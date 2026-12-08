# HyperOS guest: guards and audit

The HyperOS image is built from the Xiaomi 18 Fold (lhasa) CN OTA,
OS4.0.26.0.XPNCNXM (build CP2A.260605.016, MysticGSI's HyperOS patch set).
It is not in the app yet. This page covers what keeps it away from One UI's
data before it is offered (audit of 2026-10-25).

## What runs in system_server

The system server class path has two Xiaomi jars next to `services.jar`
(`/system/etc/classpaths/systemserverclasspath.pb`):

- `system_ext/framework/miui-services.jar`: Xiaomi's framework. It runs in the
  same system_server, and has its own copies of AOSP code that reach the phone
  without going through the guarded services.jar paths.
- `system_ext/framework/apprecovery.proinstaller.jar`: an auto-install service.

## services.jar

Every guard OneOS applies to services.jar applies to HyperOS's, with no
HyperOS-specific code apart from one fix. `guest_no_new_users.py` used to
stop on HyperOS. Its check that only `addUserDataLU` writes `mUsers` also
flagged `repairProfileGroupIdIfNecessaryLP`, which reads `mUsers` but writes
only to a SparseArray it creates itself. The check now skips such methods.
`addUserDataLU` writes the field itself, so the ColorOS and Pixel images give
the same result as before. `scripts/check-dex.py` passes.

## miui-services.jar (`switcher/patches/miui_guards.py`)

Each of these methods becomes a bare return (false for the boolean one):

| Path | Methods |
| --- | --- |
| Recovery: a recovery command in the boot control block, then reboot | `SystemServerImpl.rebootIntoRecovery`, `BcbUtil.setupOrClearBcb` (a copy of RecoverySystemService's `ctl.start setup-bcb` and uncrypt socket code) |
| Factory resets | `RescuePartyXM.executeFactoryReset` and its Runnable (`RecoverySystem.rebootPromptAndWipeUserData`), `MiuiInitServer.doFactoryReset`, `LiteFactoryResetImpl.startLiteFactoryReset` |
| Packages in /data/app (One UI's in a session) | `MiuiInitServer.deletePackagesByRegion`, `PreinstallApp.copyPreinstallApps`, `installCustApps`, `installVanwardCustApps`, `MiuiPreinstallHelper.performLegacyCopyPreinstall`, `installCustApps`, `installVanwardApps`, `batchInstallApps`, `copyLegacyPreisntallApp`, `copyMiuiPreinstallApp`, `deleteArtifactsForPreinstall`, `onStartJob` (the background job that removes native libraries) |
| Memory extension on vold | `ExtendMImpl.startExtM` |
| Xiaomi's OEM netd methods, sent to One UI's netd | every `MiuiNetworkManagementService` method that uses `IOemNetd` (28: firewall rules, QoS, Wi-Fi limits, `setPidForPackage`, `setOemNetd`; the build stops on another count) |

Three more changes:

- `RescuePartyImpl` sets `sys.powerctl` itself ("Config Reset"). It now sets
  `oneos.guest.powerctl`, the same change `guest_power_guards.py` makes in
  PowerManagerService.
- `MiuiGcImproveImpl` calls `IVold.setDiscardIoAwareGran`, a Xiaomi vold
  method. The call is removed.
- `ShutdownThreadImpl.showShutdownAnimOrDialog` set `service.bootanim.exit`
  and `ctl.start bootanim`. The guest shares One UI's init, so this would have
  started One UI's boot animation, which would then cover One UI after the
  return. Both setprops are removed, and the guest's own shutdown animation
  still runs.

The jar also gets the guards oplus-services.jar gets:

- `guest_storage_guards.py`: it finds nothing here today and runs so that a
  later build cannot add a call unnoticed.
- `guest_installd_abi.py --callers`: `AppCacheOptimizer`'s own
  `IInstalld.Stub.asInterface` goes through OneOSInstalldProxy.
- With "gvld", `guest_own_vold.py --miui` moves the jar's two "vold" lookups
  (`ExtendMImpl.connect` and `AppCacheOptimizer.connectVold`) to "gvld".
  ExtendMImpl calls Xiaomi's IVold methods (`runExtMFlush` and others) by
  reflection, with Xiaomi's transaction codes. After `miui_guards.py`, the
  jar calls `rebootPromptAndWipeUserData` nowhere. The guarded methods keep no
  dead code, so that check applies to the whole jar.

Every target has to match exactly once, or the build stops (fail closed).

## apprecovery.proinstaller.jar

`InstallService.onStart` (`com.miui.me.server.auto_install`) returns at
entry (`miui_guards.py --proinstaller`).

## Session scripts

- `make-overlays.sh` builds `miui-services_patched.jar` and
  `apprecovery.proinstaller_patched.jar`, checks both with check-dex, and
  lists both in guards.txt.
- `guest_prepare.sh` checks their hashes and binds them over the guest's
  system_ext, after its overlay. An image with miui-services.jar does not
  start unless both guarded jars are in place.
- `oneos_switch.sh` checks both against files.sha256, like the other guard
  jars.
- With "gvld", `guest_start.sh` also checks that miui-services.jar is the
  gvld build.

## Checked and left as they are

- **Weaver and gatekeeper**: Xiaomi's Sec* lock classes reach weaver only
  through the guarded `getWeaverService` (null in the guest). They make no
  direct calls.
- **Runtime.exec**: every call in miui-services.jar only reads.
- **CloudControlPreinstallService**: it uninstalls through
  `PackageManager.deletePackage`, which reaches only packages the guest's own
  PackageManagerService knows.
- **MemoryFreezeStubImpl**: it calls `IStorageManager.runExtmFlushPages`,
  which goes to the guest's StorageManagerService and from there to the
  guest's vold.
- **Shared properties**: like ColorOS, Xiaomi's code sets its own `sys.*`,
  `persist.sys.*` and `persist.vendor.*` properties in the property area it
  shares with One UI. One of these is `CrashRecoveryModuleXM`'s
  `persist.device_config.configuration.major_user_impact_level_threshold=101`.
  It makes RescueParty less aggressive, and it stays on One UI after the
  return.
- **CPU**: FEAT_MOPS instructions appear only in the linker and libc, as in
  the Find N6 image.

## Twelfth run (2026-10-28): the image's own zygote_next, reverted

0.4.25-hyperos-f8u, 3 minutes: no mobile data in apps and a black wallpaper;
system_server died at 04:55:19 (`DeadSystemException` in com.android.phone and
Google Play services). The image's own zygote_next (run 11's change) started,
but every child it forked exited at once: `Resetting FileDescriptorRegistry
for subspecies`, then `Failed to poll client socket: EBADF`, `Exiting server`
(04:53:37, 04:54:39). An app zygote
(`com.android.internal.os.AppZygoteInit/<uuid>`) therefore never listened:
system_server's process start thread retried its socket every 5 ms ("Got error
connecting to zygote, retrying. msg= Connection refused", 20,000 lines) until
`Failed to connect to Zygote through socket` after 20 s, and again. No process
could start meanwhile: MiWallpaper, which the UI activator had restarted, never
came back ("pid 12968 -> none after 15 s"), Chrome's pages never loaded, and the
watchdog ended system_server. The data network itself was up: DN-102 connected
at 04:53:38 and NetworkMonitor's HTTP and HTTPS probes passed at 04:53:41.

The handover is reverted (switch, guest_start.sh, return; socket_exec keeps
--seqpacket, set r9 stays): One UI's zygote_next forks the native-only
processes again, as up to 0.4.24, and Chrome's renderers crash as in run 11
while everything else works. The likely difference from init's start is the
file descriptors zygote_next inherits through guest_start.sh and socket_exec
(stdout and stderr on a log file, the shell's own); to be tried with only the
socket and /dev/null, on a test run watched live, before it ships again.

The CPU sampler's first lines: 53% composer at the switch, then system_server,
SystemUI, zygote64 and installd at boot, logd at 44% (the log volume), and
crash_dump64 at 103% while the stack dumps ran.

## Eleventh run (2026-10-28): Chrome, heat

0.4.24-hyperos-f8u, 13 minutes. Wallpapers (home and lock) and the cover
screen's size were right; mobile data came up; Chrome, installed in the
session, opened no page, and the phone got hot.

- **Data.** SIM 1's data network (Jazz, cid 2, then cid 3 after a reconnect
  at 04:07:25) passed NetworkMonitor's DNS, HTTP and HTTPS probes and stayed
  VALIDATED; the routes (net_fix.sh table 4242) followed it.
- **Chrome.** Its renderers (`com.android.chrome:sandboxed_process0`,
  NativeOnlySandboxedProcessService) died with SIGSEGV in
  `minikin::FontCollection::readVector` / `MinikinFontSkiaFactory::skip`
  within a second of starting, 13 times in 12 s. They are forked by Android
  17's `zygote_next` (`NativeZygoteProcess`), and the one answering was One
  UI's: started at boot from One UI's zygote_next.rc (`socket zygote_next
  seqpacket 660 root system`, `persist.zygote.zygote_next.start_on_boot`) in
  init's mount namespace, with One UI's libraries, reading HyperOS's font map.
  0.4.25-hyperos started the image's own instead (socket_exec --seqpacket,
  set r9) with One UI's stopped; that broke every app zygote and was reverted
  after run 12 (above). The ColorOS image has a zygote_next too.
- **Heat.** Skin 42-44 C for the whole session, thermal status 2, under the
  heat cap's 45 C; battery 78 to 75% in 12 minutes. The log was 230 MB in 13
  minutes again, now led by the keyboard (`InputMethodService`:
  ClassNotFoundException for `com.miui.inputmethod.InputMethodBottomManager`
  from `MiInputMethodService.onCreateInputView`, about 1,000 a file), the
  freezer (`Unexpected non-cached process may get frozen soon`, wtf with a
  stack, about 860 a file, for HyperOS's `previous-improve` processes),
  `AdrenoVK-0` ("Unknown struct ... provided to vkCmdBeginRenderPass", 16,600
  a file), RadioProxyEx (9,500) and com.xiaomi.type (8,000). The last three
  join the session's log.tag list (AdrenoVK-0 at W). The sampler now writes
  the six busiest processes every 30 s to cpu_top.log, collected with the
  stage's logs, to find what keeps the CPU busy.

## Tenth run (2026-10-27): data, wallpaper, cover size, log volume

0.4.23-hyperos-f8u on the Z Fold8 Ultra, 12 minutes. The cover screen worked;
the owner saw no mobile data, a lock-screen-only wallpaper, a cover that
looked zoomed in (the Dynamic Island past the right edge), no double tap to
wake and a warm phone.

- **Mobile data.** Turned on at 23:47:27 (Quick Settings), it failed in the
  same millisecond: `VendorRILJ: setupDataCallEx`, `RadioInterfaceManager`,
  `onSetupDataCallComplete. resultCode = 4`, cause `RADIO_NOT_AVAILABLE`.
  `VendorRIL.setupDataCall` (xiaomi-opt-telephony.jar) calls RIL's own only
  when `XmTelephonyUtils.ModemProvider.IS_XRING` is false; that reads
  `ro.vendor.radio.modem.provider`, else `ro.mi.os.soc.vendor`, which the
  image's build.prop sets to `xring`. Xiaomi's radio extension is not on a
  Samsung phone (`RadioProxyEx: getRadioProxy: ready = false`, 33,000 lines).
  The APNs loaded (Jazz for SIM 1 once the carrier config came), RIL bound
  IRadioData 2.3 for both SIMs, and SIM 1 was the data SIM. guest_props.sh
  sets `ro.vendor.radio.modem.provider=qcom` on Qualcomm phones (One UI does
  not define it); `IS_QCOM` only moves the temporary data SIM switch in calls
  to AOSP's code.
- **Wallpaper.** Until the first fold state commits (pending at 23:39:30,
  committed at 23:39:34, about 4 s after MiWallpaper bound), the display
  mapper's default layout shows the cover as a display of its own (#7). When
  #7 closed, MiWallpaper's `clearEngineServiceBySystemWhich` removed the home
  engines (1 and the cover's 4) while the inner home engine kept running;
  every later apply then got `requireEngineService returns null` (about 800
  times) and only the lock screen (2, 8) changed. A layout for state -1
  cannot be given: DeviceStateToLayoutMap makes it before reading the file and
  refuses a second one. The UI activator restarts MiWallpaper's process once,
  after display 0 is the only active built-in display; WallpaperManagerService
  rebinds a wallpaper that died once (it reverts to the built-in one after a
  second death within 10 s or a low-memory kill).
- **Cover screen size.** The UI activator forces 420 on the inner panel only;
  the cover ran at the base 480 (360 dp; One UI uses 422 on the same panel),
  and the Dynamic Island's window was laid out at 452 dpi past the edge.
  guest_prepare.sh's cover density (display_settings.xml, the panel's dpi
  down to a multiple of 20), ColorOS's since 0.4.10, now covers HyperOS: 420.
- **Log volume and warmth.** 1.37 million lines in 12 minutes. libxqos
  (`XQos: Failed to open /dev/xr_fbt`, `Failed to initialize`: 300,000; it
  opens the node again on every call, and `ro.vendor.qos.v1.enable` only picks
  another missing node), the Dolby renderer (`Failed to get Metadata`,
  51,000) and SurfaceFlinger's PerfFlinger client (17,000). guest_props.sh
  sets `log.tag.<tag>=S` for those three tags (liblog checks it before it
  formats a line); AOSP tags (BufferQueueProducer's `sendPerfSignal open perf
  fbt fail`, 18,000) stay. The heat cap went to 80% once (45.9 C, a minute).
- **Double tap to wake.** HyperOS sends the setting to Xiaomi's ITouchFeature
  HAL (not found, 222 exceptions). Samsung's panels (`/sys/class/sec/tsp1`,
  `tsp2`) have `aot_enable` and report KEY_WAKEUP, but no wake key reached the
  guest, whose InputReader also logged "Ignoring disabled device
  sec_touchscreen" with the screens off. No guest system has it yet; to be
  looked at with the phone attached.

## Ninth run (2026-10-27): the cover screen and every JPEG

The Settings rows had their text again and the inner screen turned off on
folding, but two things were left:

- **Cover screen on for a second, then dark**: the fold made the cover panel
  (port 148) display 0 with `FLAG_PRIVATE | FLAG_OWN_CONTENT_ONLY`, so every
  app was refused it ("Calling uid ... does not have access to display 0").
  SystemUI's context display was null and it crashed 444 times in the two
  folds (SplitLayout, ScreenDecorationsUtils, the keyguard shortcuts). HyperOS's
  LocalDisplayAdapter has Qualcomm's branch for a second built-in panel:
  presentation with `vendor.display.builtin_presentation`, else private, and
  own-content-only without `vendor.display.builtin_mirroring`. Samsung's vendor
  sets neither, and setting them would reach One UI's display HAL.
  `switcher/patches/qti_builtin_display_public.py` gives the panel AOSP's
  flags instead (ColorOS has no such branch: private only for
  `config_localPrivateDisplayPorts`).
- **Wallpapers, lock styles and themes never applied**: the lock screen
  editor's apply stopped after writing its first screenshot and never went
  on; the theme app's screenshots timed out. HyperOS's libhwui encodes JPEG
  through Xiaomi's XRING VPU (`JpegXEncoder`) and waits for
  `vendor.xring.hardware.graphics.vpu.jpeg.IJpegXCodecStore/default`, which
  Samsung's vendor never registers: 537 "Waited one second" from the first
  encode on, system_server's wallpaper thread included. guest_props.sh sets
  `debug.video.jpegopt.enable=0` and `debug.video.heifopt.enable=0` for the
  session (libhwui reads them with default 1; bit 0 clear uses libjpeg). Not
  the `vendor.video.*` pair, which One UI's vendor might read.

`xring.hardware.audio.event.IHalEventService` is waited for the same way, by
one system_server thread from boot on; left alone.

## Eighth run (2026-10-27): the image's own product and system_ext

HyperOS keeps `/product`, `/system_ext` and `/mi_ext` at the image root;
`system/product` and `system/system_ext` are absolute links, which read One
UI's folders from the host. The theme folders, the lid-switch device states
and the product/system_ext/mi_ext props all checked the links and did
nothing. They now use the image's own folders (guest_prepare.sh
`GUEST_PRODUCT`/`GUEST_SYSTEM_EXT`, guest_props.sh `GSE`/`GPR`).

## Seventh run (2026-10-26): fold, theme folders, device states, vold

The launcher, Recents and sound came up (hyos_spawner; the guest audioserver
registered after 10 s; a SIM 1 call reached the HAL on VSID_1). Four things
were left, and the return rebooted:

- **"Zoomed in", no wallpaper**: HyperOS logged `isFoldDevice: false` 3566
  times. The sixth run's `persist.sys.muiltdisplay_type=2` was never added:
  its check looked for `ro.config.fold_disp` among the props One UI lacks,
  and One UI defines that name too (Samsung's `2256,2504,1080,2520`). The
  check now reads the image's own build.prop. HyperOS's Java framework does
  not read `ro.config.fold_disp`, so Samsung's value stays. MiWallpaper still
  crashed in WallpaperTypeUtils.f for the same reason.
- **Icons, fonts, lock styles, wallpapers could not be applied**: Theme Store's
  `mkdirs` failed (chmod ENOENT). HyperOS's init rc files create
  `/data/system/theme`, `theme_magic` and `fonts` (owner `system_theme`, 6101)
  and about 45 more folders at boot; One UI's init never reads them.
  guest_prepare.sh now makes the missing ones under `/data/system` and
  `/data/miuilog` in the guest's own /data, with the rc's mode and owners, never
  through a link.
- **Cover screen never on**: Xiaomi's DeviceStateProviderImpl reads
  `product/etc/devicestate/device_state_configuration.xml`, whose states all
  wait on `xiaomi.sensor.fold_status`: "No declared device states match", no
  state was committed, and DisplayManager stayed on the inner panel's default
  layout. guest_prepare.sh binds a copy with Xiaomi's ids and properties: 0
  CLOSED on the lid switch closed, 3 OPENED on it open, TENT and HALF_OPENED
  request-only. guest_start.sh's layout gives HyperOS its own order (0 and 1 on
  the cover, 2 and 3 on the inner panel, 4 on the cover); the Pixel order had
  put 3 on the cover.
- **Return rebooted** ("vold is not registered"): the guest vold had taken
  "vold". make-overlays.sh now pins HyperOS's vold (string 0xf3fd, try_start's
  tbz at 0x6e2d4), service.incremental.so (0x64746) and its crashrecovery APEX
  (AOSP RescueParty.isDisabled), so set r7 has vold_patched and
  service.incremental_patched.so and the guest vold registers "gvld".

Also from the public track (0.4.17 friend logs): the return blanks the guest's
props instead of deleting them (One UI's property areas filled up over
sessions without a reboot), and the switch refuses below 16 KB free.

Bluetooth was not turned on in this run either. DisplayModeDirectorImpl logs
"only 0 and 1 are supported" for the cover's logical id (6); left for now.

## Sixth run (2026-10-26): launcher, wallpaper, sound

HyperOS ran for four minutes until the manual return: SystemUI, Quick
Settings and the signal worked, with no home screen, Recents or wallpaper and
no sound.

- **Launcher and Recents.** `com.miui.home` (Recents is part of it) is a rust
  package: MiuiHome.apk has no dex, its code is a Flutter library. With the
  fourth run's rust guards zygote started it with no code ("Didn't find class
  com.miui.maml.MamlProvider ... DexPathList[[]]"), 1008 times in four
  minutes; each start also asked for a CPU boost that failed on Xiaomi's
  `/dev/xr_fbt` (XQos, 258,000 log lines). The guards are gone again (they
  are left out of miui_guards.py). guest_start.sh now starts
  `/system_ext/bin/hyos_spawner` the way the image's `init.hyos_spawner.rc`
  does: as root, with its control socket `/dev/socket/hyos_spawner` (stream,
  0660 root:system) made by `socket_exec` (switcher/native, in the HyperOS set
  only). guest_props.sh adds `rust.runtime_version=3.1.0` and
  `rust.runtime_active=1` for the session, and the return deletes both and the
  socket.
- **Wallpaper.** MiWallpaper is a fold build (the image is Xiaomi's fold
  lhasa). It loads the cover screen's wallpaper records (which 4 and 8) only
  when `persist.sys.muiltdisplay_type` is 2 and then reads them anyway: an NPE
  in `WallpaperTypeUtils.f` at every start. The value lives in the phone's
  vendor props, which the GSI does not carry. guest_props.sh sets it to 2 for
  the session on fold profiles (memory only, never over a value One UI has).
- **Sound.** AOSP's libaudiohal@aidl.so reads
  `ro.audio.ihaladaptervendorextension_enabled` and, when it is true, waits
  with no time limit for `android.media.audio.IHalAdapterVendorExtension/default`.
  The image sets it (Xiaomi's vendor serves the extension) and so does One UI,
  whose value the guest reads. On One UI the service lives in Samsung's own
  audioserver, which the session stops, so HyperOS's audioserver never
  registered (servicemanager asked init to start the interface every second).
  After 60 s the audio keeper handed over to One UI's audioserver, whose
  permission controller HyperOS cannot fill ("NPC::checkPermission:
  controller never populated by system_server"). `switcher/patches/hyperos_audio_ext.py`
  changes the first letter of the property name in libaudiohal@aidl.so (bound
  over the image's as `libaudiohal_aidl_patched.so`), so the guest's libaudiohal
  reads an unset property and goes on without a vendor extension, which AOSP
  allows. One UI's property stays as it is. Calls use the same audio path.
- **Setup wizard.** The image's Provision is AOSP's 20 KB stub (it sets
  `device_provisioned` and `user_setup_complete` and turns itself off). There is
  no Xiaomi setup wizard to run, so guest_prepare.sh keeps setting both keys.
- **Calls.** None was made. SIM 2 was in service; SIM 1 had voice on 3G
  (`REG_HOME`, UMTS) while the network refused it data (`REG_DENIED`, causes
  7, 14 and 15). That is the modem and the network, not the guest.
- **Bluetooth.** Off by the fresh data's setting; it was not turned on.
- **Left as they are.** SurfaceFlinger "presentOrValidateDisplay 3
  presentFence:-1" (the cover screen), DisplayModeDirectorImpl "Invalid
  displayId: 6, only 0 and 1 are supported" (a virtual display), 2,249 times.

## Fifth run (2026-10-26): the brightness curve's range

With the Fold's port files next to the image's own (fourth run), HyperOS's
DisplayDeviceConfig loaded them and threw at once: "Min or max values are
invalid; raw min=0.0026; raw max=0.196299; backlight min=3.66255E-4; backlight
max=1.0". HyperOS's brightness range is wider than the curve, which covers One
UI's manual range only (the Pixel guest's range fits in it). For an image with
its own displayconfig folder, guest_prepare.sh now writes the curve with two
more points: 3.66255E-4 at 0.3 nits and 1.0 at 2600 nits. The second comes
from the curve's own slope (Samsung's composer maps the float linearly onto
the backlight; a quarter of it is about 660 nits), so it is the panel's peak.
The Pixel guest keeps the plain curve.

## Fourth run (2026-10-25): SystemUI up, then four more fixes

HyperOS booted to SystemUI (Quick Settings opened), with no home screen,
signal bars dropping in and out and a 3 % screen the slider did not change.
system_server then died.

- **IOemNetd, at the client.** `MiuiOnelinkNetManagerService`
  (miui-wifi-service.jar) called `IOemNetd.enableOnelinkNetSyncDrop`, and One
  UI's netd answered with a NullPointerException: it had run a Samsung method.
  Xiaomi numbers IOemNetd's transactions its own way (`enableWmmer` is 2,
  AOSP's `registerOemUnsolicitedEventListener`; Xiaomi's register is 45), and
  only `isAlive` (1) matches. miui_guards.py now makes the 54 other methods of
  `IOemNetd$Stub$Proxy` (miui-services.jar, the only copy; every caller uses
  it) throw `RemoteException` before anything is sent. AIDL callers have to
  handle that.
- **Home screen.** HyperOS starts "rust" packages (`com.miui.home`,
  `com.miui.weather2`) through a spawner service its own init starts when
  `rust.runtime_active=1`. One UI's init has none: "IOException while
  communicating with spawner", `Start proc 0:com.miui.home` 31 times.
  `RustProcessManagerImpl.activeRustRuntime`, `allowRustRuntime` and
  `isActiveRustTime` returned at entry, so those packages started through zygote
  and the property was not set (undone in the sixth run, above).
- **Signal.** `MiuiImsControllerImpl` (miui-telephony-common.jar) gets its
  phone when the IMS phone is made, and the guest has none. Its `log()`
  dereferenced the missing phone from `ServiceStateTracker.pollStateDone`, and
  com.android.phone died on every poll. `switcher/patches/hyperos_telephony.py`
  makes `log()` print -1 without a phone, and `isPseudoDsdaCall` answers
  false; `miui-telephony-common_patched.jar` is bound like the other
  system_ext jars.
- **Brightness.** The image has its own `product/etc/displayconfig`
  (`display_id_<Xiaomi panel>.xml`), so guest_prepare.sh left out the Fold's
  `display_port_147/148.xml`, and the Fold's panels had no nits mapping ("requesting
  nits when no mapping exists" 543 times; Xiaomi's brightness code works in
  nits). The two port files are now added next to the image's own (the
  overlay merges the folder), unless the image has port files of its own.

## HAL extensions (third run, 2026-10-25)

With netd guarded, system_server ran for 58 s and died in MiuiWifiService:
`IllegalArgumentException` from `ISupplicantXm.registerCallback`. Xiaomi asks
AOSP HAL binders for their extension (`IBinder.getExtension()`) and casts it
to a Xiaomi interface with `Stub.asInterface`, which does not check the
remote descriptor. One UI's HALs have Samsung's extensions. Six such casts:
- miui-wifi-service.jar: `IHardwareXm`, `IHostapdXm` (two classes each with
  their Aml variants) and `ISupplicantXm`;
- miui-services.jar: the vibrator's `IVibratorExt`.

`switcher/patches/hyperos_hal_ext.py` routes each cast through a helper
class added to the jar. It passes the extension on only when its descriptor
is the target interface's `DESCRIPTOR`, read at run time, and logs the one
it found otherwise (`OneOSHalExt`); Xiaomi's code then gets null, which it
handles. Any other `getExtension()` call, or another count, stops the build.
make-overlays.sh builds `miui-wifi-service_patched.jar`; guest_prepare.sh
binds it with the other two system_ext jars and refuses to start without it.

## netd (second run, 2026-10-25)

With the camera fixed, system_server ran for 58 s and then died in
`MiuiNetworkPolicyManagerService.systemReady`:
`IllegalArgumentException` from `IOemNetd.enableWmmer`. The guest's netd is
One UI's, whose `IOemNetd` has AOSP's two methods only (the listener
registration went through). Xiaomi's other methods were rejected, and
`setPidForPackage`, called for every new process, had already stopped apps
from starting ("Failure starting process"). A Xiaomi transaction code could
also match one of Samsung's own methods. miui_guards.py therefore makes every
method of the class that uses `IOemNetd` return at entry, and nothing
Xiaomi-specific reaches One UI's netd.

## framework.jar: camera status (`switcher/patches/hyperos_framework.py`)

Xiaomi added two fields to `android.hardware.CameraStatus` (`isAuxExported`,
`roleIdList`), read and written after AOSP's five. The guest's camera calls go
to One UI's cameraserver, which writes AOSP's five only. From the second
entry on, `ICameraService.addListener`'s array was read at the wrong offset
and came out null. At boot, BiometricService's camera manager registers an
availability callback; CameraManager read `cameraId` from a null entry and
system_server died. This was the first run on the Z Fold8 Ultra (2026-10-25),
stuck on the boot animation:

    NullPointerException: Attempt to read from field 'java.lang.String
    android.hardware.CameraStatus.cameraId' on a null object reference
      at CameraManager$CameraManagerGlobal.connectCameraServiceLocked
      at BiometricCameraManagerImpl.<init>

- **The patch:** `readFromParcel` and `writeToParcel` keep AOSP's five fields.
  The two extra fields stay false and null. Their only reader,
  `CameraInjector.updateMiCameraSDKCloud` (miui-framework.jar), returns at
  once for those values.
- **Build:** make-overlays.sh builds `framework_patched.jar` (only
  classes2.dex replaced) and lists it in guards.txt.
- **Setup:** guest_prepare.sh binds it over the guest's
  `system/framework/framework.jar` and refuses to start without it.
- **Effects:**
  - The image's boot image no longer matches, so ART compiles the boot class
    path in memory. It already did, because the image's ART module version
    differs from One UI's.
  - The smali round trip drops the test-API bit from the hidden-API flags
    (SDK,TEST-API becomes SDK); what apps may call is unchanged.

## Product layout (fixed in 0.4.16)

HyperOS's image has `/product` as a folder and `system/product` as an absolute
link to it; ColorOS and Pixel images have it the other way round.
guest_prepare.sh runs in One UI's mount namespace, where `system/product`
points at One UI's own `/product`. The first run put three mounts there: the
display config overlay on `/product/etc`, product_seapp_contexts and
split-permissions-google.xml. The in-place return found the stage's binds
and rebooted the phone (`reboot,oneos-inplace-failsafe`). guest_prepare.sh now
uses the guest's real product folder (`GUEST_PRODUCT`). Before and after its
setup it lists the mount points on One UI's partitions and refuses to start
if any was added. return_to_oneui.sh checks the same before an in-place
return.

## Google apps (0.4.16)

The image has the same Google layout as the ColorOS CN builds:
- `product/priv-app/GmsCore` holds only `m`, and Play services itself is in
  `product/apex/com.google.android.gmssystem.prodvic.apex`, which the phone
  never activates.
- `product/priv-app/GooglePlayServicesUpdater` is the same 2022 Play Store
  stub.
- Google Services Framework is in `system_ext/priv-app`.
- `product/etc/permissions/privapp-permissions-gms-cn-product.xml` grants
  `com.google.android.gms` its privileged permissions, MANAGE_USERS among
  them.

guest_google.sh therefore runs for HyperOS sets too (guards.txt lists
miui-services_patched.jar). It binds One UI's Play services and Play Store
copies over those two product folders, and hides One UI's GmsCore in the
gmssystem APEX bind (docs/coloros-google.md). HyperOS CN may still keep
Google services off until "Google basic services" is turned on in its
settings.

## Not done yet

- **Bluetooth**: not tried on the phone yet.

## In the app

HyperOS was local builds only up to 0.4.30 (owner, 2026-10-25). From 0.4.31
it is published like the other systems (owner, 2026-10-29: "publish HyperOS
... Allow all users to try ... Mention that it's for Fold8U and Fold8 but
others can test too"):

- `Images.HYPEROS_LHASA` (`hyperos-lhasa`): the .gz is on the OneOS download
  folder with the other images.
- The `hyper-f8u` set from `out/overlays_hyperos_r10` (r1 until the camera status fix, r2 until the netd guard, r3 until the HAL extension casts, r4 until the fourth run fixes, r5 until the sixth run fixes, r6 until the seventh run's vold pins, r7 until the ninth run's cover panel patch, r8 until socket_exec --seqpacket for zygote_next, r9 until 0.4.31's rebuild with the guards added since: the wipe guard and the native-only services guard), in every series download.
- An untested choice on every phone, after Infinity-X. Made for the Z Fold8
  Ultra and Z Fold8, whose cover the HyperOS fold layout drives; on the other
  phones it runs as a phone on the main screen.
- A system family of its own. HyperOS guest data (`com.miui.` packages) is
  never kept for a ColorOS or Pixel image, and theirs is never kept for
  HyperOS.

## HyperOS 4 Global (0.5.27)

`Images.HYPEROS_HONGKONG` (`hyperos-hongkong`, "HyperOS 4 Global") is Xiaomi's
global build OS4.0.5.0.XFRMIXM (`CP2A.260605.016`), made with MysticGSI like the
Xiaomi 18 Fold build and offered next to it on every phone that offers that
one, with its own set `hyper-hk` (`out/overlays_hyperos_hk_r2`, r2). Unlike the
Fold build it has Google apps: GmsCore is an ordinary priv-app of its product
partition and the set also stages `gmssystem_payload.img`, so sessions present
that GmsCore as on the Pixel and One UI 9.5 images and a launch cannot hide
Google services. The set adds `miui-framework_patched.jar` (DisplayFeatureManager
a no-op without Xiaomi's displayfeature service), One UI's camera kits for the
phone's form (`samcam.tar`, `samcam_a.tar`, `samcam_bar.tar`), the fold cutout
overlay and the cell broadcast payload. It was tested on the Galaxy A36.

## S26 Ultra, One UI 9.5: launcher, privacy display, back gesture (2026-11-28)

Found on the owner's S26 Ultra (SM-S948U1, One UI 9.5) with HyperOS 4 Global; staged and tested live there.

- **Home screen and Recents never started** (`com.miui.home`, HyperOS's rust launcher: "GLOBAL_RUNTIME not
  set", 189 aborts in one session). Not a HyperOS problem: on One UI 9.5 phones the guest runs
  `framework_patched_oneui95.jar`, whose `CameraCompatibilityInfo` parcels a sixth field for One UI 9.5's
  cameraserver (`cci_oneui95.py`). `CompatibilityInfo` carries that class to every app in
  `IApplicationThread.bindApplication`; Java apps read it with the same patched class, but the rust runtime
  (`libhyper_os_aidl`) reads AOSP's five fields, came out one int late, took the services map for null and
  refused the call (`oneway ... code 5 ... PERMISSION_DENIED`). `cci_oneui95_app_parcel.py` keeps the five-field
  form inside `CompatibilityInfo` (two generic helpers in `CameraCompatibilityInfo`); the camera calls keep
  six. It must run after `cci_oneui95.py` wherever the `_oneui95` framework variants are built. After it: the
  launcher is displayed in 1.8 s, 0 aborts.
- **rust.runtime_version** is the image's own (`init.hyos_spawner.rc`: 3.9.0 in HyperOS 4 Global), no longer
  3.1.0 for every image (`guest_props.sh`). Not the cause of the launcher problem; nothing was seen to read it.
- **Privacy Display**: see [hyperos-privacy-display.md](hyperos-privacy-display.md). Whole-screen privacy
  drives Samsung's panel (`screen_mode`), and Xiaomi's pixel mask is off on that panel.
- **Back swipes from the edges were hard to hit**: the launcher's strips (`GestureStubLeft/Right`) are 20 dp
  (73 px of 1440) and Samsung's panel reports an edge swipe's first position 66 to 85 px in. The launcher
  checks that first position against its own width, so wider strips alone did not help (touchable region at
  30 dp: swipes delivered and ignored; windows laid out 30 dp wide as well: the same). Now
  (`hyperos_gesture_edge.py`, `OneOSGestureEdge.java`, in services.jar) the strips' touchable region is 30 dp,
  so a touch that begins between 73 px and 105 px goes to the strip and not to the app, and
  `SystemGesturesPointerEventListener` sends a Back key for an inward swipe that began in that band. Injected
  swipes from 85 and 100 px (left) and 1355 and 1340 px (right) go back; inside 73 px the launcher's own
  gesture, with its arrow, is unchanged.
- **Samsung Camera closed at every start** ("get : argument is invalid - 90500"): the staged `samcam_bar.tar`
  carried the One UI 9.0 camera (17.0.00.43), whose version table has no 9.5. With the version made to read
  9.0 it opened and then closed while saving a photo ("load nativeNode(id: 1000200) fail"): a 9.0 camera on
  One UI 9.5's libraries. The bundle has to be built from the phone's own camera: rebuilt from the S26
  Ultra's 17.5.00.69 with the steps of `scripts/samsung-camera/build-cached.sh` (`SAMCAM_BAR=1`); every fix
  script applied as it is, and the library list changed where the old one did not fit this One UI
  (`libandroid.unicorefwk`, `libimgproc.unicorefwk`, `libLiteRt`, motion photo and OpenCV in;
  `libandroid.vexfwk`, `libimgproc.vexfwk`, `libLttAIEngines`, `libsrib_*` out). `fix_oneui_version.py` stays
  for phones updated past their staged camera.
- **"Can't get a valid device ID" toast**: `com.miui.cloudservice` (Mi Cloud). Its device id is Xiaomi's OAID,
  then its cloud id, then the Android id, and none passes its check on a Galaxy (no IMEI from the guest's
  telephony either: `QtiRadioAidl: getImei Failed`). The check is inside Xiaomi-signed apps; the package can
  be disabled in the guest (`pm disable-user --user 0 com.miui.cloudservice`).
- Still open from that session: `VibratorManagerServiceImpl` NPE on Xiaomi's `IVibratorExt` (no such HAL on a
  Galaxy), and privacy for parts of the screen (notifications, split screen), which needs
  SurfaceFlinger to send Samsung's composer privacy regions (`docs/handoff-notification-privacy.md`).
- HyperOS's gaze alert works through a stand-in for Xiaomi's AON sensing and auth HALs (front camera face
  count): `docs/hyperos-privacy-display.md`, "Gaze alert".

## The guest's own fingerprint, PIN and face (HyperOS 4 Global, S26 Ultra, 2026-12-03)

Run on the S26 Ultra (SM-S948U1, One UI 9.5): PIN, fingerprint (ultrasonic) and face were set up in HyperOS and
kept apart from One UI's; the enrolled face was still there after a session restart. What the phone showed is
under "On the phone" below.

0.5.56 gave Evolution X its own fingerprints (`guest_fp_own.py`, `guest_fp_own_cleanup.py`, helper
`OneOSGuestFp`: a throwaway gatekeeper user, uid 90, enrolled with the guest PIN; the fingerprint HAL session
opened for user 90, so One UI's user-0 templates are never listed, matched or removed). HyperOS 4 Global gets
the same, and its faces the same way.

- **PIN**: hk r2's `services_patched.jar` already carries the guest screen lock with the enrolment handle
  (`guest_local_lock.py`: `OneOSGuestLock`, the `0x4f4e454f53` handle and the `hat(JI)[B` hook are in the jar).
- **Fingerprint**: both 0.5.56 patches apply to hk r2's jar as they are (`createSession` has the same
  registers as Evolution X's). Applied with `scripts/patch-built-jar.sh`'s steps, like every biometric patch.
- **Face**: HyperOS has no camera face app of its own in this image (Evolution X's is ParanoidSense). Its
  face unlock is the framework's `FaceService` on the phone's AIDL face HAL, used only when the device feature
  `support_tee_face_unlock` is true (`SystemServiceRegistryImpl$8`: `MiuiFaceManager` then wraps `FaceManager`;
  Settings' `KeyguardSettingsFaceUnlockManager` and SystemUI read the same feature). A Galaxy has no
  device_features file, so HyperOS asked for Xiaomi's `miui.face.FaceService`, which nothing registers.
  A Galaxy does serve `android.hardware.biometrics.face.IFace/default`. Three parts:
  - `OneOSFaceGate.feature()` (miui-framework_patched.jar, `hyperos_face_enrolled.py`) answers true for
    `support_tee_face_unlock` in every process when `ro.oneos.guest.face_own=1` (`guest_props.sh`).
  - `hyperos_face_own.py` (services_patched.jar, after the two fingerprint patches): `FaceStartUserClient`
    opens the face HAL session for user 90 (`OneOSGuestFp.mapFaceUser`), and the AIDL face cleanup and removal
    clients pass their guards, all only with `OneOSGuestFp.faceOn()`. The enrolment's token is the one
    `guest_fp_own.py` already answers in `verifyGatekeeperPasswordHandle` (uid 90's).
  - `guest_prepare.sh` writes `data/system/oneos_guest_face_own` when the set's guards.txt names
    `patches/hyperos_face_own.py` and the fingerprint flag is on, and then keeps the guest's own face list.
    `ONEOS_GUEST_FACE_OWN=0` turns face off alone; `ONEOS_GUEST_FP_OWN=0` turns both off.
- **Gaze alert**: the Security app reads `hasEnrolledTemplates` and `support_owner_faces_aon_v2` only (both
  OneOSFaceGate's), never `support_tee_face_unlock`. With the guest's own face, `hasEnrolledTemplates` is no
  longer forced (`OneOSFaceGate.enrolled()`): the alert waits for a face, as on a Xiaomi phone, and
  `OneOSAon` asks the face service whether the enrolled face is there (`startMatch`: the sensing camera is
  closed for one authentication, a match is kept for a minute, a miss backs off because it counts towards the
  HAL's lockout). Not yet tried with a second person in the frame.
- The jars: `out/hyper-hk-fpface/` (local). The published `hyper-hk` lists are unchanged.

### On the phone

- **The face HAL needs the user's folder.** Samsung's face HAL keeps a user's faces in
  `/data/vendor_de/<user>/facedata` and gives no session without it ("setStorePath:
  mStorePath(/data/vendor_de/90/facedata) ... No such file or directory"). AOSP dereferences the null session:
  the guest's system_server died in `FaceHandler` 24 s into the first boot and the session returned to One UI.
  `guest_prepare.sh` now makes `/data/vendor_de/90/facedata` with user 0's owners, modes and labels, and
  `hyperos_face_own.py` turns a null session into the RemoteException the method already catches. After that:
  "setActiveUser (sensorId=1, userId=90) result=0", "enumerate: mFaceIds.size(0)".
- **Settings showed no face unlock**: `BaseMiuiFaceManager.isFaceFeatureSupport` also wants the region in
  `support_face_unlock_region_global` ("supportR:null nowR:gb"). `OneOSFaceGate.strings()` answers "ALL"
  through a third hook, in `FeatureParser.getStringArray`.
- **The enrol screen is made for Xiaomi's HAL** (Settings, `NewMultiFaceEnrollFragment`). It takes any
  `onEnrollmentProgress` for "enrolled" (Xiaomi's HAL sends one, Samsung's about thirteen), waits on "Loading
  camera" for Xiaomi's vendor code 19 ("a stage is captured") and moves one of its five bars on each. Samsung's
  HAL enrolled the face in 3 s while the screen sat still, and the screen then deleted the face it took for
  unfinished. `OneOSGuestFp.faceProgress` (hooked in `AidlResponseHandler.onEnrollmentProgress`) passes on only
  the last progress and turns the steps before it into code 19: at the first step and at 30, 55 and 80 percent.
- **Samsung's enrolment has three poses** (its own enrol app, `FaceEnrollActivity`: straight up to 30 percent,
  head up from 30 to 70, straight again). While the pose is wrong the engine sends "not detected" and its
  vendor codes 1006, 1050 and 1051, which HyperOS does not know. `OneOSGuestFp.faceFrame` (hooked in
  `onEnrollmentFrame`) sends Xiaomi's codes instead: 18 ("the head is down": Settings asks to raise it) in the
  head-up phase, 16 ("the head is up": lower it) from 70 percent, 33 ("keep your face in the frame") before 30.
  The HAL interface's `AcquiredInfo.VENDOR` is 23; the framework's number for it, which `onAcquired` takes, is 22.
- **Not seen yet**: whether `/data/vendor_de/90` outlives a reboot of the phone (One UI may remove the folders
  of users it does not know), and the lock screen's face unlock while the gaze alert holds the front camera.

## Fingerprint animation, call mic modes, AOD brightness, Xiaomi's own apps (S26 Ultra, 2026-12-03)

Same phone and image as the section above; each item was staged by hand and run there.

- **Fingerprint animation and early wake.** HyperOS's fingerprint service takes Xiaomi's vendor acquired codes
  22 and 23 for "finger down" and "finger up" (miui-services, `FingerprintServiceStubImpl.isFingerDownAcquireCode`):
  it then sends the keyguard its own acquired 100 and 101, which start and stop the lock screen's animation
  (SystemUI, `KeyguardUpdateMonitor`: `onFpsPointerDown`), and tells the power manager. Samsung's HAL says 10002
  ("capture start") and 10004 ("finger leave"), which HyperOS logged as invalid. `hyperos_fp_finger_codes.py`
  turns the two into Xiaomi's at the top of both `AidlResponseHandler.onAcquired` methods
  (`OneOSGuestFp.fpVendor`); it runs after `hyperos_face_own.py`. In the log after it: `vendorCode:22`, then
  `onAcquired: 100, 0` in SystemUI. The HAL itself took 480 ms from finger down to its match in the one unlock
  measured (capture 248 ms, identify 199 ms).
- **Call mic modes.** One UI's `MicModeManager` sets `l_mic_input_control_mode` (internet calls: 0 Standard,
  1 Voice focus, 2 its third mode) and `l_mic_input_control_mode_call` (cellular: 0, 1) in Samsung's audio HAL.
  HyperOS has no in-call mic switch in this build, and its AudioFlinger drops the keys. `OneOSMicMode` (in
  `OneOSEdmStub.dex`, started by the UI activator) watches the audio mode and sends the key straight to
  `IModule.setVendorParameters`. The HAL applies the internet-call mode in `AudioEffect::SetVoipMicModeEffect`
  only while both of its VoIP streams are active, and HyperOS plays a call through its fast output, so the
  helper holds a silent voice-communication track for the length of such a call. In an internet call the HAL
  logged `set voip_isolation_mode as 1`, `SetVoipMicModeEffect set mode as 1` and `SetECNSForVoip enable 1`.
  `switcher/apps/mic_tile` is its switch: a control centre tile (one tap steps through the modes of the running
  call) and a long-press panel with one row per kind of call and the helper's report
  (`debug.oneos.mic.state`). The choice is kept in the tile app's own file, which the helper reads every second
  (unset: Voice focus); the settings provider refuses a process started by `app_process`, so it is not in Settings. In a call on
  2026-12-04 the tile stepped through all three modes and the HAL followed each one
  (`set voip_isolation_mode as 2`, `SetVoipMicModeEffect set mode as 2`, then 1, 0, 1 ...). Cellular calls have not
  been tried.
- **Echo on internet calls.** In an Instagram call on the speaker the far end heard himself (2026-11-29): the mic
  ran on `VOIP_TX` with echo cancel and noise suppression, but HyperOS played the far end on its FAST output, and
  Samsung's HAL takes the echo reference from the VoIP output only (One UI puts the same track on `VOIP_RX`).
  Xiaomi's `AudioPolicyManager::getOutputForDevices` sets `AUDIO_OUTPUT_FLAG_VOIP_RX` for a voice-call stream only
  for two Tencent apps. `guest_prepare.sh` binds a copy of HyperOS OS4.0.5.0's `libaudiopolicymanagerdefault.so`
  with that one branch made unconditional (hash-pinned before and after; `ONEOS_GUEST_VOIP_RX=0`: off), and writes
  Xiaomi's rule file for the common VoIP apps into the guest's `/data/system/audio`
  (`ONEOS_GUEST_VOIP_RULES=0`: off). Both loaded in the guest that day and audio started; no call was made with
  them before the stage was set up again, so the far end has not confirmed it.
- **AOD brightness.** HyperOS's AOD (`com.miui.aod`, `MiuiDozeScreenBrightnessController`) sets the doze
  brightness from two Xiaomi sensors (types 33171029 and 33171027). A Galaxy has neither: every doze state ran
  at the brightness the screen had when it went off (`reason=manual, lux=-1`). `switcher/overlays/hyperos_doze`
  turns on the framework's own automatic brightness while dozing (`config_allowAutoBrightnessWhileDozing`,
  scale factor 60 percent); `guest_prepare.sh` puts it in the guest's `/oem/overlay` for a HyperOS image. On a
  Galaxy, HyperOS's `LocalDisplayAdapter$LocalDisplayDevice$2` (`services.jar`) still left the panel at `0` or
  stale brightness in three places: `setDisplayBrightness` checked `isAodNormalbrightness()` (false without a
  Xiaomi `device_features` file) and skipped `BacklightAdapter`; `run()` skipped leaving `DOZE_SUSPEND` when
  `val$brightnessChanged` was set, so Samsung's SDM dropped non-zero levels while `active_` was false; and
  `run()` restored `DOZE_SUSPEND` ~2 ms after `setDisplayBrightness`, cancelling SDM's deferred `DOZE` state
  before async `SurfaceFlinger` brightness + `Force repainting` committed. `switcher/patches/hyperos_doze_brightness.py`
  (wired into `scripts/make-overlays.sh`) forces `isAodNormalbrightness()` to true, always exits `DOZE_SUSPEND`
  to `DOZE`, and sleeps 100 ms in `DOZE` before restoring `DOZE_SUSPEND`. Live-tested on the S26 Ultra (HyperOS 4
  Global): entering `DOZE` drove `panel0-backlight/brightness` to `536` (`67 CD`), and updates while already in
  `DOZE_SUSPEND` committed (`1958` / `355 CD`, `8985` / `1763 CD`, restoring auto `541` / `67 CD`).
- **Signature permission allowlist.** Android refuses a platform-signed app outside `/system` every signature
  permission that no `<signature-permissions>` file lists. Xiaomi keeps those lists for its data-apps in
  `mi_ext`, which is empty in this image: 50 grants were refused at every boot, and the wallpaper carousel
  (`com.miui.android.fashiongallery`) died at its first window ("permission denied for window type 2009").
  `guest_prepare.sh` writes a list for the carousel, Clock, Screen Recorder and the media editor into the
  private `/system` layer (`ONEOS_GUEST_MI_SIGPERMS=0`: off). The app store, the push service and the browser
  are left out on purpose.
- **Sound effects.** Settings' entry opens Mi Sound's page, which lists only the effects the phone has (Xiaomi's
  Dolby, `ro.vendor.audio.dolby.dax.support`, or Mi Sound's own) and then reads the selected one: with none it
  dies on a null string. Settings shows the entry only while that activity resolves
  (`SettingsFeatures.isMisoundShowNeeded`), so the UI activator disables the activity. It disables Mi Cloud as
  well (`ONEOS_GUEST_MI_PAGES=0`: both left alone).
- **Status bar.** With `status_bar_padding_top` at 0 the icons sat at y 79.5 and the clock at 82, the camera
  hole's centre being 70. With a value the row's centre is (bar height - 24) / 2 + value / 2 (measured for
  -21, -8, -1 and 12 px), so the UI activator sets 2 x the hole's centre - the bar's height + 23.
- **Incoming calls.** They had never arrived in HyperOS (owner, 2026-12-07). The guest's APN table (from HyperOS's
  apns-conf.xml) had no row for `mobile.apn`, the APN One UI attaches to Rogers with, and its preferred APN for the
  SIM was the old `internet.com`. The guest sent that as the LTE attach APN; the modem re-attached and the network
  rejected it (EMM causes 15 and 13), every SETUP_DATA_CALL ended with rild's FailCause -7, the phone fell to 2G
  without data and Samsung's IMS stayed at CONNECTING: no VoLTE, so no incoming call reached the phone. Section 5c2
  of `guest_prepare.sh` already seeded One UI's preferred APN, but by name (no such row) and for sub slot + 1 (the
  guest's siminfo had slot 1 as sub 1). Now `OneOSApnSeed` (in `OneOSEdmStub.dex`) copies One UI's APN rows for the
  SIM's operator, and its preferred APN's row even when it is an MVNO's, into the guest's table before boot, turns
  off a guest row of the same APN and type with another protocol, and returns the guest's sub id and row id, which
  5c2 writes into the guest's preferred-apn prefs. Nothing in it is specific to one carrier. After it: attach with
  `mobile.apn`, both data calls (internet, IMS) with addresses, VoLTE registered (mmtel, smsip, video) a second
  later, and calls ring. `ONEOS_GUEST_APN_ROWS=0` leaves the table alone.
- **Contacts.** Xiaomi's dialer shows an empty contact page unless it is the default phone app: the call log
  refuses it ("The caller must be the default or system dialer"). Global HyperOS makes Google's Phone the
  default; the owner changed it in Settings. Nothing was changed for it.
- **Not solved.** Google sign-in in X: the credential reaches the app, which then fails against its own server.

## One UI's heat control in HyperOS (S26 Ultra, 2026-12-07)

Owner: "make the heat management now. 1:1 as One UI. shouldn't overheat." In a guest session Samsung's thermal HAL
keeps computing SKIN, but SDHMS (`com.sec.android.sdhms`), which acts on it, stops with One UI; only the coarse
heat cap (45/47/50 C, 80/65/50 %) was left. `switcher/patches/OneOSThermal.java` (in `OneOSEdmStub.dex`) runs
SDHMS's SIOP policy of this model in the guest (decrypted `siop_model.xml` over `siop_default.xml`; the numbers are
in the Java, Samsung's file is not shipped):

- **Input:** SKIN from the guest's thermal service (`getCurrentTemperaturesWithType(3)`), the value
  `dumpsys thermalservice` prints. Live: the helper's 38.9 C at 15:34:21, dumpsys 38.9 C at 15:34:20.
- **CPUFreqMax / GPUFreqMax:** SDHMS's multistage PID limiter (smali `k5`/`k4`, PID `o5`/`p0`): stages at 38, 40,
  42, 45 C, each the PID's setpoint and a floor (CPU `min` 2112000, 1747200, 1497600, 1267200 kHz; GPU 578, 578,
  500, 160 MHz); incremental PID (CPU p50 i1 d30, unit 1300 kHz, p_ratio 0.25; GPU p80 i1 d30, unit 0.4 MHz),
  snapped to a supported frequency, released at the top. Every 5 s (the PID uses the real interval).
- **CPU actuator:** the values are virtual frequencies of Samsung's `cpufreq_limit` driver (`cpufreq_table`), where
  One UI's DVFS chain ends. Its `vtable` gives each cluster's max for a value; the helper writes that split into the
  policies' `scaling_max_freq` (live: 4070400 -> perf 3513600, 2880000 -> perf 2899200, 1977600 -> perf 1996800,
  as the vtable says) and leaves `cpufreq_max_limit` alone. GPU: `kgsl-3d0/max_clock_mhz`.
- **Charging:** siop_level 80 while charging with the screen on from 36 C (2 C hysteresis), else 100; screen from
  the guest's PowerManager. Live: 80 within 5 s of the screen going on, 100 after it went off.
- **sys.siop.level:** -3..8 for 30..52 C, as SDHMS publishes it.
- **Not done:** the brightness limiter (One UI sets it through its own DisplayManager; the panel's backlight
  cooling device works in panel levels behind HyperOS's curve, so it would not be One UI's 214/172/125/100), the
  boost scenarios, the modem and Wi-Fi limiters, refresh rate, the overheat warnings; `min_high` floors (SDHMS
  picks them by load): the lower `min` ones are used.

The UI Activator starts it on HyperOS guests when the phone has Samsung's thermal HAL and `siop_level`
(`ONEOS_GUEST_THERMAL=0`: off), with `data/oneos_thermal.active` as its run flag: while it exists the heat cap
writes nothing; removing it makes the helper lift its limits and end. It lifts them when the guest's
system_server ends; `return_to_oneui.sh` does it too if the helper died (`oneos_thermal.ran`). The guest thermal
status is mapped as on Pixel (NONE under 47 C) so HyperOS does not hold back on top of One UI's caps. Log:
`thermal.log`.

Live test (guest running since 15:20, temporary dex, released by its flag): with SKIN + 7 C (test-only
`ONEOS_THERMAL_TEST_OFFSET=70`) the caps went 4396800 -> 1977600 kHz and 1200 -> 382 MHz over 80 s through stages
2 and 3, then everything was back at full (policy0 3628800, policy6 4742400, GPU 1300, siop_level 100). The running
session's heat cap loop (the old script, no flag) wrote nothing in either test window.

Compared with One UI on the same load (8 busy loops for 240 s, 60 s off; charging, screen on at 128): the policy's
CPU gains (p50 i1 d30, p_ratio 0.25, a sample every 5 s) peaked at the same SKIN but held the cap at its floor through
the whole cooling (1526 MHz on average), where One UI went back to 3974 MHz within 60 s (2817 on average). One UI's
cap depends only on its SKIN history, so its trace was replayed through the limiter: p100 i2 d0 with no p_ratio,
a sample every 2 s (SDHMS's SIOP cycle), follows it within 180 MHz on average, the policy's values within 420. With
those the helper's cooling average is 2836 MHz and the peak 44.9 C (One UI 45.0). Under load One UI averages
1637 MHz without its boost bursts (2227 MHz and an open GPU for about 6 s every 20 s, after each input event of the
test) and the helper 1540; the boost scenarios are not reproduced.

## Clear data, Clear cache and Manage space (HyperOS 4 Global, S26 Ultra, 2026-12-07)

`IInstalld.clearAppData` goes to One UI's installd, so `guest_storage_guards.py` drops it, and nothing was ever
cleared in the guest. Settings' Clear data / Clear cache did nothing, and an app that wipes itself looped:
WhatsApp on a linked device, after Account > Log out (15:50:09 `companion/deregister/start
removalReason=user_initiated`), runs `deleteCompanionCleanup/clearAppData` and expects to restart empty. Its data
was still there, so every start ran the same cleanup and was killed ("stop com.whatsapp due to clear data", 14
times from 15:50 to 15:57); the app never opened, and Manage space (WhatsApp's `StorageUsageManageSpaceActivity`,
which also ends in that cleanup) closed at once.

The framework logs each call before the dropped binder call (event 39000 `installer_clear_app_data_caller`: pid,
uid, package, IInstalld flags). `app_clear_watch.sh` (written by `guest_prepare.sh`, started by `guest_start.sh`)
reads those events in the guest and empties the package's folders on the guest's own tree: `/data/user/0/<pkg>`
for CE (0x2, keeping `lib`), `/data/user_de/0/<pkg>` for DE (0x1), `Android/data/<pkg>` for external (0x4), or
only `cache` (0x10) / `code_cache` (0x20). The folders themselves stay, `Android/media` and `obb` are kept. The
event names no user, so a guest with users besides 0 is left alone. Log lines go to `/data/app_storage.log`.
`ONEOS_GUEST_CLEAR_DATA=0` turns it off.

Live test: `pm clear com.android.egg` with files in `files/` and `cache/` left the package folder empty, owner
unchanged.

## HyperOS's CPU boosts (S26 Ultra, 2026-12-07)

HyperOS's system_server asks Xiaomi's performance HAL, `vendor.xiaomi.hardware.uniperf.IUniperf/default`, for its
boosts: launches (hint 0x1081, hot launch 0x1082), scroll and fling (0x1080), drag (0x1087), touch up (0x1085 /
0x1086), scene locks and frequency levels (PerfBoostPolicy, ThirdPartyFreqController through UniperfClient).
Samsung's vendor has no such HAL: "Failed to get Uniperf service in servicemanager" over a hundred times a session
and `PerfBoostPolicy: mUniperfEnable = false`, so no animation was ever boosted. PerfBoostPolicy looks once, in its
constructor.

`OneOSUniperf` (in `OneOSEdmStub.dex`) stands in for it: a plain Binder under that name with IUniperf V1's 18
codes and parcel layout (oneway hints, locks, freq levels and releases; safe answers for the QoS and feedback calls:
`perfGetFeedback` -1, `perfGetProp` the default except `vendor.perf.gestureflingboost.enable` = true). A boost raises
the CPU clusters' `scaling_min_freq` (40 / 55 / 75 % of each cluster's top for touch / scroll, drag and locks /
launches) and, for launches, the GPU's minimum to 500 MHz, for the hint's duration (its default when 0, 3 s at most
for a held one); never the max, so the heat control's caps still win. `guest_start.sh` starts it before zygote
(flag `data/oneos_uniperf.active`, log `data/oneos_uniperf.log`); it ends with its flag or the guest's
system_server, and `return_to_oneui.sh` puts the minimum clocks back. `ONEOS_GUEST_UNIPERF=0` turns it off.

Live, frames SurfaceFlinger missed at 120 Hz in six runs of each (the phone at 47 C skin, CPU capped at 2.1 GHz):
Recents 6.4 % -> 1.1 %, notification shade 5.8 -> 0.8, control centre 4.8 -> 0.6, app open 1.5 -> 0.4, list
scroll 3.6 -> 3.9. `PerfBoostPolicy: mUniperfEnable = true`; 112 boosts in a minute of use.

The heat control's floors follow One UI's `min_high` (2438400, 2112000, 1862400, 1632000 kHz) while the CPUs are
under 75 % busy and `min` above it, as SDHMS picks them by load: between 38 and 40 C skin it had held 2.1 GHz with
the phone idle.
