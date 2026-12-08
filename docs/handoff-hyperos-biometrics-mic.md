# Handover: HyperOS 4 Global on the S26 Ultra (biometrics done, mic mode in progress)

Written 2026-12-03 at the end of a long session, for the next agent. Read this first, then
`docs/hyperos.md` (last section, "The guest's own fingerprint, PIN and face") and
`docs/hyperos-privacy-display.md`.

The owner runs this fork (`Sunehildeep/OneOS-1`, remote `origin`; upstream is `fahadalijaved/OneOS`, remote
`upstream`). Phone: Galaxy S26 Ultra (SM-S948U1, One UI 9.5, KernelSU, adb root). Guest under test: HyperOS 4
Global (`hyperos-hongkong` image, `hyper-hk` set). He wants every change to end up in a pull request so normal
users get it through staging.

## What is done and committed

| Commit | What |
| --- | --- |
| `d9ad9fc` | Merge of upstream 0.5.56 into `main`. His own work (privacy display, gaze alert, gesture edge) checked intact. |
| `28a1470` | HyperOS: own fingerprint, PIN, face; gaze alert that matches the enrolled face. |
| this commit | This handover and `scripts/dev/`. |

Confirmed by the owner on the phone: PIN, fingerprint enrol + unlock, face enrol with correct hints and
progress bars. Confirmed in logs: the enrolled face survives a session restart; privacy panel and shield bridge
run; Bring apps watcher runs.

**Not confirmed by anyone yet**
- Lock-screen face unlock in HyperOS (asked twice, never answered).
- Gaze alert with the enrolled face (`OneOSAon.startMatch`), needs a second person or
  `setprop debug.oneos.aon.faces 2` in the guest.
- Privacy display for notifications and split screen (leaves no log line; needs his eyes).
- Camera: his bundle is staged again but nobody opened the camera or checked post-processing after a shot.
- AOD auto brightness: see "Parked".
- Whether `/data/vendor_de/90` outlives a phone reboot.

## The one thing to understand about this setup

The OneOS app stages the **published** set: files on the upstream author's server, matched by hash
(`app-android/packages/hyper-hk.sha256`, `guards.txt`). Everything of the owner's is hand-staged on top, so any
re-stage from the app wipes it. That is why he "lost" the camera fix, the Mi Cloud disable and the privacy
patches at the start of this session.

A pull request can carry sources, scripts and build wiring. Only the upstream author can rebuild the set,
upload it and update the hash lists. Do not edit the `hyper-hk` package lists: the hashes point at his server.

## Build environment on this PC (none of it is in the repo)

- No HyperOS image and no `out/` from `make-overlays.sh` here. The image is on the phone:
  `/sdcard/Download/OneOS_HyperOS4_Global.img.gz`. The published set's files are in the app's cache:
  `/data/data/com.fahadali.oneos/files/oneos-files/<sha256>`.
- apktool 3.0.3 was downloaded to the session scratch folder (gone after the session; get it again from the
  iBotPeaches GitHub release).
- adb: **use `C:\Program Files\SuperDisplay\adb\adb.exe`**. SuperDisplay keeps its own adb server (v40); the
  SDK's adb (v41) kills it on every call and commands fail at random.
- Java helpers are compiled in WSL (Ubuntu). Its SDK only has the Windows `d8.bat`, so `d8.jar` is wrapped:
  a local d8 shim (a fake SDK whose build-tools/36.0.0/d8 runs d8.jar). It makes `/tmp/fakesdk` and runs
  `scripts/build-guest-fp-smali.sh` and `scripts/build-gaze-smali.sh`. For the stub dex:
  `ANDROID_HOME=/tmp/fakesdk sh switcher/patches/build_edm_stub.sh`.
- `build-gaze-smali.sh` also rewrites the three `OneOSShieldInfo*.smali` with a different hash line (CRLF
  working copy): `git checkout` them afterwards. The generated smali embeds the sha256 of the Java source;
  compute it on the LF form (`tr -d '\r' < X.java | sha256sum`) and fix the header line, or the repo's test
  for stale smali fails on Linux.
- A formatter hook reformats `.py` files on Edit/Write. For the owner's existing scripts, patch bytes with a
  small Python script instead, or the diff becomes the whole file.
- Shell heredocs passed through this harness lose one level of backslashes. Write Python that contains `\n`
  escapes to a file with the Write tool, do not inline it in a heredoc.
- The PC's C: drive filled up once from decoded jars. Clean scratch as you go.

## How the jars were built (no image needed)

`scripts/patch-built-jar.sh`'s steps, done by hand because several patchers run on one jar:

1. Pull the published jar from the app cache by hash, `apktool d -r`.
2. Run the patchers on the tree, in this order for `services_patched.jar`:
   `guest_fp_own.py`, `guest_fp_own_cleanup.py`, `hyperos_gesture_edge.py <tree> OneOSGestureEdge.smali`,
   `hyperos_face_own.py`.
