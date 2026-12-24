# iOS (OneiOS)

**iKernel (Native)** is the recommended default engine on supported iOS 27 phones (Galaxy S24 Ultra, S25/S25+/S25 Ultra,
S26/S26 Ultra, S23 series, Z Fold5/6/7, Z Flip5/7, etc.) whenever a runtime with `bin/ikernel` and `bin/ikernel-gpuhost`
is staged and the user has not explicitly picked another engine. With no `engine=` in any `xnuhost.conf`, the switch
(`oneios_switch.sh`) now starts iKernel on every phone whose staged runtime has `bin/ikernel`, hosted-only devices
included (OneiOS #529, owner decision 2026-12-25), and root's `engine` status line reports it, so the app shows
iKernel. **Hosted XNU (`xnuhost`)** is the compatibility choice: an explicit `engine=xnu`, a runtime without
`bin/ikernel`, or the Galaxy A56's iOS 16.5 (`20F66`) image.

**Gunyah (native VM)** is very experimental, buggy, and not recommended on most phones. It appears last in **Runtime
engine** (below iKernel and Hosted XNU), is never selected automatically by default on any phone, and shows a one-time
disclaimer before the first engine pick, guest setup, or switch (`OneiosGunyahPrefs`, `alpha_accepted`). It was tested
only on the base Galaxy S25 (SM-S931B). A phone without `/dev/gunyah` is told so in the picker, as is any phone blocked
by the runtime's probe (`gunyah-blocked firmware|reset|refused`, from `oneios_gunyah.sh --check-device`), such as locked
Samsung SM8650 firmware (Galaxy S24 Ultra) or a phone where the last Gunyah start was refused or restarted the phone.
Guest setup is refused there too, before its download.

When Gunyah is explicitly selected and the runtime includes the Gunyah guest kit, **Prepare Gunyah guest** appears on
the iOS page. OneOS asks before downloading from Apple and shows preparation progress while One UI remains running.
Setup stages the guest separately from the hosted image and keeps any existing Gunyah data. Switching is
a separate action. [Gunyah setup guide](https://github.com/akshaynexus/OneiOS/blob/main/docs/gunyah.md#on-phone-setup-with-the-guest-kit)

OneiOS integrates Apple's iOS as a OneOS-style session alongside One UI. Unlike OneOS's Android guests, OneiOS is not an
`ImageRef` and uses no Android framework overlays or guard jars: One UI's framework stops, and the session starts
**`xnuhost`** — OneiOS's source-built XNU running as a userspace Linux process on One UI's kernel — against an iOS image
set built or imported by the user.

Volume Up + Volume Down held for 3 seconds returns to One UI in place when every post-session check passes, or by a
clean reboot failsafe otherwise. Holding **Power + Volume Down (~7 s)** performs a hardware restart into One UI from any
state.

The runtime, kernel patches, hardware bridges, and CLI live in
[akshaynexus/OneiOS](https://github.com/akshaynexus/OneiOS). This document describes OneOS's side of the integration and
the contract between the two repositories.

## Scope and device support

| Tier | Devices | iOS build(s) | Gate behavior |
|---|---|---|---|
| **Tested & working** | Samsung Galaxy S24 Ultra (`SM-S928`, `e3q`, `SM8650`, profile `s-ultra-8650`, incl. `SM-S928B/U/U1/W/N/0`) | iOS 27.3 (`24C69`, recommended), iOS 27.2.1 (`24B156`), iOS 27.0.1 (`24A446`) | Experimental warning + acknowledgement tick required before every switch. |
| **Offered (untested)** | Galaxy S25 / S25+ / S25 Ultra (`SM-S931/S936/S938`, `pa1q/pa2q/pa3q`, `SM8750`) | iOS 27.3 (`24C69`, recommended) / `24B156` / `24A446` | Shown with explicit not-this-phone warning, device note, and acknowledgement tick. |
| **Offered (untested)** | Galaxy S26 / S26 Exynos / S26 Ultra (`SM-S942`/`SC-51G`/`SM-S948`, `m1q/m1s/m3q`, `SM8850`/`s5e9965`) | iOS 27.3 (`24C69`, recommended) / `24B156` / `24A446` | Shown with explicit not-this-phone warning, device note, and acknowledgement tick. |
| **Offered (untested)** | Galaxy S23 (`SM-S911`, `dm1q`, `SM8550`) | iOS 27.3 (`24C69`, recommended) / `24B156` / `24A446` | Shown with explicit not-this-phone warning, device note, and acknowledgement tick. |
| **Offered (untested)** | Galaxy A56 (`SM-A566`, `a56x`, `s5e8855`, profile `a56`) | iOS 16.5 (`20F66`, prelinked with `24A446` XNU) | Shown with explicit warning and acknowledgement tick; Make iOS image builds `20F66` only. |
| **Experimental** | Galaxy A55 (SM-A556, a55x, s5e8845, profile a55) | iOS 16.5 (20F66, prelinked with 24A446 XNU) | Hosted only. Requires a OneiOS runtime with the galaxy-a55 row from [OneiOS #209](https://github.com/akshaynexus/OneiOS/pull/209). Contributor-reported boot and brightness on SM-A556E; this combined build has not been tested on hardware. |
| **Automatic, untested** | Unlisted ARM64 devices with a model and codename | iOS 27 | Requires iKernel, DRM takeover, hardware Metal and explicit untested-device and takeover acknowledgements. |
| **Unavailable** | Missing identity, incompatible ABI, disabled or conflicting device profiles | — | No automatic offer. |
| **GPU not supported** | Galaxy A15 (`SM-A155*`, `a15`, MT6789), Moto G06 (`lagos`, MT6769), Galaxy A16 (`SM-A165*`, `a16`, MT6789), Galaxy A33 (`SM-A336*`, `a33x`, Exynos 1280), and any other Mali GPU reporting Vulkan below 1.3 | — | Refused before anything is staged or switched; no tracker reports for it. Tracked in [OneiOS #549](https://github.com/akshaynexus/OneiOS/issues/549). |

**GPU not supported (OneiOS #549).** iKernel draws through hardware Metal (metal2vulkan), which needs a Vulkan
1.3-class GPU with the features and workgroup limits Metal's shaders use. `OneiosGpuSupport` (core/model, unit tested)
decides from facts read without root (model, codename, `ro.soc.model`, `ro.hardware.egl`, Android's
`FEATURE_VULKAN_HARDWARE_VERSION`): the four phones of #549 are refused by model prefix or codename whatever the probe
says, since the A15 (#507) and the G06 (#505) report Vulkan 1.3 and the iKernel GPU host still refuses them
(`rt-refused-no-device`); the A16 (#514) lacks the required features and limits; the A33 (#504) reports Vulkan 1.1.
Any other Mali GPU (EGL `mali`, or a Mali-only chip) whose Vulkan version is below 1.3 is refused by the same rule. A
Mali GPU with Vulkan 1.3 or an unknown version is not refused, and Adreno and Xclipse GPUs are not judged by it. On a
refused phone the iOS page shows a **GPU not supported** card with the reason and the main button is off; every
setup job (download, import, Make iOS image, kernel update, switch) is refused before it starts, and so is the
automatic update. Report a problem, Report a device test, crash reports (manual and automatic), failure reports and
profile requests show the explanation instead of sending, with **View logs** and a link to #549. Checking, returning
to One UI, removing and viewing logs still work.

The **automatic profile** applies only to the iOS card. It never adds an Android ROM choice or
modifies the user's saved engine. The app checks eligibility again before launch. Both
`status ikernel-metal` and `switch VERSION 1 takeover ikernel-metal` request native takeover
and require the staged runtime's automatic Metal preflight confirmation. Update the runtime if
the confirmation is missing. The GPU host must then open a hardware device before iOS launches.
There is no 2D fallback. After returning to Android use **Report a device test** on the iOS page.
The trial was tested with host fixtures only.

### Decentralized host device table

Supported host devices are defined in `akshaynexus/OneiOS` (`runtime/bridges/hw/host_device.rs`), published as
`devices.json` at the repo root and packed into every runtime tarball at `lib/devices.json`.
The automatic offer leaves this list unchanged. Known profiles and valid manifest matches take priority.

`OneiosHostDevices.resolve` resolves the device list in order without blocking the UI:

1. Daily background fetch of `https://raw.githubusercontent.com/akshaynexus/OneiOS/main/devices.json` (30 min backoff on
   failure).
2. Last-good cached copy in app storage.
3. Staged runtime's `lib/devices.json`.
4. Built-in offline fallback (`OneiosSystem.PROFILE_IDS` and fallback notes in `Oneios.kt`).

## Architecture: OneOS vs. OneiOS

The integration splits strictly between the Android app (this repository) and the staged OneiOS runtime (from
`akshaynexus/OneiOS` releases):

| Component | Owned by | Contents & role |
|---|---|---|
| **OneOS Android app** | This repository (`app-android`, `full` edition only) | Systems card & iOS screens, root launcher & stage verification (`OneiosRoot`), pinned `assets/root/oneios_root.sh` and boot-status assets (`boot_status.sh`, `OneOSBootStatus.dex`, `oneos_boot_icon.png`), release download/import orchestration (`zstd-jni`), and `oneios-tool serve` JSON-RPC client. |
| **OneiOS runtime package** (`oneios-runtime-<ver>-arm64.tar.zst` + `.sha256`) | `akshaynexus/OneiOS` GitHub Releases | `bin/xnuhost`, hardware bridges and phone check tools (`bridgectl`, `gpuctl`, `displayctl`, `brightctl`, `camctl`, `oneios-display`, `oneios-audio`), `bin/oneios-tool`, session scripts (`scripts/oneios_switch.sh`, `scripts/oneios_return.sh`), per-build XNU kernels (`kernel/`), prelink pairing files (`lib/kb/<build>/`), IPSW profiles (`lib/profiles/`), manifests (`lib/devices.json`, `lib/checks.json`, `lib/switches.json`), and guest plug-ins (`lib/guest/`). |
| **iOS image set** (`manifest.json`, volumes, `kernel.kc`, overlay) | User-owned (**never** bundled in git or releases) | Built on-phone via **Make iOS image** (downloads directly from Apple and prelinks locally) or imported from a user-built `.tar.zst`. Neither OneOS nor OneiOS ever hosts or ships Apple firmware, IPSWs, or kernelcaches. |

### Package and manifest contract (format 1, session ABI 1)

Both runtime tarballs and imported image sets are plain ustar/pax/GNU tars compressed with zstd (window at most `2^27`,
e.g. `zstd -19 --long=27`), containing regular files and directories only (no symlinks, device nodes, or `..` segments),
with a top-level `runtime.json` or `manifest.json` (`format: 1`).

- **Runtime verification:** `OneiosManifests` checks `format == 1`, `session_abi == 1`, `xnuhost` executable entry, and
  every file's exact size and SHA-256 while streaming through root's `receive` verb. `scripts/oneios_switch.sh` and
  `scripts/oneios_return.sh` are ordinary runtime files verified under `runtime.sha256` — they are not embedded in the
  APK.
- **Image verification:** every file listed in `manifest.json` is verified by size and SHA-256 on import and recorded in
  `image.sha256` and `image.ids`. Mutable session overrides live separately in `$STAGE/config/xnuhost.conf` so toggling
  switches never invalidates image verification.
- **Multi-build kernels and pairing data:** `runtime.json` advertises per-build kernels (`kernels[]`) and prelink
  pairing directories (`kbs`, under `runtime/lib/kb/<build>/`). Only Apple's decoded `kernelcache.macho` (fetched from
  Apple on-device and verified against the pinned SHA-256) is stored in writable `$STAGE/kb/` (or `kb-<BUILD>/`).

## Stage layout and `oneios_root.sh` contract

OneiOS uses its own root-only stage at `/data/local/tmp/oneios` (`root:root`, mode `0700`), completely separate from
OneOS's Android stage (`/data/local/tmp/oneos`). Neither session kind starts while the other has active mounts or an
open session.

| Path under `/data/local/tmp/oneios` | Purpose |
|---|---|
| `bin/oneios_root.sh` | Pinned root helper (`BuildConfig.ONEIOS_ROOT_SHA256`, `ONEIOS_ROOT_BYTES`). |
| `bin/boot_status.sh`, `bin/OneOSBootStatus.dex`, `bin/oneos_boot_icon.png` | Shared OneOS boot-status renderer, pinned via `BuildConfig.ONEIOS_BOOT_SCREEN_SHA256`. |
| `runtime/`, `runtime.conf`, `runtime.sha256`, `runtime.ids` | Staged runtime (including `runtime/scripts/oneios_switch.sh` and `oneios_return.sh`), read-only in a session. |
| `image/`, `image.conf`, `image.sha256`, `image.ids` | Staged iOS image set, read-only in a session. |
| `config/xnuhost.conf` | Mutable user/session settings outside `image/` and `manifest.json`; survives runtime/image updates. |
| `data/` | Guest writable state; preserved across runtime/image updates, deleted by Remove. |
| `session/` | Active/last session state (`xnuhost.pid`, `xnuhost.log`, `xnuhost.exit`, `ready`, `return.request`, `tmp/`). |
| `control/` | Host-side switch/return control (`state`, `stop.lock`, `stopped`, `base/`, `bootui/`, `display.log`, `watchdog_feeder.log`, `usb.log`); read-only inside `xnuhost`'s namespace. |
| `logs/` | Rotated `xnuhost-<epoch>.log` files (last 5 sessions) and kernel update receipts. |
| `checks/` | Hardware check logs, camera captures, and saved backlight/ALS restore values. |
| `kb/`, `kb-<BUILD>/` | Cached Apple decoded `kernelcache.macho` per build for fast kernel updates. |
| `tool/`, `make/`, `make-kernel/`, `kernel.prev/` | `oneios-tool serve` scratch/work folders and previous kernel fallback set. |

### Launcher and verb contract

`OneiosRoot` (`:core:root`) never executes scripts from app storage. Every privileged call uses a fixed launcher string
that verifies ownership (`0:0`), permissions, byte length, and `BuildConfig.ONEIOS_ROOT_SHA256` before invoking
`$STAGE/bin/oneios_root.sh` with strictly validated arguments (plain tokens, decimals, 64-hex digests, or safe relative
paths).

| Category | Verbs | Contract & guarantees |
|---|---|---|
| **Read-only inspection** | `status [ikernel-metal]`, `logs`, `logfile`, `switchlog <offset>` | `status` answers without creating a stage if absent and runs quick stat/id preflight (`ONEIOS_CHECK_QUICK=1`). Log reads require a single-link regular file, reject symlinks and have time limits. The switch follower reads only `switch.log` and accepts a decimal byte offset. |
| **Package & kernel staging** | `begin`, `receive`, `script`, `finish` (`runtime\|image\|kernel`), `restore kernel`, `kbinput`, `kbcache`, `kbclean`, `remove` | Writes only inside `$STAGE`. Verifies byte count and SHA-256 on every file received. `script` stages only the pinned boot-status assets (`boot_status.sh`, `OneOSBootStatus.dex`, `oneos_boot_icon.png`). `remove` refuses during an active session. |
| **Session config** | `conf` (`load\|show\|check\|set\|unset\|write\|write-force\|restore\|engine`) | Reads/edits `$STAGE/config/xnuhost.conf` atomically via the staged `oneios-tool` (and `conf engine` for `xnu` vs `ikernel`) without modifying `image/` or `manifest.json`. |
| **Native iOS update** | `update-ikernel`, `remove-old-ios` | `update-ikernel` downloads, migrates, selects and verifies iOS 27.3 while stopped (accepts staged `24B156` or `24C69` images; with no native root yet it prepares from the staged image first). A separate switch requires user confirmation. `remove-old-ios` deletes the copy that update replaced (`oneios-tool phone ikernel old-v54 --remove`, or unused `.v54-*` leftovers when `ikernel-root` is absent), on any selected engine while iOS is stopped. |
| **Experimental macOS guest (iKernel)** | `prepare-macos [ipsw_path_or_url]` | Prepares the separate `$STAGE/ikernel-macos-root` directory using the verified runtime's `oneios-tool phone ikernel prepare-macos --local "$STAGE"` (optionally passing `--ipsw <https-url-or-local-.ipsw>`). Never modifies `$STAGE/ikernel-root` or `$STAGE/image/`, and refuses during an open session. `status` emits `macos-root ready\|missing` and `guest-os ios\|macos`. |
| **Native iOS storage** | `ikernel-storage show\|auto\|<GiB>` | Measures the prepared iKernel root or updates the shared capacity with the verified runtime tool while iOS is stopped. |
| **iOS storage use** | `storage show`, `storage clean <downloads\|kernel-backup\|ikernel\|hosted-data\|remove-macos>...` | `show` reads only: one `du` over the stage and the Gunyah guest, as `storage-item <id> <KiB>` and `storage-free <KiB>` results (ids `image`, `runtime`, `hosted-data`, `ikernel`, `remove-macos`, `other`, `gunyah`, `old-ios`, `kernel-backup`, `downloads`; a file linked into two places counts once, where it is in use). `clean` deletes downloads/build caches (including inactive `kb-*` and interrupted repairs), the kept older kernel, unused engine data (`ikernel` only when Hosted XNU/Gunyah is selected; `hosted-data` only when iKernel/Gunyah is selected), or the separate experimental macOS root and scratch (`remove-macos`, never touching `$STAGE/ikernel-root`); it refuses during a session, with the stage mounted, or while a download or build runs. The "iOS storage" page deletes replaced native copies with `remove-old-ios` (on every engine) and the Gunyah guest with `gunyah-reset`. |
| **On-phone tooling & checks** | `tool`, `untool`, `check`, `uncheck`, `checkfile` | Runs verified `runtime/bin/oneios-tool serve` (stdio JSON-RPC) or staged hardware check tools beside One UI. Refuses during an active session; `uncheck` restores backlight/ALS/display state after a stop or timeout. |
| **Session control** | `switch <versionCode> <ack> [hosted\|takeover] [xnu\|ikernel\|ikernel-metal\|gunyah]`, `return` | Executes verified `$STAGE/runtime/scripts/oneios_switch.sh` and `oneios_return.sh` detached in `init`'s mount namespace. `switch` runs full preflight hashing before touching One UI. With `ikernel` active, root verifies `runtime/bin/ikernel` and `runtime/bin/ikernel-gpuhost`, forces `ONEIOS_SESSION_MODE=takeover`, and exports `ONEIOS_ENGINE=ikernel`. `return` is a no-op if no session is open. |
| **FairPlay, Apple ID shim and SAPD pieces** | `patches`, `addon-merge`, `sapd-place <kitdir>`, `sapd-kit <dir>`, `corefetch <dir>`, `corefp-place <apk...\|dir>` | `patches` is read only: the staged `oneios-tool image patches --stage STAGE` names every piece (`@@PATCH <id> <applied\|missing\|unknown> <detail>` in the fixed id order `kernel`, `kernel-fairplay`, `kernel-service-addon`, `kernel-sapd-inject`, `kernel-appleid-compat`, `addon`, `shim-appleid`, `shim-activation`, `shim-location`, `shim-fairplay`, `sapd-service`, `sapd-mescal`, `sapd-assets`, `corefp-kit`, `conf`, `boot`, then `@@PATCHES done: N items, A applied, M missing, U unknown`), and root answers `@@RESULT patch <id> <state> <detail>` per item and `@@RESULT patches <applied> <missing> <unknown>`; it writes nothing. `addon-merge` (`image addon-merge`) and `sapd-place` (`image sapd-place --kit`) write `kernel.kc.gpuaddon`, `overlay/userland/owner-trust.json` and the set's `manifest.json` into root's empty scratch folder; root checks every word of the `@@ADDON`/`@@SAPD placed:` line and every file (size, SHA-256, nothing else), rewrites `image.sha256` and `image.ids` and moves the three files in. `sapd-kit` (`sapd kit-fetch --out DIR`) checks every `@@KIT file: PATH SHA256 BYTES` line against what the tool wrote. `corefetch` (`corefp fetch --out DIR`) downloads Apple Music's APK/XAPK from APKPure (never installed) and checks every `@@APKFET file: PATH SHA256 BYTES` line; `corefp-place` extracts `libCoreFP.so` from an installed package's APKs (`base.apk` plus any Play Store `splitSourceDirs` under `/data/app/~~.../`, owned by `system` 1000 or `root` 0) or a fetched stage folder (removing the fetched folder once placed or empty). All refuse during a session, refuse a runtime whose tool has no command ("needs a newer runtime"), and a refusal leaves the staged set exactly as it was. |

## Session flow and safety invariants

Every safety mechanism for returning to One UI runs on One UI's side of the kernel and does not depend on iOS or
`xnuhost` being responsive.

### Session lifecycle

1. **Preflight (`oneios_switch.sh --check`):** Before any host change, verifies root, stage ownership, runtime
   `session_abi == 1`, arm64 ELF `xnuhost`, full `runtime.sha256` hashes, image manifest and hashes, One UI fully up,
   no open OneOS/OneiOS session, readable volume keys, battery/free-space minimums, and the acknowledgement tick. Any
   failure returns `PREFLIGHT REFUSED: <reason>` with One UI untouched.
2. **Way-back arming & baseline:** Captures One UI's baseline (critical daemon PIDs, SELinux mode, brightness, CPU/GPU
   clock caps, USB gadget state) and starts the host-side watcher, volume-key readers, and key-state poller in `init`'s
   mount namespace, holding kernel wakelock `oneios_session`. One UI is not stopped unless every return helper is up.
3. **Framework handoff & boot screen:** Under `control/stop.lock`, saves shmem THP mode (sets `advise` for 2 MiB host
   pages), stops One UI's `zygote`/`zygote_secondary` (leaving `surfaceflinger`, vendor composer, `audioserver`, `netd`,
   `vold`, `keystore2`, and radio running), starts Samsung's software watchdog feeder, and shows OneOS's boot-status
   screen (`control/bootui/`) until `oneios-display` posts the first non-black guest frame (`session/ready`).
4. **Isolated `xnuhost` execution:** Starts `xnuhost` inside a new mount namespace and cgroup
   (`/sys/fs/cgroup/oneios_session`, `oom_score_adj = 500`), waiting on it from the inner shell so its exact exit code
   or signal is always recorded to `session/xnuhost.exit` and `session/xnuhost.log`.
5. **Return to One UI (`oneios_return.sh`):** Coordinates via `control/stop.lock`, stops `xnuhost` and the session
   cgroup/namespace, restores clocks/brightness/shmem/USB, and passes Gates A, B, and C — or triggers the reboot
   failsafe if any check fails or times out.

### Isolation and hard prohibitions

- **Mount namespace isolation:** `xnuhost` runs in a fresh mount namespace with `$STAGE` bind-mounted over `/data`. One
  UI's app data, `/data/system`, and `/data/misc` (keystore, gatekeeper, lock-screen state) do not exist in that
  namespace; the inner shell aborts before starting `xnuhost` if any host `/data` path is visible or if `runtime`,
  `image`, `control`, `bin`, or `config` is writable.
- **Resource containment:** `xnuhost` runs in `/sys/fs/cgroup/oneios_session` with `oom_score_adj = 500` so the kernel
  ends `xnuhost` before host daemons or return helpers under memory pressure.
- **Forbidden operations:** `xnuhost` and the session scripts never grab side/volume key devices (`EVIOCGRAB` is
  forbidden on key inputs), never run realtime threads, never leave their cgroup or mount namespace, never lower
  `xnuhost`'s OOM score, never call `setenforce`, never write `persist.*` properties, never modify One UI partitions,
  never talk to `vold`/`keystore2`/`gatekeeper`/`weaver`/`locksettings`, and never write under `/sys/power` other than
  holding the host-side `oneios_session` wakelock.

### Layered return paths

| Priority | Mechanism | Guarantees |
|---|---|---|
| 1 | **Volume Up + Volume Down for 3 s** (`getevent -lq` readers + `getevent -pl` `EVIOCGKEY` state poll) | Host-side processes in `init`'s mount namespace, root cgroup, `oom_score_adj = -1000`. Key-state polling works even if a process grabs input events. |
| 2 | **Host watcher** | Triggers return on `session/return.request` (keys, guest `XH_HALT_RETURN`, or `adb`), on `xnuhost` exit (recording exit code/signal in `session/xnuhost.exit` + OOM/dmesg/lmkd diagnostics), if `xnuhost` fails to start within 60 s, or if `session/ready` is not written within 600 s. |
| 3 | **In-place return (`oneios_return.sh`)** | Coordinates atomically with the switch via `control/stop.lock`. Sends `SIGTERM` (20 s) then kills the session cgroup/namespace, restores clocks/brightness/shmem/USB, verifies **Gate A** (no leftover session processes or stage mounts, critical host daemons & SELinux unchanged), **Gate B** (restarts vendor composer, SurfaceFlinger, audio/media/zygote restart list), starts One UI's zygote, and verifies **Gate C** (`system_server` survives through user 0 unlock). |
| 4 | **Per-step return guard & reboot failsafe** | Dedicated guard enforces per-step deadlines (90 s stop, 45 s Gate A, 75 s Gate B, 45 s zygote start, 290 s Gate C; 600 s total). Any failed gate or timeout executes the reboot failsafe (`oneios-inplace-failsafe`) cleanly back to One UI. |
| 5 | **Power + Volume Down (~7 s)** | PMIC hardware restart. Always boots into One UI because sessions make no persistent changes to partitions, properties, or SELinux. |

### Optional Android takeover mode

The Switch confirm sheet offers an opt-in **Android takeover** toggle (`session-mode=takeover`) on every phone (since
2026-12-18; before, only the `s-ultra-8650` and `s-ultra-8850` profiles). It was tested only where OneiOS's host
table (`devices.json`) has `takeover: true`, or on those two profiles. On any other phone, the sheet shows one more
tick, `OneiosSystem.TAKEOVER_UNTESTED_ACK`, while the takeover is on (iKernel, or the toggle ticked), and Switch
needs it then. Before stopping One UI, preflight verifies that `xnuhost --host-info` reports `takeover=yes` or
`takeover=untested` (it warns on `untested`). A runtime up to 0.1.94 reports `takeover=no` there, and the switch
refuses it. In takeover mode, `xnuhost` grabs only the touchscreen (`sec_touchscreen`, never key devices), the
switch stops non-critical services listed in `takeover-stops` (restarted in Gate B), optionally reclaims caches, and
runs a host-side battery-temperature CPU cap (50 °C / 52 °C / 55 °C return trigger). All state is restored on return.

### Native iKernel runtime engine (`engine=ikernel`)

Alongside the default **Hosted XNU** engine (`engine=xnu`), OneOS supports switching to **iKernel (Native)**
(`engine=ikernel`, `xnuhost --mode ikernel`) when the staged runtime includes executable `bin/ikernel` and
`bin/ikernel-gpuhost`. The status check verifies the presence of each executable and its entry in `runtime.sha256`.
`OneiosFlowTest` exercises the missing-file and checksum refusal messages with both paths.

- **Configuration (`oneios_root.sh conf engine`):** Selecting **iKernel (Native)** in the iOS page or **Switches**
  writes `engine=ikernel` and `session-mode=takeover` to `$STAGE/config/xnuhost.conf`, and clears hosted-XNU RAM
  reserve/cap overrides (`ram`, `ram-percent`, `ram-session-reserve`, `ram-giveback`) so iKernel automatically allocates
  full CPU, GPU, and RAM with no reserved RAM limit. Selecting **Hosted XNU** removes `engine=ikernel` (writing
  `engine=xnu` if an image config specifies `engine=ikernel`) and keeps all existing hosted-XNU behavior unchanged.
- **Session launch (`oneios_root.sh switch`):** When `engine=ikernel` is selected (via `config/xnuhost.conf` or the
  optional fourth `switch` argument `ikernel`), `oneios_root.sh` verifies both executables against `runtime.sha256`,
  automatically forces takeover mode (`ONEIOS_SESSION_MODE=takeover`), and exports `ONEIOS_ENGINE=ikernel` to the
  runtime-packaged `oneios_switch.sh`. All return-to-One-UI safeguards (volume-key chord, host watcher, wakelock,
  watchdog feeder, and `oneios_return.sh` in-place restore / reboot failsafe) stay active.
- **Update to iOS 27.3** is available on the iOS page in One UI for a prepared default iPhone18,2 native
  iOS 27.2.1 (24B156) installation. If the staged tool predates the update command **or** the staged runtime
  lacks a complete OneiOS.app, the row first checks for and installs a newer OneiOS runtime through the normal
  release downloader. Status reports `native-companion missing` for a missing, empty, unowned or unlisted
  executable, Info.plist or app icon. This quick check does not replace the installer's verification.
  The app checks the native build and prerequisites again before downloading firmware. If no newer release
  supplies the companion, import a complete runtime before retrying. Do not erase the existing iOS files.
  Finish or cancel an in-progress OneOS APK installation before starting an upgrade; replacing the app can
  stop the migration worker.
  Allow 11.9 GB of downloads from Apple and 36 GiB free plus room for a copy of your iOS data. The verified
  runtime tool checks the pinned firmware and installs a separate native root and disk, keeping the old pair.
  Interrupted downloads can resume. A previous migration or existing slot blocks replacement to protect user data.
  The hosted image stays on 24B156. The iOS page shows **iOS 27.3 (24C69) is installed** separately.
  **Checking the copy of your iOS data** follows the copy step. A reported mismatch stops the upgrade.
  The runtime prerequisite replaces the runtime files only. The native installer handles the separate copy of
  guest data and registration of the OneiOS app in the new installation.
  After a successful update and fresh preflight, choose **Switch to iOS 27.3** with the normal safety checks
  or **Later** to stay in One UI. No switch starts automatically, and no download beyond a new install's own 27.3 pick.

  On first start, iOS may ask you to finish setup. Follow the prompts without erasing data. Check your apps,
  including OneiOS, and your personal files. The retained installation is a separate copy. Changes made after
  the upgrade do not sync between versions. **Remove the iOS files** deletes both installations and their data.
  **Delete the old iOS 27.2.1 copy** (shown while status says `native-old 1`) deletes only the replaced system, its
  disk and its data copy, after a confirmation. There is no way back to it.

  **New installs and version alignment:** **Make iOS image** offers **iOS 27.3 (24C69), recommended** first (followed by
  27.2.1 `24B156` and 27.0.1 `24A446`), building one `24C69` image set directly from Apple for both Hosted XNU and
  iKernel (`prepare-v54` prepares `24C69` directly from a staged `24C69` image). `status` reports `native <build>` and
  `native-old 1` on every engine whenever `ikernel-root` or `.v54-*` copies exist. When iKernel is already on `24C69`
  while the Hosted XNU image is still on an older build, the iOS page and **iOS storage** show **Update Hosted XNU to
  iOS 27.3** to align both engines on the same `24C69` image without losing data.

  The optional `status` record `native 24B156`, `native 24C69`, `native unprepared` or `native runtime` comes from a
  verified staged tool check. `unprepared`: iKernel is selected and the 24B156 image has no native root yet.
  `runtime`: the tool lacks `update-v54`. The root verb accepts no arguments and runs
  `$STAGE/runtime/bin/oneios-tool phone ikernel update-v54 --local "$STAGE"`. OneOS requires success and a single
  `native 24C69` result, then repeats status before presenting the switch dialog. Host-tested only. The app flow
  has not been booted on a phone.
- **iOS storage** is under **On this phone** on the iOS page, with every engine. Return to One UI first. It shows what
  each iOS installation uses (with version/build labels for Hosted XNU and iKernel) and the phone's free space, then
  the old and unused files that can go, each with its size and a tick: downloads and old build caches (ticked by
  default, including inactive `kb-*` folders and repair backups), replaced old native iOS copies and leftover `.v54-*`
  archives (shown and deletable on every engine), the kernel before the last update, unused other-engine data
  (`ikernel` when Hosted XNU/Gunyah is selected; `hosted-data` when iKernel/Gunyah is selected, both unchecked by
  default), and the Gunyah guest. **Free** asks once and deletes them. What the active engine runs from is shown and
  cannot be deleted there. A staged `sapd-kit` with a nonempty, root-owned `sapd-ios` counts
  with the image because native iKernel can load it directly. Clearing downloads keeps that kit
  and can remove an unfinished fetch.
- **Change how much space iOS can use**, on the same page with iKernel, opens the size limit.
  Opening the editor measures the native iOS files once and shows used and available space alongside free space
  on the phone. **Automatic** uses the available shared space while keeping 2 GiB for One UI. For a smaller or
  larger limit, choose **Custom capacity (GiB)**, enter the desired total in whole GiB and tap **Save**.
  OneOS previews the available space and rejects sizes below usage or above the current maximum. A smaller
  limit keeps all files. The setting takes effect on the next iOS start. Space stays shared with One UI and
  actual capacity can fall if the phone fills up.

  The editor requires a compatible runtime and the prepared default native 24B156 root. It runs
  `$STAGE/runtime/bin/oneios-tool phone ikernel storage --local "$STAGE" --json` with no additional flags
  to measure, `--gib N` to set a limit or `--auto` to clear it. The tool rechecks usage and free space at
  save time. The app never resizes `data.img`. Hosted XNU keeps its existing **iOS data** row.
- **Repair iKernel:** Tap **iKernel installation is incomplete** and review the failure before confirming
  **Repair iKernel**. **What root said** shows the copyable reason. The app stays in One UI and uses the verified
  runtime's `oneios-tool phone ikernel prepare-v54 --local "$STAGE" --repair` to restore a missing or truncated
  shared cache in the standard 24B156 installation from the staged image. Keep 10 GiB free. The matching runtime
  retains the previous firmware and leaves iOS data in place; OneOS never removes the stage or resets a custom
  root. A separate `--check` must report `iKernel root ready` before normal preflight runs again. No automatic
  switch. For an older tool, update the runtime. For unsupported damage, copy the exact reason and use
  **Runtime engine → Hosted XNU** instead of deleting iOS files.
- **Experimental macOS guest OS (`engine=ikernel`, opt-in):** iOS 27 remains the default guest OS everywhere and
  macOS is never enabled automatically. When `engine=ikernel` is active and both `bin/ikernel` and
  `bin/ikernel-gpuhost` are staged, `oneios_root.sh status` checks whether `$STAGE/ikernel-macos-root` is a root-owned
  non-symlink directory containing `System/Library/CoreServices/SystemVersion.plist` with `<string>macOS</string>`
  (`@@RESULT macos-root ready|missing`) and reads `$STAGE/config/xnuhost.conf` (`ikernel-os=macos` or an
  `ikernel-root=` pointing to a valid macOS root) to emit `@@RESULT guest-os macos|ios`.
  - **OneMacOS (macOS 27's own page, `OnemacosActivity`):** The home carousel shows a **macOS 27 (OneMacOS)** card
    beside iOS 27 on the Galaxy S24 Ultra (SM-S928*) only. Its page is the iOS 27 page's screen (the same cards,
    checklist rows and one primary button) with the macOS steps of `OnemacosSteps`: **Get the runtime** (the one
    runtime both systems use), **Use iKernel** (`conf engine ikernel`, or a newer runtime when the staged one has no
    iKernel), **Set up macOS** (root's `prepare-macos` on this phone: the IPSW members come from Apple with
    `remotezip`, fwprep builds `$STAGE/ikernel-macos-root`, 65 GB free on `/data` is needed, and each `@@STEP` line of
    the tool shows on the step while it runs) and **Use macOS for the next switch** (`ikernel-os=macos` and the macOS
    root and scratch in `config/xnuhost.conf`). When every step is done, the button is **Switch to macOS
    (experimental)**, the same confirm as iOS 27 with the way back to One UI. No computer is needed. The iOS 27 page
    links to this page, and while the next switch starts macOS its button is **Use iOS 27 for the next switch**
    (it unsets the three keys) in place of the switch. Needs OneiOS with `oneios-tool fwprep` (a release runtime has
    no `bin/fwprep`).
  - **Guest OS switcher:** The **Guest OS** row in **Switches** (`OneiosSwitchesActivity`) displays **iOS (default)** or **macOS (experimental · iKernel)** alongside macOS root readiness.
    Choosing **iOS (default)** unsets `ikernel-os`, `ikernel-root`, and `ikernel-scratch` in `config/xnuhost.conf` so
    iOS 27 boots normally. Choosing **macOS (experimental, iKernel)** sets `ikernel-os=macos`,
    `ikernel-root=/data/local/tmp/oneios/ikernel-macos-root`, and
    `ikernel-scratch=/data/local/tmp/oneios/ikernel-macos-scratch` when the macOS root is ready, or offers
    **Prepare macOS root** (`OneiosRoot.Verb.PREPARE_MACOS`, optionally accepting a validated HTTPS IPSW URL or local
    `.ipsw` path, or noting the PC command `oneios-tool phone ikernel prepare-macos`).
  - **Isolation and cleanup:** Preparing or switching to macOS never modifies `$STAGE/ikernel-root` or `$STAGE/image/`.
    When `guest-os=macos` and the macOS root is ready, iKernel switching works without requiring a staged hosted iOS
    `image/` while preserving all preflight and volume-key return safeguards. Removing the macOS root explicitly uses
    `storage clean remove-macos` (deleting only `$STAGE/ikernel-macos-root` and `$STAGE/ikernel-macos-scratch`).
    Public and sanitized bug reports allowlist `ikernel-os` (`auto`, `ios`, `macos`) and `ikernel-input` (`auto`,
    `trackpad`, `touch-mouse`) while continuing to strip `ikernel-root` and `ikernel-scratch` paths. Host-tested only
    (not booted on a phone yet).
- **Discovery prompt (`OneiosIkernelPrompt`, `OneiosIkernelPromptDialog`):** New users during initial OneiOS setup and
  existing Hosted XNU users upgrading to this build are shown a one-time prompt for **iKernel
  (Alpha — Recommended)**. It uses automatic takeover and device-dependent GPU acceleration. Tapping
  **Try iKernel (Recommended)** selects it when the staged runtime includes both `bin/ikernel` and
  `bin/ikernel-gpuhost`, or queues the choice until a compatible runtime is staged. The root helper checks both
  files against the staged SHA-256 list before selecting iKernel or starting a session.
  Tapping **Keep Hosted XNU** / **Use Hosted XNU** records the dismissal without
  nagging again, while keeping the runtime selector (with an `Alpha · Recommended` badge) in Settings, the iOS page, and
  Switches.

## Screens in OneOS

### Understanding a failed step

Open the failed step to see which operation stopped, the reason returned by root or the tool when
available, and a suggested next step. **Copy error** copies a short diagnostic to the Android clipboard.
It filters common credentials, addresses and private paths. Review the text before sharing it.
Copying leaves the screen open and includes the app and last checked runtime versions when available.
It does not send a report or retry the operation. If more detail is needed, use **Session logs**
and choose the session that failed. Android 12 can read update metadata and check log export
manifests with the same size limits as later versions. A partial, oversized (over 128 KiB)
or unredacted export manifest stops the export.

### When a switch seems stuck

Tap **Live switch log** while One UI is still running. The screen shows the latest step and time
since it changed. The dialog lists recent steps and any refusal, newest first. **Copy details**
copies the filtered text. **Share** opens Android's chooser with the same text. Neither attaches
the log file. Review it first. For the original file, use the toolbar menu and **View full switch log**.
That file may contain earlier sessions and private data. After returning to One UI, **Session logs**
also has **Switch (switch.log)**.

Starting the launcher doesn't prove that Android has begun shutting down. The session script checks
the phone again and can spend minutes preparing iKernel. Extraction counts show bytes and files per
volume. The reader follows a separate, bounded stream for the current attempt only, for up to five
minutes or 1 MiB. If paused, reopen the log to reconnect. Closing it never cancels the switch.
An accepted switch invalidates the cached ready state and defers the next status check to avoid
racing iKernel preparation for the exclusive stage lock. The original return gesture stays available.

Host tests covered new lines arriving during a switch, late refusal, stale attempts, credential
filtering, and extraction progress. A replay of a previous S24 Ultra log recognized 20 checks,
the guest update and all five switch stages. Live Android UI validation is pending.

### If iKernel returns to One UI after the first frame

OneOS 0.5.182 pairs with [OneiOS 0.1.91](https://github.com/akshaynexus/OneiOS/releases/tag/v0.1.91).
Update the runtime in OneOS while iOS is stopped. The runtime carries the
[graphics memory changes](https://github.com/akshaynexus/OneiOS/commit/249d2bad9233f918b3670fac9f74b779649664e2)
and [CPU and GPU boost fixes](https://github.com/akshaynexus/OneiOS/commit/d93d141450a754c5e21f245447b1cd942026d4c5).
Existing installations can keep their iOS image and settings.

Use **Session logs** to match the failed attempt to its time. A refusal about free space
on `/data` means the phone needs more storage before it can start. If iOS appeared and then
closed, check that session's `xnuhost` log. Repeated `shed at memory level` messages indicate
RAM pressure. A GPU-host `signal 9` alone cannot identify the cause. For a recurrence, include
the runtime version and both logs from that attempt in a private report after reviewing them.

The graphics changes ran on a development S24 Ultra. The power changes have host coverage.
The [S25 Ultra report](https://github.com/akshaynexus/OneiOS/issues/314) still needs a retest.

### Repairing a configuration line

1. In **Switches**, open **Edit file**. The editor checks the draft after you pause typing. Select an
   error to jump to its line. The warnings list is separate and does not block saving.
2. For example, a line containing only `native-cellular` needs a value. Tap **Fix**, then choose
   `native-cellular=1` (on) or `native-cellular=0` (off). The change affects that line in the draft.
   OneOS checks the result again. Use **Save** to apply the draft, or discard it to leave the file alone.
3. For settings without a safe quick fix, use the displayed rule and edit the line yourself.
   If the draft has changed since a check, the old repair cannot apply. **Restore previous** uses
   the backup from the last save and replaces the entire file.

The editor uses the installed runtime's catalog and the existing `conf check` and `conf write` replies.
This works with the 0.1.88 catalog, including keys outside the graphical toggle list. Without a usable
catalog there are no automatic value choices. A configuration diagnostic identifies the line and rule
without copying the draft. The screenshot case was replayed with the old and new tool on the host.
Screen interaction has not been tested on a phone.

### Screen reference

All OneiOS UI lives in `app/src/full` (never in OneOS Probe, verified by `ProbeApkCheckTask` and `EditionsTest`) and
reuses OneOS's One UI layouts and components:

- **In-app App Updater & Changelog Viewer (`UpdateCheck`, `AppUpdater`, `OneiosChangelog`, `AppUpdateDialog`):** Checks
  `https://api.github.com/repos/akshaynexus/OneiOS/releases` (with `/releases/latest` fallback) automatically on launch
  (hourly rate limit, 10-minute retry backoff) and manually from **Settings → Updates** and **About**. Shows a
  dismissible update banner/card and a scrollable **Update Available + Changelog** dialog displaying version, release
  date, APK size, SHA-256 verification status, formatted markdown sections/bullets, **Download & Install** (with live
  progress, SHA-256 + signing verification, root `selfupdate` or Android `PackageInstaller`), **Later** (per-tag snooze),
  and **View on GitHub**. Installing an APK update ignores automatic read-only status/stage/log checks (`StageCheck`,
  `LogJob`, `OneiosJob` checks, read-only `oneios-tool` queries) and only blocks while a mutating setup, write, delete,
  or switch job is active. Also provides a **What's New / Changelog** viewer in Settings and About, shown once after an
  app upgrade when matching release notes are available.

- **Systems card & iOS page (`OneiosActivity`):** Displays phone/stage status, runtime engine selector (**Hosted XNU**
  vs **iKernel (Native)** with iKernel and GPU host availability), automatic hourly update banner for
  runtime, kernel, and app releases from `akshaynexus/OneiOS`, the unified setup checklist (**Get the runtime**,
  **Make iOS image**, **Update the kernel**), primary **Switch** (or **Back to One UI**) button, and overflow actions.
- **Hardware options:** Open the iOS page and tap **Hardware options** below Runtime engine. The staged runtime's
  catalog determines which controls appear for S Pen, motion, haptics, Wi-Fi, video encoding, and tap to wake.
  **Use device default** removes the session override so the image and phone profile can choose. The other choices
  write explicit overrides for the next iOS session, including **Automatic** for backend discovery. The controls
  do not change Android's settings. Changes are unavailable during a session or while it returns to One UI.
- **Switch confirm & progress (`OneiosSwitchConfirm`, `OneiosSwitchActivity`):** Shows the selected runtime engine, the
  ways back to One UI, required experimental and untested-device acknowledgement ticks, optional takeover toggle
  (automatically enabled for **iKernel (Native)**), and live preflight step
  progress (`CHECKING: ...` streamed as `@@STEP` lines with elapsed timer). Read-only iOS status checks run
  independently of Android's `StageCheck`. A refused switch includes the plain-language reason, available
  root detail and **Copy error**. The app filters the diagnostic before displaying or copying it.
- **Make iOS image (`OneiosToolActivity`, `OneiosMakeImage`):** Runs `oneios-tool serve make-image` directly on the
  phone with live step progress, byte rates, pause/resume/cancel, and build selection (`24C69` recommended, `24B156`,
  or `24A446` on iOS 27 devices; `20F66` on Galaxy A55 and A56). Also supports importing a prebuilt `.tar.zst` image set.
- **Kernel updates (`OneiosKernelUpdate`):** Fetches and caches Apple's pinned kernelcache per build into `kb/` (or
  `kb-<BUILD>/`), prelinks `kernel.kc` using the staged runtime's `kernel/` and `lib/kb/<build>/`, and preserves the
  prior kernel in `kernel.prev/` for one-tap rollback (`restore kernel`).
- **Hardware checks (`OneiosChecksActivity`, `OneiosChecks`):** Runs the staged runtime's diagnostic tools (`bridgectl`,
  `gpuctl`, `displayctl`, `brightctl`, `camctl`) while One UI keeps running, classifying results via `oneios-tool checks
  classify` (with local fallback), enforcing per-check timeouts, and restoring backlight/ALS/display state on stop or
  timeout.
- **Failed OneiOS operations & crash fallback (`OneiosUpgradeReports`, `OneiosCrashReports`, `OneiosCrashDetect`):**
  Open **Reports and issue progress → Last failed OneiOS operation** to read, copy, or turn the most recent
  filtered failure log into a report, even without a tracker key. **Report failed setup, upgrades, and crashes
  automatically** is off by default, independent of performance telemetry and manual log sharing. Choose once at a
  native update, from a crash banner, or in **Log sharing settings**. Turning it off clears queued uploads.
  Cancelled tasks do not file reports. A later status check recovers an interrupted native upgrade if its original
  build is still active, and checks whether the last returned iOS session ended in a crash/panic/failsafe
  (deduplicated by session key so a crash is never reported or prompted twice).
  With consent, failed setup, Gunyah setup, Make iOS image, iKernel repair, runtime/image/kernel/add-on updates,
  switch/boot failures, and crashed iOS sessions send a private redacted report to the tracker (with active
  non-identity `xnuhost.conf` settings — strictly stripping all `identity*` keys, `ios16-serial`,
  `keystore-tee-alias`, `host-props`, `host-root`, UUIDs, and private paths). A public GitHub issue shows the
  general cause only. Up to six queued failure reports are retained for offline retry over 24 hours, and every
  submitted report is saved via `OneiosReporting.rememberSubmitted` so it immediately appears in **Reports and
  issue progress**. When automatic reporting is off, a newly crashed iOS session offers a 1-tap banner on
  `OneiosActivity` (**Send report**, **Always auto-report & send**, **Dismiss**), and error dialogs/cards
  (`OneiosErrors`) offer a 1-tap **Report error** button prefilled with the failing operation and error details.
- **Device tests.** After returning to Android from a completed boot, open
  **Reports and issue progress → Report a device test**. A device support request requires a staged runtime, a
  staged iOS image, and at least one finished session (`lastReturn != null`). Phones that have not booted iOS yet
  are directed to file a regular bug report instead, which still includes the automatic host profile and hardware
  facts for debugging. Confirm all four basic checks from a single session (iOS Home Screen, usable display, touch,
  and safe return to Android). Leave graphics at **Unknown or untested** unless the session logs confirm hardware
  acceleration or software rendering (GPU acceleration requires the Home Screen check).
  Choose **Edit draft** to review the `[Device support]` request, SoC, board, hardware, Android display mode,
  detected automatic profile (`auto-*` fields from `xnuhost --host-info`), and results. Add any custom settings you
  needed. **Preview report** includes the model, codename, Android and current installation versions, and an
  **Automatic host profile & hardware facts** section. **Copy & open GitHub** copies the draft for manual posting.
  **Send report**, when available, sends via the tracker with redacted session logs required and the reviewed
  settings (prioritizing `auto-*` fields within the 64-entry cap). Reporting a test does not automatically approve a
  device profile. Host tests (`OneiosReportDraftTest`, `OneiosScriptTest`, `OneiosReportingAppTest`) cover draft
  formatting, four-check gating, hardware sanitization, `host-info` parsing, and the report payload. No phone was
  booted or report submitted during these tests.
- **Session logs, Reports & issue progress (`OneiosLogsActivity`, `OneiosLogActivity`, `OneiosReportsActivity`, `OneiosIssueDetailActivity`, `OneiosBugReport`, `OneiosReporting`, `OneiosTrackerReport`, `OneiosIssueThread`):**
  Views `session/xnuhost.log`, the five prior rotated logs, and switch/return/display/feeder logs with chunked
  loading, search, and level chips (`E`, `!!`, `panic`, `guest`). Summarizes boot progress, panics, and exit causes
  via `oneios-tool serve log-summary` (with local fallback). Tapping **Reports and issue progress** opens the
  dedicated One UI `OneiosReportsActivity`, which merges saved tracker reports and watched GitHub issues into
  deduplicated cards with live status badges (**Fixed**, **Being worked on** / **Maintainer replied**, **Open**,
  **Closed**), comment counts, dates, and latest-comment previews. Tapping any card opens
  `OneiosIssueDetailActivity` to read the full summary and up to the latest 30 GitHub comments (with a highlighted
  `Maintainer` badge for `akshaynexus`, selectable text, clickable links, and a link to GitHub for earlier comments).
  Sending a report (`OneiosReporting`) shows a 3-step visual progress dialog with live horizontal progress bar and
  byte/percentage counter during redacted log ZIP upload, attaches sanitized `xnuhost.conf` settings for bugs, and
  links straight into `OneiosIssueDetailActivity` after submission. On automatic/unlisted profiles (and blocked
  `host-device=none` setups), `oneios_root.sh status` captures the runtime's `host-info:` line (from preflight or
  `bin/xnuhost --host-info`, reported as `@@RESULT host-info`) and `OneiosReportDraft.autoProfileSettings` adds
  strictly validated public `auto-*` hardware/profile fields (form factor, base profile, GPU probe, panels, backend,
  RAM, Vulkan version/level, ABI, touch, backlight, Wi-Fi — never serials, IMEIs, paths, URLs, or long numeric IDs)
  to tracker reports, crash reports, automatic failure reports, and manual GitHub issue previews without cluttering
  listed devices such as Galaxy S24 Ultra. All GitHub lookups remain unauthenticated public
  GETs to `https://api.github.com/repos/akshaynexus/OneiOS/...` capped at 512 KiB.
  Guided **Reports and issue progress** (`OneiosReporting`) collects a redacted ZIP via `oneios-tool serve log-bundle`
  (`OneiosLogsJob.collectRedactedBundle`) and submits reports (with or without logs) to `POST /api/reports` on
  `BuildConfig.ONEIOS_TRACKER_URL` (default `https://hackios.appaiproxy.com`) when a `report:write` key is provided
  at build time (`-Poneios.trackerKey`, `ONEIOS_TRACKER_KEY`, or `~/.oneios-tracker-key`), returning a copyable
  Report ID (`#N`) and linked GitHub issue, and tracking status via `GET /api/reports/{id}`. **What’s broken?**
  requires a nonblank description even with logs attached.
  Apple ID sign-in/verification and FairPlay are known work-in-progress issues. A mention in **What’s broken?**
  returns the user to the intact draft before preview. For mixed reports, remove those details and describe
  only the separate problem; the app does not silently delete any text.
  **What works?** and **What changed?** are optional. Validation preserves the draft.
  Reports label the installed app version and code, Android release and build, runtime, iOS release and
  build, kernel IDs, engine and ABI when available. For each attached log the tracker also receives
  version numbers from its redacted startup banner, or unknown if the banner cannot be recognized.
  Each report can be sent without logs, with the last session, with one or more picked sessions, or
  with all retained sessions. Attaching logs is a choice for the current report only. For the tracker, the runtime
  packs the full selected logs after redaction and compression, with no excerpts.
  The app verifies the ZIP's size and checksum and streams it from private storage to the tracker as
  `application/zip` with exact `Content-Length` and an `X-OneiOS-Report` metadata header. The tracker accepts up to
  100 MB of compressed data and restricts ZIP downloads to admins. `X-OneiOS-Report` also carries structured
  private `profile_info` and `session_info` objects (`OneiosReportDraft.privateProfileInfo` / `privateSessionInfo`)
  so tracker admins can inspect automatic host profiles and session details privately without exposing them on
  public GitHub issues. Under **Tools and telemetry**, **Send private profile & session info** sends a standalone
  PoW-attested, redacted session log bundle with `X-OneiOS-Profile` to `POST /api/device-profiles` for private
  admin-only profile debugging and server-side log verification (no public GitHub issue is created). Runtimes that
  return excerpts require an update
  before sending the full selection. Local exports have no app-imposed total log size cap. **Share session logs**
  lists the last and earlier retained sessions, then offers a redacted runtime-log ZIP via the Android share sheet
  or an issue report for those sessions. The picker starts empty. Earlier sessions can be shared without
  the latest. The app checks the multi-session ZIP against the selection before sharing. Reports including
  archived sessions omit current switch settings.
  Manual **Copy & open GitHub** and the separately labelled, unredacted **Private ZIP** stay available as fallbacks; a build
  without the key says so in the report preview and the settings (OneiOS's `scripts/release/release.sh` refuses to
  build a release APK without it). **Performance telemetry** (`OneiosTelemetry`, opt-in, off by default: the first-run
  offer and the report settings): after a status check that finds no session open, with at least 30 seconds between attempts, the app
  asks `oneios-tool serve report-attest` for the last session's summary (duration, FPS avg/min/max, temperatures,
  battery discharge, numeric fault counts including host call and thread faults, up to 300 samples per series, and the
  runtime engine and version from that session when recorded) and its
  proof-of-work, and posts it to `POST /api/telemetry` with the same key (no free text, no log file, no GitHub issue;
  a summary already sent is skipped here and answered as a duplicate by the tracker). A missing or null engine in
  the bounded session preview keeps that session in its original position. The full log can still identify the engine
  during attestation. OneOS sends those exact metrics and never substitutes the current engine preference.
  **Enable and send history**
  on the first opt-in also starts a one-time send of up to 32 retained sessions. Existing choices keep their original
  scope. Only this initial opt-in can resume a history batch on later status checks. The app waits an hour after a
  tracker rate-limit response before automatically retrying that batch. **Send performance telemetry now** in the
  report menu offers the latest session or all retained sessions without changing automatic sharing. Turning sharing
  off clears the pending batch and stops further sends. OneOS's
  redacted *Collect logs* (`assets/logs/collect.list`) also collects `oneios/` logs.
- **Switches & config editor (`OneiosSwitchesActivity`, `OneiosConfEditActivity`, `OneiosIkernelFeatures`):** Dedicated
  **Runtime engine** selector (**Hosted XNU** vs **iKernel (Native)**), graphical toggle list driven by
  `runtime/lib/switches.json` (including a multi-choice 10-feature checklist with raw-text fallback for
  `ikernel-features`, preserving unknown future tokens), and a raw text editor for `$STAGE/config/xnuhost.conf`,
  validated through `oneios_root.sh conf` without touching `image/` or `manifest.json`.
- **FairPlay, Apple ID shim and SAPD pieces (`OneiosPatchesActivity`, `OneiosPatches`):** Reachable from the iOS page's
  overflow menu when a runtime and an image set are staged. One row per piece the staged runtime's
  `oneios-tool image patches` names (root's read-only `patches` verb), each Applied / Missing / Unknown with a short
  explanation and the tool's own words, and for a piece that is not in, the button that puts it in from this phone:
  **Update the kernel** (the kernel items), **Merge the add-on** (`addon-merge`, with the shims), **Put the kit in**
  (Apple Music's FairPlay kit: `corefp-place` when Apple Music is installed, or explicit one-tap consent to
  `corefetch` then `corefp-place` without installing the APK) or **Fetch and place** (the SAPD kit, `sapd-kit` then
  `sapd-place`). The actions that change the set ask first and state which files change; a refusal leaves the set as
  it was. Staging a runtime also runs this check by itself and puts in every missing piece whose materials are on the
  phone: the add-on is merged (retrying once with `addon-merge replace` when the set's sidecar holds stale
  plug-ins), Apple Music's FairPlay kit is placed when Apple Music is installed (never auto-downloading from APKPure
  without user consent), and the SAPD kit is fetched and placed. A refusal is reported in the staging result instead
  of failing it, so an update's features work out of the box.
- **Native services on phone-built images** ([OneiOS #468](https://github.com/akshaynexus/OneiOS/issues/468)).
  A completed image build and a runtime update use root's current status to recognize a stopped
  24B156 or 24C69 iKernel installation even without a file-picker receipt. When the verified
  runtime reports a missing add-on or a GPU-only add-on and no configuration opt-out, OneOS
  can fetch the missing service kit into `sapd-kit` beside the image. The same check runs
  when the hosted add-on cannot be merged on an imported set. Root checks every file. A second
  read of Patches must show the service, client and assets applied before reporting success.
  This path leaves the image and its manifest alone. Existing kits and disabled or incomplete
  installations stay in place. A download failure is reported separately from the completed
  installation. A status check alone never downloads a kit. Host-tested only. Confirm a real
  forecast and `ikernel: sapd: sapd-native: ready (staged kit)` on the phone.

## Tests and related documentation

- **Config and diagnostics.** Run `./gradlew :core:model:test --tests '*OneiosConf*' --tests '*OneiosFailureTest'`
  from `app-android`. For the end-to-end host test, set `ONEIOS_TOOL_CONF` to the absolute path of a
  host build of `oneios-tool`, then run
  `./gradlew :core:root:testDebugUnitTest --tests '*OneiosScriptTest.confAgainstTheRealTool' --rerun`.
  The fake stage exercises checking the missing value, correcting the draft, saving and restoring a backup.
  No phone, root grant or production configuration is needed.

- **Unit tests:** `:core:model` (`OneiosTest`, `OneiosHostDevicesTest`, `OneiosPlainTest`, `OneiosPatchesTest`,
  `OneiosToolTest`, `OneiosChecksTest`, `OneiosLogsTest`, `OneiosConfTest`, `OneiosUpdatesTest`) and `:core:root`
  (`OneiosScriptTest`, `OneiosFlowTest`, `OneiosImportTest`, `OneiosMakeImageTest`, `OneiosKernelUpdateTest`,
  `OneiosStepsTest`, `OneiosToolSessionTest`, `OneiosToolScriptTest`, `OneiosToolScreensTest`). `OneiosScriptTest`
  audits `oneios_root.sh` invariants and runs verbs against a fake stage under `dash`, `mksh`, and `busybox`; the
  four piece verbs (`patches`, `addon-merge`, `sapd-place`, `sapd-kit`) run against the stand-in
  `resources/oneios/patches-tool.sh` in their placed, none, error, stray-file, wrong-sum and old-runtime modes.
- **Upstream OneiOS documentation** (`https://github.com/akshaynexus/OneiOS`):
  - [`docs/architecture.md`](https://github.com/akshaynexus/OneiOS/blob/main/docs/architecture.md) — system architecture,
    XNU hosting, and bridges.
  - [`oneos/interface.md`](https://github.com/akshaynexus/OneiOS/blob/main/oneos/interface.md) — full session ABI 1,
    manifest schemas, hardware-check contracts, and log markers.
  - [`docs/releases.md`](https://github.com/akshaynexus/OneiOS/blob/main/docs/releases.md) — runtime tarball packaging
    and release layout.
  - [`tools/oneios-tool/README.md`](https://github.com/akshaynexus/OneiOS/blob/main/tools/oneios-tool/README.md) —
    `oneios-tool` CLI and `serve` JSON-RPC protocol.