3. `apktool b`, then put only the changed `classes*.dex` into a copy of the original jar, stored
   (`jar --update --no-compress`). `scripts/check-dex.py` on the result. (`scripts/dex-container-fix.py` needs
   `dexdump`; these jars are plain dex 039 with the same dex count, so it does not apply. Compare class lists
   instead.)

Other jars of the hand-staged set, each from its published file:
- `miui-framework_patched.jar` + `hyperos_face_enrolled.py <tree> OneOSFaceGate.smali`
- `miui-services_patched.jar` + `hyperos_privacy_panel.py <tree> OneOSPrivacyPanel.smali`
- `framework_patched_oneui95.jar` + `cci_oneui95_app_parcel.py`, then
  `hyperos_shield_info_bridge.py <tree> OneOSShieldInfo*.smali`
- `libsurfaceflinger_patched.so` through `hyperos_sf_privacy_regions.py <in> <out>`
- `OneOSEdmStub.dex` from the repo (`switcher/assets/`)

The results are on this PC in `out/hyper-hk-fpface/` (gitignored), sha256 prefixes:
`services 7222fd49`, `miui-framework e5f3c403`, `miui-services a432da26`, `framework_oneui95 cf80ce0c`,
`libsurfaceflinger 9496b066`, `OneOSEdmStub 023a48d6`.

**Gap for the pull request:** upstream applies every biometric patch by hand too; none of
`guest_no_biometric_remove`, `guest_fp_own_cleanup`, `hyperos_face_own` is in `scripts/make-overlays.sh`, and
nothing writes the `guards.txt` line that `guest_prepare.sh` looks for (`patches/guest_fp_own.py`,
`patches/hyperos_face_own.py`). Wire them in so one rebuild gives the whole set.

## Staging and launching by hand

State of the phone when the session ended: **a HyperOS session was running**, staged with the files above.

- Stage: `/data/local/tmp/oneos`. Originals of everything replaced: `/data/local/tmp/oneos_fpface_bak`.
- The owner's camera bundle: `/data/local/tmp/oneos_cam/samcam_bar.tar` (built from the S26 Ultra's own camera
  17.5.00.69). Staged as `samcam_bar.tar`.
- Replace a staged file: `scripts/dev/stage-swap.sh` (run on the phone as root, files to swap in
  `/data/local/tmp/fpface_in`). It keeps mode and label, rewrites the hash in `files.sha256` and `guards.txt`,
  then checks the whole stage. `guards.txt` got one extra comment line naming the patches (that line is what
  turns own-fingerprint and own-face on).
- Session scripts: the phone's copies differ from upstream's repo copies in a few comments, so apply
  `git diff upstream/main -- switcher/assets/X.sh` to the phone's copy with `patch`, do not overwrite.
- Launch (the app's own path, works with the phone locked):
  `su -c 'sh /data/local/tmp/oneos/bin/oneos_root.sh launch session 199 <16 hex> 0 1 1 1 0 1 1 1'`
  (199 is the app's versionCode; the flags are hideGms heatCap secIms edmStub verboseBoot fullLogs shareFiles
  mediaChip, taken from `session.env`). It refuses, before changing anything, when:
  - a leftover `logcat_capture.sh` is in the stage: move it to `attic/<epoch>/`;
  - the battery is at 42.0 C or more: wait (back-to-back switches heat the phone).
- Return: write anything to `$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_return` (the folder had to
  be made once, owned like its parent). Wait for "One UI restored in place" in `auto_return.log`.
- Run something inside the guest:
  `busybox nsenter -t <guest system_server pid> -m -- /system/bin/sh /data/oneos_genv.sh <command>`.
- Full session log: `/data/local/tmp/oneos_logs/boot.log*`.
- Never tap "set up again" in the OneOS app: it restores the published files.

Manual fixes that live only in this guest's data (not in scripts yet):
- `pm disable-user --user 0 com.miui.cloudservice` (the "Can't get a valid device ID" toast).
- Bring apps: the app sends its catalog at launch; an adb launch skips that. `scripts/dev/OneOSBringCatalog.java`
  builds the same catalog in One UI (through `app_process`, as root, no `ActivityThread.systemMain`: that
  aborts in One UI's font set-up), then `oneos_root.sh bring-catalog <bytes> < file`. Done once; 87 user and
  267 system apps.

## Mic mode: where it stopped

Goal: Samsung's call mic modes (Standard / Voice focus) in HyperOS, with a switch. The owner believed he had
built this earlier. He had not: the phone only holds his research from 2026-11-29 (`/data/local/tmp/callcap*`,
`cap5.sh`, `apm/`, `sec/`), and that test never ran during a call.

**What One UI does** (its `services.jar`, `com.samsung.android.server.audio.MicModeManager` / `MicModeType`):

| Call type | Key | Values |
| --- | --- | --- |
| Internet calls (audio mode 3) | `l_mic_input_control_mode` | 0 standard, 1 voice focus, 2 a third mode (not tried) |
| Cellular calls (audio mode 2) | `l_mic_input_control_mode_call` | 0 standard, 1 voice focus |

There is no auto mode. One UI remembers the last choice (`Settings.System` `mic_mode_enable`,
`mic_mode_effect`, `voip_call_mic_mode`, `call_mic_mode`).

**Three blockers found, all solved without touching Samsung's HAL:**

1. HyperOS's AudioFlinger takes the key and drops it (`DeviceHalAidl: setParameters`, nothing reaches the
   HAL): HyperOS runs without Samsung's vendor-parameter extension. Send it straight to
   `IModule.setVendorParameters` instead: `scripts/dev/hal-vendor-param.sh <key> <value>`, run inside the
   guest. Same route as `g_call_sim_slot` in `guest_start.sh`. The HAL answers
   `onSetSECTelephonyParameters set voip_isolation_mode as 1` / `set call_isolation_mode as 1`.
2. His test used the internet-call key only. Cellular needs the `_call` key.
3. The HAL applies the internet-call mode in `AudioEffect::SetVoipMicModeEffect` (libaudiocorehal.qti.so,
   0x19b98c), which returns early unless the platform mode is 3 **and both** VoIP streams exist and are
   active: `VOIP_RECORD` and `VOIP_PLAYBACK`. HyperOS opens the VoIP mic stream (with AEC and NS) but plays the
   call through its FAST output, so `VOIP_PLAYBACK` stays idle. A silent track with
   `USAGE_VOICE_COMMUNICATION`, 48 kHz stereo, `PERFORMANCE_MODE_NONE` lands on HyperOS's `VOIP_RX` output and
   activates it: `scripts/dev/OneOSVoipRx.java`. With it running during a live internet call the HAL logged
   `pal_set_param: param id 1007`, `SetVoipMicModeEffect set mode as 1`, and `... as 0` when switched back.

**Not verified:** that it is audible (needs someone on the other end), cellular calls (the HAL said
`configureMicMode: invalid pal handle` outside a call, which is expected), and whether the silent track
changes call volume or echo.

**To build:**
- A helper in `OneOSEdmStub.dex` (like `OneOSAon`, started from the UI Activator in `oneos_switch.sh`, only when
  the phone's audio HAL has the keys): watch the audio mode; in mode 3 send the key and run the silent track
  while the mode is not standard; in mode 2 send the `_call` key; remember the choice across calls.
- A switch. **The owner refused a notification.** HyperOS has no native in-call mic switcher in this build:
  SystemUI's "Mic noise cancellation" (`volume/panel/component/mnc`) is AOSP's desktop studio-mic entry with
  its availability compiled to false; Settings' "Suppress noise during calls" arrays are referenced by no
  screen; Global HyperOS uses Google's Phone app. Options put to him, unanswered when he left: a control
  centre tile (my pick; needs a small tile app staged with the session, and a request-file handshake like the
  guest app's `oneos_return`), HyperOS's volume panel (Xiaomi plugin code, fragile), or a Settings toggle.
  **Ask him before building.**

## Parked

- **AOD auto brightness** (he asked to check): HyperOS has AOD on (`doze_always_on=1`), state `DOZE_SUSPEND`,
  brightness reason `manual`, doze brightness config 0.0. At that moment the panel's backlight
  (`/sys/class/backlight/panel/brightness`) read 0 and `/sys/class/lcd/panel/alpm` read 0 in a bright room.
  Either AOD was not showing or it shows only after a tap. Ask him what he sees, then sample those nodes
  while he covers the light sensor.
- **Camera post-processing** (he asked to check): needs one photo taken in HyperOS, then read
  `camera_worker.log` and the session log for the processing stage.
- **Region change crashes HyperOS**: `failed to set system property "ro.miui.region"`
  (`MiuiInitServer$InitCustEnvironmentTask.importCustProperties`). One UI's property service refuses the
  write and Xiaomi's code does not catch it. Seen once at 15:34.
- **Google accounts into the guest**: discussed, not started. Risky (the login token is tied to the device
  registration, the keystore ranges differ, Google may revoke it). If tried, with a throwaway account first.
- `hyperos_face_own.py` has no unit test; it was checked against the real jar only.
- `scripts/test-guest-local-lock.py` was not run after `OneOSGuestFp` changed.

## Things the owner said that matter

- "Make sure my changes aren't overwritten": check his files after any merge.
- He wants real functionality copied from the Xiaomi/Samsung originals, not approximations ("lets copy the
  real functionality").
- No notification for the mic switch.
- Short answers. He reads little and is often on his phone.
- Commit and push when he says so; `main` on `origin` is where his work goes.
