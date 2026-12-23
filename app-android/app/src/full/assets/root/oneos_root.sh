#!/system/bin/sh
# OneOS root script, app 0.3.7 (versionCode 11): every change the OneOS app
# makes to the phone as root is one of the verbs below, and nothing else.
#
# The app never runs this file from its own storage. Its launcher
# (RootScript.kt, a fixed text) runs only $STAGE/bin/oneos_root.sh (while
# there is no $STAGE, the old stage's: $LEGACY/bin/oneos_root.sh, which
# migrate_legacy then renames), owned by root and writable by root only, and
# only when its SHA-256 equals the hash pinned in the app's BuildConfig. `begin` may first install it there, and
# `recover` into a stage OneOS prepared (an older build's script in bin, so its
# unfinished session can still be restored): the launcher reads it from stdin
# and checks the same hash before it runs.
# Arguments are fixed words, decimal numbers and hex SHA-256 only.
#
#   begin <new|keep|aside> <profile> <image> <set> <versionCode>
#           new: the stage must be empty. keep: adopt the stage and its guest
#           data (the guest's /data), only for the image that made that data
#           and never another system's (image_family).
#           aside: rename the stage to oneos.old-<epoch> and start an
#           empty one. <set> must be the file set of <image> on <profile>
#           (profile_set, set_image).
#   receive <name> <bytes> <sha256>   stdin: exactly <bytes> bytes of <name>
#   keep-raw <bytes> <sha256>         use the system.raw already in the stage
#   table <bytes>                     stdin: host_installd.table
#   env <bytes>                       stdin: session.env
#   finish <profile> <image> <set> <versionCode>
#   launch <session|dry> <versionCode> <sessionId> <hideGms> <heatCap> <secIms> <edmStub>
#          [verboseBoot [fullLogs [shareFiles]]]   (0|1 each; defaults 0, 1 and 0:
#                                     fullLogs is ONEOS_FULL_LOGS, the session's whole
#                                     logcat capture; shareFiles is ONEOS_SHARE_FILES,
#                                     One UI's DCIM, Pictures... shown in the guest)
#                                     secIms 0|1: this launch's
#                                     ONEOS_GUEST_SEC_IMS (this phone's
#                                     Samsung IMS app in the guest)
#                                     edmStub 0|1: this launch's
#                                     ONEOS_GUEST_EDM_STUB (answer Knox's
#                                     edmnativehelper, so a camera open is
#                                     not 5 s late)
#                                     hideGms 0|1: this launch's
#                                     ONEOS_GUEST_HIDE_GMS (1 only for an
#                                     image in IMAGES_GMS); heatCap 0|1: its
#                                     ONEOS_HEAT_CAP (Cool down when hot)
#   recover                           restore One UI's persist props after a
#                                     session that never returned (hard reset)
#   old-list                          read only: every oneos.old-* and .trash-*
#                                     folder (and lineage_stage.old-*, .trash-*,
#                                     their names up to 0.3.6), its size, image
#                                     and state
#   purge <name>                      delete one of those (0.3.5), after checks
#   restore <name>                    use a set-aside stage again (0.4.10): the
#                                     stage moves aside, oneos.old-<name> back
#   remove                            delete everything OneOS put on the phone
#                                     (0.4.25): every copy, the stage, the log
#                                     capture and the session's helper files
#   bring-collect <bytes>             stdin: <bytes> of chosen package names,
#                                     one per line (0.4.75). Copies each user
#                                     app's APKs and its One UI data into
#                                     $STAGE/data/oneos_bring/<pkg> (the guest
#                                     reads it at /data/oneos_bring), so the
#                                     guest starts it signed in. One UI's data
#                                     is only read; only the apps named are
#                                     copied again, the others stay (build 104)
#   bring-clear                       delete the brought apps
#                                     ($STAGE/data/oneos_bring), through purge
#   bring-status                      read only (build 104): each brought app,
#                                     what became of it in the guest, and
#                                     whether One UI's app or data is newer
#
# Writes: only under $STAGE. Documented exceptions, nothing else:
#   - begin aside renames $STAGE to its sibling $STAGE.old-<epoch>;
#   - restore renames $STAGE to $STAGE.old-<epoch> and one
#     oneos.old-<epoch>[-<pid>] that has a stage marker to $STAGE, only when
#     neither has anything mounted at or under it in any readable mount table,
#     no loop device uses a file in either, no bridge is up and neither holds
#     a session still open or one that never returned (a session earlier in
#     this boot that returned is fine); if the second rename fails, the first
#     is undone;
#   - remove moves $DATA/local/tmp/oneos_logs and the session's six helper
#     files there (adb_watchdog.sh/.log, ims_watchdog.sh/.log,
#     ui_activator.log, restore_app.log) into the stage, purges every copy,
#     then renames the stage to $STAGE.old-<epoch> and purges it, all after
#     purge's and restore's checks for every one of them;
#   - purge renames one oneos.old-<epoch>[-<pid>] to oneos.trash-<epoch>
#     and deletes it, only when it is root's, not a link, nothing is mounted
#     at or under it in any readable mount table, no loop device uses a file
#     in it, no bridge is up and it holds no session of this boot (checked
#     before the rename and again after it);
#   - launch moves itself out of the app's cgroup (/sys/fs/cgroup/cgroup.procs)
#     and starts oneos_switch.sh, the session, in init's mount namespace;
#   - recover runs the staged guest_props.sh recover (resetprop);
#   - before its verb, every run renames the stage and its copies from their
#     names up to app 0.3.6 (lineage_stage, lineage_stage.old-*, .trash-*) to
#     the OneOS names, each only while it is idle (migrate_legacy);
#   - bring-collect and bring-clear rename the last brought apps
#     ($STAGE/data/oneos_bring, nothing else) to $STAGE.old-<epoch> and purge
#     it, after purge's checks.
# Reads of One UI's user data, never written: selfupdate reads the app's own
# downloaded update; bring-collect reads the data folders of the packages the
# owner chose (through /proc/1/root) and copies them into the stage.
# Apart from purge (and remove and bring, through it), nothing is ever deleted except this script's own files: incoming/*.part,
# incoming/plan and incoming/received, and an old system.raw that a new one
# replaces (an image, never user data). Everything else that is in the way is
# moved to $STAGE/attic/<epoch>/. Every refusal comes before the first change
# of its verb (`@@REFUSED <why>`, exit 2); bad arguments exit 3, a failed
# write exits 4 (`@@FAILED <what>`). The renames of migrate_legacy are no
# verb's: they come first, and stay when the verb then refuses.
#
# Tests (StageScriptTest, under dash and busybox ash) set ONEOS_TEST_ROOT to a
# fake root folder: every path below gets that prefix, and launch refuses after
# its checks and its session.env line, before anything starts. As uid 0 the
# prefix is refused outright.

umask 022
T="${ONEOS_TEST_ROOT:-}"
if [ -n "$T" ]; then
    [ "$(id -u)" != 0 ] || { echo "@@REFUSED ONEOS_TEST_ROOT is for tests, never as root"; exit 3; }
    ROOT_UID=$(id -u)
    ROOT_OWNER="$(id -u):$(id -g)"
else
    PATH="/system/bin:/system/xbin:$PATH"
    ROOT_UID=0
    ROOT_OWNER=0:0
fi
STAGE="$T/data/local/tmp/oneos"
# The stage's path up to app 0.3.6 (OneLineage's name): renamed to $STAGE by
# migrate_legacy, never written otherwise.
LEGACY="$T/data/local/tmp/lineage_stage"
# This script, as the launcher ran it ($STAGE/bin/oneos_root.sh, or the old
# stage's before migrate_legacy renames it).
SELF=$0
DATA="$T/data"
PROC="$T/proc"
SYSFS="$T/sys"
ADB="$T/data/adb"

# --- What this build stages (kept equal to the app's model by StageScriptTest) ---
APP_PACKAGE=com.fahadali.oneos
SPLASH_COMPONENT=com.fahadali.oneos/.ui.GapSplashActivity
OLD_SWITCHER=com.wewaffles.onelineage
IMAGE_SDK=37
# Experimental tester builds only (0.5.35-oneui8test1): One UI 9.5 (oneui95-s948b, SDK 37) on a phone still on
# One UI 8.0/8.5 (SDK 36). The app's Gradle build writes a copy of this script with this line set to 1 when it is
# made with -Poneos.a17OnA16=true (app/build.gradle.kts), and pins that copy; every other build ships it as 0 and
# refuses the pair as before. Why the pair is tried at all: the One UI 9.5 set reads the phone's installd codes at
# runtime by name and signature (RUNTIME_CODES), and IGateKeeperService codes 1-6 are the same in AOSP Android 16
# and One UI 9.5; its camera codes are One UI 9.0's, so guest_prepare.sh keeps the camera off there.
ONEOS_A17_ON_A16=0
# 0.5.57 testing APK only (owner 12-03: "post a test apk with EvoX in testing topic"): with -Poneos.aospOnA16=true the
# Gradle build's copy says 1 here too, and a17_on_a16_set routes Evolution X on the S22s held on One UI 8 to its One UI 8
# set (evox-a16), as Profiles.withAospOnA16 offers it. 0 in every other build: that pair is refused as before.
ONEOS_AOSP_ON_A16=0
# 0.4.66: the images of SDK 36 (Android 16, for One UI 8 phones); every other image is IMAGE_SDK.
IMAGES_SDK36="oxygenos16-cph2745"
# SHA-256 of the method lines of switcher/patches/host_installd.txt: the
# installd codes the guard jars carry (InstalldExpected.SHA256).
INSTALLD_SHA=791e52c441b62944f88244a2610b9433c869c9c3916a49f43d14552de82280f2
# SDK 36 images' sets carry One UI 8.5's codes (host_installd_a16.txt, staged as host_installd.txt;
# InstalldExpected.SHA256_A16); One UI 8.0's table works with them too (SHA256_A16_ONEUI80).
INSTALLD_SHA_36=a7c17883707d9b0b85e3f75f6d83cb4522ba1d120026d29308b69da968945977
INSTALLD_OK_36="a7c17883707d9b0b85e3f75f6d83cb4522ba1d120026d29308b69da968945977 9cd356141db2861d0e3858b923cbd1baf9dc1473e62c9dac4e655379abd09b21"
# 0.5.28: One UI 9.5's table (switcher/patches/host_installd_95.txt, InstalldExpected.SHA256_95; the S26
# phones updated to One UI 9.5). Accepted only with a set whose guards.txt has RUNTIME_CODES: its
# services_patched.jar reads the codes from this phone's table instead of carrying One UI 9.0's.
INSTALLD_SHA_95=86a30991dbd5d91aeda1726ec860b12a2d057dd7b9ca3872f32376478078a23c
RUNTIME_CODES="# installd and IOemNetd codes read on the phone at runtime (OneOSInstalldCodes, OneOSOemNetdCodes): One UI 9.0 and 9.5 phones"
# Session scripts from switcher/assets plus the expected installd table.
SCRIPTS="guest_runtime.sh guest_root guest_zygiskd guest_zygisk_ptrace guest_zygisk.so guest_vector.bundle guest_manager.apk oneos_switch.sh boot_status.sh OneOSBootStatus.dex oneos_boot_icon.png guest_prepare.sh guest_agent.sh guest_start.sh guest_props.sh return_to_oneui.sh libsec-ril-patch.sh check_host_apex.sh bridges.sh fold8_coloros.sh OneOSFold8Geometry.dex fold8_pixel.sh guest_google.sh zygote_exec OneOSEdmStub.dex oneos_btaudio oneos_essential_key oneos_bpf_ringbuf OneOSOverlayDimen.dex OneOSAmbientTrigger.dex OneOSCsc.dex OneOSPixelCorners.apk OneOSEvoxCorners.apk OneOSPixel18Corners.apk OneOSGsi18Corners.apk OneOSMotoCorners.apk OneOSPixel18Display.apk OneOSDefaultRefresh.apk OneOSJackInput.apk OneOSNoHidlBiometrics.apk OneOSPowerProfile.apk OneOSHyperDoze.apk OneOSMicTile.apk oneos_devices.tsv oneos_devpics.tar OneOSGalleryStub.apk oneos_c2nrect.so liboneos_sbaidl.so OneOSRcdCorners.apk OneOSTabS9FeBrightness.apk OneOSTabS9FeCamCompat.jar samcam_oneui_compat.txt OneOSCamOneUiCompat-e5.m.jar OneOSCamOneUiCompat-f5.k.jar host_installd.txt samcam_flash_compat.txt OneOSCamFlashCompat-208e19e93aa4.jar OneOSCamFlashCompat-aa3fcc210d9a.jar"
SET_COMMON="services_patched.jar oplus-services_patched.jar vold_patched service.incremental_patched.so OneOSGuest.apk ims-ext-common_patched.jar oplus-telephony-common_patched.jar surfaceflinger_patched guards.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img"
# The Pixel sets (the Fold's 0.3.7, the S26 Ultra's 0.4.10, the Pixel 9 Pro XL's 0.4.22): services.jar with the guest vold as gvld, the signal
# poll, Pixel's status bar RRO, the in-guest OneOS app and its own payloads.
SET_PIXEL="services_patched.jar framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so samcam.tar vold_patched service.incremental_patched.so guards.txt oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSPixelStatusBar.apk OneOSPixelDoze.apk OneOSGuest.apk art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img cellbroadcast_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img gmssystem_payload.img"
# Infinity-X (0.4.27): both guard jars, the camera codes, the guest vold, the AOSP
# signal poll, the IMS backoff, the in-guest app and its own payloads.
SET_INFINITYX="services_patched.jar oplus-services_patched.jar framework_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so telephony-common_patched.jar samcam.tar guards.txt ims-ext-common_patched.jar oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSGuest.apk OneOSPixelStatusBar.apk art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img gmssystem_payload.img"
# LineageOS 24 (0.5.06): the guards, the camera codes, the guest vold, the AOSP signal poll, the IMS backoff, the in-guest app, the
# fold and tablet overlays and its own payloads; no Google payload (One UI's Google apps, guest_google.sh).
SET_LINEAGE="services_patched.jar framework_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so telephony-common_patched.jar guards.txt ims-ext-common_patched.jar oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSGuest.apk OneOSPixelStatusBar.apk OneOSFoldCutout.apk OneOSTabletQs.apk oneos-apex-requires.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img OneOSPixelDoze.apk libbootanimation_preapex_patched.so samcam_a.tar samcam_bar.tar"
# PixelOS 17 (0.5.35, POCO F7 build, for the ARMv8.2 Galaxy A series): the Lineage-like set with its own gmssystem.
SET_PIXELOS="services_patched.jar framework_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so telephony-common_patched.jar guards.txt ims-ext-common_patched.jar oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSGuest.apk OneOSPixelDoze.apk OneOSBrightnessRange.apk OneOSBrightnessRange34.apk OneOSPixelStatusBar.apk OneOSFoldCutout.apk OneOSTabletQs.apk oneos-apex-requires.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img gmssystem_payload.img"
# Evolution X 12.4 (0.5.56, Redmi Note 13 Pro 5G build, testing on the A36): the PixelOS set from its own image.
SET_EVOX="services_patched.jar framework_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so telephony-common_patched.jar guards.txt ims-ext-common_patched.jar oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSGuest.apk OneOSPixelDoze.apk OneOSBrightnessRange.apk OneOSBrightnessRange34.apk OneOSPixelStatusBar.apk OneOSFoldCutout.apk OneOSTabletQs.apk oneos-apex-requires.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img gmssystem_payload.img samcam_a.tar samcam_bar.tar"
# Android 18 Developer Preview (testing on the A36): Google's GSI; the Evolution X set's files from its own image.
SET_ANDROIDPREVIEW="services_patched.jar framework_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so telephony-common_patched.jar guards.txt oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk OneOSGuest.apk OneOSPixelDoze.apk OneOSBrightnessRange.apk OneOSBrightnessRange34.apk OneOSPixelStatusBar.apk OneOSFoldCutout.apk OneOSTabletQs.apk oneos-apex-requires.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img nfcservices_payload.img telephonycore_payload.img conscrypt_payload.img profiling_payload.img samcam_a.tar samcam_bar.tar libcameracompatbilityinfo_patched.so libbootanimation_preapex_patched.so os.statsd_payload.img uprobestats_payload.img"
# The HyperOS set (docs/hyperos.md; every phone from 0.4.31): services.jar and Xiaomi's two guarded jars, the signal poll, the
# QTI IMS backoff, the in-guest OneOS app and the image's payloads. No gvld pins yet.
SET_HYPEROS="services_patched.jar miui-services_patched.jar apprecovery.proinstaller_patched.jar framework_patched.jar miui-wifi-service_patched.jar miui-telephony-common_patched.jar vold_patched service.incremental_patched.so libcamera_client_patched.so guards.txt oneos-telephony.jar oneos-telephony.sha256 OneOSPhoneInjection.apk ims-ext-common_patched.jar OneOSGuest.apk socket_exec libaudiohal_aidl_patched.so MiWallpaper_patched.apk art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img bt_payload.img libsurfaceflinger_patched.so telephony-common_patched.jar samcam.tar samcam_bar.tar xiaomi-opt-telephony_patched.jar"
# HyperOS 4 Global (0.5.27): the HyperOS guards plus miui-framework, guest vold, camera kits and stub, fold cutout, apex requirements, 18 payloads incl. gmssystem (set r2); no tethering.
SET_HYPERHK="OneOSCameraProcessingStub.apk OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk adservices_payload.img apprecovery.proinstaller_patched.jar appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img ims-ext-common_patched.jar libaudiohal_aidl_patched.so libcamera_client_patched.so libsurfaceflinger_patched.so mediaprovider_payload.img miui-framework_patched.jar miui-services_patched.jar miui-telephony-common_patched.jar miui-wifi-service_patched.jar ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 permission_payload.img rkpd_payload.img runtime_payload.img samcam.tar samcam_a.tar samcam_bar.tar sdkext_payload.img service.incremental_patched.so services_patched.jar socket_exec telephony-common_patched.jar vold_patched wifi_payload.img"
# Nothing OS 5.0 (0.4.33, the Z Fold8 Ultra): its system is close to AOSP, so only
# services.jar and framework.jar need the guards; no vendor framework, no vold
# patch (its build is unknown to the patcher) and no signal poll injection.
SET_NOTHING="NothingGenerateRingtoneService_patched.apk NothingLauncher3_patched.apk OneOSBrightnessRange.apk OneOSFoldCutout.apk OneOSGuest.apk OneOSNtAbout.apk OneOSNtAboutFlip.apk OneOSNtAboutFold8.apk OneOSNtAboutPhone.apk OneOSNtAboutS26U.apk OneOSNtEssentialKey.apk OneOSPhoneInjection.apk OneOSTabletQs.apk SystemUI_patched.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar guards.txt healthfitness_payload.img i18n_payload.img ims-ext-common_patched.jar libbootanimation_preapex_patched.so libcamera_client_patched.so mediaprovider_payload.img nfcservices_payload.img nothing_customringtone.tar nothing_product_media.tar nt-telephony-common_patched.jar ondevicepersonalization_payload.img oneos-telephony.jar oneos-telephony.sha256 permission_payload.img rkpd_payload.img runtime_payload.img samcam.tar samcam_bar.tar sdkext_payload.img service.incremental_patched.so services_patched.jar surfaceflinger_patched vold_patched wifi_payload.img"
SET_NOTHINGA="NothingLauncher3_patched.apk OneOSBrightnessRange.apk OneOSBrightnessRange34.apk OneOSFoldCutout.apk OneOSGuest.apk OneOSNtAbout.apk OneOSNtAboutFlip.apk OneOSNtAboutFold8.apk OneOSNtAboutPhone.apk OneOSNtAboutS26U.apk OneOSNtEssentialKey.apk OneOSPhoneInjection.apk OneOSTabletQs.apk SystemUI_patched.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img ims-ext-common_patched.jar libbootanimation_preapex_patched.so libcamera_client_patched.so mediaprovider_payload.img nfcservices_payload.img nothing_product_media.tar nt-telephony-common_patched.jar ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 permission_payload.img rkpd_payload.img runtime_payload.img samcam_a.tar sdkext_payload.img service.incremental_patched.so services_patched.jar surfaceflinger_patched telephony-common_patched.jar vold_patched wifi_payload.img"
# One UI 9.5 (0.5.22): the Galaxy S26 Ultra build's guarded jars and camera libraries, signal poll, payloads and software floating features (set r1); no vold, no tethering.
SET_ONEUI="OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk OneOSPixelStatusBar.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img libcamera_client_patched.so libcameracompatbilityinfo_patched.so mediaprovider_payload.img nfcservices_payload.img npumanager_payload.img ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 oneui_floating_add.txt permission_payload.img rkpd_payload.img runtime_payload.img sdkext_payload.img services_patched.jar vold_patched service.incremental_patched.so telephony-common_patched.jar telephonycore_payload.img webapp_payload.img wifi_payload.img samcam_a_oneui.tar samsung.shell_payload.img SamsungDeviceHealthManagerService_patched.apk"
# One UI 9.5 on the Z Fold8 (0.5.35, pull request #328): the same plus Josh's Fold8 files.
SET_FOLDONEUI="Fold8OneUI95Framework.apk F8UOneUI95Framework.apk Fold8OneUI95Home.apk Fold8OneUI95Services.jar Fold8OneUI95Settings.apk Fold8OneUI95SystemUI.apk OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk OneOSPixelStatusBar.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img libcamera_client_patched.so libcameracompatbilityinfo_patched.so mediaprovider_payload.img nfcservices_payload.img npumanager_payload.img ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 oneui_floating_add.txt permission_payload.img rkpd_payload.img runtime_payload.img sdkext_payload.img services_patched.jar vold_patched service.incremental_patched.so telephony-common_patched.jar telephonycore_payload.img webapp_payload.img wifi_payload.img samcam_a_oneui.tar samsung.shell_payload.img FoldOneUI95SystemUIChips.apk SamsungDeviceHealthManagerService_patched.apk"
# Tester builds: One UI 9.5 on One UI 8 (oneui95-a16): the oneui95 set and the image's own modules One UI 8 cannot lend.
SET_ONEUIEIGHT="OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk OneOSPixelStatusBar.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img cellbroadcast_payload.img configinfrastructure_payload.img crashrecovery_payload.img extservices_payload.img framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img libcamera_client_patched.so libcameracompatbilityinfo_patched.so mediaprovider_payload.img nfcservices_payload.img npumanager_payload.img ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 oneui_floating_add.txt permission_payload.img rkpd_payload.img runtime_payload.img sdkext_payload.img services_patched.jar vold_patched service.incremental_patched.so telephony-common_patched.jar telephonycore_payload.img webapp_payload.img wifi_payload.img samcam_a_oneui.tar conscrypt_payload.img profiling_payload.img os.statsd_payload.img media_payload.img media.swcodec_payload.img resolv_payload.img ipsec_payload.img uwb_payload.img devicelock_payload.img scheduling_payload.img neuralnetworks_payload.img tzdata_payload.img uprobestats_payload.img samsung.lifeguard_payload.img samsung.shell_payload.img samsung.media.imagecodec.system_payload.img samsung.spqr_payload.img samsung.media.extractor_payload.img samsung.media.swcodec.system_payload.img samsung.mediacontextanalyzer_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar service-bluetooth_patched.jar SamsungDeviceHealthManagerService_patched.apk"
# OxygenOS 16 (0.4.67): ColorOS's common files and its own payloads; the guest vold as gvld from r2 (0.4.69).
SET_OXYGENOS="services_patched.jar oplus-services_patched.jar vold_patched service.incremental_patched.so OneOSGuest.apk ims-ext-common_patched.jar oplus-telephony-common_patched.jar surfaceflinger_patched guards.txt art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img cellbroadcast_payload.img conscrypt_payload.img profiling_payload.img"
SET_OXYGENPAD="services_patched.jar oplus-services_patched.jar vold_patched service.incremental_patched.so OneOSGuest.apk ims-ext-common_patched.jar oplus-telephony-common_patched.jar surfaceflinger_patched guards.txt oplus-framework_patched.jar framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so OplusGestureUI_patched.apk OplusGestureUI_patched.apk.src_sha256 samcam.tar art_payload.img i18n_payload.img runtime_payload.img sdkext_payload.img crashrecovery_payload.img extservices_payload.img permission_payload.img wifi_payload.img appsearch_payload.img mediaprovider_payload.img adservices_payload.img rkpd_payload.img healthfitness_payload.img ondevicepersonalization_payload.img configinfrastructure_payload.img cellbroadcast_payload.img"
# OriginOS 7 (0.4.73): vivo's own jars, libraries, launcher and feature list, the signal poll, the fold
# cutout overlay and the image's payloads (set r17).
SET_ORIGINOS="BBKLauncher2_patched.apk BBKLauncher2_patched.apk.src_sha256 OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img configinfrastructure_payload.img conscrypt_payload.img crashrecovery_payload.img extservices_payload.img framework-adapter_patched.jar framework-wifi_patched.jar framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img libandroid_servers_patched.so libbluetooth_jni_patched.so libcamera_client_patched.so libcomposer_ext_patched.so libinputflinger_patched.so libinputservice_patched.so libsensorservice_patched.so mediaprovider_payload.img ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 oneos-vivo-features.txt permission_payload.img profiling_payload.img rkpd_payload.img runtime_payload.img sdkext_payload.img service.incremental_patched.so services_patched.jar surfaceflinger_patched telephony-common_patched.jar telephonycore_payload.img tethering_payload.img vivo-framework_patched.jar vivo-service-wifi-ex-impl_patched.jar vivo-service-wifi_patched.jar vivo-services_patched.jar vivo-telephony-common-platform-ex_patched.jar vold_patched wifi_payload.img FingerprintUI_patched.apk FingerprintUI_patched.apk.src_sha256"
# 0.5.79: OriginOS 7 on One UI 8 (originos-a16): SET_ORIGINOS without the tethering module (One UI's stays).
SET_ORIGINOSEIGHT="BBKLauncher2_patched.apk BBKLauncher2_patched.apk.src_sha256 OneOSFoldCutout.apk OneOSGuest.apk OneOSPhoneInjection.apk adservices_payload.img appsearch_payload.img art_payload.img bt_payload.img configinfrastructure_payload.img conscrypt_payload.img crashrecovery_payload.img extservices_payload.img framework-adapter_patched.jar framework-wifi_patched.jar framework_patched.jar gmssystem_payload.img guards.txt healthfitness_payload.img i18n_payload.img libandroid_servers_patched.so libbluetooth_jni_patched.so libcamera_client_patched.so libcomposer_ext_patched.so libinputflinger_patched.so libinputservice_patched.so libsensorservice_patched.so mediaprovider_payload.img ondevicepersonalization_payload.img oneos-apex-requires.txt oneos-telephony.jar oneos-telephony.sha256 oneos-vivo-features.txt permission_payload.img profiling_payload.img rkpd_payload.img runtime_payload.img sdkext_payload.img service.incremental_patched.so services_patched.jar surfaceflinger_patched telephony-common_patched.jar telephonycore_payload.img vivo-framework_patched.jar vivo-service-wifi-ex-impl_patched.jar vivo-service-wifi_patched.jar vivo-services_patched.jar vivo-telephony-common-platform-ex_patched.jar vold_patched wifi_payload.img FingerprintUI_patched.apk FingerprintUI_patched.apk.src_sha256"
# Host /data trees of switcher/assets/bridges.sh (relative to /data).
BRIDGE_HOSTS="app app-staging user user_de dalvik-cache misc/profiles data media misc/user misc_ce/0/sdksandbox misc_de/0/sdksandbox misc_ce/0/rollback misc_de/0/rollback resource-cache"
ENV_KEYS="ONEOS_APP ONEOS_PROFILE ONEOS_SPLASH_COMPONENT ONEOS_WALLPAPER_PROBE ONEOS_RECORD ONEOS_LOGCAT ONEOS_GUEST_FORM ONEOS_GUEST_FOLD ONEOS_COVER_TSP ONEOS_GUEST_FOLD_CONTINUE ONEOS_GUEST_UNFOLD_PORTRAIT ONEOS_GUEST_COMPACT_WINDOW ONEOS_GUEST_WALLPAPER_GRID ONEOS_GUEST_HIDE_GMS ONEOS_HEAT_CAP ONEOS_GUEST_SEC_IMS ONEOS_GUEST_EDM_STUB ONEOS_VERBOSE_BOOT ONEOS_FULL_LOGS ONEOS_SHARE_FILES ONEOS_RETURN_MODE"
# Images whose Google services a session may hide (ONEOS_GUEST_HIDE_GMS=1;
# ImageRef.gmsHideable): the Find X9 Ultra IN build (again from 0.4.11) and
# the Find N6 global build (0.4.38). The Pixel images have them too, but their
# sessions present their own GmsCore, and oneos_switch.sh refuses to hide that.
IMAGES_GMS="coloros17-findn6 coloros17-findx9u-in-1105 nothingos5-metroid oxygenos16-cph2745 oxygenos17-opd2514 lineage24-infiniti android18-gsi"

# <id>: <model prefix> <codename> <SoC> <form>. Enabled profiles only (the
# S25 Ultra from 0.3.1, the Galaxy S25 from 0.3.4, the Z Fold7 from 0.4.8,
# the Galaxy S25+ and the Z Fold8 from 0.4.10, the Exynos Galaxy S26+ and Z
# Flip7 from 0.4.17). A flip gets the phone settings (env_value: not fold).
profile_info() {
    case "$1" in
        f8u) echo "SM-F976 q8q SM8850 fold" ;;
        a06) echo "SM-A066 a06x MT6835 bar" ;;
        a07-5g) echo "SM-A076 a07x MT6835 bar" ;;
        a15) echo "SM-A155 a15 MT6789 bar" ;;
        a24) echo "SM-A245 a24 MT6789 bar" ;;
        a25) echo "SM-A256 a25x s5e8825 bar" ;;
        a33) echo "SM-A336 a33x s5e8825 bar" ;;
        m33-5g) echo "SM-M336 m33x s5e8825 bar" ;;
        a34) echo "SM-A346 a34x MT6877 bar" ;;
        a53) echo "SM-A536 a53x s5e8825 bar" ;;
        e55) echo "SM-E556 m55xq SM7450 bar" ;;
        s-fe-9925) echo "SM-S711 r11s s5e9925 bar" ;;
        s-fe-8450) echo "SM-S711 r11q SM8450 bar" ;;
        s-plus-9925) echo "SM-S906 g0s s5e9925 bar" ;;
        s-ultra-9925) echo "SM-S908 b0s s5e9925 bar" ;;
        s-ultra-8450) echo "SM-S908 b0q SM8450 bar" ;;
        s-ultra-8450-jp) echo "SCG14 SCG14 SM8450 bar" ;;
        s-8450-jp) echo "SCG13 SCG13 SM8450 bar" ;;
        s-8450-dcm) echo "SC-51C SC-51C SM8450 bar" ;;
        s-ultra-8450-dcm) echo "SC-52C SC-52C SM8450 bar" ;;
        s-ultra-8850) echo "SM-S948 m3q SM8850 bar" ;;
        s-ultra-8750) echo "SM-S938 pa3q SM8750 bar" ;;
        s-8750) echo "SM-S931 pa1q SM8750 bar" ;;
        s-8750-jp) echo "SCG31 SCG31 SM8750 bar" ;;
        f7) echo "SM-F966 q7q SM8750 fold" ;;
        s-plus-8750) echo "SM-S936 pa2q SM8750 bar" ;;
        f8) echo "SM-F971 h8q SM8850 fold" ;;
        s-8850) echo "SM-S942 m1q SM8850 bar" ;;
        s-8850-jp) echo "SC-51G m1q SM8850 bar" ;;
        s-ultra-8650) echo "SM-S928 e3q SM8650 bar" ;;
        s-8550) echo "SM-S911 dm1q SM8550 bar" ;;
        s-plus-8550) echo "SM-S916 dm2q SM8550 bar" ;;
        s-plus-8850) echo "SM-S947 m2q SM8850 bar" ;;
        s-plus-9965) echo "SM-S947 m2s s5e9965 bar" ;;
        flip7) echo "SM-F766 b7s s5e9955 flip" ;;
        a56) echo "SM-A566 a56x s5e8855 bar" ;;
        a57) echo "SM-A576 a57x s5e8865 bar" ;;
        flip5) echo "SM-F731 b5q SM8550 flip" ;;
        f6) echo "SM-F956 q6q SM8650 fold" ;;
        f5) echo "SM-F946 q5q SM8550 fold" ;;
        f4) echo "SM-F936 q4q SM8475 fold" ;;
        gta9) echo "SM-X115 gta9 MT8781V/CA bar" ;;
        gta9wifi) echo "SM-X110 gta9wifi MT8781V/NA bar" ;;
        gta11wifi) echo "SM-X130 gta11wifi MT8781V/NA bar" ;;
        tab-s9) echo "SM-X710 gts9wifi SM8550 bar" ;;
        tab-s10-fe) echo "SM-X526 gts10fe s5e8855 bar" ;;
        tab-s10-fe-wifi) echo "SM-X520 gts10fewifi s5e8855 bar" ;;
        tab-s10-fe-plus-wifi) echo "SM-X620 gts10fepwifi s5e8855 bar" ;;
        tab-s12-ultra) echo "SM-X940 gts12uwifi MT6993 bar" ;;
        tab-s9-fe-plus) echo "SM-X610 gts9fepwifi s5e8835 bar" ;;
        tab-s9-fe) echo "SM-X510 gts9fewifi s5e8835 bar" ;;
        tab-s9-fe-5g) echo "SM-X516 gts9fe s5e8835 bar" ;;
        tab-s9-ultra) echo "SM-X910 gts9uwifi SM8550 bar" ;;
        tab-s11) echo "SM-X730 gts11wifi MT6991 bar" ;;
        tab-s11-ultra) echo "SM-X930 gts11uwifi MT6991 bar" ;;
        tab-s11-ultra-5g) echo "SM-X936 gts11u MT6991 bar" ;;
        tab-s10-lite) echo "SM-X400 gts10litewifi s5e8835 bar" ;;
        tab-s10-lite-5g) echo "SM-X406 gts10lite s5e8835 bar" ;;
        a07) echo "SM-A075 a07 MT6789 bar" ;;
        flip8) echo "SM-F776 b8s s5e9965 flip" ;;
        a36) echo "SM-A366 a36xq SM6475 bar" ;;
        a27) echo "SM-A276 a27xq SM6475 bar" ;;
        s-ultra-8550) echo "SM-S918 dm3q SM8550 bar" ;;
        flip6) echo "SM-F741 b6q SM8650 flip" ;;
        s-9945) echo "SM-S921 e1s s5e9945 bar" ;;
        s-8650) echo "SM-S921 e1q SM8650 bar" ;;
        s-plus-8650) echo "SM-S926 e2q SM8650 bar" ;;
        s-edge-8750) echo "SM-S937 psq SM8750 bar" ;;
        s-fe-9945) echo "SM-S721 r12s s5e9945 bar" ;;
        a26) echo "SM-A266 a26x s5e8835 bar" ;;
        a17) echo "SM-A175 a17 MT6789 bar" ;;
        a16-4g) echo "SM-A165 a16 MT6789 bar" ;;
        a16-s166) echo "SM-S166 a16x s5e8535 bar" ;;
        a35) echo "SM-A356 a35x s5e8835 bar" ;;
        a54) echo "SM-A546 a54x s5e8835 bar" ;;
        a16) echo "SM-A166 a16x s5e8535 bar" ;;
        a17-5g) echo "SM-A176 a17x s5e8535 bar" ;;
        m17-5g) echo "SM-M176 a17x s5e8535 bar" ;;
        flip7-fe) echo "SM-F761 b7r s5e9945 flip" ;;
        s-9965) echo "SM-S942 m1s s5e9965 bar" ;;
        a55) echo "SM-A556 a55x s5e8845 bar" ;;
        a37) echo "SM-A376 a37x s5e8845 bar" ;;
        s25-fe) echo "SM-S731 r13s s5e9945 bar" ;;
        s26-fe) echo "SM-S741 r14s s5e9955 bar" ;;
        s-8450) echo "SM-S901 r0q SM8450 bar" ;;
        s-plus-8450) echo "SM-S906 g0q SM8450 bar" ;;
        m55s) echo "SM-M558 m55xq SM7450 bar" ;;
        s-plus-9945) echo "SM-S926 e2s s5e9945 bar" ;;
        s-ultra-8550-jp) echo "SCG20 SCG20 SM8550 bar" ;;
        s-9925) echo "SM-S901 r0s s5e9925 bar" ;;
        a16-mtk) echo "SM-A166 a16xm MT6835 bar" ;;
        s-8550-jp) echo "SCG19 SCG19 SM8550 bar" ;;
        s-8550-dcm) echo "SC-51D SC-51D SM8550 bar" ;;
        m35) echo "SM-M356 m35x s5e8835 bar" ;;
        m36) echo "SM-M366 m36x s5e8835 bar" ;;
        m47) echo "SM-M476 m47xq SM6475 bar" ;;
        a15-5g) echo "SM-A156 a15x MT6835 bar" ;;
        *) return 1 ;;
    esac
}

# <profile> <image>: the file set staged with that image on that phone
# (Profiles: PhoneProfile.choices). From 0.3.3 a phone may take more than one
# image; the staged image decides the set.
profile_set() {
    a17_on_a16_set "$1" "$2" && return 0
    case "$1 $2" in
        "f8u coloros17-findn6") echo n6-f8u ;;
        "f8u pixel11fold-yogi") echo pixel-f8u ;;
        "f8u hyperos-lhasa") echo hyper-f8u ;;
        "f8u hyperos-hongkong") echo hyper-hk ;;
        "f8u nothingos5-metroid") echo nothing-f8u ;;
        "f8 nothingos5-metroid") echo nothing-f8u ;;
        "s-ultra-8850 nothingos5-metroid") echo nothing-f8u ;;
        "s-8850 nothingos5-metroid") echo nothing-f8u ;;
        "s-8850-jp nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-8850 nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-9965 nothingos5-metroid") echo nothing-f8u ;;
        "s-9965 nothingos5-metroid") echo nothing-f8u ;;
        "flip8 nothingos5-metroid") echo nothing-f8u ;;
        "s-ultra-8750 nothingos5-metroid") echo nothing-f8u ;;
        "s-8750 nothingos5-metroid") echo nothing-f8u ;;
        "s-8750-jp nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-8750 nothingos5-metroid") echo nothing-f8u ;;
        "s-ultra-8650 nothingos5-metroid") echo nothing-f8u ;;
        "f7 nothingos5-metroid") echo nothing-f8u ;;
        "f5 nothingos5-metroid") echo nothing-f8u ;;
        "f6 nothingos5-metroid") echo nothing-f8u ;;
        "flip8 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip8 pixel11pro-kodiak") echo pixel-sultra ;;
        "flip8 infinityx41-findx9u") echo infinityx ;;
        "flip8 lineage24-infiniti") echo lineage ;;
        "flip8 oneui95-s948b") echo oneui95 ;;
        "flip8 hyperos-lhasa") echo hyper-f8u ;;
        "flip8 hyperos-hongkong") echo hyper-hk ;;
        "a36 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a36 infinityx41-findx9u") echo infinityx ;;
        "a36 lineage24-infiniti") echo lineage ;;
        "a36 pixelos17-onyx") echo pixelos ;;
        "a36 evox17-garnet") echo evox ;;
        "a36 android18-gsi") echo android18 ;;
        "a36 pixel18-panther") echo pixel18 ;;
        "a36 helloui17-wukong") echo helloui17 ;;
        "a36 oneui95-s948b") echo oneui95 ;;
        "a36 hyperos-lhasa") echo hyper-f8u ;;
        "a36 hyperos-hongkong") echo hyper-hk ;;
        "a36 nothingos5-asteroids") echo nothing-a ;;
        "a36 originos7-pd2609ma") echo originos ;;
        "a27 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a27 infinityx41-findx9u") echo infinityx ;;
        "a27 lineage24-infiniti") echo lineage ;;
        "a27 pixelos17-onyx") echo pixelos ;;
        "a27 evox17-garnet") echo evox ;;
        "a27 android18-gsi") echo android18 ;;
        "a27 helloui17-wukong") echo helloui17 ;;
        "a27 pixel18-panther") echo pixel18 ;;
        # 0.5.35: PixelOS on every bar phone on One UI 9 (owner), untested beyond the A36. 0.5.61: Pixel 18 too (owner 12-06).
        "s-ultra-8850 pixelos17-onyx") echo pixelos ;;
        "s-ultra-8850 evox17-garnet") echo evox ;;
        "s-ultra-8850 pixel18-panther") echo pixel18 ;;
        "s-ultra-8750 pixelos17-onyx") echo pixelos ;;
        "s-ultra-8750 evox17-garnet") echo evox ;;
        "s-ultra-8750 pixel18-panther") echo pixel18 ;;
        "s-8750 pixelos17-onyx") echo pixelos ;;
        "s-8750 evox17-garnet") echo evox ;;
        "s-8750 pixel18-panther") echo pixel18 ;;
        "s-8750-jp pixelos17-onyx") echo pixelos ;;
        "s-8750-jp evox17-garnet") echo evox ;;
        "s-8750-jp pixel18-panther") echo pixel18 ;;
        "s-plus-8750 pixelos17-onyx") echo pixelos ;;
        "s-plus-8750 evox17-garnet") echo evox ;;
        "s-plus-8750 pixel18-panther") echo pixel18 ;;
        "s-8850 pixelos17-onyx") echo pixelos ;;
        "s-8850 evox17-garnet") echo evox ;;
        "s-8850 pixel18-panther") echo pixel18 ;;
        "s-8850-jp pixelos17-onyx") echo pixelos ;;
        "s-8850-jp evox17-garnet") echo evox ;;
        "s-8850-jp pixel18-panther") echo pixel18 ;;
        "s-ultra-8650 pixelos17-onyx") echo pixelos ;;
        "s-ultra-8650 evox17-garnet") echo evox ;;
        "s-ultra-8650 pixel18-panther") echo pixel18 ;;
        "s-8650 pixelos17-onyx") echo pixelos ;;
        "s-8650 evox17-garnet") echo evox ;;
        "s-8650 pixel18-panther") echo pixel18 ;;
        "s-8550 pixelos17-onyx") echo pixelos ;;
        "s-8550 evox17-garnet") echo evox ;;
        "s-8550 pixel18-panther") echo pixel18 ;;
        "s-plus-8550 pixelos17-onyx") echo pixelos ;;
        "s-plus-8550 evox17-garnet") echo evox ;;
        "s-plus-8550 pixel18-panther") echo pixel18 ;;
        "s-plus-8850 pixelos17-onyx") echo pixelos ;;
        "s-plus-8850 evox17-garnet") echo evox ;;
        "s-plus-8850 pixel18-panther") echo pixel18 ;;
        "s-plus-9965 pixelos17-onyx") echo pixelos ;;
        "s-plus-9965 evox17-garnet") echo evox ;;
        "s-plus-9965 pixel18-panther") echo pixel18 ;;
        "a56 pixelos17-onyx") echo pixelos ;;
        "a56 evox17-garnet") echo evox ;;
        "a56 pixel18-panther") echo pixel18 ;;
        "a57 pixelos17-onyx") echo pixelos ;;
        "a57 evox17-garnet") echo evox ;;
        "a57 pixel18-panther") echo pixel18 ;;
        "a07 pixelos17-onyx") echo pixelos ;;
        "a07 evox17-garnet") echo evox ;;
        "a07 pixel18-panther") echo pixel18 ;;
        "s-ultra-8550 pixelos17-onyx") echo pixelos ;;
        "s-ultra-8550 evox17-garnet") echo evox ;;
        "s-ultra-8550 pixel18-panther") echo pixel18 ;;
        "flip5 pixelos17-onyx") echo pixelos ;;
        "f5 evox17-garnet") echo evox ;;
        "f6 evox17-garnet") echo evox ;;
        "f7 evox17-garnet") echo evox ;;
        "f8 evox17-garnet") echo evox ;;
        "f8u evox17-garnet") echo evox ;;
        "flip5 evox17-garnet") echo evox ;;
        "flip6 evox17-garnet") echo evox ;;
        "flip7 evox17-garnet") echo evox ;;
        "flip7-fe evox17-garnet") echo evox ;;
        "flip8 evox17-garnet") echo evox ;;
        "flip8 helloui17-wukong") echo helloui17 ;;
        "s-9945 pixelos17-onyx") echo pixelos ;;
        "s-9945 evox17-garnet") echo evox ;;
        "s-9945 pixel18-panther") echo pixel18 ;;
        "s-edge-8750 pixelos17-onyx") echo pixelos ;;
        "s-edge-8750 evox17-garnet") echo evox ;;
        "s-edge-8750 pixel18-panther") echo pixel18 ;;
        "s-fe-9945 pixelos17-onyx") echo pixelos ;;
        "s-fe-9945 evox17-garnet") echo evox ;;
        "s-fe-9945 pixel18-panther") echo pixel18 ;;
        "a26 pixelos17-onyx") echo pixelos ;;
        "a26 evox17-garnet") echo evox ;;
        "a26 pixel18-panther") echo pixel18 ;;
        "a17 pixelos17-onyx") echo pixelos ;;
        "a17 evox17-garnet") echo evox ;;
        "a17 pixel18-panther") echo pixel18 ;;
        "a16 pixelos17-onyx") echo pixelos ;;
        "a16 evox17-garnet") echo evox ;;
        "a16 pixel18-panther") echo pixel18 ;;
        "s-9965 pixelos17-onyx") echo pixelos ;;
        "s-9965 evox17-garnet") echo evox ;;
        "s-9965 pixel18-panther") echo pixel18 ;;
        "a16-4g pixelos17-onyx") echo pixelos ;;
        "a16-4g evox17-garnet") echo evox ;;
        "a16-4g pixel18-panther") echo pixel18 ;;
        "a16-s166 pixelos17-onyx") echo pixelos ;;
        "a16-s166 evox17-garnet") echo evox ;;
        "a16-s166 pixel18-panther") echo pixel18 ;;
        "a35 pixelos17-onyx") echo pixelos ;;
        "a35 evox17-garnet") echo evox ;;
        "a35 pixel18-panther") echo pixel18 ;;
        "a54 pixelos17-onyx") echo pixelos ;;
        "a54 evox17-garnet") echo evox ;;
        "a54 pixel18-panther") echo pixel18 ;;
        "a17-5g pixelos17-onyx") echo pixelos ;;
        "m17-5g pixelos17-onyx") echo pixelos ;;
        "a17-5g evox17-garnet") echo evox ;;
        "m17-5g evox17-garnet") echo evox ;;
        "a17-5g pixel18-panther") echo pixel18 ;;
        "m17-5g pixel18-panther") echo pixel18 ;;
        "a15 pixelos17-onyx") echo pixelos ;;
        "a15 evox17-garnet") echo evox ;;
        "a15 pixel18-panther") echo pixel18 ;;
        "a34 pixelos17-onyx") echo pixelos ;;
        "a34 evox17-garnet") echo evox ;;
        "a34 pixel18-panther") echo pixel18 ;;
        "a55 pixelos17-onyx") echo pixelos ;;
        "a55 evox17-garnet") echo evox ;;
        "a55 pixel18-panther") echo pixel18 ;;
        "a37 pixelos17-onyx") echo pixelos ;;
        "a37 evox17-garnet") echo evox ;;
        "a37 pixel18-panther") echo pixel18 ;;
        "s25-fe pixelos17-onyx") echo pixelos ;;
        "s25-fe evox17-garnet") echo evox ;;
        "s25-fe pixel18-panther") echo pixel18 ;;
        "s-plus-9945 pixelos17-onyx") echo pixelos ;;
        "s-plus-9945 evox17-garnet") echo evox ;;
        "s-plus-9945 pixel18-panther") echo pixel18 ;;
        "s-ultra-8550-jp pixelos17-onyx") echo pixelos ;;
        "s-ultra-8550-jp evox17-garnet") echo evox ;;
        "s-ultra-8550-jp pixel18-panther") echo pixel18 ;;
        "s-8550-jp pixelos17-onyx") echo pixelos ;;
        "s-8550-dcm pixelos17-onyx") echo pixelos ;;
        "s-8550-jp evox17-garnet") echo evox ;;
        "s-8550-dcm evox17-garnet") echo evox ;;
        "s-8550-jp pixel18-panther") echo pixel18 ;;
        "s-8550-dcm pixel18-panther") echo pixel18 ;;
        "m35 pixelos17-onyx") echo pixelos ;;
        "m35 evox17-garnet") echo evox ;;
        "m35 pixel18-panther") echo pixel18 ;;
        "m36 pixelos17-onyx") echo pixelos ;;
        "m36 evox17-garnet") echo evox ;;
        "m36 pixel18-panther") echo pixel18 ;;
        "s-plus-8650 pixelos17-onyx") echo pixelos ;;
        "s-plus-8650 evox17-garnet") echo evox ;;
        "s-plus-8650 pixel18-panther") echo pixel18 ;;
        "s26-fe pixelos17-onyx") echo pixelos ;;
        "s26-fe evox17-garnet") echo evox ;;
        "s26-fe pixel18-panther") echo pixel18 ;;
        "a27 oneui95-s948b") echo oneui95 ;;
        "a27 hyperos-lhasa") echo hyper-f8u ;;
        "a27 hyperos-hongkong") echo hyper-hk ;;
        "a27 nothingos5-asteroids") echo nothing-a ;;
        "s-ultra-8850 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-ultra-8850 pixel11pro-kodiak") echo pixel-sultra ;;
        "s-ultra-8750 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-ultra-8750 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8750 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8750-jp coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8750 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8750-jp pixel9proxl-komodo") echo pixel9-sultra ;;
        "f7 coloros17-findn6") echo n6-f8u ;;
        "s-plus-8750 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-8750 pixel9proxl-komodo") echo pixel9-sultra ;;
        "f8 coloros17-findn6") echo n6-global-f8 ;;
        "f8 pixel11fold-yogi") echo pixel-f8 ;;
        "s-8850 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8850 pixel11pro-kodiak") echo pixel-sultra ;;
        "s-8850-jp coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8850-jp pixel11pro-kodiak") echo pixel-sultra ;;
        "s-ultra-8650 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-ultra-8650 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8550 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8550 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-plus-8550 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-8550 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-plus-8850 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-8850 pixel11pro-kodiak") echo pixel-sultra ;;
        "s-plus-9965 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-9965 pixel11pro-kodiak") echo pixel-sultra ;;
        "s-9965 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-9965 pixel11pro-kodiak") echo pixel-sultra ;;
        "flip7 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip7 pixel9proxl-komodo") echo pixel9-sultra ;;
        "a56 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a56 nothingos5-asteroids") echo nothing-a ;;
        "a57 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a57 nothingos5-asteroids") echo nothing-a ;;
        "a56 pixel9proxl-komodo") echo pixel9-sultra ;;
        "a57 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-ultra-8550 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip6 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-9945 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8650 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-8650 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8650 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-plus-8650 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8650 infinityx41-findx9u") echo infinityx ;;
        "s-plus-8650 infinityx41-findx9u") echo infinityx ;;
        "s-8650 lineage24-infiniti") echo lineage ;;
        "s-8650 oneui95-s948b") echo oneui95 ;;
        "s-plus-8650 lineage24-infiniti") echo lineage ;;
        "s-plus-8650 oneui95-s948b") echo oneui95 ;;
        "s-8650 hyperos-lhasa") echo hyper-f8u ;;
        "s-8650 hyperos-hongkong") echo hyper-hk ;;
        "s-plus-8650 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-8650 hyperos-hongkong") echo hyper-hk ;;
        "s-8650 nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-8650 nothingos5-metroid") echo nothing-f8u ;;
        "s-ultra-8550 pixel9proxl-komodo") echo pixel9-sultra ;;
        "flip6 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-9945 pixel9proxl-komodo") echo pixel9-sultra ;;
        "flip5 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip5 pixel9proxl-komodo") echo pixel9-sultra ;;
        "f8u infinityx41-findx9u") echo infinityx ;;
        "f8u lineage24-infiniti") echo lineage ;;
        "f8u oneui95-s948b") echo oneui95-f8 ;;
        "f8 infinityx41-findx9u") echo infinityx ;;
        "f8 lineage24-infiniti") echo lineage ;;
        "f8 oneui95-s948b") echo oneui95-f8 ;;
        "f8 hyperos-lhasa") echo hyper-f8u ;;
        "f8 hyperos-hongkong") echo hyper-hk ;;
        "f7 infinityx41-findx9u") echo infinityx ;;
        "f7 lineage24-infiniti") echo lineage ;;
        "f7 oneui95-s948b") echo oneui95 ;;
        "f7 hyperos-lhasa") echo hyper-f8u ;;
        "f7 hyperos-hongkong") echo hyper-hk ;;
        "f5 hyperos-lhasa") echo hyper-f8u ;;
        "f5 hyperos-hongkong") echo hyper-hk ;;
        "s-ultra-8850 infinityx41-findx9u") echo infinityx ;;
        "s-ultra-8850 lineage24-infiniti") echo lineage ;;
        "s-ultra-8850 oneui95-s948b") echo oneui95 ;;
        "s-ultra-8850 hyperos-lhasa") echo hyper-f8u ;;
        "s-ultra-8850 hyperos-hongkong") echo hyper-hk ;;
        "s-plus-8850 infinityx41-findx9u") echo infinityx ;;
        "s-plus-8850 lineage24-infiniti") echo lineage ;;
        "s-plus-8850 oneui95-s948b") echo oneui95 ;;
        "s-plus-8850 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-8850 hyperos-hongkong") echo hyper-hk ;;
        "s-8850 infinityx41-findx9u") echo infinityx ;;
        "s-8850 lineage24-infiniti") echo lineage ;;
        "s-8850 oneui95-s948b") echo oneui95 ;;
        "s-8850 hyperos-lhasa") echo hyper-f8u ;;
        "s-8850 hyperos-hongkong") echo hyper-hk ;;
        "s-8850-jp infinityx41-findx9u") echo infinityx ;;
        "s-8850-jp lineage24-infiniti") echo lineage ;;
        "s-8850-jp oneui95-s948b") echo oneui95 ;;
        "s-8850-jp hyperos-lhasa") echo hyper-f8u ;;
        "s-8850-jp hyperos-hongkong") echo hyper-hk ;;
        "s-plus-9965 infinityx41-findx9u") echo infinityx ;;
        "s-plus-9965 lineage24-infiniti") echo lineage ;;
        "s-plus-9965 oneui95-s948b") echo oneui95 ;;
        "s-plus-9965 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-9965 hyperos-hongkong") echo hyper-hk ;;
        "s-9965 infinityx41-findx9u") echo infinityx ;;
        "s-9965 lineage24-infiniti") echo lineage ;;
        "s-9965 oneui95-s948b") echo oneui95 ;;
        "s-9965 hyperos-lhasa") echo hyper-f8u ;;
        "s-9965 hyperos-hongkong") echo hyper-hk ;;
        "s-ultra-8750 infinityx41-findx9u") echo infinityx ;;
        "s-ultra-8750 lineage24-infiniti") echo lineage ;;
        "s-ultra-8750 oneui95-s948b") echo oneui95 ;;
        "s-ultra-8750 hyperos-lhasa") echo hyper-f8u ;;
        "s-ultra-8750 hyperos-hongkong") echo hyper-hk ;;
        "s-plus-8750 infinityx41-findx9u") echo infinityx ;;
        "s-plus-8750 lineage24-infiniti") echo lineage ;;
        "s-plus-8750 oneui95-s948b") echo oneui95 ;;
        "s-plus-8750 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-8750 hyperos-hongkong") echo hyper-hk ;;
        "s-8750 infinityx41-findx9u") echo infinityx ;;
        "s-8750-jp infinityx41-findx9u") echo infinityx ;;
        "s-8750 lineage24-infiniti") echo lineage ;;
        "s-8750-jp lineage24-infiniti") echo lineage ;;
        "s-8750 oneui95-s948b") echo oneui95 ;;
        "s-8750-jp oneui95-s948b") echo oneui95 ;;
        "s-8750 hyperos-lhasa") echo hyper-f8u ;;
        "s-8750-jp hyperos-lhasa") echo hyper-f8u ;;
        "s-8750 hyperos-hongkong") echo hyper-hk ;;
        "s-8750-jp hyperos-hongkong") echo hyper-hk ;;
        "s-ultra-8650 infinityx41-findx9u") echo infinityx ;;
        "s-ultra-8650 lineage24-infiniti") echo lineage ;;
        "s-ultra-8650 oneui95-s948b") echo oneui95 ;;
        "s-ultra-8650 hyperos-lhasa") echo hyper-f8u ;;
        "s-ultra-8650 hyperos-hongkong") echo hyper-hk ;;
        "s-8550 infinityx41-findx9u") echo infinityx ;;
        "s-8550 lineage24-infiniti") echo lineage ;;
        "s-8550 oneui95-s948b") echo oneui95 ;;
        "s-8550 hyperos-lhasa") echo hyper-f8u ;;
        "s-8550 hyperos-hongkong") echo hyper-hk ;;
        "s-plus-8550 infinityx41-findx9u") echo infinityx ;;
        "s-plus-8550 lineage24-infiniti") echo lineage ;;
        "s-plus-8550 oneui95-s948b") echo oneui95 ;;
        "s-plus-8550 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-8550 hyperos-hongkong") echo hyper-hk ;;
        "flip7 infinityx41-findx9u") echo infinityx ;;
        "flip7 lineage24-infiniti") echo lineage ;;
        "flip7 oneui95-s948b") echo oneui95 ;;
        "flip7 hyperos-lhasa") echo hyper-f8u ;;
        "flip7 hyperos-hongkong") echo hyper-hk ;;
        "flip7 helloui17-wukong") echo helloui17 ;;
        "a56 infinityx41-findx9u") echo infinityx ;;
        "a56 lineage24-infiniti") echo lineage ;;
        "a56 oneui95-s948b") echo oneui95 ;;
        "a57 infinityx41-findx9u") echo infinityx ;;
        "a57 lineage24-infiniti") echo lineage ;;
        "a57 oneui95-s948b") echo oneui95 ;;
        "a56 hyperos-lhasa") echo hyper-f8u ;;
        "a56 hyperos-hongkong") echo hyper-hk ;;
        # 0.5.79 test 8 (owner 12-18): OriginOS on the A56 (test 7 offered it without this row).
        "a56 originos7-pd2609ma") echo originos ;;
        "a56 helloui17-wukong") echo helloui17 ;;
        "a57 hyperos-lhasa") echo hyper-f8u ;;
        "a57 hyperos-hongkong") echo hyper-hk ;;
        "a57 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8550 infinityx41-findx9u") echo infinityx ;;
        "s-ultra-8550 lineage24-infiniti") echo lineage ;;
        "s-ultra-8550 oneui95-s948b") echo oneui95 ;;
        "flip6 infinityx41-findx9u") echo infinityx ;;
        "flip6 lineage24-infiniti") echo lineage ;;
        "flip6 oneui95-s948b") echo oneui95 ;;
        "flip6 helloui17-wukong") echo helloui17 ;;
        "s-9945 infinityx41-findx9u") echo infinityx ;;
        "s-9945 lineage24-infiniti") echo lineage ;;
        "s-9945 oneui95-s948b") echo oneui95 ;;
        "s-ultra-8550 hyperos-lhasa") echo hyper-f8u ;;
        "s-ultra-8550 hyperos-hongkong") echo hyper-hk ;;
        "s-9945 hyperos-lhasa") echo hyper-f8u ;;
        "s-9945 hyperos-hongkong") echo hyper-hk ;;
        "flip5 infinityx41-findx9u") echo infinityx ;;
        "flip5 lineage24-infiniti") echo lineage ;;
        "flip5 oneui95-s948b") echo oneui95 ;;
        "flip5 hyperos-lhasa") echo hyper-f8u ;;
        "flip5 hyperos-hongkong") echo hyper-hk ;;
        "flip5 originos7-pd2609ma") echo originos ;;
        "f6 coloros17-findn6") echo n6-f8u ;;
        "f6 infinityx41-findx9u") echo infinityx ;;
        "f6 lineage24-infiniti") echo lineage ;;
        "f6 oneui95-s948b") echo oneui95 ;;
        "f6 helloui17-wukong") echo helloui17 ;;
        "f5 coloros17-findn6") echo n6-f8u ;;
        "f5 infinityx41-findx9u") echo infinityx ;;
        "f5 lineage24-infiniti") echo lineage ;;
        "f5 originos7-pd2609ma") echo originos ;;
        "f5 oneui95-s948b") echo oneui95 ;;
        "f5 helloui17-wukong") echo helloui17 ;;
        "a07 infinityx41-findx9u") echo infinityx ;;
        "a07 lineage24-infiniti") echo lineage ;;
        "a07 oneui95-s948b") echo oneui95 ;;
        "a07 nothingos5-asteroids") echo nothing-a ;;
        "s-edge-8750 nothingos5-metroid") echo nothing-f8u ;;
        "s-edge-8750 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-edge-8750 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-edge-8750 infinityx41-findx9u") echo infinityx ;;
        "s-edge-8750 lineage24-infiniti") echo lineage ;;
        "s-edge-8750 oneui95-s948b") echo oneui95 ;;
        "s-edge-8750 hyperos-lhasa") echo hyper-f8u ;;
        "s-edge-8750 hyperos-hongkong") echo hyper-hk ;;
        "s-fe-9945 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-fe-9945 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-fe-9945 infinityx41-findx9u") echo infinityx ;;
        "s-fe-9945 lineage24-infiniti") echo lineage ;;
        "s-fe-9945 oneui95-s948b") echo oneui95 ;;
        "s-fe-9945 hyperos-lhasa") echo hyper-f8u ;;
        "s-fe-9945 hyperos-hongkong") echo hyper-hk ;;
        "s-fe-9945 helloui17-wukong") echo helloui17 ;;
        "a26 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a26 infinityx41-findx9u") echo infinityx ;;
        "a26 lineage24-infiniti") echo lineage ;;
        "a26 oneui95-s948b") echo oneui95 ;;
        "a26 nothingos5-asteroids") echo nothing-a ;;
        "a35 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a35 infinityx41-findx9u") echo infinityx ;;
        "a35 lineage24-infiniti") echo lineage ;;
        "a35 oneui95-s948b") echo oneui95 ;;
        "a35 nothingos5-asteroids") echo nothing-a ;;
        "a54 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a54 infinityx41-findx9u") echo infinityx ;;
        "a54 lineage24-infiniti") echo lineage ;;
        "a54 oneui95-s948b") echo oneui95 ;;
        "a54 nothingos5-asteroids") echo nothing-a ;;
        "a16-4g infinityx41-findx9u") echo infinityx ;;
        "a16-4g lineage24-infiniti") echo lineage ;;
        "a16-4g oneui95-s948b") echo oneui95 ;;
        "a16-4g nothingos5-asteroids") echo nothing-a ;;
        "a16-s166 infinityx41-findx9u") echo infinityx ;;
        "a16-s166 lineage24-infiniti") echo lineage ;;
        "a16-s166 oneui95-s948b") echo oneui95 ;;
        "a16-s166 nothingos5-asteroids") echo nothing-a ;;
        "a17 infinityx41-findx9u") echo infinityx ;;
        "a17 lineage24-infiniti") echo lineage ;;
        "a17 oneui95-s948b") echo oneui95 ;;
        "a17 nothingos5-asteroids") echo nothing-a ;;
        "a16 infinityx41-findx9u") echo infinityx ;;
        "a16 lineage24-infiniti") echo lineage ;;
        "a16 oneui95-s948b") echo oneui95 ;;
        "a16 nothingos5-asteroids") echo nothing-a ;;
        "a17-5g infinityx41-findx9u") echo infinityx ;;
        "m17-5g infinityx41-findx9u") echo infinityx ;;
        "a17-5g lineage24-infiniti") echo lineage ;;
        "m17-5g lineage24-infiniti") echo lineage ;;
        "a17-5g oneui95-s948b") echo oneui95 ;;
        "m17-5g oneui95-s948b") echo oneui95 ;;
        "a17-5g nothingos5-asteroids") echo nothing-a ;;
        "m17-5g nothingos5-asteroids") echo nothing-a ;;
        "a34 infinityx41-findx9u") echo infinityx ;;
        "a34 lineage24-infiniti") echo lineage ;;
        "a34 oneui95-s948b") echo oneui95 ;;
        "a34 nothingos5-asteroids") echo nothing-a ;;
        "a15 infinityx41-findx9u") echo infinityx ;;
        "a15 lineage24-infiniti") echo lineage ;;
        "a15 oneui95-s948b") echo oneui95 ;;
        "a15 nothingos5-asteroids") echo nothing-a ;;
        "a07 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "f8u originos7-pd2609ma") echo originos ;;
        "f8u helloui17-wukong") echo helloui17 ;;
        "f8 originos7-pd2609ma") echo originos ;;
        "f8 helloui17-wukong") echo helloui17 ;;
        "f7 originos7-pd2609ma") echo originos ;;
        "f7 helloui17-wukong") echo helloui17 ;;
        "s-8850 originos7-pd2609ma") echo originos ;;
        "s-8850 helloui17-wukong") echo helloui17 ;;
        "s-8850-jp originos7-pd2609ma") echo originos ;;
        "s-8850-jp helloui17-wukong") echo helloui17 ;;
        "s-plus-8850 originos7-pd2609ma") echo originos ;;
        "s-plus-8850 helloui17-wukong") echo helloui17 ;;
        "s-plus-9965 originos7-pd2609ma") echo originos ;;
        "s-plus-9965 helloui17-wukong") echo helloui17 ;;
        "s-9965 originos7-pd2609ma") echo originos ;;
        "s-9965 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8850 originos7-pd2609ma") echo originos ;;
        "s-ultra-8850 helloui17-wukong") echo helloui17 ;;
        "s-8750 originos7-pd2609ma") echo originos ;;
        "s-8750 helloui17-wukong") echo helloui17 ;;
        "s-8750-jp originos7-pd2609ma") echo originos ;;
        "s-8750-jp helloui17-wukong") echo helloui17 ;;
        "s-plus-8750 originos7-pd2609ma") echo originos ;;
        "s-plus-8750 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8750 originos7-pd2609ma") echo originos ;;
        "s-ultra-8750 helloui17-wukong") echo helloui17 ;;
        "s-edge-8750 originos7-pd2609ma") echo originos ;;
        "s-edge-8750 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8650 originos7-pd2609ma") echo originos ;;
        "s-ultra-8650 helloui17-wukong") echo helloui17 ;;
        "s-8650 originos7-pd2609ma") echo originos ;;
        "s-8650 helloui17-wukong") echo helloui17 ;;
        "s-plus-8650 originos7-pd2609ma") echo originos ;;
        "s-plus-8650 helloui17-wukong") echo helloui17 ;;
        "s-8550 originos7-pd2609ma") echo originos ;;
        "s-plus-8550 originos7-pd2609ma") echo originos ;;
        "s-ultra-8550 originos7-pd2609ma") echo originos ;;
        # 0.4.91: OxygenOS 16 for the S23s still on One UI 8.0/8.5 (the owner, 2026-11-11), untested there.
        "f4 oxygenos16-cph2745") echo oxygen16 ;;
        # 0.5.41: Galaxy Tabs, OxygenOS 17 for tablets only (testing).
        "gta9 oxygenos17-opd2514") echo oxygen17pad ;;
        "gta9wifi oxygenos17-opd2514") echo oxygen17pad ;;
        "gta11wifi oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s9 oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s10-fe oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s10-fe-wifi oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s10-fe-plus-wifi oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s12-ultra oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s9-fe-plus oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s10-lite oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s10-lite-5g oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s9-fe oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s9-fe-5g oxygenos17-opd2514") echo oxygen17pad ;;
        # Galaxy Tab S9 FE (pull request #371): One UI 9.5 besides OxygenOS 17 Pad (owner, 2026-11-25).
        "tab-s9-fe oneui95-s948b") echo oneui95 ;;
        "tab-s9-fe-5g oneui95-s948b") echo oneui95 ;;
        "tab-s9-ultra oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s11 oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s11-ultra oxygenos17-opd2514") echo oxygen17pad ;;
        "tab-s11-ultra-5g oxygenos17-opd2514") echo oxygen17pad ;;
        "gta9 oneui95-s948b") echo oneui95 ;;
        "gta9wifi oneui95-s948b") echo oneui95 ;;
        "gta11wifi oneui95-s948b") echo oneui95 ;;
        "tab-s9 oneui95-s948b") echo oneui95 ;;
        "tab-s10-fe oneui95-s948b") echo oneui95 ;;
        "tab-s10-fe-wifi oneui95-s948b") echo oneui95 ;;
        "tab-s10-fe-plus-wifi oneui95-s948b") echo oneui95 ;;
        "tab-s12-ultra oneui95-s948b") echo oneui95 ;;
        "tab-s9-fe-plus oneui95-s948b") echo oneui95 ;;
        "tab-s10-lite oneui95-s948b") echo oneui95 ;;
        "tab-s10-lite-5g oneui95-s948b") echo oneui95 ;;
        "tab-s9-ultra oneui95-s948b") echo oneui95 ;;
        "tab-s11 oneui95-s948b") echo oneui95 ;;
        "tab-s11-ultra oneui95-s948b") echo oneui95 ;;
        "tab-s11-ultra-5g oneui95-s948b") echo oneui95 ;;
        "s-8550 oxygenos16-cph2745") echo oxygen16 ;;
        "s-plus-8550 oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-8550 oxygenos16-cph2745") echo oxygen16 ;;
        "flip5 oxygenos16-cph2745") echo oxygen16 ;;
        "a06 oxygenos16-cph2745") echo oxygen16 ;;
        "a07-5g oxygenos16-cph2745") echo oxygen16 ;;
        "a15 oxygenos16-cph2745") echo oxygen16 ;;
        "a24 oxygenos16-cph2745") echo oxygen16 ;;
        "a25 oxygenos16-cph2745") echo oxygen16 ;;
        "a33 oxygenos16-cph2745") echo oxygen16 ;;
        "m33-5g oxygenos16-cph2745") echo oxygen16 ;;
        "a34 oxygenos16-cph2745") echo oxygen16 ;;
        "a53 oxygenos16-cph2745") echo oxygen16 ;;
        "e55 oxygenos16-cph2745") echo oxygen16 ;;
        "s-fe-9925 oxygenos16-cph2745") echo oxygen16 ;;
        "s-fe-8450 oxygenos16-cph2745") echo oxygen16 ;;
        "s-plus-9925 oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-9925 oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-8450 oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-8450-jp oxygenos16-cph2745") echo oxygen16 ;;
        "s-8450-jp oxygenos16-cph2745") echo oxygen16 ;;
        "s-8450-dcm oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-8450-dcm oxygenos16-cph2745") echo oxygen16 ;;
        "a07 oxygenos16-cph2745") echo oxygen16 ;;
        "a26 oxygenos16-cph2745") echo oxygen16 ;;
        "a35 oxygenos16-cph2745") echo oxygen16 ;;
        "a54 oxygenos16-cph2745") echo oxygen16 ;;
        "a17 oxygenos16-cph2745") echo oxygen16 ;;
        "a16-4g oxygenos16-cph2745") echo oxygen16 ;;
        "a16 oxygenos16-cph2745") echo oxygen16 ;;
        "a16-s166 oxygenos16-cph2745") echo oxygen16 ;;
        "a17-5g oxygenos16-cph2745") echo oxygen16 ;;
        "m17-5g oxygenos16-cph2745") echo oxygen16 ;;
        "a17 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a16-4g coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a16 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a16-s166 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a17-5g coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "m17-5g coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a34 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a15 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip7-fe coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "flip7-fe pixel9proxl-komodo") echo pixel9-sultra ;;
        "flip7-fe infinityx41-findx9u") echo infinityx ;;
        "flip7-fe lineage24-infiniti") echo lineage ;;
        "flip7-fe oneui95-s948b") echo oneui95 ;;
        "flip7-fe hyperos-lhasa") echo hyper-f8u ;;
        "flip7-fe hyperos-hongkong") echo hyper-hk ;;
        "flip7-fe helloui17-wukong") echo helloui17 ;;
        "a26 hyperos-lhasa") echo hyper-f8u ;;
        "a26 hyperos-hongkong") echo hyper-hk ;;
        "a26 helloui17-wukong") echo helloui17 ;;
        "a35 hyperos-lhasa") echo hyper-f8u ;;
        "a35 hyperos-hongkong") echo hyper-hk ;;
        "a35 helloui17-wukong") echo helloui17 ;;
        "a54 hyperos-lhasa") echo hyper-f8u ;;
        "a54 hyperos-hongkong") echo hyper-hk ;;
        "a54 helloui17-wukong") echo helloui17 ;;
        "a07 hyperos-lhasa") echo hyper-f8u ;;
        "a07 hyperos-hongkong") echo hyper-hk ;;
        "a07 helloui17-wukong") echo helloui17 ;;
        "a17 hyperos-lhasa") echo hyper-f8u ;;
        "a17 hyperos-hongkong") echo hyper-hk ;;
        "a17 helloui17-wukong") echo helloui17 ;;
        "a16-4g hyperos-lhasa") echo hyper-f8u ;;
        "a16-4g hyperos-hongkong") echo hyper-hk ;;
        "a16-4g helloui17-wukong") echo helloui17 ;;
        "a16 hyperos-lhasa") echo hyper-f8u ;;
        "a16 hyperos-hongkong") echo hyper-hk ;;
        "a16 helloui17-wukong") echo helloui17 ;;
        "a16-s166 hyperos-lhasa") echo hyper-f8u ;;
        "a16-s166 hyperos-hongkong") echo hyper-hk ;;
        "a16-s166 helloui17-wukong") echo helloui17 ;;
        "a17-5g hyperos-lhasa") echo hyper-f8u ;;
        "m17-5g hyperos-lhasa") echo hyper-f8u ;;
        "a17-5g hyperos-hongkong") echo hyper-hk ;;
        "a17-5g helloui17-wukong") echo helloui17 ;;
        "m17-5g hyperos-hongkong") echo hyper-hk ;;
        "m17-5g helloui17-wukong") echo helloui17 ;;
        "a34 hyperos-lhasa") echo hyper-f8u ;;
        "a34 hyperos-hongkong") echo hyper-hk ;;
        "a34 helloui17-wukong") echo helloui17 ;;
        "a15 hyperos-lhasa") echo hyper-f8u ;;
        "a15 hyperos-hongkong") echo hyper-hk ;;
        "a15 helloui17-wukong") echo helloui17 ;;
        "a55 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a55 infinityx41-findx9u") echo infinityx ;;
        "a55 lineage24-infiniti") echo lineage ;;
        "a55 oneui95-s948b") echo oneui95 ;;
        "a55 hyperos-lhasa") echo hyper-f8u ;;
        "a55 hyperos-hongkong") echo hyper-hk ;;
        "a55 oxygenos16-cph2745") echo oxygen16 ;;
        "a55 nothingos5-asteroids") echo nothing-a ;;
        "a55 helloui17-wukong") echo helloui17 ;;
        "a37 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "a37 infinityx41-findx9u") echo infinityx ;;
        "a37 lineage24-infiniti") echo lineage ;;
        "a37 oneui95-s948b") echo oneui95 ;;
        "a37 hyperos-lhasa") echo hyper-f8u ;;
        "a37 hyperos-hongkong") echo hyper-hk ;;
        "a37 oxygenos16-cph2745") echo oxygen16 ;;
        "a37 nothingos5-asteroids") echo nothing-a ;;
        "a37 helloui17-wukong") echo helloui17 ;;
        "s25-fe coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s25-fe pixel9proxl-komodo") echo pixel9-sultra ;;
        "s25-fe infinityx41-findx9u") echo infinityx ;;
        "s25-fe lineage24-infiniti") echo lineage ;;
        "s25-fe oneui95-s948b") echo oneui95 ;;
        "s25-fe hyperos-lhasa") echo hyper-f8u ;;
        "s25-fe hyperos-hongkong") echo hyper-hk ;;
        "s25-fe helloui17-wukong") echo helloui17 ;;
        "s26-fe coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s26-fe pixel9proxl-komodo") echo pixel9-sultra ;;
        "s26-fe infinityx41-findx9u") echo infinityx ;;
        "s26-fe lineage24-infiniti") echo lineage ;;
        "s26-fe oneui95-s948b") echo oneui95 ;;
        "s26-fe hyperos-lhasa") echo hyper-f8u ;;
        "s26-fe hyperos-hongkong") echo hyper-hk ;;
        "s26-fe helloui17-wukong") echo helloui17 ;;
        "s-8450 oxygenos16-cph2745") echo oxygen16 ;;
        "s-plus-8450 oxygenos16-cph2745") echo oxygen16 ;;
        "m55s oxygenos16-cph2745") echo oxygen16 ;;
        "s-9945 nothingos5-metroid") echo nothing-f8u ;;
        "s-9945 originos7-pd2609ma") echo originos ;;
        "s-9945 helloui17-wukong") echo helloui17 ;;
        "s-plus-9945 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-plus-9945 pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-plus-9945 infinityx41-findx9u") echo infinityx ;;
        "s-plus-9945 lineage24-infiniti") echo lineage ;;
        "s-plus-9945 oneui95-s948b") echo oneui95 ;;
        "s-plus-9945 hyperos-lhasa") echo hyper-f8u ;;
        "s-plus-9945 hyperos-hongkong") echo hyper-hk ;;
        "s-plus-9945 nothingos5-metroid") echo nothing-f8u ;;
        # 0.5.19: Nothing OS on the S23, S23+ and S23 Ultra (owner, untested).
        "s-8550 nothingos5-metroid") echo nothing-f8u ;;
        "s-8550 helloui17-wukong") echo helloui17 ;;
        "s-plus-8550 nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-8550 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8550 nothingos5-metroid") echo nothing-f8u ;;
        "s-ultra-8550 helloui17-wukong") echo helloui17 ;;
        "flip5 nothingos5-metroid") echo nothing-f8u ;;
        "flip5 helloui17-wukong") echo helloui17 ;;
        "s-ultra-8550-jp nothingos5-metroid") echo nothing-f8u ;;
        "s-8550-jp nothingos5-metroid") echo nothing-f8u ;;
        "s-8550-dcm nothingos5-metroid") echo nothing-f8u ;;
        "s-plus-9945 originos7-pd2609ma") echo originos ;;
        "s-plus-9945 helloui17-wukong") echo helloui17 ;;
        # 0.4.92: the au Galaxy S23 Ultra (SCG20): the S23 Ultra's rows, untested.
        "s-ultra-8550-jp coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-ultra-8550-jp pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-ultra-8550-jp infinityx41-findx9u") echo infinityx ;;
        "s-ultra-8550-jp lineage24-infiniti") echo lineage ;;
        "s-ultra-8550-jp oneui95-s948b") echo oneui95 ;;
        "s-ultra-8550-jp hyperos-lhasa") echo hyper-f8u ;;
        "s-ultra-8550-jp hyperos-hongkong") echo hyper-hk ;;
        "s-ultra-8550-jp oxygenos16-cph2745") echo oxygen16 ;;
        "s-ultra-8550-jp originos7-pd2609ma") echo originos ;;
        "s-ultra-8550-jp helloui17-wukong") echo helloui17 ;;
        "s-9925 oxygenos16-cph2745") echo oxygen16 ;;
        "a16-mtk oxygenos16-cph2745") echo oxygen16 ;;
        # 0.4.93: the au Galaxy S23 (SCG19): the S23's rows, untested.
        "s-8550-jp coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8550-dcm coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "s-8550-jp pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8550-dcm pixel9proxl-komodo") echo pixel9-sultra ;;
        "s-8550-jp infinityx41-findx9u") echo infinityx ;;
        "s-8550-dcm infinityx41-findx9u") echo infinityx ;;
        "s-8550-jp lineage24-infiniti") echo lineage ;;
        "s-8550-dcm lineage24-infiniti") echo lineage ;;
        "s-8550-jp oneui95-s948b") echo oneui95 ;;
        "s-8550-dcm oneui95-s948b") echo oneui95 ;;
        "s-8550-jp hyperos-lhasa") echo hyper-f8u ;;
        "s-8550-dcm hyperos-lhasa") echo hyper-f8u ;;
        "s-8550-jp hyperos-hongkong") echo hyper-hk ;;
        "s-8550-dcm hyperos-hongkong") echo hyper-hk ;;
        "s-8550-jp oxygenos16-cph2745") echo oxygen16 ;;
        "s-8550-dcm oxygenos16-cph2745") echo oxygen16 ;;
        "s-8550-jp originos7-pd2609ma") echo originos ;;
        "s-8550-jp helloui17-wukong") echo helloui17 ;;
        "s-8550-dcm originos7-pd2609ma") echo originos ;;
        "s-8550-dcm helloui17-wukong") echo helloui17 ;;
        # 0.4.95: the Galaxy M35 5G (the A35's rows) and the Galaxy A15 5G with MediaTek (OxygenOS 16 only), untested.
        "m35 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "m35 infinityx41-findx9u") echo infinityx ;;
        "m35 lineage24-infiniti") echo lineage ;;
        "m35 oneui95-s948b") echo oneui95 ;;
        "m35 oxygenos16-cph2745") echo oxygen16 ;;
        "m35 hyperos-lhasa") echo hyper-f8u ;;
        "m35 hyperos-hongkong") echo hyper-hk ;;
        "m35 nothingos5-asteroids") echo nothing-a ;;
        "m35 helloui17-wukong") echo helloui17 ;;
        # 0.5.35 (PR #327): the Galaxy M36 5G, the M35's rows, untested.
        "m36 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "m36 infinityx41-findx9u") echo infinityx ;;
        "m36 lineage24-infiniti") echo lineage ;;
        "m36 oneui95-s948b") echo oneui95 ;;
        "m36 oxygenos16-cph2745") echo oxygen16 ;;
        "m36 hyperos-lhasa") echo hyper-f8u ;;
        "m36 hyperos-hongkong") echo hyper-hk ;;
        "m36 nothingos5-asteroids") echo nothing-a ;;
        "m36 helloui17-wukong") echo helloui17 ;;
        # 0.5.77 (PR #531): the Galaxy M47 5G (SM-M476, m47xq, SM6475), the A27's rows (the A36's but OriginOS), untested.
        "m47 coloros17-findx9u-in-1105") echo x9u-in-1105-sultra ;;
        "m47 infinityx41-findx9u") echo infinityx ;;
        "m47 lineage24-infiniti") echo lineage ;;
        "m47 pixelos17-onyx") echo pixelos ;;
        "m47 evox17-garnet") echo evox ;;
        "m47 android18-gsi") echo android18 ;;
        "m47 helloui17-wukong") echo helloui17 ;;
        "m47 pixel18-panther") echo pixel18 ;;
        "m47 oneui95-s948b") echo oneui95 ;;
        "m47 hyperos-lhasa") echo hyper-f8u ;;
        "m47 hyperos-hongkong") echo hyper-hk ;;
        "m47 nothingos5-asteroids") echo nothing-a ;;
        "a15-5g oxygenos16-cph2745") echo oxygen16 ;;
        *) a17_on_a16_set "$1" "$2" ;;
    esac
}

# Tester builds (ONEOS_A17_ON_A16=1): One UI 9.5 with its One UI 8 set (oneui95-a16) on the phones whose rows above do not offer it
# (the ones held on One UI 8.0/8.5: OxygenOS 16 only), and in place of the plain oneui95 set on the phones whose rows do
# (oneui8test5: the A35 34c9856c on One UI 8 got the plain set; profile_set asks this list first), as
# Profiles.withOneUi95OnA16 offers it. A list, not rows of the table, so the table stays exactly what a normal build's
# app offers (StageAuditTest checks both).
A17_ON_A16_PROFILES="gta9 gta9wifi a06 a07-5g a24 a25 a33 m33-5g a53 e55 s-fe-9925 s-fe-8450 s-plus-9925 s-ultra-9925 s-ultra-8450 s-ultra-8450-jp s-8450 m55s s-9925 a16-mtk a15-5g flip8 a36 a27 s-8650 s-plus-8650 f7 s-ultra-8850 s-plus-8850 s-8850 s-8850-jp s-plus-9965 s-9965 s-ultra-8750 s-plus-8750 s-8750 s-8750-jp s-ultra-8650 s-8550 s-plus-8550 flip7 a56 a57 s-ultra-8550 flip6 s-9945 flip5 f6 f5 f4 a07 s-edge-8750 s-fe-9945 a26 a35 a54 a16-4g a16-s166 a17 a16 a17-5g m17-5g a34 a15 flip7-fe a55 a37 s25-fe s26-fe s-plus-9945 s-ultra-8550-jp s-8550-jp s-8550-dcm m35 m36 m47 s-plus-8450 tab-s9-fe tab-s9-fe-5g tab-s9 tab-s9-ultra tab-s9-fe-plus tab-s10-fe tab-s10-fe-wifi tab-s10-fe-plus-wifi tab-s11 tab-s11-ultra tab-s11-ultra-5g tab-s12-ultra s-8450-jp s-8450-dcm s-ultra-8450-dcm tab-s10-lite tab-s10-lite-5g gta11wifi"
# The S22s held on One UI 8 and the A24: Nothing OS 5 and the Evolution X testing APK (Profiles.S22_A16_PROFILES).
S22_A16_PROFILES="s-9925 s-8450 s-plus-9925 s-plus-8450 s-ultra-9925 s-ultra-8450 s-ultra-8450-jp s-8450-jp s-8450-dcm s-ultra-8450-dcm a24"
# ColorOS 17 (Find X9 Ultra IN) and Pixel 18 with their One UI 8 sets on the phones held on One UI 8.0/8.5 (0.5.51 the S22s,
# 0.5.64 the S23 FE, A06, A07 5G, A25, A33, A53 and E55 too), as Profiles.withColorOsOnA16 and Profiles.withPixel18OnA16.
COLOROS_A16_PROFILES="s-9925 s-8450 s-plus-9925 s-plus-8450 s-ultra-9925 s-ultra-8450 s-ultra-8450-jp s-8450-jp s-8450-dcm s-ultra-8450-dcm a24 s-fe-9925 s-fe-8450 a06 a07-5g a25 a33 m33-5g a53 e55 m55s gta9 gta9wifi"
# HyperOS 4 Global with its One UI 8 set (Profiles.HYPEROS_A16_PROFILES): the S22s and the A24, and from 0.5.75 the S23 FE.
HYPEROS_A16_PROFILES="$S22_A16_PROFILES s-fe-9925 s-fe-8450"
# 0.5.69: the same phones without the Tab A9s, for the AOSP-family systems' One UI 8 sets (Profiles.AOSP_A16_PROFILES).
AOSP_A16_PROFILES="s-9925 s-8450 s-plus-9925 s-plus-8450 s-ultra-9925 s-ultra-8450 s-ultra-8450-jp s-8450-jp s-8450-dcm s-ultra-8450-dcm a24 s-fe-9925 s-fe-8450 a06 a07-5g a25 a33 m33-5g a53 e55 m55s"
a17_on_a16_set() { # <profile> <image>
    # PR #482 explicitly pairs Pixel 18 with the One UI 8 set on both Tab A9 profiles; keep this target-scoped rather than enabling all tester pairs.
    if [ "$2" = pixel18-panther ] && { [ "$1" = gta9 ] || [ "$1" = gta9wifi ]; }; then
        echo pixel18-a16; return 0
    fi
    if [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = coloros17-findx9u-in-1105 ] && in_list "$1" "$COLOROS_A16_PROFILES"; then
        echo x9u-in-1105-a16; return 0
    fi
    # The AOSP-family systems with their One UI 8 sets (Experimental.AOSP_A16_SETS): Evolution X (0.5.57 testing APK on the
    # S22s), and from 0.5.69 (owner 12-11) Evolution X, PixelOS, Infinity-X and LineageOS on every phone of
    # AOSP_A16_PROFILES in every build, as Profiles.withAospOnA16.
    if [ "$ONEOS_A17_ON_A16" = 1 ] && in_list "$1" "$AOSP_A16_PROFILES"; then
        case "$2" in
            evox17-garnet) echo evox-a16; return 0 ;;
            pixelos17-onyx) echo pixelos-a16; return 0 ;;
            infinityx41-findx9u) echo infinityx-a16; return 0 ;;
            lineage24-infiniti) echo lineage-a16; return 0 ;;
        esac
    fi
    # Pixel 18 with its One UI 8 set (0.5.62 tester APK on the S22s; 0.5.64 every phone of the list, Profiles.withPixel18OnA16).
    if [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = pixel18-panther ] && in_list "$1" "$COLOROS_A16_PROFILES"; then
        echo pixel18-a16; return 0
    fi
    # 0.5.59 (pull request #416): Nothing OS 5 with its One UI 8 set on the same S22s (Profiles.withNothingOnA16).
    if [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = nothingos5-asteroids ] && in_list "$1" "$S22_A16_PROFILES"; then
        echo nothing-a-a16; return 0
    fi
    # 0.5.73 (owner 12-12: "Lets add hyperos for s22 series next"): HyperOS 4 Global with its One UI 8 set on the same
    # S22s (Profiles.withHyperOsOnA16).
    if [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = hyperos-hongkong ] && in_list "$1" "$HYPEROS_A16_PROFILES"; then
        echo hyper-hk-a16; return 0
    fi
    # 0.5.79 (owner 12-17: "Add originOS to S22 series and S23FE and all"): OriginOS 7 with its One UI 8 set on every
    # One UI 8 bar phone (Profiles.withOriginOsOnA16, AOSP_A16_PROFILES).
    if [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = originos7-pd2609ma ] && in_list "$1" "$AOSP_A16_PROFILES"; then
        echo originos-a16; return 0
    fi
    [ "$ONEOS_A17_ON_A16" = 1 ] && [ "$2" = oneui95-s948b ] && in_list "$1" "$A17_ON_A16_PROFILES" || return 1
    # 0.5.57 (One UI 9.5 beta 2): only on a One UI 8 phone (SDK 36), as Profiles.withOneUi95OnA16 with the app's
    # Experimental.hostSdk. A One UI 9 phone keeps the plain oneui95 set: the One UI 8 set's jars are still beta 1
    # builds (A36 12-03: guest system_server died on them, then root refused the app's plain set). No SDK read
    # (the test root): as before.
    a16_sdk=$(getprop ro.build.version.sdk 2>/dev/null)
    [ -z "$a16_sdk" ] || [ "$a16_sdk" = 36 ] || return 1
    echo oneui95-a16
}

# <image id>: <unpacked bytes> <unpacked SHA-256>, as staged in system.raw.
# Under the fake test root (only) ONEOS_TEST_RAW stands in for a 10 GB image.
image_raw() {
    if [ -n "$T" ] && [ -n "${ONEOS_TEST_RAW:-}" ]; then
        echo "$ONEOS_TEST_RAW"
        return 0
    fi
    case "$1" in
        coloros17-findn6) echo "14829686784 eec6c10581657b17f3164d6f964c749b351c4a7ec07233840da5f6a0ce28a47c" ;;
        coloros17-findx9u-in) echo "14669168640 92c7cd8485dd6ef80d1f5c734ea13a8744510c15b77a18471eb11078df84ddb6" ;;
        coloros17-findx9u-in-1105) echo "14782214144 6c089f2d043d60f34b40dd58ad44f88621163163c1664121753311a115da8d7c" ;;
        pixel11fold-yogi) echo "6559223808 8b303c37916288545b3b4a317c368d89680b5c3ce09873dc764381ddd0e32830" ;;
        pixel11pro-kodiak) echo "6529871872 ac661a520263fa73a2b9996f19763350457b1558863d1dc15326a365ce1784c6" ;;
        hyperos-lhasa) echo "7749939200 269309b8869d4de41c5c852d230b4b7075b8ff733d9244f4fb868ec7109baeac" ;;
        hyperos-hongkong) echo "10482176000 29083fa42c8144637066015d9648f9c927ddf761eefdf78989024e88f13e1721" ;;
        nothingos5-metroid) echo "6067867648 484f0e3a3dd2929f37b3201a57ceaf56aeca98b049a6a1f58558a2139f8a0b7b" ;;
        oneui95-s948b) echo "14266609664 5f7c588d6c5d05be40efc7dc69cb0e3a24a8cfdda7a82794c16a5fc5feddadd2" ;;
        nothingos5-asteroids) echo "5972463616 d21ded7b8b36b9cd8896e8159e7c274ae160f08de0f270eb17c14c63e66f6de6" ;;
        pixel9proxl-komodo) echo "5837496320 2ef2dfe164dc6cac44c574696da474e71a01d9a769eda9c1a265d018c1d45a5c" ;;
        infinityx41-findx9u) echo "6677426176 899ce57a069959b6463263074f35e5aadadeb7bb46f0c0a756d2ba64168545e2" ;;
        lineage24-infiniti) echo "2327068672 f1ce7c1add2dae73c681b29ccb86068864d5f42886bc1c22d249891f3bdf6261" ;;
        pixelos17-onyx) echo "5046312960 7913053cc74036ad5df18d188c4b47411856e4ea1b2b94389ce567f15489cdf3" ;;
        evox17-garnet) echo "6170165248 1e6b04abd7bfcc6b5bc56171cc17f5f98f70db016f96eaa7118060ece3b8845b" ;;
        android18-gsi) echo "4274835456 276649ea4a7af0c2dc8bf540dc5c59eb130592601ae244eda170a5b4fdcbfa22" ;;
        pixel18-panther) echo "6322204672 8c3185baffaba2844286de8d9c8a1aaf5d7da3685b48abfb3a4bc866d68bc0e1" ;;
        helloui17-wukong) echo "17787023360 678135b00a9e708f9e688b1358214d486cad0466dfa094c236669a496e785416" ;;
        oxygenos16-cph2745) echo "12273344512 dafbb026f97692b7d59b8f4ae2f46773e88e0d5bf0e1fee46b3636ff56b06e90" ;;
        oxygenos17-opd2514) echo "11920068608 3fd6ea6021333e942c985067e8d2fdf4ce6f28494cdfb182b07a76b07233c81c" ;;
        originos7-pd2609ma) echo "15998222336 9eab3c6de0938a8f31a96be0bfdc9d2c511198aa40704e0206bd633becfdd8ee" ;;
        *) return 1 ;;
    esac
}

set_files() {
    case "$1" in
        n6-global-f8) echo "$SET_COMMON oplus-framework_patched.jar OneOSWallpapersFoldGrid.apk cellbroadcast_payload.img framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so samcam.tar Fold8SystemUI.apk Fold8AngleRelay.dex KeKeThemeSpace_patched.apk oplus_odm_ai.tar GlobalVerifiedAddons.tar ColorPanoramicSystemUI.apk" ;;
        n6-f8u) echo "$SET_COMMON oplus-framework_patched.jar OneOSWallpapersFoldGrid.apk cellbroadcast_payload.img framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so samcam.tar Fold8SystemUI.apk Fold8AngleRelay.dex KeKeThemeSpace_patched.apk oplus_odm_ai.tar ColorPanoramicSystemUI.apk" ;;
        x9u-in-1105-sultra) echo "$SET_COMMON oplus-framework_patched.jar cellbroadcast_payload.img framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so samcam.tar KeKeThemeSpace_patched.apk oplus_odm_ai.tar ColorPanoramicSystemUI.apk samcam_a.tar OplusGestureUI_patched.apk OplusGestureUI_patched.apk.src_sha256 framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        pixel-f8u) echo "$SET_PIXEL Fold8PixelSystemUI.apk Fold8AngleRelay.dex OneOSPixelUnfold.apk yogi-services_patched.jar libbootanimation_preapex_patched.so OneOSPixelLauncher.apk OneOSFoldCutout.apk" ;;
        pixel-f8) echo "$SET_PIXEL Fold8PixelSystemUI.apk Fold8AngleRelay.dex Fold8PixelUnfold.apk yogi-services_patched.jar libbootanimation_preapex_patched.so OneOSPixelLauncher.apk" ;;
        pixel-sultra) echo "$SET_PIXEL OneOSPixelSystemUI.apk OneOSPixelLauncher.apk framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        hyper-f8u) echo "$SET_HYPEROS framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        hyper-hk) echo "$SET_HYPERHK framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        # 0.5.73: HyperOS 4 Global on One UI 8 (the S22s): without the One UI 9.5 camera, with the image's Android 17
        # modules One UI 8 cannot lend (nfcservices from the LineageOS image, HyperOS has none), its connectivity_native
        # and the One UI 8 / 8.5 camera jars.
        hyper-hk-a16) echo "$SET_HYPERHK conscrypt_payload.img devicelock_payload.img ipsec_payload.img media.swcodec_payload.img media_payload.img neuralnetworks_payload.img nfcservices_payload.img npumanager_payload.img os.statsd_payload.img profiling_payload.img resolv_payload.img scheduling_payload.img telephonycore_payload.img tzdata_payload.img uprobestats_payload.img uwb_payload.img webapp_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar" ;;
        nothing-f8u) echo "$SET_NOTHING framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        nothing-a) echo "$SET_NOTHINGA" ;;
        # Nothing OS 5 on One UI 8 (0.5.59, pull request #416, the S22s): the nothing-a files, the image's Android 17
        # modules One UI 8 cannot lend, its connectivity_native and qti-telephony-utils with ims-ext-common's classes.
        nothing-a-a16) echo "$SET_NOTHINGA conscrypt_payload.img profiling_payload.img os.statsd_payload.img media_payload.img media.swcodec_payload.img resolv_payload.img ipsec_payload.img uwb_payload.img devicelock_payload.img scheduling_payload.img neuralnetworks_payload.img tzdata_payload.img uprobestats_payload.img npumanager_payload.img telephonycore_payload.img webapp_payload.img tethering_connectivity_native_a17.so qti-telephony-utils_patched.jar framework_patched_oneui8.jar framework_patched_oneui85.jar NothingSettings_patched.apk NothingSettings_patched.apk.src_sha256" ;;
        oneui95) echo "$SET_ONEUI framework_patched_oneui95.jar" ;;
        oneui95-f8) echo "$SET_FOLDONEUI" ;;
        oneui95-a16) echo "$SET_ONEUIEIGHT" ;;
        # ColorOS 17 on One UI 8 (0.5.51, the S22s): the X9U IN files without the One UI 9.5 camera, the image's
        # Android 17 modules One UI 8 cannot lend, its connectivity_native, One UI 8 / 8.5 camera jars.
        x9u-in-1105-a16) echo "$SET_COMMON oplus-framework_patched.jar cellbroadcast_payload.img framework_patched.jar telephony-common_patched.jar libcamera_client_patched.so samcam.tar KeKeThemeSpace_patched.apk oplus_odm_ai.tar ColorPanoramicSystemUI.apk samcam_a.tar OplusGestureUI_patched.apk OplusGestureUI_patched.apk.src_sha256 conscrypt_payload.img profiling_payload.img os.statsd_payload.img media_payload.img media.swcodec_payload.img resolv_payload.img ipsec_payload.img uwb_payload.img devicelock_payload.img scheduling_payload.img neuralnetworks_payload.img tzdata_payload.img uprobestats_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar nfcservices_payload.img npumanager_payload.img telephonycore_payload.img webapp_payload.img" ;;
        pixel9-sultra) echo "$SET_PIXEL OneOSPixelSystemUI.apk OneOSPixelLauncher.apk libcameracompatbilityinfo_patched.so" ;;
        infinityx) echo "$SET_INFINITYX framework_patched_oneui95.jar libcamera_client_patched_oneui95.so SystemUI_glyph.apk" ;;
        lineage) echo "$SET_LINEAGE framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        pixelos) echo "$SET_PIXELOS framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        evox) echo "$SET_EVOX framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        android18) echo "$SET_ANDROIDPREVIEW" ;;
        helloui17) echo "$SET_PIXELOS framework_patched_oneui95.jar libcamera_client_patched_oneui95.so surfaceflinger_patched cellbroadcast_payload.img motorola.enterprise_payload.img motorola.motosecure_payload.img SettingsMoto_patched.apk SettingsMoto_patched.apk.src_sha256 SystemUIMoto_patched.apk SystemUIMoto_patched.apk.src_sha256" ;;
        pixel18) echo "$SET_ANDROIDPREVIEW gmssystem_payload.img OneOSPixelSystemUI.apk OneOSPixelLauncher.apk SettingsGoogle_patched.apk SettingsGoogle_patched.apk.src_sha256 framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        pixel18-a16) echo "$SET_ANDROIDPREVIEW gmssystem_payload.img OneOSPixelSystemUI.apk OneOSPixelLauncher.apk SettingsGoogle_patched.apk SettingsGoogle_patched.apk.src_sha256 media_payload.img media.swcodec_payload.img resolv_payload.img ipsec_payload.img uwb_payload.img devicelock_payload.img scheduling_payload.img neuralnetworks_payload.img tzdata_payload.img npumanager_payload.img webapp_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar service-telecom_patched.jar service-telecom_patched.jar.src_sha256" ;;
        # 0.5.57 testing APK: Evolution X on One UI 8 (the S22s): the evox files without the One UI 9.5 camera, the image's
        # Android 17 modules One UI 8 cannot lend, its connectivity_native, One UI 8 / 8.5 camera jars.
        evox-a16) echo "$SET_EVOX os.statsd_payload.img media_payload.img media.swcodec_payload.img resolv_payload.img ipsec_payload.img uwb_payload.img devicelock_payload.img scheduling_payload.img neuralnetworks_payload.img tzdata_payload.img uprobestats_payload.img npumanager_payload.img webapp_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar" ;;
        lineage-a16) echo "$SET_LINEAGE devicelock_payload.img framework_patched_oneui8.jar framework_patched_oneui85.jar ipsec_payload.img media.swcodec_payload.img media_payload.img neuralnetworks_payload.img npumanager_payload.img os.statsd_payload.img resolv_payload.img scheduling_payload.img tethering_connectivity_native_a17.so tzdata_payload.img uprobestats_payload.img uwb_payload.img webapp_payload.img" ;;
        pixelos-a16) echo "$SET_PIXELOS devicelock_payload.img framework_patched_oneui8.jar framework_patched_oneui85.jar ipsec_payload.img media.swcodec_payload.img media_payload.img neuralnetworks_payload.img npumanager_payload.img os.statsd_payload.img resolv_payload.img scheduling_payload.img tethering_connectivity_native_a17.so tzdata_payload.img uprobestats_payload.img uwb_payload.img webapp_payload.img" ;;
        infinityx-a16) echo "$SET_INFINITYX SystemUI_glyph.apk devicelock_payload.img framework_patched_oneui8.jar framework_patched_oneui85.jar ipsec_payload.img media.swcodec_payload.img media_payload.img neuralnetworks_payload.img npumanager_payload.img os.statsd_payload.img resolv_payload.img scheduling_payload.img tethering_connectivity_native_a17.so tzdata_payload.img uprobestats_payload.img uwb_payload.img webapp_payload.img" ;;
        oxygen16) echo "$SET_OXYGENOS" ;;
        oxygen17pad) echo "$SET_OXYGENPAD" ;;
        originos) echo "$SET_ORIGINOS framework_patched_oneui95.jar libcamera_client_patched_oneui95.so" ;;
        # 0.5.79: OriginOS 7 on One UI 8: without the One UI 9.5 camera, with the image's Android 17 modules One UI 8 cannot
        # lend, its connectivity_native and the One UI 8 / 8.5 camera jars; no tethering module (One UI's stays).
        originos-a16) echo "$SET_ORIGINOSEIGHT devicelock_payload.img ipsec_payload.img media.swcodec_payload.img media_payload.img neuralnetworks_payload.img nfcservices_payload.img npumanager_payload.img os.statsd_payload.img resolv_payload.img scheduling_payload.img tzdata_payload.img uprobestats_payload.img uwb_payload.img webapp_payload.img tethering_connectivity_native_a17.so framework_patched_oneui8.jar framework_patched_oneui85.jar" ;;
        *) return 1 ;;
    esac
}

# <set>: the image it was built from (scripts/make-overlays.sh, PackageSet.imageId).
set_image() {
    case "$1" in
        n6-global-f8) echo coloros17-findn6 ;;
        n6-f8u) echo coloros17-findn6 ;;
        x9u-in-1105-sultra) echo coloros17-findx9u-in-1105 ;;
        pixel-f8u|pixel-f8) echo pixel11fold-yogi ;;
        pixel-sultra) echo pixel11pro-kodiak ;;
        hyper-f8u) echo hyperos-lhasa ;;
        hyper-hk) echo hyperos-hongkong ;;
        hyper-hk-a16) echo hyperos-hongkong ;;
        nothing-f8u) echo nothingos5-metroid ;;
        nothing-a) echo nothingos5-asteroids ;;
        nothing-a-a16) echo nothingos5-asteroids ;;
        oneui95) echo oneui95-s948b ;;
        oneui95-f8) echo oneui95-s948b ;;
        oneui95-a16) echo oneui95-s948b ;;
        x9u-in-1105-a16) echo coloros17-findx9u-in-1105 ;;
        pixel9-sultra) echo pixel9proxl-komodo ;;
        infinityx) echo infinityx41-findx9u ;;
        lineage) echo lineage24-infiniti ;;
        pixelos) echo pixelos17-onyx ;;
        evox) echo evox17-garnet ;;
        android18) echo android18-gsi ;;
        pixel18) echo pixel18-panther ;;
        helloui17) echo helloui17-wukong ;;
        evox-a16) echo evox17-garnet ;;
        lineage-a16) echo lineage24-infiniti ;;
        pixelos-a16) echo pixelos17-onyx ;;
        infinityx-a16) echo infinityx41-findx9u ;;
        pixel18-a16) echo pixel18-panther ;;
        oxygen16) echo oxygenos16-cph2745 ;;
        oxygen17pad) echo oxygenos17-opd2514 ;;
        originos) echo originos7-pd2609ma ;;
        originos-a16) echo originos7-pd2609ma ;;
        *) return 1 ;;
    esac
}

# <image id>: the system it is a build of (ImageRef.family, 0.3.7). Guest data
# is kept only for an image of its own system: the packages in its
# packages.xml tell ColorOS data (com.oplus., com.coloros.) from Pixel data
# (Pixel's launcher, com.google.android.apps.nexuslauncher), Infinity-X data
# (its updater, com.infinity.updater; it has OPPO packages too) and HyperOS data
# (com.miui.) (data_family).
image_family() {
    case "$1" in
        coloros17-findn6|coloros17-findx9u|coloros17-findx9u-in|coloros17-findx9u-in-1105) echo coloros ;;
        pixel11fold-yogi|pixel11pro-kodiak|pixel9proxl-komodo|evox17-garnet|android18-gsi|pixel18-panther) echo pixel ;;
        pixelos17-onyx) echo pixelos ;;
        infinityx41-findx9u) echo infinityx ;;
        lineage24-infiniti) echo lineage ;;
        hyperos-lhasa) echo hyperos ;;
        hyperos-hongkong) echo hyperos ;;
        nothingos5-metroid|nothingos5-asteroids) echo nothing ;;
        oxygenos16-cph2745|oxygenos17-opd2514) echo oxygenos ;;
        originos7-pd2609ma) echo originos ;;
        oneui95-s948b) echo oneui ;;
        helloui17-wukong) echo motorola ;;
        *) return 1 ;;
    esac
}

# The system whose guest data the stage holds (StageStatus.guest, the same
# words in the same order as status.list); nothing when no package tells.
data_family() {
    pk="$STAGE/data/system/packages.xml"
    # PixelOS (0.5.35): its updater; its data also has Pixel's launcher and LineageOS packages, so it goes first.
    # Evolution X (0.5.56): LineageOS-based with Pixel's launcher; its updater tells it (the Pixel family for the A36 test).
    if grep -q -s -F "org.evolution.updater" "$pk"; then
        echo pixel
    # Hello UI 17 (Motorola): its packages; its data has Google's apps but not Pixel's launcher.
    elif grep -q -s -F "com.motorola." "$pk"; then
        echo motorola
    elif grep -q -s -F "net.pixelos.ota" "$pk"; then
        echo pixelos
    elif grep -q -s -F "com.infinity.updater" "$pk"; then
        echo infinityx
    # LineageOS (0.5.06): its packages without Infinity-X's updater (Infinity-X is
    # Lineage-based, so it is checked first).
    elif grep -q -s -F "org.lineageos.updater" "$pk"; then
        echo lineage
    elif grep -q -s -F "com.oneplus.membership" "$pk"; then
        echo oxygenos
    elif grep -q -s -F "com.bbk.launcher2" "$pk"; then
        echo originos
    elif grep -q -s -F "com.oplus." "$pk" || grep -q -s -F "com.coloros." "$pk"; then
        echo coloros
    elif grep -q -s -F "com.google.android.apps.nexuslauncher" "$pk"; then
        echo pixel
    elif grep -q -s -F "com.miui." "$pk"; then
        echo hyperos
    fi
}

# The set of <image> on <profile>, only when both tables agree (fail closed):
# profile_set names it, and set_image says it was built from that image.
pair_set() { # <profile> <image>
    ps=$(profile_set "$1" "$2") || return 1
    [ "$(set_image "$ps")" = "$2" ] || return 1
    echo "$ps"
}

# Executables 0755 (as scripts/deploy-phone.sh pushes them; PackageFile.mode).
file_mode() {
    case "$1" in
        *.sh|guest_root|guest_zygiskd|guest_zygisk_ptrace|zygote_exec|oneos_btaudio|oneos_essential_key|oneos_bpf_ringbuf|surfaceflinger_patched|vold_patched) echo 0755 ;;
        *) echo 0644 ;;
    esac
}

# --- Helpers ---------------------------------------------------------------
say() { printf '%s\n' "$*"; }
refuse() { say "@@REFUSED $*"; exit 2; }
die() { say "@@FAILED $*"; exit 4; }
usage() { say "@@REFUSED bad arguments: $*"; exit 3; }
step() { say "@@STEP $*"; }

is_dec() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ ${#1} -le 18 ]
}
is_hex64() {
    case "$1" in *[!0-9a-f]*) return 1 ;; esac
    [ ${#1} -eq 64 ]
}
is_id() {
    case "$1" in ''|-*|*[!a-z0-9-]*) return 1 ;; esac
    [ ${#1} -le 32 ]
}
in_list() {
    for x in $2; do [ "$x" = "$1" ] && return 0; done
    return 1
}
# Launch's fix state (RootScript.HOTFIX_TOKEN, the same pattern):
# 1:<s|t>:<bucket 1..100>:<highest>:<staged serial|0>:<bad csv, 64 at most|->:<opt-out 0|1>.
is_fix_state() {
    case "$1" in ''|*[!0-9a-z:,-]*) return 1 ;; esac
    [ ${#1} -le 1131 ] || return 1
    printf '%s\n' "$1" | grep -Eqx '1:[st]:(100|[1-9][0-9]?):(0|[1-9][0-9]{0,15}):(0|[1-9][0-9]{0,15}):(-|[1-9][0-9]{0,15}(,[1-9][0-9]{0,15}){0,63}):[01]'
}
sha() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
# Owned by root, not a link, writable by root only (stat %A: group w is the
# 6th character, other w the 9th).
mine() {
    [ -L "$1" ] && return 1
    [ -e "$1" ] || return 1
    case "$(stat -c '%u %A' "$1" 2>/dev/null)" in
        "$ROOT_UID "?????w*|"$ROOT_UID "????????w*) return 1 ;;
        "$ROOT_UID "*) return 0 ;;
    esac
    return 1
}
# a >= b for byte counts: awk, because mksh (Android's sh) has 32-bit arithmetic.
ge() { awk -v a="$1" -v b="$2" 'BEGIN { exit !(a + 0 >= b + 0) }'; }
own() { chown "$ROOT_OWNER" "$1" && chmod "$2" "$1"; }
mkdir_mine() {
    if [ -e "$1" ] || [ -L "$1" ]; then
        [ -d "$1" ] && mine "$1" && return 0
        mv "$1" "$1.old-$(date +%s)-$$" || return 1
    fi
    mkdir "$1" && own "$1" 0755
}
# Moves stage entries into $STAGE/attic/<epoch>/ (never deletes them).
ATTIC=""
to_attic() {
    for a in "$@"; do
        [ -e "$STAGE/$a" ] || [ -L "$STAGE/$a" ] || continue
        if [ -z "$ATTIC" ]; then
            mkdir_mine "$STAGE/attic" || die "could not make $STAGE/attic"
            ATTIC="$STAGE/attic/$(date +%s)"
            [ -e "$ATTIC" ] && ATTIC="$ATTIC-$$"
            mkdir_mine "$ATTIC" || die "could not make $ATTIC"
        fi
        mv "$STAGE/$a" "$ATTIC/" || die "could not move $a to the attic"
        say "@@INFO moved $a to ${ATTIC#$STAGE/}"
    done
}

# --- Is the stage idle? (init's mount namespace and this one) ---------------
mountinfo_ok() {
    for m in "$PROC/1/mountinfo" "$PROC/self/mountinfo"; do
        awk '$5 == "/" { f = 1 } END { exit !f }' "$m" 2>/dev/null || refuse "could not read $m"
    done
}
mounted_under() {
    awk -v p="$1" '$5 == p || index($5, p "/") == 1 { print $5 }' "$PROC/1/mountinfo" "$PROC/self/mountinfo" 2>/dev/null | sort -u
}
# Init's table only: the switch makes its bridges in init's namespace, and this
# script runs in the app's, where Android's app data isolation mounts tmpfs on
# /data/data, /data/user and /data/user_de (0.3.0 on the Fold: "still bridged"
# right after a clean reboot).
bridged() {
    for h in $BRIDGE_HOSTS; do
        awk -v p="$DATA/$h" '$5 == p { print $5 }' "$PROC/1/mountinfo" 2>/dev/null
    done | sort -u
}
raw_attached() {
    for b in "$SYSFS"/block/loop*/loop/backing_file; do
        [ -r "$b" ] && cat "$b" 2>/dev/null
    done | grep -q -F "$STAGE/system.raw"
}
# A session of this boot (0.4.71): its snapshot (guest_props.sh, seconds after launch), or a
# session/current.json launch wrote in this boot less than 3 minutes ago (before the snapshot).
# Until the guest's loop device is attached the stage looks idle, and a setup's verbs could
# move or replace system.raw under a starting session (0.4.69 A54 204aa0f8: launched with
# system.raw at 02:44:39, guest_prepare.sh at 02:45:07 found none).
session_starting() {
    a="$STAGE/persist_session.active"
    if [ -f "$a" ] && [ "$(sed -n 's/^boot_id=//p' "$a" | head -n 1)" = "$(boot_id)" ]; then return 0; fi
    # launch itself: only a running session (a return removes the snapshot; a quick switch again is fine).
    [ "${1:-}" != launch ] || return 1
    cj="$STAGE/session/current.json"
    [ -f "$cj" ] || return 1
    grep -q -F '"mode": "session"' "$cj" && grep -q -F "\"boot\": \"$(boot_id)\"" "$cj" || return 1
    age=$(( $(date +%s) - $(stat -c %Y "$cj" 2>/dev/null || echo 0) ))
    [ "$age" -lt 180 ]
}
idle_or_refuse() {
    if session_starting "${1:-}"; then refuse "a session is starting or running: return to One UI first"; fi
    mountinfo_ok
    m=$(mounted_under "$STAGE" | head -n 3 | tr '\n' ' ')
    [ -z "$m" ] || refuse "mounted in the stage: $m- restart the phone first"
    b=$(bridged | head -n 3 | tr '\n' ' ')
    [ -z "$b" ] || refuse "still bridged from a session: $b- restart the phone first"
    if raw_attached; then refuse "system.raw is attached to a loop device - restart the phone first"; fi
}
boot_id() { cat "$PROC/sys/kernel/random/boot_id" 2>/dev/null; }

# --- The marker: exactly the text StageMarker.toJson() writes --------------
# oneos.stage/2 (0.3.3) names the file set too. A oneos.stage/1 marker
# (0.3.0-0.3.2, M_SET empty) is still read, so an older stage stays OneOS's
# for keep and recover; launch refuses it.
marker_text() { # <versionCode> <profile> <image> <set> <created>
    printf '{\n  "schema": "oneos.stage/2",\n  "versionCode": %s,\n  "profile": "%s",\n  "image": "%s",\n  "set": "%s",\n  "created": %s\n}\n' "$1" "$2" "$3" "$4" "$5"
}
marker_text_v1() { # <versionCode> <profile> <image> <created>
    printf '{\n  "schema": "oneos.stage/1",\n  "versionCode": %s,\n  "profile": "%s",\n  "image": "%s",\n  "created": %s\n}\n' "$1" "$2" "$3" "$4"
}
read_marker() {
    mk="$STAGE/.oneos_stage"
    [ -f "$mk" ] && mine "$mk" || return 1
    M_CODE=$(sed -n 's/^  "versionCode": \([0-9][0-9]*\),$/\1/p' "$mk")
    M_PROFILE=$(sed -n 's/^  "profile": "\([a-z0-9-]*\)",$/\1/p' "$mk")
    M_IMAGE=$(sed -n 's/^  "image": "\([a-z0-9-]*\)",$/\1/p' "$mk")
    M_SET=$(sed -n 's/^  "set": "\([a-z0-9-]*\)",$/\1/p' "$mk")
    M_CREATED=$(sed -n 's/^  "created": \([0-9][0-9]*\)$/\1/p' "$mk")
    is_dec "$M_CODE" && is_id "$M_PROFILE" && is_id "$M_IMAGE" && is_dec "$M_CREATED" || return 1
    have=$(sha256sum < "$mk" | cut -d' ' -f1)
    if [ -n "$M_SET" ]; then
        is_id "$M_SET" && [ "$(marker_text "$M_CODE" "$M_PROFILE" "$M_IMAGE" "$M_SET" "$M_CREATED" | sha256sum | cut -d' ' -f1)" = "$have" ]
    else
        [ "$(marker_text_v1 "$M_CODE" "$M_PROFILE" "$M_IMAGE" "$M_CREATED" | sha256sum | cut -d' ' -f1)" = "$have" ]
    fi
}

# --- The plan of the preparation in progress (begin writes it) --------------
PLAN="$STAGE/incoming/plan"
RECEIVED="$STAGE/incoming/received"
need_plan() {
    [ -f "$PLAN" ] && mine "$PLAN" || refuse "no preparation in progress (begin first)"
    read -r P_PROFILE P_IMAGE P_SET P_CODE P_EPOCH < "$PLAN"
    pinfo=$(profile_info "$P_PROFILE") || refuse "the plan names an unknown profile"
    set -- $pinfo
    is_id "$P_SET" && [ "$(pair_set "$P_PROFILE" "$P_IMAGE")" = "$P_SET" ] && is_dec "$P_CODE" && is_dec "$P_EPOCH" ||
        refuse "the plan is not well formed"
    P_FORM=$4
    P_FILES="$SCRIPTS $(set_files "$P_SET")"
    set -- $(image_raw "$P_IMAGE")
    P_RAW_BYTES=$1
    P_RAW_SHA=$2
}
received_sum() { [ -f "$RECEIVED" ] && awk -v n="$1" 'NF == 2 && $2 == n { s = $1 } END { if (s != "") print s }' "$RECEIVED"; }
record_received() {
    { [ -f "$RECEIVED" ] && awk -v n="$2" '$2 != n' "$RECEIVED"; echo "$1  $2"; } > "$RECEIVED.tmp" &&
        own "$RECEIVED.tmp" 0644 && mv -f "$RECEIVED.tmp" "$RECEIVED" || die "could not record $2"
}
write_raw_id() {
    id_stat=$(stat -c '%d:%i:%s:%Y' "$STAGE/system.raw") || die "could not stat system.raw"
    echo "$1 $2 $id_stat" > "$STAGE/system.raw.id.tmp" && own "$STAGE/system.raw.id.tmp" 0644 &&
        mv -f "$STAGE/system.raw.id.tmp" "$STAGE/system.raw.id" || die "could not write system.raw.id"
}

# --- Checks shared by table/env/finish and launch ---------------------------
# session.env: every allowed key once, each with exactly the profile's value;
# ONEOS_GUEST_HIDE_GMS 0, or 1 when the image is in IMAGES_GMS;
# ONEOS_HEAT_CAP 1 (Prepare) or 0 (a launch with Cool down when hot off).
env_value() {
    case "$1" in
        ONEOS_APP|ONEOS_LOGCAT) echo 1 ;;
        ONEOS_PROFILE) echo "$3" ;;
        ONEOS_SPLASH_COMPONENT) echo "$SPLASH_COMPONENT" ;;
        ONEOS_WALLPAPER_PROBE|ONEOS_RECORD) echo 0 ;;
        # 0.5.44: Galaxy Tabs (profiles tab-*) run ColorOS as a tablet (oplus.hardware.type.tablet).
        ONEOS_GUEST_FORM) if [ "$2" = fold ]; then echo fold; else case "$3" in tab-*|gta9|gta9wifi|gta11wifi) echo tablet ;; *) echo phone ;; esac; fi ;;
        ONEOS_GUEST_FOLD) if [ "$2" = fold ]; then echo layout; else echo off; fi ;;
        ONEOS_COVER_TSP|ONEOS_GUEST_FOLD_CONTINUE|ONEOS_GUEST_UNFOLD_PORTRAIT|ONEOS_GUEST_COMPACT_WINDOW|ONEOS_GUEST_WALLPAPER_GRID)
            if [ "$2" = fold ]; then echo 1; else echo 0; fi ;;
        ONEOS_GUEST_HIDE_GMS) echo 0 ;;
        ONEOS_HEAT_CAP) echo 1 ;;
        # 0.4.20: this phone's Samsung IMS app in the guest (VoLTE), a launch's choice, 0 or 1 on any phone.
        ONEOS_GUEST_SEC_IMS) echo 0 ;;
        # 0.4.32: the Knox edmnativehelper stand-in, a launch's choice, 0 or 1 on any phone.
        ONEOS_GUEST_EDM_STUB|ONEOS_VERBOSE_BOOT) echo 0 ;;
        # 0.5.x: the session's full logcat capture, a launch's choice (Full session logs); Prepare writes 1.
        ONEOS_FULL_LOGS) echo 1 ;;
        # 0.5.20: One UI's DCIM, Pictures, Download, Documents, Movies and Music shown in the guest, a launch's choice (Share my files); Prepare writes 0.
        ONEOS_SHARE_FILES) echo 0 ;;
        # 0.4.7: Back to One UI restarts One UI in place; a failed check reboots.
        ONEOS_RETURN_MODE) echo inplace ;;
        *) return 1 ;;
    esac
}
check_env() { # <file> <form> <profile> <image>
    f=$1
    [ -f "$f" ] || refuse "session.env missing"
    ge 4096 "$(stat -c %s "$f")" || refuse "session.env is over 4096 bytes"
    [ "$(( $(tail -c 1 "$f" | wc -l) + 0 ))" -eq 1 ] || refuse "session.env does not end with a newline"
    seen=" "
    while IFS= read -r line; do
        case "$line" in
            *[!A-Za-z0-9_=./-]*|'') refuse "session.env line '$line' has characters that are not allowed" ;;
        esac
        key=${line%%=*}
        val=${line#*=}
        [ "$key" != "$line" ] || refuse "session.env line '$line' is not KEY=VALUE"
        case "$seen" in *" $key "*) refuse "session.env sets $key twice" ;; esac
        seen="$seen$key "
        want=$(env_value "$key" "$2" "$3") || refuse "session.env key $key is not allowed"
        if [ "$key" = ONEOS_GUEST_SEC_IMS ] || [ "$key" = ONEOS_GUEST_EDM_STUB ] || [ "$key" = ONEOS_VERBOSE_BOOT ] || [ "$key" = ONEOS_FULL_LOGS ] || [ "$key" = ONEOS_SHARE_FILES ]; then
            case "$val" in 0|1) continue ;; *) refuse "session.env $key=$val is not 0 or 1" ;; esac
        fi
        if [ "$key" = ONEOS_GUEST_HIDE_GMS ] && [ "$val" = 1 ]; then
            in_list "$4" "$IMAGES_GMS" || refuse "session.env hides Google services, but $4 has none a session may hide"
            continue
        fi
        [ "$key" = ONEOS_HEAT_CAP ] && [ "$val" = 0 ] && continue
        [ "$val" = "$want" ] || refuse "session.env $key=$val (profile $3: $want)"
    done < "$f"
    for k in $ENV_KEYS; do
        # A system prepared before 0.5.20 has no ONEOS_SHARE_FILES line: off; the launch adds it.
        [ "$k" = ONEOS_SHARE_FILES ] && continue
        case "$seen" in *" $k "*) ;; *) refuse "session.env lacks $k" ;; esac
    done
}
# host_installd.table (InstalldTableFormat 1): this phone's fingerprint, the
# source jar's SHA-256, a valid trailer, and methods equal to the staged
# host_installd.txt, whose method lines hash to INSTALLD_SHA.
image_sdk() { # <image id>
    if in_list "$1" "$IMAGES_SDK36"; then echo 36; else echo "$IMAGE_SDK"; fi
}
# a17_on_a16 <image id>: the tester build's one pair, One UI 9.5 (SDK 37) on this phone's One UI 8 (SDK 36).
a17_on_a16() {
    [ "$(image_sdk "$1")" = 37 ] && [ "$(getprop ro.build.version.sdk)" = 36 ] || return 1
    # Pixel 18 with pixel18-a16 is the dedicated tested-in-progress pair for both Tab A9 profiles.
    if [ "$1" = pixel18-panther ] && { [ "${M_PROFILE:-${P_PROFILE:-}}" = gta9 ] || [ "${M_PROFILE:-${P_PROFILE:-}}" = gta9wifi ]; }; then
        return 0
    fi
    [ "$ONEOS_A17_ON_A16" = 1 ] || return 1
    case "$1" in
        oneui95-s948b) return 0 ;;
        # ColorOS 17 Pad on the Galaxy Tab A9 (gta9): the tablet set reads the codes at runtime too.
        oxygenos17-opd2514) return 0 ;;
        # ColorOS 17 on the phones held on One UI 8 (a17_on_a16_set; 0.5.51 the S22s); its set reads the codes at runtime too.
        coloros17-findx9u-in-1105) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$COLOROS_A16_PROFILES" ;;
        # Evolution X (0.5.57 testing APK on the S22s), PixelOS, Infinity-X and LineageOS (0.5.69, every build) with their
        # One UI 8 sets on AOSP_A16_PROFILES; their sets read the codes at runtime too.
        evox17-garnet|pixelos17-onyx|infinityx41-findx9u|lineage24-infiniti) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$AOSP_A16_PROFILES" ;;
        # Pixel 18 (0.5.62 tester APK on the S22s; 0.5.64 the phones ColorOS 17 runs on).
        pixel18-panther) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$COLOROS_A16_PROFILES" ;;
        # 0.5.59 (pull request #416): Nothing OS 5 on the same S22s; its set reads the codes at runtime too.
        nothingos5-asteroids) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$S22_A16_PROFILES" ;;
        # 0.5.73: HyperOS 4 Global with its One UI 8 set (hyper-hk-a16) on the same S22s; it reads the codes at runtime too.
        hyperos-hongkong) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$HYPEROS_A16_PROFILES" ;;
        # 0.5.79: OriginOS 7 with its One UI 8 set (originos-a16) on AOSP_A16_PROFILES; its set reads the codes at runtime too.
        originos7-pd2609ma) in_list "${M_PROFILE:-${P_PROFILE:-}}" "$AOSP_A16_PROFILES" ;;
        *) return 1 ;;
    esac
}

check_table() { # <file> <image id>
    f=$1
    if [ "$(image_sdk "$2")" = 36 ]; then carried=$INSTALLD_SHA_36 ok=$INSTALLD_OK_36
    else carried=$INSTALLD_SHA ok=$INSTALLD_SHA
        if grep -qxF "$RUNTIME_CODES" "$STAGE/guards.txt" 2>/dev/null; then
            ok="$ok $INSTALLD_SHA_95"
            # Tester build: a set that reads the codes at runtime maps each call to One UI 8.5's or 8.0's
            # code by name and signature and refuses one the phone lacks, as it does for One UI 9.5's table.
            a17_on_a16 "$2" && ok="$ok $INSTALLD_OK_36"
        fi
    fi
    [ -f "$f" ] || refuse "host_installd.table missing"
    ge 65536 "$(stat -c %s "$f")" || refuse "host_installd.table is over 64 kB"
    [ "$(grep -v '^#' "$STAGE/host_installd.txt" 2>/dev/null | sha256sum | cut -d' ' -f1)" = "$carried" ] ||
        refuse "host_installd.txt in the stage is not the table the OneOS jars carry"
    [ "$(sed -n 1p "$f")" = "oneos.installd-table 1" ] || refuse "host_installd.table: bad first line"
    fp=$(getprop ro.build.fingerprint)
    [ -n "$fp" ] && [ "$(sed -n 2p "$f")" = "fingerprint $fp" ] || refuse "host_installd.table is not for this One UI build ($fp)"
    set -- $(sed -n 3p "$f")
    [ $# -eq 3 ] && [ "$1" = source ] && is_hex64 "$3" || refuse "host_installd.table: bad source line"
    case "$2" in
        /system/*|/system_ext/*|/product/*|/apex/*) ;;
        *) refuse "host_installd.table: source $2 is not a system jar" ;;
    esac
    case "$2" in *..*) refuse "host_installd.table: source $2" ;; esac
    [ "$(sha "$T$2")" = "$3" ] || refuse "host_installd.table: $2 is not the jar the table was derived from (One UI updated?)"
    n=$(sed -n 's/^methods \([0-9][0-9]*\)$/\1/p' "$f" | head -n 1)
    is_dec "$n" && [ "$n" -ge 1 ] && [ "$n" -le 512 ] || refuse "host_installd.table: bad methods line"
    [ "$(sed -n 4p "$f")" = "methods $n" ] || refuse "host_installd.table: bad methods line"
    lines=$(wc -l < "$f")
    [ "$((lines + 0))" -eq $((n + 5)) ] || refuse "host_installd.table: expected $n methods and a trailer"
    [ "$(sed -n "$((n + 5))p" "$f")" = "sha256 $(sed '$d' "$f" | sha256sum | cut -d' ' -f1)" ] ||
        refuse "host_installd.table: the sha256 trailer does not match"
    in_list "$(sed -n "5,$((n + 4))p" "$f" | sha256sum | cut -d' ' -f1)" "$ok" ||
        refuse "this phone's installd table differs from the one the OneOS jars carry"
}
# Every staged file of the profile, root's and matching files.sha256; no file
# the session scripts would bind or run that the list does not name.
check_files() { # <names>
    s="$STAGE/files.sha256"
    [ -f "$s" ] && mine "$s" || refuse "files.sha256 is missing or not root's"
    want=0
    for n in $1; do
        want=$((want + 1))
        sum=$(awk -v n="$n" 'NF == 2 && $2 == n { print $1 }' "$s")
        is_hex64 "$sum" || refuse "files.sha256 does not list $n once"
        [ -f "$STAGE/$n" ] && mine "$STAGE/$n" || refuse "$n is missing, a link, or not root's"
        [ "$(sha "$STAGE/$n")" = "$sum" ] || refuse "$n changed since it was prepared"
    done
    [ "$(grep -c . "$s")" -eq "$want" ] || refuse "files.sha256 lists other files"
    for f in "$STAGE"/* "$STAGE"/.[!.]*; do
        [ -e "$f" ] || [ -L "$f" ] || continue
        [ -d "$f" ] && [ ! -L "$f" ] && continue
        n=${f##*/}
        case "$n" in
            # guest_prepare.sh writes and starts these each switch; they can outlive an in-place
            # return. 0.5.14: bring_watch.sh too (the Bring apps watcher).
            oneos_wdog_feeder.sh|bring_watch.sh) ;;
            # oneos_switch.sh writes it for the guest panel's own shape at every switch
            guest_panel_fit.sh) ;;
            # 0.5.75 (A26 Exynos: "Update" on every start): oneos_switch.sh writes these at every switch as well
            oneos_exynos_steady.sh|oneos_uxboost.sh|oneos_colormode.sh|oneos_aodfp.sh|oneos_aodzone.sh) ;;
            # Runtime-patched session caches regenerated by guest_prepare.sh on each switch
            oneos_Settings_patched.apk|oneos_ColorPanoramicSystemUI_patched.apk|oneos_Wallpapers_patched.apk|\
            oneos_services_patched.jar|oneos_OplusScreenRecorder_patched.apk|oneos_KeyguardPersonalityClocks_patched.apk|\
            oneos_telephony_common_patched.jar|oneos_oplus_telephony_common_patched.jar|\
            surfaceflinger_unirender|.surfaceflinger_unirender.src|\
            libaudioflinger_sb_patched.so|liboplusvideoboostservice_patched.so|libaudioclientextimpl_patched.so|\
            oplus_performance_shared_patched.so|libqti-perfd-client_system_patched.so|libqti_performance_patched.so|\
            liboplus-uah-client_patched.so|rf_patch_*.so|rf_patch_*.so.src)
                [ -f "$f" ] && mine "$f" || refuse "$n is a link or not root's" ;;
            *_patched*|*_payload.img|*.apk|*.jar|*.so|*.sh|*.tar|Fold8AngleRelay.dex|zygote_exec|oneos_btaudio|oneos_essential_key|socket_exec|clean_apex_info_list.xml|oneui_floating_add.txt|oneos-*)
                in_list "$n" "$1" || refuse "$n is in the stage but was not prepared (left from an older stage)" ;;
        esac
    done
}
check_raw() { # <bytes> <sha256>
    rid="$STAGE/system.raw.id"
    [ -f "$STAGE/system.raw" ] && mine "$STAGE/system.raw" || refuse "system.raw is missing, a link, or not root's"
    [ -f "$rid" ] && mine "$rid" || refuse "system.raw.id is missing or not root's"
    set -- $1 $2 $(cat "$rid")
    [ $# -eq 5 ] && [ "$3" = "$1" ] && [ "$4" = "$2" ] || refuse "system.raw.id is not this profile's image"
    [ "$(stat -c '%d:%i:%s:%Y' "$STAGE/system.raw")" = "$5" ] || refuse "system.raw changed since it was verified"
}

# --- Verbs --------------------------------------------------------------------
data_upgrade() { # <from image> <to image>: whether to's setup may keep from's guest data
    case "$1 $2" in "coloros17-findx9u-in coloros17-findx9u-in-1105") return 0 ;; esac
    return 1
}
do_begin() {
    [ $# -eq 5 ] || usage "begin <new|keep|aside> <profile> <image> <set> <versionCode>"
    mode=$1
    case "$mode" in new|keep|aside) ;; *) usage "begin mode $mode" ;; esac
    is_id "$2" && is_id "$3" && is_id "$4" && is_dec "$5" || usage "begin $*"
    profile_info "$2" > /dev/null || refuse "profile $2 is not one this build prepares"
    pset=$(pair_set "$2" "$3") || refuse "profile $2 does not run $3"
    [ "$4" = "$pset" ] || refuse "$4 is not the file set of $3 on $2 ($pset)"
    B_PROFILE=$2 B_IMAGE=$3 B_SET=$4 B_CODE=$5
    idle_or_refuse
    ours=0
    read_marker && ours=1
    E=$(date +%s)
    entries=$(ls -A "$STAGE" 2>/dev/null | grep -v -x -e bin -e incoming -e attic | head -n 1)
    # OneOS's own unfinished session: its snapshot is the only way back to
    # One UI's persist props, so it is restored (recover) before anything else.
    if [ "$ours" = 1 ] && [ -f "$STAGE/persist_session.active" ]; then
        if [ "$(sed -n 's/^boot_id=//p' "$STAGE/persist_session.active" | head -n 1)" = "$(boot_id)" ]; then
            refuse "a session of this stage is still running"
        fi
        refuse "the last session never returned: restore One UI's settings first (Last session)"
    fi
    case "$mode" in
        new)
            [ -z "$entries" ] || refuse "the stage is not empty (keep it or move it aside)"
            ;;
        keep)
            # Guest data stays with the image that made it (0.3.3: a phone may
            # take more than one image, and another build could change or
            # break it): the marker's image, or the plan's for a preparation
            # that did not finish (keep never crosses images, so it is the same).
            if [ -e "$STAGE/data" ] || [ -L "$STAGE/data" ]; then
                made=""
                if [ "$ours" = 1 ]; then
                    made=$M_IMAGE
                elif [ -f "$STAGE/.oneos_update" ] && mine "$STAGE/.oneos_update"; then
                    made=$(sed -n 's/^  "image": "\([a-z0-9-]*\)",$/\1/p' "$STAGE/.oneos_update")
                    is_id "$made" || made="another image"
                elif [ -f "$PLAN" ] && mine "$PLAN"; then
                    { read -r pp made pr < "$PLAN" && is_id "$made"; } || made="another image"
                fi
                # 0.5.10: the first Find X9 Ultra IN build is retired for its 1105 build; its data
                # moves on as an over-the-air update would (Images.DATA_UPGRADES), never back.
                [ -z "$made" ] || [ "$made" = "$B_IMAGE" ] || data_upgrade "$made" "$B_IMAGE" ||
                    refuse "the stage's guest data is from $made, not $B_IMAGE: move the stage aside"
                # And never another system's data (0.3.7): a stage another tool
                # made (no marker, no plan), or one whose marker names an image
                # its data is not from (scripts/deploy-phone.sh without --fresh).
                dfam=$(data_family)
                ifam=$(image_family "$B_IMAGE") || refuse "$B_IMAGE has no system family"
                # 0.5.46: the ColorOS 17 Pad build is the OxygenOS family by its ids, but its ColorOS ignores
                # OnePlus's membership app, so its data reads as ColorOS's: its own when this image made it.
                [ "$dfam:$ifam" = coloros:oxygenos ] && [ -n "$made" ] && [ "$made" = "$B_IMAGE" ] && dfam=$ifam
                if [ -n "$dfam" ] && [ "$dfam" != "$ifam" ]; then
                    [ "$dfam" = lineage ] && refuse "the stage holds LineageOS data, not $B_IMAGE's: move it aside"
                    refuse "the stage holds another system's guest data ($dfam), not $B_IMAGE's: move the stage aside"
                fi
            fi
            if [ "$ours" = 0 ]; then
                # 0.5.56: an update of this very image that did not finish (its .oneos_update names it, the data is its
                # system's) is kept: Evolution X's, PixelOS's and Infinity-X's data carry LineageOS packages too, and an
                # Evolution X update cut by a Wi-Fi drop was refused at every retry (owner, A36).
                own_update=0
                [ -n "${made:-}" ] && [ "$made" = "$B_IMAGE" ] && [ -n "${dfam:-}" ] && [ "$dfam" = "${ifam:-}" ] && own_update=1
                if [ "$own_update" = 0 ] && grep -q -s -F "org.lineageos." "$STAGE/data/system/packages.xml"; then
                    refuse "the stage holds LineageOS data, not $B_IMAGE's: move it aside"
                fi
                # Never trust another stage's persist snapshot (it could
                # delete One UI's props on restore).
                to_attic persist_session.active persist_props.snapshot
            fi
            ;;
        aside)
            self_sum=$(sha "$SELF")
            OLD="$STAGE.old-$E"
            [ -e "$OLD" ] && OLD="$OLD-$$"
            step "aside $OLD"
            mv "$STAGE" "$OLD" || die "could not move the stage aside"
            mkdir "$STAGE" && own "$STAGE" 0755 && mkdir "$STAGE/bin" && own "$STAGE/bin" 0755 || die "could not make a new stage"
            cp "$OLD/bin/oneos_root.sh" "$STAGE/bin/.oneos_root.sh.new" && own "$STAGE/bin/.oneos_root.sh.new" 0755 &&
                [ "$(sha "$STAGE/bin/.oneos_root.sh.new")" = "$self_sum" ] &&
                mv -f "$STAGE/bin/.oneos_root.sh.new" "$STAGE/bin/oneos_root.sh" || die "could not install the root script in the new stage"
            say "@@RESULT aside ${OLD#$T}"
            ;;
    esac
    own "$STAGE" 0755 || die "could not make the stage root's"
    mkdir_mine "$STAGE/incoming" || die "could not make $STAGE/incoming"
    for f in "$STAGE/incoming"/* "$STAGE/incoming"/.[!.]*; do
        [ -e "$f" ] || [ -L "$f" ] || continue
        if [ -f "$f" ] || [ -L "$f" ]; then rm -f "$f"; else to_attic "incoming/${f##*/}"; fi
    done
    # A durable identity checkpoint survives app death, reboot and repeated retries.
    # It never authorizes boot; launch refuses it until finish commits everything.
    if [ "$mode" = keep ] && [ "$ours" = 1 ]; then
        cp "$STAGE/.oneos_stage" "$STAGE/.oneos_update.tmp" && own "$STAGE/.oneos_update.tmp" 0644 &&
            mv -f "$STAGE/.oneos_update.tmp" "$STAGE/.oneos_update" || die "could not checkpoint the installed system"
    fi
    # The last preparation's records: the new one writes its own, and a
    # half-prepared stage has none (the app and the scripts then refuse).
    to_attic .oneos_stage files.sha256 system.raw.id session.env host_installd.table
    echo "$B_PROFILE $B_IMAGE $B_SET $B_CODE $E" > "$PLAN" && own "$PLAN" 0644 || die "could not write the plan"
    say "@@OK begin $mode"
}

do_receive() {
    [ $# -eq 3 ] || usage "receive <name> <bytes> <sha256>"
    name=$1 bytes=$2 sum=$3
    is_dec "$bytes" && is_hex64 "$sum" || usage "receive $*"
    need_plan
    if [ "$name" = system.raw ]; then
        [ "$bytes" = "$P_RAW_BYTES" ] && [ "$sum" = "$P_RAW_SHA" ] || refuse "system.raw: not the $P_IMAGE image"
        mode=0644
    else
        in_list "$name" "$P_FILES" || refuse "$name is not a file of $P_SET"
        ge 268435456 "$bytes" || refuse "$name is too large"
        mode=$(file_mode "$name")
    fi
    idle_or_refuse
    dst="$STAGE/$name"
    if [ -L "$dst" ] || { [ -e "$dst" ] && [ ! -f "$dst" ]; }; then to_attic "$name"; fi
    if [ "$name" = system.raw ] && [ -f "$dst" ]; then
        # The old image goes first, so two copies never need room.
        rm -f "$dst" || die "could not remove the old system.raw"
        say "@@INFO removed the old system.raw"
    fi
    set -- $(stat -f -c '%a %S' "$STAGE" 2>/dev/null)
    [ $# -eq 2 ] && ge "$(awk -v a="$1" -v s="$2" 'BEGIN { printf "%.0f", a * s }')" "$(awk -v b="$bytes" 'BEGIN { printf "%.0f", b + 1073741824 }')" ||
        refuse "not enough free space for $name"
    part="$STAGE/incoming/$name.part"
    rm -f "$part"
    step "receive $name $bytes"
    head -c "$bytes" > "$part" || { rm -f "$part"; die "could not write $name"; }
    got=$(stat -c %s "$part")
    [ "$got" = "$bytes" ] || { rm -f "$part"; refuse "$name arrived with $got of $bytes bytes"; }
    step "verify $name"
    [ "$(sha "$part")" = "$sum" ] || { rm -f "$part"; refuse "$name does not match its SHA-256"; }
    own "$part" "$mode" && mv -f "$part" "$dst" || die "could not put $name in place"
    [ "$name" = system.raw ] && write_raw_id "$bytes" "$sum"
    record_received "$sum" "$name"
    say "@@OK receive $name"
}

do_keep_raw() {
    [ $# -eq 2 ] || usage "keep-raw <bytes> <sha256>"
    is_dec "$1" && is_hex64 "$2" || usage "keep-raw $*"
    need_plan
    [ "$1" = "$P_RAW_BYTES" ] && [ "$2" = "$P_RAW_SHA" ] || refuse "not the $P_IMAGE image"
    idle_or_refuse
    f="$STAGE/system.raw"
    [ -f "$f" ] && [ ! -L "$f" ] || refuse "there is no system.raw on this phone"
    got=$(stat -c %s "$f")
    if [ "$got" != "$1" ]; then
        to_attic system.raw
        refuse "system.raw has $got bytes, not the $P_IMAGE image: moved to the attic; pick the .gz"
    fi
    step "verify system.raw"
    if [ "$(sha "$f")" != "$2" ]; then
        to_attic system.raw
        refuse "system.raw is not the $P_IMAGE image (SHA-256 differs): moved to the attic; pick the .gz"
    fi
    own "$f" 0644 || die "could not make system.raw root's"
    write_raw_id "$1" "$2"
    record_received "$2" system.raw
    say "@@OK keep-raw"
}

# Set files the stage already has (0.4.42, keep-raw's twin for the set's files): a repair or
# an app update re-sent all of a set's files to root one call each (90 s for 51 files on the
# Fold). stdin: <bytes> of "<sha256>  <name>" lines, the app's list for this set. Each named
# file of the plan that the stage holds as a root-owned regular file with exactly that SHA-256
# and its mode is recorded as received; the app sends the rest with receive. finish hashes every
# file again against what was recorded.
do_keep_files() {
    [ $# -eq 1 ] || usage "keep-files <bytes>"
    is_dec "$1" && ge 65536 "$1" || usage "keep-files size $1"
    need_plan
    idle_or_refuse
    part="$STAGE/incoming/keep-files.part"
    rm -f "$part"
    head -c "$1" > "$part" || { rm -f "$part"; die "could not read the list"; }
    [ "$(stat -c %s "$part")" = "$1" ] || { rm -f "$part"; refuse "the list arrived incomplete"; }
    kept=0
    while read -r sum name rest; do
        [ -n "$sum$name" ] || continue
        { is_hex64 "$sum" && [ -z "$rest" ]; } || { rm -f "$part"; refuse "the list is not sha256sum lines"; }
        case "$name" in ''|.*|*[!A-Za-z0-9._+-]*) rm -f "$part"; refuse "the list names '$name'" ;; esac
        in_list "$name" "$P_FILES" || { rm -f "$part"; refuse "$name is not a file of $P_SET"; }
        kf="$STAGE/$name"
        [ -f "$kf" ] && [ ! -L "$kf" ] && mine "$kf" || continue
        [ "0$(stat -c %a "$kf")" = "$(file_mode "$name")" ] || continue
        [ "$(sha "$kf")" = "$sum" ] || continue
        record_received "$sum" "$name"
        say "@@RESULT kept $name"
        kept=$((kept + 1))
    done < "$part"
    rm -f "$part"
    say "@@INFO $kept files already in the stage"
    say "@@OK keep-files"
}

# table and env: stdin is a small text file, checked before it is put in place.
receive_text() { # <name> <bytes> <max>
    is_dec "$2" && ge "$3" "$2" || usage "$1 size $2"
    need_plan
    part="$STAGE/incoming/$1.part"
    rm -f "$part"
    head -c "$2" > "$part" || { rm -f "$part"; die "could not write $1"; }
    [ "$(stat -c %s "$part")" = "$2" ] || { rm -f "$part"; refuse "$1 arrived incomplete"; }
    own "$part" 0644 || die "could not make $1 root's"
}

do_table() {
    [ $# -eq 1 ] || usage "table <bytes>"
    receive_text host_installd.table "$1" 65536
    [ -n "$(received_sum host_installd.txt)" ] || { rm -f "$part"; refuse "host_installd.txt was not received"; }
    ( check_table "$part" "$P_IMAGE" ) || { rm -f "$part"; exit 2; }
    mv -f "$part" "$STAGE/host_installd.table" || die "could not put host_installd.table in place"
    say "@@OK table"
}

do_env() {
    [ $# -eq 1 ] || usage "env <bytes>"
    receive_text session.env "$1" 4096
    ( check_env "$part" "$P_FORM" "$P_PROFILE" "$P_IMAGE" ) || { rm -f "$part"; exit 2; }
    mv -f "$part" "$STAGE/session.env" || die "could not put session.env in place"
    say "@@OK env"
}

do_finish() {
    [ $# -eq 4 ] || usage "finish <profile> <image> <set> <versionCode>"
    need_plan
    [ "$1" = "$P_PROFILE" ] && [ "$2" = "$P_IMAGE" ] && [ "$3" = "$P_SET" ] && [ "$4" = "$P_CODE" ] || refuse "finish does not match the plan"
    idle_or_refuse
    step "files"
    list=""
    for n in $P_FILES; do
        sum=$(received_sum "$n")
        is_hex64 "$sum" || refuse "$n was not received"
        [ -f "$STAGE/$n" ] && mine "$STAGE/$n" && [ "$(sha "$STAGE/$n")" = "$sum" ] || refuse "$n changed after it was received"
        list="$list$sum  $n
"
    done
    [ "$(received_sum system.raw)" = "$P_RAW_SHA" ] || refuse "the image was not received or checked"
    check_raw "$P_RAW_BYTES" "$P_RAW_SHA"
    check_env "$STAGE/session.env" "$P_FORM" "$P_PROFILE" "$P_IMAGE"
    check_table "$STAGE/host_installd.table" "$P_IMAGE"
    printf '%s' "$list" | LC_ALL=C sort -k2 > "$STAGE/files.sha256.tmp" && own "$STAGE/files.sha256.tmp" 0644 &&
        mv -f "$STAGE/files.sha256.tmp" "$STAGE/files.sha256" || die "could not write files.sha256"
    # Every other flat file that is not the sessions' own state goes to the
    # attic, so the scripts can never bind a leftover (framework_patched.jar,
    # an old payload or RRO, OneLineage's 7zz).
    step "attic"
    for f in "$STAGE"/* "$STAGE"/.[!.]*; do
        [ -e "$f" ] || [ -L "$f" ] || continue
        [ -d "$f" ] && [ ! -L "$f" ] && continue
        n=${f##*/}
        in_list "$n" "$P_FILES system.raw system.raw.id files.sha256 session.env host_installd.table .oneos_update" && continue
        case "$n" in
            *.log|persist_props.snapshot|persist_session.active|guest_locale|guest_props.added|guest_props.overridden|guest_props.boot|guest_props.blanked|guest_props.blanked.boot|\
            host_wifi_on|host_adb_on|host_mobile_data|host_supplicant_svc|host_apex.before|host_apex.after|guest_mntns|guest_rootdev) continue ;;
            # Regenerable runtime-patched caches: drop instead of archiving ~574 MB per update into attic/.
            oneos_Settings_patched.apk|oneos_ColorPanoramicSystemUI_patched.apk|oneos_Wallpapers_patched.apk|\
            oneos_services_patched.jar|oneos_OplusScreenRecorder_patched.apk|oneos_KeyguardPersonalityClocks_patched.apk|\
            oneos_telephony_common_patched.jar|oneos_oplus_telephony_common_patched.jar|\
            surfaceflinger_unirender|.surfaceflinger_unirender.src|\
            libaudioflinger_sb_patched.so|liboplusvideoboostservice_patched.so|libaudioclientextimpl_patched.so|\
            oplus_performance_shared_patched.so|libqti-perfd-client_system_patched.so|libqti_performance_patched.so|\
            liboplus-uah-client_patched.so|rf_patch_*.so|rf_patch_*.so.src)
                [ ! -L "$f" ] && { rm -f "$f"; continue; } ;;
        esac
        to_attic "$n"
    done
    check_files "$P_FILES"
    marker_text "$P_CODE" "$P_PROFILE" "$P_IMAGE" "$P_SET" "$(date +%s)" > "$STAGE/.oneos_stage.tmp" && own "$STAGE/.oneos_stage.tmp" 0644 &&
        mv -f "$STAGE/.oneos_stage.tmp" "$STAGE/.oneos_stage" || die "could not write the marker"
    rm -f "$STAGE/.oneos_update" "$PLAN" "$RECEIVED"
    say "@@OK finish"
}

# The root manager's own busybox and resetprop, never a search of /data.
find_tools() {
    BB=""
    for c in "$ADB/ksu/bin/busybox" "$ADB/ap/bin/busybox" "$ADB/magisk/busybox"; do
        [ -x "$c" ] && { BB=$c; break; }
    done
    RP=""
    # Magisk has no resetprop file in /data/adb/magisk: the magisk binary is
    # resetprop by its name, linked in Magisk's own tmpfs (/debug_ramdisk, /sbin
    # before Android 11). Without it every Magisk phone was refused at the switch
    # ("Your root app is missing a tool", 0.4.37 report).
    for c in "$ADB/ksu/bin/resetprop" "$ADB/ap/bin/resetprop" /debug_ramdisk/resetprop /sbin/resetprop; do
        [ -x "$c" ] && { RP=$c; break; }
    done
}

# What the switch started by this launch ($1: its session id) said in its own
# check before it changes anything (oneos_switch.sh's preflight), read from the
# log $2: "passed", "refused <its reason>", or nothing when neither line came
# within $3 seconds. The one place where this script waits (its one sleep).
switch_verdict() {
    sv_left=$3
    while true; do
        sv=$(awk -v sid="$1" '
            index($0, "=== OneOS app launch " sid " ") == 1 { on = 1; v = ""; next }
            on && v == "" && index($0, "PREFLIGHT REFUSED: ") == 1 { v = "refused " substr($0, 20) }
            on && v == "" && index($0, "Preflight passed") == 1 { v = "passed" }
            END { print v }' "$2" 2>/dev/null)
        [ -z "$sv" ] || { printf '%s\n' "$sv"; return 0; }
        [ "$sv_left" -gt 0 ] || return 1
        sv_left=$((sv_left - 1))
        sleep 1
    done
}

do_launch() {
    [ $# -ge 7 ] && [ $# -le 14 ] || usage "launch <session|dry> <versionCode> <sessionId> <hideGms> <heatCap> <secIms> <edmStub> [verboseBoot [fullLogs [shareFiles [mediaChip [nowPlaying [cscFeatures [fixState]]]]]]]"
    mode=$1 code=$2 sid=$3 gms=$4 heat=$5 secims=$6 edmstub=$7 verbose=${8:-0} fulllogs=${9:-1} sharefiles=${10:-0} mediachip=${11:-1} nowplaying=${12:-0} cscmask=${13:-31} fixstate=${14:-}
    case "$mode" in session|dry) ;; *) usage "launch mode $mode" ;; esac
    is_dec "$code" || usage "launch versionCode $code"
    case "$sid" in *[!0-9a-f]*|'') usage "launch session id" ;; esac
    [ ${#sid} -eq 16 ] || usage "launch session id"
    case "$gms" in 0|1) ;; *) usage "launch hideGms $gms" ;; esac
    case "$heat" in 0|1) ;; *) usage "launch heatCap $heat" ;; esac
    case "$secims" in 0|1) ;; *) usage "launch secIms $secims" ;; esac
    case "$edmstub" in 0|1) ;; *) usage "launch edmStub $edmstub" ;; esac
    case "$verbose" in 0|1) ;; *) usage "launch verboseBoot $verbose" ;; esac
    case "$fulllogs" in 0|1) ;; *) usage "launch fullLogs $fulllogs" ;; esac
    case "$sharefiles" in 0|1) ;; *) usage "launch shareFiles $sharefiles" ;; esac
    case "$mediachip" in 0|1) ;; *) usage "launch mediaChip $mediachip" ;; esac
    case "$nowplaying" in 0|1) ;; *) usage "launch nowPlaying $nowplaying" ;; esac
    # One UI guests' CSC features (guest_prepare.sh): 1 recording, 2 Scam detection, 4 Live Translate, 8 Bixby text call,
    # 16 Messages categories; 31, all on, without the argument.
    is_dec "$cscmask" && [ "$cscmask" -le 31 ] || usage "launch cscFeatures $cscmask"
    # 12-20: the app's OneOS fix state for the in-guest agent (guest_agent.sh); none when the app passes none.
    [ -z "$fixstate" ] || is_fix_state "$fixstate" || usage "launch fixState"
    [ -n "$T" ] || [ "$(id -u)" = 0 ] || refuse "not root"
    step "checks"
    [ ! -e "$STAGE/.oneos_update" ] || refuse "the installed system update did not finish: retry the update"
    read_marker || refuse "the stage has no OneOS marker: prepare first"
    [ "$M_CODE" = "$code" ] || refuse "prepared by app build $M_CODE, this is build $code: prepare again"
    pinfo=$(profile_info "$M_PROFILE") || refuse "the stage is prepared for $M_PROFILE, which this build does not switch"
    # The staged image decides the set: the marker's must be that image's on this phone.
    [ -n "$M_SET" ] && [ "$(pair_set "$M_PROFILE" "$M_IMAGE")" = "$M_SET" ] ||
        refuse "the stage holds $M_IMAGE with ${M_SET:-no file set}, not its file set for $M_PROFILE: prepare again"
    [ "$gms" = 0 ] || in_list "$M_IMAGE" "$IMAGES_GMS" || refuse "$M_IMAGE has no Google services a session may hide"
    [ "$mediachip" = 1 ] || [ "$M_IMAGE" = oneui95-s948b ] ||
        refuse "the media chip option is unavailable for this system"
    [ "$nowplaying" = 0 ] || [ "$M_IMAGE" = pixel18-panther ] ||
        refuse "the Now Playing option is unavailable for this system"
    set -- $pinfo
    form=$4
    model=$(getprop ro.product.model)
    case "$model" in "$1"*) ;; *) refuse "this phone ($model) is not a $1" ;; esac
    [ "$(getprop ro.product.device)" = "$2" ] || refuse "codename $(getprop ro.product.device), profile $M_PROFILE is $2"
    [ "$(getprop ro.soc.model)" = "$3" ] || refuse "chip $(getprop ro.soc.model), profile $M_PROFILE is $3"
    isdk=$(image_sdk "$M_IMAGE")
    # The tester build's One UI 9.5 on One UI 8 is the only other Android version that starts (a17_on_a16).
    [ "$(getprop ro.build.version.sdk)" = "$isdk" ] || a17_on_a16 "$M_IMAGE" ||
        refuse "Android SDK $(getprop ro.build.version.sdk), the image is $isdk"
    idle_or_refuse launch
    if [ -f "$STAGE/persist_session.active" ]; then
        refuse "the last session never returned: restore One UI's settings first (Last session)"
    fi
    # 0.5.53: copies that bring-add moved aside during earlier sessions go now, with the guest down (A35
    # Moumin367: one app that failed to install was brought again and again from inside the guest, and its old
    # copies piled up in oneos_bring/.aside to over 50 GB, as only bring-collect emptied it).
    if [ -d "$STAGE/data/oneos_bring/.aside" ] && [ ! -L "$STAGE/data" ] && [ ! -L "$STAGE/data/oneos_bring" ]; then
        # In a subshell: purge_one's checks refuse (exit) when, say, a bridge is still up, and that must not
        # end the launch; the folder then stays for the next run.
        ( bring_drop "$STAGE/data/oneos_bring/.aside" ) >/dev/null 2>&1 || true
    fi
    names="$SCRIPTS $(set_files "$M_SET")"
    check_files "$names"
    set -- $(image_raw "$M_IMAGE")
    check_raw "$1" "$2"
    check_table "$STAGE/host_installd.table" "$M_IMAGE"
    check_env "$STAGE/session.env" "$form" "$M_PROFILE" "$M_IMAGE"
    find_tools
    [ -n "$BB" ] || refuse "no busybox at the root manager's paths"
    for a in sh nsenter setsid; do
        "$BB" --list 2>/dev/null | grep -q -x "$a" || refuse "$BB lacks $a"
    done
    [ -n "$RP" ] || refuse "no resetprop at the root manager's paths"
    pm path android 2>/dev/null | grep -q '^package:' || refuse "pm does not answer"
    if pm path "$OLD_SWITCHER" 2>/dev/null | grep -q '^package:'; then
        refuse "the old switcher ($OLD_SWITCHER) is installed: uninstall it"
    fi
    keys=$(getevent -pl 2>/dev/null)
    case "$keys" in *KEY_VOLUMEUP*) ;; *) refuse "no Volume Up key found (getevent)" ;; esac
    case "$keys" in *KEY_VOLUMEDOWN*) ;; *) refuse "no Volume Down key found (getevent)" ;; esac
    bat="$SYSFS/class/power_supply/battery"
    cap=$(cat "$bat/capacity" 2>/dev/null)
    st=$(cat "$bat/status" 2>/dev/null)
    temp=$(cat "$bat/temp" 2>/dev/null)
    is_dec "$cap" && is_dec "${temp#-}" || refuse "battery not readable"
    [ "$cap" -ge 30 ] || [ "$st" = Charging ] || [ "$st" = Full ] || refuse "battery at $cap% and not charging"
    [ "$temp" -lt 420 ] || refuse "battery too warm"
    if [ -f "$STAGE/data/system/packages.xml" ] && [ ! -L "$STAGE/data/system/packages.xml" ]; then
        launch_min_bytes=2147483648
        launch_min_label="2 GiB"
    else
        launch_min_bytes=6442450944
        launch_min_label="6 GiB"
    fi
    set -- $(stat -f -c '%a %S' "$DATA" 2>/dev/null)
    [ $# -eq 2 ] && ge "$(awk -v a="$1" -v s="$2" 'BEGIN { printf "%.0f", a * s }')" "$launch_min_bytes" ||
        refuse "less than $launch_min_label free on /data"

    # This launch's Google services choice (the Switch screen; Prepare wrote 0),
    # its Cool down when hot (Advanced; Prepare wrote 1), its Samsung IMS choice
    # and (0.4.32) its Knox edm stub choice (both Advanced; Prepare wrote 0), its
    # Verbose boot (Prepare wrote 0), Full session logs (Prepare wrote 1) and
    # (0.5.20) Share my files (Prepare wrote 0) choices: the eight lines of session.env a launch changes, after every check. The next
    # launch writes its own. (Before the test root's stop, so the tests see it.)
    grep -q '^ONEOS_SHARE_FILES=' "$STAGE/session.env" || echo "ONEOS_SHARE_FILES=0" >> "$STAGE/session.env" || die "could not write session.env for this launch"
    sed -e "s/^ONEOS_GUEST_HIDE_GMS=.*/ONEOS_GUEST_HIDE_GMS=$gms/" -e "s/^ONEOS_HEAT_CAP=.*/ONEOS_HEAT_CAP=$heat/" \
        -e "s/^ONEOS_GUEST_SEC_IMS=.*/ONEOS_GUEST_SEC_IMS=$secims/" \
        -e "s/^ONEOS_VERBOSE_BOOT=.*/ONEOS_VERBOSE_BOOT=$verbose/" \
        -e "s/^ONEOS_FULL_LOGS=.*/ONEOS_FULL_LOGS=$fulllogs/" \
        -e "s/^ONEOS_SHARE_FILES=.*/ONEOS_SHARE_FILES=$sharefiles/" \
        -e "s/^ONEOS_GUEST_EDM_STUB=.*/ONEOS_GUEST_EDM_STUB=$edmstub/" "$STAGE/session.env" > "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_GUEST_HIDE_GMS=$gms" "$STAGE/session.env.tmp" && grep -q -x "ONEOS_HEAT_CAP=$heat" "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_GUEST_SEC_IMS=$secims" "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_VERBOSE_BOOT=$verbose" "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_FULL_LOGS=$fulllogs" "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_SHARE_FILES=$sharefiles" "$STAGE/session.env.tmp" &&
        grep -q -x "ONEOS_GUEST_EDM_STUB=$edmstub" "$STAGE/session.env.tmp" &&
        own "$STAGE/session.env.tmp" 0644 &&
        mv -f "$STAGE/session.env.tmp" "$STAGE/session.env" || die "could not write session.env for this launch"
    [ -z "$T" ] || refuse "test root: every launch check passed, nothing was started"

    mkdir_mine "$STAGE/session" || die "could not make $STAGE/session"
    {
        echo "{"
        echo "  \"schema\": \"oneos.session/1\","
        echo "  \"session\": \"$sid\","
        echo "  \"mode\": \"$mode\","
        echo "  \"epoch\": $(date +%s),"
        echo "  \"boot\": \"$(boot_id)\","
        echo "  \"versionCode\": $code,"
        echo "  \"profile\": \"$M_PROFILE\","
        echo "  \"image\": \"$M_IMAGE\","
        echo "  \"set\": \"$M_SET\","
        echo "  \"hideGms\": $gms,"
        echo "  \"secIms\": $secims,"
        echo "  \"edmStub\": $edmstub,"
        echo "  \"files\": \"$(sha "$STAGE/files.sha256")\","
        echo "  \"table\": \"$(sha "$STAGE/host_installd.table")\""
        echo "}"
    } > "$STAGE/session/current.json.tmp" && own "$STAGE/session/current.json.tmp" 0644 &&
        mv -f "$STAGE/session/current.json.tmp" "$STAGE/session/current.json" || die "could not write session/current.json"
    # 12-20: what the in-guest agent (guest_agent.sh, started by guest_prepare.sh) needs and cannot learn in the
    # guest, root's alone next to current.json: hotfix.env, this launch's fix state as the app passed it, and
    # host_apk, "<path> <sha256>" of the installed OneOS APK whose headless helper (OneOSLive) collects logs while
    # the guest runs. Read now, while One UI's package manager still answers; the agent hashes the file again
    # before every run and refuses another one. Neither is needed to start: on any failure they are left out,
    # and the guest's Share logs then waits for the return as before.
    rm -f "$STAGE/session/hotfix.env" "$STAGE/session/hotfix.env.tmp" "$STAGE/session/host_apk" "$STAGE/session/host_apk.tmp"
    if [ -n "$fixstate" ]; then
        printf '%s\n' "$fixstate" > "$STAGE/session/hotfix.env.tmp" && own "$STAGE/session/hotfix.env.tmp" 0600 &&
            mv -f "$STAGE/session/hotfix.env.tmp" "$STAGE/session/hotfix.env" || rm -f "$STAGE/session/hotfix.env.tmp"
    fi
    hapk=$(pm path "$APP_PACKAGE" 2>/dev/null | sed -n 's/^package://p' | grep '/base[.]apk$' | head -n 1)
    case "$hapk" in /*.apk) ;; *) hapk="" ;; esac
    case "$hapk" in *[!A-Za-z0-9._~=+/-]*|*..*) hapk="" ;; esac
    if [ -n "$hapk" ] && [ -f "$hapk" ] && [ ! -L "$hapk" ]; then
        hsum=$(sha "$hapk")
        is_hex64 "$hsum" && printf '%s %s\n' "$hapk" "$hsum" > "$STAGE/session/host_apk.tmp" &&
            own "$STAGE/session/host_apk.tmp" 0600 && mv -f "$STAGE/session/host_apk.tmp" "$STAGE/session/host_apk" ||
            rm -f "$STAGE/session/host_apk.tmp"
    fi
    echo "=== OneOS app launch $sid $mode $(date '+%F %T') epoch $(date +%s) profile $M_PROFILE image $M_IMAGE set $M_SET hide-gms $gms sec-ims $secims edm-stub $edmstub ===" >> "$STAGE/takeover_app.log"
    # Out of the app's cgroup: ActivityManager kills an app's whole cgroup when
    # the app dies, and the app dies when One UI's framework stops.
    echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    # Use only the checked session.env and choices validated by this launch.
    for v in $(env | sed -n 's/^\(ONEOS_[A-Za-z0-9_]*\)=.*/\1/p'); do unset "$v"; done
    [ "$mode" = dry ] && export ONEOS_PREPARE_ONLY=1
    "$BB" nsenter -t 1 -m -- "$BB" setsid /system/bin/sh -c \
        'set -a; . "$1/session.env"; set +a
         export ONEOS_ONEUI95_MEDIA_CHIP="$2" ONEOS_GUEST_NOW_PLAYING="$3"
         export ONEOS_GUEST_CSC_RECORDING=$(($4 & 1 ? 1 : 0)) ONEOS_GUEST_CSC_SCAM=$(($4 & 2 ? 1 : 0)) \
             ONEOS_GUEST_CSC_LIVE_TRANSLATE=$(($4 & 4 ? 1 : 0)) ONEOS_GUEST_CSC_TEXT_CALL=$(($4 & 8 ? 1 : 0)) \
             ONEOS_GUEST_CSC_MSG_CATEGORIES=$(($4 & 16 ? 1 : 0))
         exec /system/bin/sh "$1/oneos_switch.sh"' oneos-session "$STAGE" "$mediachip" "$nowplaying" "$cscmask" \
        </dev/null >>"$STAGE/takeover_app.log" 2>&1 &
    # The switch checks once more by itself before it changes anything and can
    # still refuse there, with its reason only in takeover_app.log. Up to 0.4.95
    # the launch was answered before that: a refusal left the app's screen on
    # "Shutting down One UI" for good (a Galaxy S23 whose property space was
    # nearly full, twice, a report on 0.4.95). So the answer waits for that
    # verdict. The step line tells the app that a session was started (it keeps
    # the launch for Last session); no verdict in time is answered as before.
    step "switch started"
    verdict=$(switch_verdict "$sid" "$STAGE/takeover_app.log" 90)
    case "$verdict" in
        "refused "*) refuse "${verdict#refused }" ;;
    esac
    say "@@OK launch $sid"
}

do_recover() {
    [ $# -eq 0 ] || usage "recover"
    read_marker || refuse "the stage has no OneOS marker"
    [ -f "$STAGE/persist_session.active" ] || { say "@@OK recover nothing to restore"; exit 0; }
    pinfo=$(profile_info "$M_PROFILE") || refuse "unknown profile $M_PROFILE"
    set -- $pinfo
    s="$STAGE/files.sha256"
    [ -f "$s" ] && mine "$s" || refuse "files.sha256 is missing or not root's"
    sum=$(awk 'NF == 2 && $2 == "guest_props.sh" { print $1 }' "$s")
    is_hex64 "$sum" && mine "$STAGE/guest_props.sh" && [ "$(sha "$STAGE/guest_props.sh")" = "$sum" ] ||
        refuse "guest_props.sh is not the prepared one"
    find_tools
    [ -n "$BB" ] || refuse "no busybox at the root manager's paths"
    step "recover"
    ONEOS_APP=1 STAGE="$STAGE" "$BB" nsenter -t 1 -m -- /system/bin/sh "$STAGE/guest_props.sh" recover </dev/null
    rc=$?
    case "$rc" in
        # guest_props.sh recover puts back only the language and OPPO's
        # persist.oplus.* (props clearly the guest's): a Pixel or HyperOS
        # session's other persist props stay in One UI (docs/pixel-guest.md),
        # so say so.
        0) if [ "$(image_family "$M_IMAGE")" != coloros ]; then
               say "@@OK recover restored the language only (other settings the session saved stay)"
           else
               say "@@OK recover restored"
           fi ;;
        3) refuse "the session may still be running (same boot, or the stage is mounted)" ;;
        4) say "@@OK recover untrusted: its snapshot was not this stage's, moved to the attic" ;;
        *) die "guest_props.sh recover exit $rc" ;;
    esac
}

# --- Old stages (0.3.5): what begin aside left behind, listed and deleted ----
# oneos.old-<epoch>[-<pid>] is a stage begin aside (or a foreign stage) moved
# out of the way, with its whole ColorOS install; oneos.trash-<epoch> is one a
# purge renamed and could not finish deleting. Up to 0.3.6 they were
# lineage_stage.old-* and lineage_stage.trash-*: still listed and deleted under
# those names while migrate_legacy cannot rename them. Nothing else in
# /data/local/tmp is listed or touched.
OLD_PARENT="$DATA/local/tmp"
old_name_ok() {
    case "$1" in
        oneos.old-*) on_rest=${1#oneos.old-} ;;
        oneos.trash-*) on_rest=${1#oneos.trash-} ;;
        lineage_stage.old-*) on_rest=${1#lineage_stage.old-} ;;
        lineage_stage.trash-*) on_rest=${1#lineage_stage.trash-} ;;
        *) return 1 ;;
    esac
    on_epoch=${on_rest%%-*}
    on_pid=${on_rest#"$on_epoch"}
    on_pid=${on_pid#-}
    is_dec "$on_epoch" && [ ${#on_epoch} -le 12 ] || return 1
    [ "$on_rest" = "$on_epoch" ] || { is_dec "$on_pid" && [ ${#on_pid} -le 10 ]; }
}
# A mount at or under $1 in any mount namespace this root can read: init's,
# this process's and every other process's (a guest namespace that is still
# around). A table that exists but cannot be read counts as mounted.
mounted_anywhere() {
    for m in "$PROC"/[0-9]*/mountinfo "$PROC/self/mountinfo"; do
        [ -e "$m" ] || continue
        if [ ! -r "$m" ]; then echo "$m (unreadable)"; continue; fi
        awk -v p="$1" '$5 == p || index($5, p "/") == 1 { print $5 }' "$m" 2>/dev/null
    done | sort -u
}
backed_by_files_in() {
    for b in "$SYSFS"/block/loop*/loop/backing_file; do
        [ -r "$b" ] && cat "$b" 2>/dev/null
    done | awk -v p="$1/" 'index($0, p) == 1' | head -n 3
}
# 1 when the stage at $1 records a session of this boot (still running, or a
# phone that was never restarted since).
# A session of this boot that is still running (guest_props.boot) or never
# returned (persist_session.active). 0.4.13: not return_keys/boot, the return
# watcher's record, which stays after a clean in-place return and kept every
# copy from such a session undeletable until a restart.
session_this_boot() {
    now=$(boot_id)
    [ -n "$now" ] || return 0
    for f in "$1/persist_session.active" "$1/guest_props.boot"; do
        [ -f "$f" ] && grep -q -F "$now" "$f" 2>/dev/null && return 0
    done
    return 1
}
old_checks() { # <path>
    d=$1
    # Root's, any mode: a foreign stage begin moved aside can be world-writable
    # (OneLineage's was drwxrwxrwx). rm -rf never follows the links inside, and
    # the mount checks below are what keeps One UI's data out of reach.
    [ -d "$d" ] && [ ! -L "$d" ] && [ "$(stat -c %u "$d" 2>/dev/null)" = "$ROOT_UID" ] ||
        refuse "${d#$T} is not a root-owned folder"
    [ "$d" != "$STAGE" ] || refuse "that is the active stage"
    m=$(mounted_anywhere "$d" | head -n 3 | tr '\n' ' ')
    [ -z "$m" ] || refuse "something is mounted in ${d#$T}: $m- restart the phone first"
    l=$(backed_by_files_in "$d" | tr '\n' ' ')
    [ -z "$l" ] || refuse "a loop device uses a file in ${d#$T}: $l- restart the phone first"
    b=$(bridged | head -n 3 | tr '\n' ' ')
    [ -z "$b" ] || refuse "still bridged from a session: $b- restart the phone first"
    if session_this_boot "$d"; then refuse "${d#$T} had a session in this boot - restart the phone first"; fi
}
do_old_list() {
    [ $# -eq 0 ] || usage "old-list"
    mountinfo_ok
    count=0
    for d in "$OLD_PARENT"/oneos.old-* "$OLD_PARENT"/oneos.trash-* "$OLD_PARENT"/lineage_stage.old-* "$OLD_PARENT"/lineage_stage.trash-*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        name=${d##*/}
        old_name_ok "$name" || continue
        kb=$(du -sk "$d" 2>/dev/null | cut -f1)
        is_dec "$kb" || kb=0
        img=unknown
        mk="$d/.oneos_stage"
        if [ -f "$mk" ] && [ ! -L "$mk" ]; then
            i=$(sed -n 's/^  "image": "\([a-z0-9-]*\)",$/\1/p' "$mk")
            is_id "$i" && img=$i
        fi
        data=0
        [ -d "$d/data" ] && data=1
        busy=0
        { [ -n "$(mounted_anywhere "$d")" ] || [ -n "$(backed_by_files_in "$d")" ] || session_this_boot "$d"; } && busy=1
        say "@@RESULT old $name $kb $img $data $busy"
        count=$((count + 1))
    done
    say "@@OK old-list $count"
}
# The only deletion of user data in this script, and its audited exception
# (StageAudit): OLDDIR is exactly $OLD_PARENT/<checked name>, TRASH its
# oneos.trash-<epoch> sibling, rm -rf only on "$TRASH". purge and remove
# (each copy, and the stage once it is renamed to one) both go through it.
purge_one() { # <name>, already old_name_ok
    asked=$1
    # Listed under its name up to 0.3.6 and renamed since (migrate_legacy).
    case "$1" in
        lineage_stage.*)
            if [ ! -e "$OLD_PARENT/$1" ] && [ ! -L "$OLD_PARENT/$1" ] && [ -d "$OLD_PARENT/oneos.${1#lineage_stage.}" ]; then
                set -- "oneos.${1#lineage_stage.}"
                old_name_ok "$1" || usage "purge: '$1' is not an old stage name"
            fi
            ;;
    esac
    OLDDIR="$OLD_PARENT/$1"
    old_checks "$OLDDIR"
    kb=$(du -sk "$OLDDIR" 2>/dev/null | cut -f1)
    is_dec "$kb" || kb=0
    case "$1" in
        oneos.trash-*|lineage_stage.trash-*) TRASH="$OLDDIR" ;;
        *)
            TRASH="$OLD_PARENT/oneos.trash-$(date +%s)"
            [ -e "$TRASH" ] && TRASH="$TRASH-$$"
            step "rename $1"
            mv "$OLDDIR" "$TRASH" || die "could not rename ${OLDDIR#$T}"
            ;;
    esac
    # Again on the new name: nothing may have appeared in between.
    old_checks "$TRASH"
    step "delete ${TRASH#$T}"
    rm -rf "$TRASH" || true
    [ ! -e "$TRASH" ] || die "could not delete all of ${TRASH#$T}; it stays as ${TRASH##*/}"
    say "@@RESULT purged $asked $kb"
}
do_purge() {
    [ $# -eq 1 ] || usage "purge <name>"
    old_name_ok "$1" || usage "purge: '$1' is not an old stage name"
    mountinfo_ok
    purge_one "$1"
    say "@@OK purge $1"
}

# Everything OneOS put on the phone (0.4.25, Advanced > Remove OneOS data;
# owner: "remove the folders it creates ... clean stages, or whole OneOS
# folders"): every old copy, the stage with the guest's data, the session's
# log capture ($OLD_PARENT/oneos_logs) and the session's helper files in
# $OLD_PARENT. Every check comes first, for all of them, so it refuses before
# its first change: the stage as restore checks it (nothing mounted at or
# under it anywhere, no loop device on its files, no session running or one
# that never returned), no bridge up, each copy as purge checks it, and the log
# folder root's with nothing mounted in it. The log folder and the helper files
# are then moved into the stage (the only writes outside it: $LOGS and $HELPER,
# exactly these names, StageAudit); the copies are purged, and the stage is
# renamed to an old copy and purged like one (purge_one checks again before and
# after its rename). Nothing else in /data/local/tmp is touched. This script
# runs on from its open file once its folder is gone.
do_remove() {
    [ $# -eq 0 ] || usage "remove"
    mountinfo_ok
    restore_checks "$STAGE"
    b=$(bridged | head -n 3 | tr '\n' ' ')
    [ -z "$b" ] || refuse "still bridged from a session: $b- restart the phone first"
    copies=""
    for d in "$OLD_PARENT"/oneos.old-* "$OLD_PARENT"/oneos.trash-* "$OLD_PARENT"/lineage_stage.old-* "$OLD_PARENT"/lineage_stage.trash-*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        old_name_ok "${d##*/}" || continue
        old_checks "$d"
        copies="$copies ${d##*/}"
    done
    LOGS="$OLD_PARENT/oneos_logs"
    if [ -e "$LOGS" ] || [ -L "$LOGS" ]; then
        [ -d "$LOGS" ] && [ ! -L "$LOGS" ] && [ "$(stat -c %u "$LOGS" 2>/dev/null)" = "$ROOT_UID" ] ||
            refuse "${LOGS#$T} is not a root-owned folder"
        m=$(mounted_anywhere "$LOGS" | head -n 3 | tr '\n' ' ')
        [ -z "$m" ] || refuse "something is mounted in ${LOGS#$T}: $m- restart the phone first"
    fi
    kb=$(du -sk "$STAGE" 2>/dev/null | cut -f1)
    is_dec "$kb" || kb=0
    mkdir_mine "$STAGE/removed" || die "could not make the stage's removed folder"
    if [ -d "$LOGS" ]; then
        step "move ${LOGS#$T} into the stage"
        mv "$LOGS" "$STAGE/removed/" || die "could not move ${LOGS#$T} into the stage"
    fi
    for HELPER in "$OLD_PARENT/adb_watchdog.sh" "$OLD_PARENT/adb_watchdog.log" "$OLD_PARENT/ims_watchdog.sh" "$OLD_PARENT/ims_watchdog.log" "$OLD_PARENT/ui_activator.log" "$OLD_PARENT/restore_app.log"; do
        [ -f "$HELPER" ] || [ -L "$HELPER" ] || continue
        mv "$HELPER" "$STAGE/removed/" || die "could not move ${HELPER#$T} into the stage"
    done
    for c in $copies; do purge_one "$c"; done
    OLD="$STAGE.old-$(date +%s)"
    [ -e "$OLD" ] && OLD="$OLD-$$"
    [ ! -e "$OLD" ] || die "${OLD#$T} exists already; the copies are gone, the stage stays"
    step "aside ${STAGE#$T}"
    mv "$STAGE" "$OLD" || die "could not move the stage aside; the copies are gone, the stage stays"
    purge_one "${OLD##*/}"
    say "@@RESULT removed $kb"
    say "@@OK remove"
}

# One system only (0.5.09; owner: "remove only one OS or its data and start
# fresh ... as simple as clicking the hero card or its 3dot button"). Both run
# on the idle, prepared stage only, with the checks restore and purge use, and
# refuse, having changed nothing, while a session is starting, running or never
# returned, anything of one is mounted or bridged, or one ran in this boot
# (purge_one's rule: restart the phone first). Old copies, the log capture and
# the downloaded system files are never touched.
#   remove-system: the system set up now, with its apps and data, goes; the
#                  stage is renamed to its $OLD sibling, a new stage with only
#                  bin/oneos_root.sh (as begin aside makes it) takes its place,
#                  and purge_one deletes the renamed one.
#   reset-data:    the system stays set up; only its apps, accounts and
#                  settings ($STAGE/data) go: moved into a new $OLD folder that
#                  purge_one deletes. The next start is a first start
#                  (oneos_switch.sh makes $STAGE/data again).
one_system_checks() {
    read_marker || refuse "no system is set up"
    idle_or_refuse
    restore_checks "$STAGE"
    if session_this_boot "$STAGE"; then refuse "this system ran since the phone started - restart the phone first, then try again"; fi
}
do_remove_system() {
    [ $# -eq 0 ] || usage "remove-system"
    one_system_checks
    self_sum=$(sha "$SELF")
    OLD="$STAGE.old-$(date +%s)"
    [ -e "$OLD" ] && OLD="$OLD-$$"
    [ ! -e "$OLD" ] || refuse "${OLD#$T} exists already"
    step "aside ${STAGE#$T}"
    mv "$STAGE" "$OLD" || die "could not move the stage aside; nothing was removed"
    mkdir "$STAGE" && own "$STAGE" 0755 && mkdir "$STAGE/bin" && own "$STAGE/bin" 0755 ||
        die "could not make a new stage; the system stays as the old copy ${OLD##*/}"
    cp "$OLD/bin/oneos_root.sh" "$STAGE/bin/.oneos_root.sh.new" && own "$STAGE/bin/.oneos_root.sh.new" 0755 &&
        [ "$(sha "$STAGE/bin/.oneos_root.sh.new")" = "$self_sum" ] &&
        mv -f "$STAGE/bin/.oneos_root.sh.new" "$STAGE/bin/oneos_root.sh" ||
        die "could not install the root script in the new stage; the system stays as the old copy ${OLD##*/}"
    purge_one "${OLD##*/}"
    say "@@OK remove-system $M_IMAGE"
}
do_reset_data() {
    [ $# -eq 0 ] || usage "reset-data"
    one_system_checks
    [ ! -L "$STAGE/data" ] || refuse "${STAGE#$T}/data is a link"
    if [ ! -e "$STAGE/data" ]; then
        say "@@RESULT purged none 0"
        say "@@OK reset-data $M_IMAGE"
        return 0
    fi
    [ -d "$STAGE/data" ] || refuse "${STAGE#$T}/data is not a folder"
    OLD="$STAGE.old-$(date +%s)"
    [ -e "$OLD" ] && OLD="$OLD-$$"
    [ ! -e "$OLD" ] || refuse "${OLD#$T} exists already"
    mkdir "$OLD" && own "$OLD" 0700 || die "could not make ${OLD#$T}; nothing was removed"
    step "move the system's apps and data out of the stage"
    mv "$STAGE/data" "$OLD/data" || die "could not move the data out of the stage; nothing was removed"
    purge_one "${OLD##*/}"
    say "@@OK reset-data $M_IMAGE"
}

# Fingerprints added in guest systems (0.5.57, owner: "an option ... to remove it even after removing the OS"): a
# guest that enrols its own fingerprints keeps them under a secure user One UI never owns (uid 90, OneOSGuestFp), and
# they outlive the system they were added in. guest-fp-clear removes exactly that user: the fingerprint driver's
# files in its User_90 folders (the files only, never User_0 or any other user) and gatekeeper's record of uid 90
# (IGateKeeperService.clearSecureUserId, transaction 5), then the current stage's own list and handle when that guest
# enrols its own. One UI's fingerprints are not touched. Refused while a session starts or runs.
do_guest_fp_clear() {
    [ $# -eq 0 ] || usage "guest-fp-clear"
    if session_starting ""; then refuse "a session is starting or running: return to One UI first"; fi
    gfn=0
    for GFP in "$DATA/vendor/biometrics/fp/User_90/"* "$DATA/vendor/biometrics/info/User_90/"*; do
        [ -f "$GFP" ] && [ ! -L "$GFP" ] || continue
        rm -f "$GFP" && gfn=$((gfn + 1))
    done
    gk=0
    [ -n "$T" ] || { service call android.service.gatekeeper.IGateKeeperService 5 i32 90 > /dev/null 2>&1 && gk=1; }
    gfl=0
    if [ -f "$STAGE/data/system/oneos_guest_fp_own" ]; then
        for GFS in "$STAGE/data/system/users/0/settings_fingerprint.xml" "$STAGE/data/system/users/0/settings_fingerprint_0.xml" "$STAGE/data/system/oneos_guest_fp_handle"; do
            [ -f "$GFS" ] && [ ! -L "$GFS" ] || continue
            rm -f "$GFS" && gfl=$((gfl + 1))
        done
    fi
    say "@@RESULT guest-fp $gfn $gk $gfl"
    say "@@OK guest-fp-clear"
}

# An app's kernel tool (0.5.10; owner: "rather than asking the users to
# uninstall ... disable it", and turn it back on when they choose). The S24
# family's kernel panicked in free_pipe_info while a store app's native helper
# (libtimer.so from its lib folder) ran; the switch refuses while it runs
# (oneos_switch.sh). tool-app off <pkg> disables only an app whose libtimer.so
# runs now (pm disable-user: the app and its data stay, nothing is removed; its
# tool stops, which may restart the phone once, as an uninstall would) and
# records it in $STAGE/tool_apps first, so the record outlives such a restart.
# tool-app on <pkg> enables only an app that record names and drops it from
# the record. tool-app list prints the record. No other app is ever touched.
tool_running() { # <pkg>: whether its libtimer.so runs now
    for ex in "$PROC"/[0-9]*/exe; do
        t=$(ls -l "$ex" 2>/dev/null | sed -n 's/.* -> //p')
        case "$t" in "/data/app/"*"/$1-"*"/lib/"*"/libtimer.so") return 0 ;; esac
    done
    return 1
}
tool_pids() { # <pkg>: the pids whose program is its libtimer.so
    for ex in "$PROC"/[0-9]*/exe; do
        t=$(ls -l "$ex" 2>/dev/null | sed -n 's/.* -> //p')
        case "$t" in "/data/app/"*"/$1-"*"/lib/"*"/libtimer.so") p=${ex%/exe}; echo "${p##*/}" ;; esac
    done
}
tool_files() { # <pkg>: the libtimer.so files its running tools were started from, once each
    for ex in "$PROC"/[0-9]*/exe; do
        t=$(ls -l "$ex" 2>/dev/null | sed -n 's/.* -> //p')
        case "$t" in "/data/app/"*"/$1-"*"/lib/"*"/libtimer.so") echo "$t" ;; esac
    done | sort -u
}
do_tool_app() {
    case "${1:-}" in
        list)
            [ $# -eq 1 ] || usage "tool-app list"
            if [ -f "$STAGE/tool_apps" ] && mine "$STAGE/tool_apps"; then
                while read -r t; do is_package "$t" && say "@@RESULT tool_app $t"; done < "$STAGE/tool_apps"
            fi
            say "@@OK tool-app list"
            return 0 ;;
        off|on) [ $# -eq 2 ] && is_package "$2" || usage "tool-app ${1:-} <package>" ;;
        *) usage "tool-app <off|on> <package> | tool-app list" ;;
    esac
    [ ! -e "$STAGE/tool_apps" ] || { [ -f "$STAGE/tool_apps" ] && mine "$STAGE/tool_apps"; } || refuse "${STAGE#$T}/tool_apps is not root's own file"
    part="$STAGE/.tool_apps.new"
    if [ "$1" = off ]; then
        # Only a session that runs now stops it (a refused switch a moment ago leaves no snapshot).
        if [ -f "$STAGE/persist_session.active" ] && [ "$(sed -n 's/^boot_id=//p' "$STAGE/persist_session.active" | head -n 1)" = "$(boot_id)" ]; then
            refuse "a session is running: return to One UI first"
        fi
        tool_running "$2" || refuse "$2 runs no kernel tool now; nothing was changed"
        { [ -f "$STAGE/tool_apps" ] && grep -v -x -F "$2" "$STAGE/tool_apps"; echo "$2"; } > "$part" && own "$part" 0644 && mv -f "$part" "$STAGE/tool_apps" ||
            die "could not record $2"
        files=$(tool_files "$2")
        step "disable $2"
        pm disable-user --user 0 "$2" > /dev/null 2>&1 || die "pm could not turn $2 off"
        # 0.5.19 (owner: it "keeps coming back ... even after they manually disable the app", "works only if
        # they uninstall"): the tool is a program in the app's lib folder, started by something outside the
        # app (it runs as the shell user), so a disabled app's tool still started at the next boot. Its
        # libtimer.so loses its execute bits while the app is off (nothing can start it, as after an
        # uninstall; the app and its data stay); tool-app on gives the recorded mode back.
        for f in $files; do
            [ -f "$T$f" ] && [ ! -L "$T$f" ] || continue
            m=$(stat -c %a "$T$f" 2>/dev/null) || continue
            { [ -f "$STAGE/tool_app_files" ] && awk -v f="$f" '$3 != f' "$STAGE/tool_app_files"; echo "$2 $m $f"; } > "$STAGE/.tool_app_files.new" &&
                own "$STAGE/.tool_app_files.new" 0644 && mv -f "$STAGE/.tool_app_files.new" "$STAGE/tool_app_files" ||
                die "could not record $f"
            TOOLF="$T$f"
            chmod 0 "$TOOLF" || die "could not take the execute bits off $f"
            step "no exec ${f##*/} ($m -> 0)"
        done
        # 0.5.17 (owner: Turn it off "is just bringing them back to start"): the app's tool runs as root,
        # outside the app's own processes, so pm's force-stop leaves it running and the next switch is
        # refused again (a tester: "su -c 'pm disable com.roottimer.app' didn't work"). Stop it too, only
        # the process whose program is that app's libtimer.so; this may restart the phone once.
        if [ "$PROC" = /proc ]; then
            step "stop $2's kernel tool"
            for pid in $(tool_pids "$2"); do kill -s KILL "$pid" 2>/dev/null; done
            tool_running "$2" && die "$2 is off, but its kernel tool still runs: restart the phone, then switch"
        fi
        say "@@OK tool-app off $2"
    else
        [ -f "$STAGE/tool_apps" ] && grep -q -x -F "$2" "$STAGE/tool_apps" || refuse "OneOS did not turn $2 off; nothing was changed"
        step "enable $2"
        pm enable --user 0 "$2" > /dev/null 2>&1 || die "pm could not turn $2 on"
        if [ -f "$STAGE/tool_app_files" ] && mine "$STAGE/tool_app_files"; then
            while read -r rp rm rf; do
                [ "$rp" = "$2" ] || continue
                case "$rm" in [0-7][0-7][0-7]) ;; *) continue ;; esac
                case "$rf" in "/data/app/"*"/$2-"*"/lib/"*"/libtimer.so") ;; *) continue ;; esac
                TOOLF="$T$rf"
                [ -f "$TOOLF" ] && [ ! -L "$TOOLF" ] && chmod "$rm" "$TOOLF" && step "exec ${rf##*/} back ($rm)"
            done < "$STAGE/tool_app_files"
            { awk -v p="$2" '$1 != p' "$STAGE/tool_app_files"; true; } > "$STAGE/.tool_app_files.new" && own "$STAGE/.tool_app_files.new" 0644 &&
                mv -f "$STAGE/.tool_app_files.new" "$STAGE/tool_app_files" || die "could not update the file record"
        fi
        { grep -v -x -F "$2" "$STAGE/tool_apps"; true; } > "$part" && own "$part" 0644 && mv -f "$part" "$STAGE/tool_apps" || die "could not update the record"
        say "@@OK tool-app on $2"
    fi
}

# Use a set-aside stage again (0.4.10). Like purge's checks, but a session
# earlier in this boot that returned is fine (session_this_boot would refuse
# it): only a session still running or one that never returned stops it.
restore_checks() { # <path>
    d=$1
    [ -d "$d" ] && [ ! -L "$d" ] && [ "$(stat -c %u "$d" 2>/dev/null)" = "$ROOT_UID" ] ||
        refuse "${d#$T} is not a root-owned folder"
    m=$(mounted_anywhere "$d" | head -n 3 | tr '\n' ' ')
    [ -z "$m" ] || refuse "something is mounted in ${d#$T}: $m- return to One UI, or restart the phone"
    l=$(backed_by_files_in "$d" | tr '\n' ' ')
    [ -z "$l" ] || refuse "a loop device uses a file in ${d#$T}: $l- restart the phone first"
    [ ! -f "$d/persist_session.active" ] || refuse "${d#$T} holds a session that never returned: restore One UI's settings first (Last session)"
    if [ -f "$d/guest_props.boot" ] && [ "$(cat "$d/guest_props.boot" 2>/dev/null)" = "$(boot_id)" ]; then
        refuse "${d#$T} has a session running"
    fi
}
do_restore() {
    [ $# -eq 1 ] || usage "restore <name>"
    case "$1" in oneos.old-*) ;; *) usage "restore: '$1' is not a set-aside stage (oneos.old-<time>)" ;; esac
    old_name_ok "$1" || usage "restore: '$1' is not an old stage name"
    mountinfo_ok
    RFROM="$OLD_PARENT/$1"
    [ "$RFROM" != "$STAGE" ] || refuse "that is the active stage"
    [ -f "$RFROM/.oneos_stage" ] && [ ! -L "$RFROM/.oneos_stage" ] || refuse "$1 has no stage marker: OneOS did not set it up"
    [ -d "$RFROM/bin" ] && [ ! -L "$RFROM/bin" ] || refuse "$1 has no bin folder: not a whole stage"
    mine "$RFROM" && mine "$RFROM/bin" || refuse "$1 or its bin folder is not root's alone (writable by others)"
    b=$(bridged | head -n 3 | tr '\n' ' ')
    [ -z "$b" ] || refuse "still bridged from a session: $b- restart the phone first"
    restore_checks "$RFROM"
    restore_checks "$STAGE"
    OLD="$STAGE.old-$(date +%s)"
    [ -e "$OLD" ] && OLD="$OLD-$$"
    [ ! -e "$OLD" ] || refuse "${OLD#$T} exists already"
    step "aside ${STAGE#$T}"
    mv "$STAGE" "$OLD" || die "could not move the stage aside"
    step "restore $1"
    if ! mv "$RFROM" "$STAGE"; then
        mv "$OLD" "$STAGE" || die "could not restore $1, nor put the stage back from ${OLD#$T}"
        die "could not restore $1; the stage is as it was"
    fi
    say "@@RESULT restored $1 ${OLD##*/}"
    say "@@OK restore $1"
}

# --- The names up to app 0.3.6 ------------------------------------------------
# The stage was lineage_stage (the name OneLineage gave it), its copies
# lineage_stage.old-<epoch>[-<pid>] and lineage_stage.trash-<epoch>. Before its
# verb, every run renames them to the OneOS names with the same suffix, each
# one only while it is idle (legacy_busy: nothing mounted at or under it in any
# mount table root can read, no loop device on a file in it, no bridge up, no
# session of this boot) and only while the new name is free. The launcher runs
# this script from the old stage while there is no new one. A copy that cannot
# be renamed yet keeps its name (old-list and purge take both). The stage:
#   stage  (the verbs that use it) refuse while it cannot be renamed, and while
#          both lineage_stage and oneos exist;
#   copies (old-list, purge: they never touch the stage) go on, from the old
#          stage while it cannot be renamed.
# The only writes are the two mv below, from $LEGACY or a checked
# lineage_stage.* name to its OneOS name (StageAudit).
legacy_busy() { # <path>: why it cannot be renamed now; nothing when it is idle
    lb=$(mounted_anywhere "$1" | head -n 3 | tr '\n' ' ')
    [ -z "$lb" ] || { say "something is mounted in it: $lb"; return 0; }
    lb=$(backed_by_files_in "$1" | tr '\n' ' ')
    [ -z "$lb" ] || { say "a loop device uses a file in it: $lb"; return 0; }
    lb=$(bridged | head -n 3 | tr '\n' ' ')
    [ -z "$lb" ] || { say "still bridged from a session: $lb"; return 0; }
    if session_this_boot "$1"; then say "it had a session in this boot"; fi
    return 0
}
migrate_legacy() { # <stage|copies>
    lm=0
    for lp in "$LEGACY" "$OLD_PARENT"/lineage_stage.old-* "$OLD_PARENT"/lineage_stage.trash-*; do
        [ -d "$lp" ] && [ ! -L "$lp" ] && lm=1
    done
    [ "$lm" = 1 ] || return 0
    mountinfo_ok
    for MFROM in "$OLD_PARENT"/lineage_stage.old-* "$OLD_PARENT"/lineage_stage.trash-*; do
        [ -d "$MFROM" ] && [ ! -L "$MFROM" ] || continue
        mn=${MFROM##*/}
        old_name_ok "$mn" && [ "$(stat -c %u "$MFROM" 2>/dev/null)" = "$ROOT_UID" ] || continue
        MTO="$OLD_PARENT/oneos.${mn#lineage_stage.}"
        if [ -e "$MTO" ] || [ -L "$MTO" ]; then
            say "@@INFO $mn keeps its name: ${MTO##*/} exists"
            continue
        fi
        why=$(legacy_busy "$MFROM")
        if [ -n "$why" ]; then
            say "@@INFO $mn keeps its name for now: $why"
            continue
        fi
        if mv "$MFROM" "$MTO"; then say "@@INFO renamed $mn to ${MTO##*/}"; else say "@@INFO could not rename $mn"; fi
    done
    [ -d "$LEGACY" ] && [ ! -L "$LEGACY" ] || return 0
    if [ -e "$STAGE" ] || [ -L "$STAGE" ]; then
        both="both ${STAGE#$T} and ${LEGACY#$T} (the stage's path up to OneOS 0.3.6) are on this phone, and OneOS uses one stage: move the one you do not need out of /data/local/tmp as root (or rename it to ${STAGE#$T}.old-<time> to see it under Old copies), then try again"
        [ "$1" = copies ] || refuse "$both"
        say "@@INFO $both"
        return 0
    fi
    why=$(legacy_busy "$LEGACY")
    [ -n "$why" ] || [ "$(stat -c %u "$LEGACY" 2>/dev/null)" = "$ROOT_UID" ] || why="it is not root's folder"
    if [ -n "$why" ]; then
        [ "$1" = copies ] || refuse "the stage is still at ${LEGACY#$T}, its path up to OneOS 0.3.6, and cannot be renamed to ${STAGE#$T} now ($why) - restart the phone first"
        say "@@INFO the stage stays at ${LEGACY#$T} for now: $why"
        STAGE="$LEGACY"
        return 0
    fi
    step "rename ${LEGACY#$T} to ${STAGE#$T}"
    mv "$LEGACY" "$STAGE" || die "could not rename ${LEGACY#$T} to ${STAGE#$T}"
    [ "$SELF" != "$LEGACY/bin/oneos_root.sh" ] || SELF="$STAGE/bin/oneos_root.sh"
    say "@@INFO renamed the stage ${LEGACY#$T} to ${STAGE#$T}"
}

# The app's own update (0.4.41). The app downloaded the APK of its GitHub
# release into its files (oneos-update/OneOS.apk) and checked it: the SHA-256
# update.json names, its own signing certificate, a higher versionCode. Root
# copies it into the stage, checks its size and hash again and hands it to pm
# with the app's package name: pm refuses another package, another signing key
# and an older version. The install kills the app, so this shell leaves the
# app's cgroup first and opens OneOS again when pm is done.
do_selfupdate() {
    [ $# -eq 3 ] || usage "selfupdate <bytes> <sha256> <versionCode>"
    bytes=$1 sum=$2 code=$3
    is_dec "$bytes" && is_hex64 "$sum" && is_dec "$code" || usage "selfupdate $*"
    ge 268435456 "$bytes" || refuse "the update is too large"
    # The one read outside the stage (StageAudit): the app's own download, never written.
    upsrc="$DATA/user/0/$APP_PACKAGE/files/oneos-update/OneOS.apk"
    [ -f "$upsrc" ] && [ ! -L "$upsrc" ] || refuse "the downloaded update is not in the app's files"
    upd="$STAGE/update"
    mkdir_mine "$upd" || die "could not make the stage's update folder"
    rm -f "$upd"/OneOS-*.apk
    upapk="$STAGE/update/OneOS-$code.apk"
    step "copy the update"
    cat "$upsrc" > "$upapk" || { rm -f "$upapk"; die "could not copy the update"; }
    got=$(stat -c %s "$upapk")
    [ "$got" = "$bytes" ] || { rm -f "$upapk"; refuse "the update has $got of $bytes bytes"; }
    [ "$(sha "$upapk")" = "$sum" ] || { rm -f "$upapk"; refuse "the update does not match its SHA-256"; }
    own "$upapk" 0644 || die "could not keep the update"
    [ -z "$T" ] || refuse "test root: the update was checked, nothing was installed"
    # The app may be gone before the last line: writing to it must not end this shell.
    trap '' PIPE
    echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    step "install $code"
    echo "=== OneOS app update to $code $(date '+%F %T') ===" >> "$STAGE/selfupdate.log"
    pm install -r --pkg "$APP_PACKAGE" "$upapk" > "$upd/pm.out" 2>&1
    out=$(cat "$upd/pm.out")
    printf '%s\n' "$out" >> "$STAGE/selfupdate.log"
    rm -f "$upapk"
    case "$out" in *Success*) ;; *) refuse "pm: $(printf '%s\n' "$out" | tail -n 1)" ;; esac
    am start -n "$APP_PACKAGE/.ui.MainActivity" >> "$STAGE/selfupdate.log" 2>&1
    say "@@OK selfupdate $code"
}

# One verb at a time on the stage (0.4.71). A root verb outlives the app that started it (an app
# update kills the app; keep-raw then keeps hashing 12 GB for minutes): without a lock a setup or a
# launch of the new app could run beside it, and the old keep-raw, receive or begin could move or
# delete system.raw under them (0.4.69 A54 204aa0f8, two app updates at 02:40, then system.raw gone
# 28 s after a launch that had checked it). The lock is a file in the stage's bin folder holding
# the pid, made with noclobber; one whose pid is no longer this script is stale and taken over.
take_lock() {
    LOCK="$STAGE/bin/.lock"
    if ! ( set -C; echo $$ > "$LOCK" ) 2>/dev/null; then
        p=$(cat "$LOCK" 2>/dev/null)
        if is_dec "$p" && [ "$p" != "$$" ] && tr '\000' ' ' < "$PROC/$p/cmdline" 2>/dev/null | grep -q -F oneos_root; then
            refuse "another OneOS step is still running (pid $p): wait for it to end, or restart the phone"
        fi
        rm -f "$LOCK"
        ( set -C; echo $$ > "$LOCK" ) 2>/dev/null || refuse "another OneOS step is starting: try again"
    fi
    trap 'rm -f "$LOCK"' EXIT
}

# --- Experimental guest root / modules -----------------------------------------
guest_state() {
    is_id "$1" || usage "guest image"
    [ -f "$STAGE/.oneos_stage" ] || refuse "prepare this system first"
    read_marker || refuse "the prepared system marker is invalid"
    [ "$M_IMAGE" = "$1" ] || refuse "the prepared system is different"
    mountinfo_ok
    if [ "${2:-}" = status ]; then
        [ ! -L "$STAGE/data/oneos_root" ] || refuse "guest root state contains a symlink"
        return 0
    fi
    [ -z "$(mounted_under "$STAGE")" ] || refuse "the guest is running or mounted"
    for p in "$STAGE/data" "$STAGE/data/oneos_root" "$STAGE/data/oneos_root/adb" "$STAGE/data/oneos_root/adb/modules_update"; do
        [ ! -L "$p" ] || refuse "guest root state contains a symlink"
        [ ! -e "$p" ] || [ -d "$p" ] || refuse "guest root state is not a folder"
        [ -d "$p" ] || mkdir "$p" || die "cannot create guest root state"
    done
}
do_guest_runtime() {
    [ $# = 2 ] || usage "guest-runtime image action"
    guest_state "$1" "$2"
    case "$2" in
        enable) printf '' > "$STAGE/data/oneos_root/enabled" ;;
        disable) rm -f "$STAGE/data/oneos_root/enabled" ;;
        status) ;;
        select-*)
            provider=${2#select-}
            case "$provider" in ''|*[!A-Za-z0-9._-]*|.*) usage "framework id" ;; esac
            if [ "$provider" != zygisk_vector ]; then
                [ -f "$STAGE/data/oneos_root/adb/modules/$provider/.oneos-framework" ] || [ -f "$STAGE/data/oneos_root/adb/modules_update/$provider/.oneos-framework" ] || refuse "import this framework first"
            fi
            printf '%s\n' "$provider" > "$STAGE/data/oneos_root/framework"
            for m in "$STAGE/data/oneos_root/adb/modules/$provider" "$STAGE/data/oneos_root/adb/modules_update/$provider"; do
                [ -d "$m" ] && [ ! -L "$m" ] || continue
                [ ! -L "$m/disable" ] || refuse "module flag is a symlink"
                rm -f "$m/disable"
            done
            ;;
        *) usage "guest runtime action" ;;
    esac
    if [ -f "$STAGE/data/oneos_root/enabled" ]; then say "@@RESULT enabled"; else say "@@RESULT disabled"; fi
    selected=zygisk_vector; [ ! -f "$STAGE/data/oneos_root/framework" ] || selected=$(cat "$STAGE/data/oneos_root/framework")
    say "@@RESULT selected $selected"
    if [ -x "$STAGE/guest_root" ] && [ -f "$STAGE/guest_vector.bundle" ] && [ -f "$STAGE/guest_manager.apk" ]; then
        say "@@RESULT runtime-ready"
    fi
    for base in modules modules_update; do
        for m in "$STAGE/data/oneos_root/adb/$base/"*; do
            [ -d "$m" ] && [ ! -L "$m" ] || continue
            say "@@RESULT module ${m##*/} $base"
            kind=module
            if [ -f "$m/.oneos-framework" ]; then
                kind=$(cat "$m/.oneos-framework")
                say "@@RESULT framework ${m##*/} $kind"
            fi
            enabled=1; [ ! -f "$m/disable" ] || enabled=0
            namehex=$(sed -n 's/^name=//p' "$m/module.prop" | head -n 1 | head -c 256 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            deschex=$(sed -n 's/^description=//p' "$m/module.prop" | head -n 1 | head -c 1024 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            verhex=$(sed -n 's/^version=//p' "$m/module.prop" | head -n 1 | head -c 128 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            authorhex=$(sed -n 's/^author=//p' "$m/module.prop" | head -n 1 | head -c 256 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            codehex=$(sed -n 's/^versionCode=//p' "$m/module.prop" | head -n 1 | head -c 32 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            updatehex=$(sed -n 's/^updateJson=//p' "$m/module.prop" | head -n 1 | head -c 1024 | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
            caps=""
            [ ! -f "$m/action.sh" ] || caps=action
            [ ! -f "$m/webroot/index.html" ] || caps="${caps:+$caps,}webui"
            caps=${caps:--}
            removed=0; [ ! -f "$m/remove" ] || removed=1
            say "@@RESULT module-info ${m##*/} $enabled $base $kind ${verhex:--} ${namehex:--} ${deschex:--} ${authorhex:--} ${codehex:--} ${updatehex:--} $caps $removed"
            if [ -f "$m/.oneos-disabled-reason" ] && [ ! -L "$m/.oneos-disabled-reason" ]; then
                reasonhex=$(head -c 180 "$m/.oneos-disabled-reason" | tr -d '\r\n' | od -An -v -tx1 | tr -d ' \n')
                [ -z "$reasonhex" ] || say "@@RESULT module-reason ${m##*/} $base $reasonhex"
            fi
        done
    done
    say "@@OK guest-runtime"
}
do_guest_module_state() {
    [ $# = 3 ] || usage "guest-module-state image module on-or-off"
    guest_state "$1"
    case "$2" in ''|*[!A-Za-z0-9._-]*|.*) usage "module id" ;; esac
    case "$3" in on|off|remove|restore) ;; *) usage "module state" ;; esac
    if [ "$3" = remove ] || [ "$3" = restore ]; then
        selected=zygisk_vector; [ ! -f "$STAGE/data/oneos_root/framework" ] || selected=$(cat "$STAGE/data/oneos_root/framework")
        [ "$2" != "$selected" ] || refuse "select another framework before removing this one"
    fi
    changed=0
    for m in "$STAGE/data/oneos_root/adb/modules/$2" "$STAGE/data/oneos_root/adb/modules_update/$2"; do
        [ -d "$m" ] && [ ! -L "$m" ] || continue
        case "$3" in
            on|off)
                if [ -f "$m/.oneos-framework" ] && [ "$3" = on ]; then
                    selected=zygisk_vector; [ ! -f "$STAGE/data/oneos_root/framework" ] || selected=$(cat "$STAGE/data/oneos_root/framework")
                    [ "$2" = "$selected" ] || refuse "select this framework on the pre-boot page first"
                fi
                [ ! -L "$m/disable" ] || refuse "module flag is a symlink"
                if [ "$3" = on ]; then
                    [ ! -L "$m/.oneos-disabled-reason" ] || refuse "module flag is a symlink"
                    rm -f "$m/disable" "$m/.oneos-disabled-reason"
                else
                    printf '' > "$m/disable"
                fi ;;
            remove|restore)
                [ ! -L "$m/remove" ] || refuse "module flag is a symlink"
                if [ "$3" = remove ]; then printf '' > "$m/remove"; else rm -f "$m/remove"; fi ;;
        esac
        changed=1
    done
    [ "$changed" = 1 ] || refuse "module is not staged in this guest"
    say "@@OK guest-module-state $2 $3"
}
do_guest_module() {
    [ $# = 4 ] || usage "guest-module image id bytes sha256"
    guest_state "$1" "$2"
    case "$2" in ''|*[!A-Za-z0-9._-]*|.*|vector|oneos|zygisksu) usage "module id" ;; esac
    is_dec "$3" && ge 536870912 "$3" && is_hex64 "$4" || usage "module bundle size/hash"
    [ -x "$STAGE/guest_root" ] && mine "$STAGE/guest_root" || refuse "update the prepared system to this build first"
    [ ! -L "$STAGE/data/oneos_root/import.bundle" ] || refuse "module import is a symlink"
    rm -f "$STAGE/data/oneos_root/import.bundle"
    head -c "$3" > "$STAGE/data/oneos_root/import.bundle" || die "module transfer failed"
    [ "$(stat -c %s "$STAGE/data/oneos_root/import.bundle")" = "$3" ] && [ "$(sha "$STAGE/data/oneos_root/import.bundle")" = "$4" ] || { rm -f "$STAGE/data/oneos_root/import.bundle"; refuse "module bundle did not arrive intact"; }
    [ ! -L "$STAGE/data/oneos_root/adb/modules_update/$2" ] || { rm -f "$STAGE/data/oneos_root/import.bundle"; refuse "module update is a symlink"; }
    if [ -e "$STAGE/data/oneos_root/adb/modules_update/$2" ]; then
        to_attic "data/oneos_root/adb/modules_update/$2"
    fi
    mkdir "$STAGE/data/oneos_root/adb/modules_update/$2" || die "could not create module update"
    if ! "$STAGE/guest_root" --unpack "$STAGE/data/oneos_root/adb/modules_update/$2" < "$STAGE/data/oneos_root/import.bundle"; then
        rm -f "$STAGE/data/oneos_root/import.bundle"; to_attic "data/oneos_root/adb/modules_update/$2"; refuse "invalid module bundle"
    fi
    rm -f "$STAGE/data/oneos_root/import.bundle"
    [ "$(sed -n 's/^id=//p' "$STAGE/data/oneos_root/adb/modules_update/$2/module.prop" | head -n 1 | tr -d '\r')" = "$2" ] || { to_attic "data/oneos_root/adb/modules_update/$2"; refuse "module id does not match its bundle"; }
    if [ -f "$STAGE/data/oneos_root/adb/modules/$2/remove" ] && [ ! -L "$STAGE/data/oneos_root/adb/modules/$2/remove" ]; then
        rm -f "$STAGE/data/oneos_root/adb/modules/$2/remove"
    fi
    say "@@OK guest-module $2"
}

# --- Bring apps (0.4.75) ----------------------------------------------------
# Copy the chosen user apps' APKs and their One UI data into the guest's data
# tree ($STAGE/data/oneos_bring, which the guest reads at /data/oneos_bring), so
# the guest can start them already signed in (guest_start.sh's restore step lays
# the data over a fresh install at boot). One way, host -> guest: One UI's data
# is only READ here, every write is under $STAGE.
#
# The reads of One UI's app data are this script's audited exception
# (StageAudit): BCE and BDE are exactly the chosen package's two data folders
# (credential and device encrypted, bring_sources), BFROM the entries of each,
# and the only commands that take them are bring-collect's tests, its du and
# its two copies into the stage, and the one find of bring-status that looks
# for a file newer than the copy. They are named through init's root: the app's
# own mount namespace, which this shell may have inherited, hides every other
# app's data.
# Cache folders are left out (a login lives in databases/, shared_prefs/ and
# files/, not in cache). stdin is the package list the app sent
# (BringApps.manifest: one package name per line).
is_package() {
    case "$1" in ''|.*|*.|*[!A-Za-z0-9._]*|*..*) return 1 ;; esac
    case "$1" in *.*) return 0 ;; *) return 1 ;; esac
}

# Deletes one brought app's folder, or all of them, the way this script deletes
# any tree: the folder is renamed to an old copy's name beside the stage ($OLD)
# and purge_one deletes it after its checks. Returns 1, with nothing touched,
# when the folder is there but is not root's own (the guest can write its /data).
bring_drop() { # <the stage's bring folder, or one folder in it>
    [ -e "$1" ] || [ -L "$1" ] || return 0
    [ -d "$1" ] && mine "$1" || return 1
    OLD="$STAGE.old-$(date +%s)"
    [ -e "$OLD" ] && OLD="$OLD-$$"
    mv "$1" "$OLD" || die "could not move the brought apps aside"
    purge_one "${OLD##*/}"
}

# One UI's two data folders of $pkg (a name is_package accepted), read only.
# 0.5.31: while a session runs, the session's bridges cover these folders in One UI's namespace (and so in
# init's root) with the guest's copies; One UI's own are then read from the switch's read-only view of them
# (guest_prepare.sh, $T/mnt/oneos_oneui), which the guest never sees.
bring_sources() {
    if bring_view; then
        BCE="$T/mnt/oneos_oneui/data/$pkg"
        BDE="$T/mnt/oneos_oneui/user_de/0/$pkg"
    else
        BCE="$PROC/1/root$DATA/data/$pkg"
        BDE="$PROC/1/root$DATA/user_de/0/$pkg"
    fi
}
# Whether a session runs and its read-only view of One UI's folders is there.
bring_view() {
    { [ "$BRING_LIVE" = 1 ] || [ -s "$STAGE/guest_mntns" ]; } && [ -d "$T/mnt/oneos_oneui/app" ] && [ -d "$T/mnt/oneos_oneui/data" ]
}

# The first line of one of a brought app's mark files, plain characters only
# (the guest's restore script writes applied and failed).
bring_mark() {
    [ -f "$1" ] && [ ! -L "$1" ] || return 0
    head -n 1 "$1" 2>/dev/null | tr -c 'A-Za-z0-9 ._:,()=/\n-' ' ' | cut -c1-240
}

# What one session of this stage's data looks like to bring: the stage's data
# folder (root's) and the bring folder in it (root's alone, 0700).
bring_dirs() {
    if [ ! -d "$STAGE/data" ]; then
        mkdir "$STAGE/data" && own "$STAGE/data" 0755 || die "could not make the stage's data folder"
    fi
    # Root's alone: the copies keep One UI's owners, which mean other apps in the
    # guest. A folder there that is not root's own is not deleted: mkdir_mine
    # moves it aside.
    mkdir_mine "$STAGE/data/oneos_bring" && own "$STAGE/data/oneos_bring" 0700 || die "could not make the bring folder"
}

# Clears a folder in the bring folder before a copy takes its place. With the
# guest down (BRING_LIVE unset) that is bring_drop. While a session runs
# (bring-add) purge_one's checks would refuse, as the session's bridges are up,
# so the folder is only moved aside, inside the bring folder (root's alone), and
# the next verb that runs with the guest down deletes it.
BRING_LIVE=0
BRING_SYSTEM=0
bring_clearout() { # <a folder in the bring folder>
    if [ "$BRING_LIVE" = 1 ]; then bring_aside "$1"; else bring_drop "$1"; fi
}
bring_aside() { # <a folder in the bring folder>; 1 when it is not root's own
    [ -e "$1" ] || [ -L "$1" ] || return 0
    [ -d "$1" ] && mine "$1" || return 1
    mkdir_mine "$STAGE/data/oneos_bring/.aside" || die "could not make the aside folder"
    mv "$1" "$STAGE/data/oneos_bring/.aside/${1##*/}-$(date +%s)-$$" || die "could not move ${1##*/} aside"
}

# One package's copy, the same code for bring-collect (guest down, one run for
# every app of the list) and bring-add (a running session, one app). Each one is
# copied beside its place ($NEW) and swapped in when all of it is there, so the
# copy that waits for the guest stays whole when this run is cut short. since
# (before the first byte) and stamp (after the last, with the APK's path) are
# what bring-status compares One UI with, and stamp is what the guest marks as
# applied. Returns 0 when the copy is in place, 1 when the app was skipped (the
# reason is in BRING_WHY and said as an @@INFO line). The caller made
# $STAGE/data/oneos_bring (bring_dirs) and set NEW.
# A user app's base APK in One UI (0.5.22). With no session running, pm answers for One UI. While a session runs it
# answers from the other system's package manager (its services stand in for One UI's): an app installed only in
# One UI read as "not an installed user app" in Add apps (owner and users, 11-18). Then One UI's own folder under
# /data/app is read instead, /data/app/<random>/<package>-<random>/, the newest when an update left two. Only for a
# name is_package accepted.
apk_of() { # <package>
    if bring_view; then
        ls -td "$T"/mnt/oneos_oneui/app/*/"$1"-*/base.apk 2>/dev/null | head -n 1
    elif [ "$BRING_LIVE" = 1 ] || [ -s "$STAGE/guest_mntns" ]; then
        ls -td "$DATA"/app/*/"$1"-*/base.apk 2>/dev/null | head -n 1
    else
        pm path "$1" 2>/dev/null </dev/null | sed -n 's/^package://p' | head -n 1
    fi
}

# Only the host Package Manager can supply paths. For live requests it cannot be
# queried after handoff, so bring-catalog saves its answers outside guest data.
bring_system_records() {
    pm list packages -s -f -U --user 0 "$@" </dev/null | awk '
        /^package:\/[^ ]+ uid:[0-9]+$/ {
            uid = $2; sub(/^uid:/, "", uid)
            pkg = $1; sub(/^.*=/, "", pkg)
            path = $1; sub(/^package:/, "", path); sub(/=[^=]+$/, "", path)
            print pkg, uid, path
        }'
}

bring_system_path() {
    case "$1" in *[!A-Za-z0-9._~+=/-]*|*//*|*/.*|*/../*) return 1 ;; esac
    case "$1" in
        /data/app/*/*/*.apk) return 0 ;;
    esac
    _app_path=$1
    case "$_app_path" in /system/system_ext/*|/system/product/*|/system/vendor/*|/system/odm/*) _app_path=${_app_path#/system} ;; esac
    case "$_app_path" in
        /system/*|/system_ext/*|/product/*|/vendor/*|/odm/*) _app_path=${_app_path#/*/} ;;
        *) return 1 ;;
    esac
    case "$_app_path" in app/*.apk|priv-app/*.apk) return 0 ;; esac
    return 1
}

system_apk_of() {
    if [ "$BRING_LIVE" = 1 ] || [ -s "$STAGE/guest_mntns" ]; then
        _map="$STAGE/bring-system-apps"
        [ -f "$_map" ] && [ ! -L "$_map" ] && mine "$_map" || return 1
        awk -v p="$1" '$1 == p {print $2, $3; exit}' "$_map"
    else
        bring_system_records "$1" | awk -v p="$1" '$1 == p {print $2, $3; exit}'
    fi
}

# Resolve a system record to the host's APK, never to the bridged guest /data/app.
bring_resolve_system_apk() {
    _uid=${1%% *}
    _path=${1#* }
    is_dec "$_uid" && ge "$_uid" 10000 && ge 19999 "$_uid" && bring_system_path "$_path" || return 1
    case "$_path" in
        /data/app/*)
            if [ "$BRING_LIVE" = 1 ] || [ -s "$STAGE/guest_mntns" ]; then
                bring_view || return 1
                printf '%s\n' "$T/mnt/oneos_oneui/${_path#/data/}"
                return
            fi ;;
    esac
    printf '%s\n' "$T$_path"
}

bring_one() { # <a name is_package accepted>
    pkg=$1
    BRING_WHY=""
    dst="$STAGE/data/oneos_bring/$pkg"
    system_record=""
    if [ "$BRING_LIVE" != 1 ] || [ "$BRING_SYSTEM" = 1 ]; then
        system_record=$(system_apk_of "$pkg")
    fi
    system=0
    if [ -n "$system_record" ] || [ "$BRING_SYSTEM" = 1 ]; then
        system=1
        first=$(bring_resolve_system_apk "$system_record")
        BRING_WHY="no portable system APK available on One UI"
    else
        first=$(apk_of "$pkg")
        case "$first" in *..*) first="" ;; "$DATA"/app/*/*.apk|"$T"/mnt/oneos_oneui/app/*/*.apk) ;; *) first="" ;; esac
        BRING_WHY="not an installed user app"
    fi
    if [ ! -f "$first" ] || [ -L "$first" ]; then
        say "@@INFO $pkg: $BRING_WHY, skipped"
        return 1
    fi
    apkdir=${first%/*}
    # A flat system directory can contain independent APKs. Only a package's
    # own directory may contribute split APKs.
    set -- "$first"
    case "${apkdir##*/}" in app|priv-app) ;; *) set -- "$apkdir"/*.apk ;; esac
    # Room for it, and 2 GiB left for One UI afterwards. A system app brings its APKs only: its data
    # folders are not read, and the copies below skip them (BCE and BDE may still name the app before).
    if [ "$system" = 1 ]; then
        kb=$(du -sk "$@" 2>/dev/null | awk '{total += $1} END {print total + 0}')
    else
        bring_sources
        kb=$(du -sk "$apkdir" "$BCE" "$BDE" 2>/dev/null | awk '{total += $1} END {print total + 0}')
    fi
    free=$(stat -f -c '%a %S' "$DATA" 2>/dev/null)
    blocks=${free%% *}; block_size=${free#* }
    if ! { is_dec "$kb" && is_dec "$blocks" && is_dec "$block_size" && awk -v f="$blocks" -v b="$block_size" -v k="$kb" 'BEGIN { exit !(f * b / 1024 >= k + 2097152) }'; }; then
        BRING_WHY="not enough free space on the phone"
        say "@@INFO $pkg: $BRING_WHY, skipped"
        return 1
    fi
    # The app's turn: the screen names it while it is copied.
    step "$pkg"
    # What a run that was cut short left there goes first (a folder that is
    # not root's own is moved aside by mkdir_mine, never deleted).
    bring_clearout "$NEW" || true
    mkdir_mine "$NEW" && mkdir_mine "$NEW/apk" || die "could not make ${NEW#$T}"
    date +%s > "$NEW/since" || die "could not write in ${NEW#$T}"
    if [ "$system" = 1 ]; then
        printf '' > "$NEW/system" && own "$NEW/system" 0600 || die "could not mark the system app copy"
    fi
    for apk in "$@"; do
        [ -f "$apk" ] && [ ! -L "$apk" ] || continue
        name=${apk##*/}
        case "$name" in *[!A-Za-z0-9._-]*) continue ;; esac
        cat "$apk" > "$NEW/apk/$name" && own "$NEW/apk/$name" 0644 || die "could not copy $name of $pkg"
    done
    lost=0
    if [ "$system" = 0 ] && [ -d "$BCE" ] && [ ! -L "$BCE" ]; then
        mkdir_mine "$NEW/ce" || die "could not make ${NEW#$T}/ce"
        for BFROM in "$BCE"/* "$BCE"/.[!.]* "$BCE"/..?*; do
            [ -e "$BFROM" ] || [ -L "$BFROM" ] || continue
            case "${BFROM##*/}" in cache|code_cache) continue ;; esac
            cp -a "$BFROM" "$NEW/ce/" 2>/dev/null || lost=$((lost + 1))
        done
    elif [ "$system" = 0 ]; then
        lost=$((lost + 1))
    fi
    if [ "$system" = 0 ] && [ -d "$BDE" ] && [ ! -L "$BDE" ]; then
        mkdir_mine "$NEW/de" || die "could not make ${NEW#$T}/de"
        for BFROM in "$BDE"/* "$BDE"/.[!.]* "$BDE"/..?*; do
            [ -e "$BFROM" ] || [ -L "$BFROM" ] || continue
            case "${BFROM##*/}" in cache|code_cache) continue ;; esac
            cp -a "$BFROM" "$NEW/de/" 2>/dev/null || lost=$((lost + 1))
        done
    fi
    [ "$lost" = 0 ] || say "@@INFO $pkg: $lost of its data items could not be read; it may ask to sign in"
    printf '%s\n%s\n' "$(date +%s)" "$first" > "$NEW/stamp" || die "could not write in ${NEW#$T}"
    # The copy brought before goes only now that the new one is whole.
    if ! bring_clearout "$dst"; then
        BRING_WHY="its folder in the stage is not root's own"
        say "@@INFO $pkg: $BRING_WHY, skipped"
        return 1
    fi
    mv "$NEW" "$dst" || die "could not put the copy of $pkg in place"
    kb=$(du -sk "$dst" 2>/dev/null | cut -f1)
    is_dec "$kb" || kb=0
    say "@@RESULT brought $pkg $kb"
    return 0
}

do_bring_collect() {
    [ $# -eq 1 ] || usage "bring-collect <bytes>"
    is_dec "$1" && ge 65536 "$1" || usage "bring-collect size $1"
    read_marker || refuse "no system is set up (prepare one first)"
    idle_or_refuse
    [ ! -L "$STAGE/data" ] || refuse "${STAGE#$T}/data is a link"
    mkdir_mine "$STAGE/incoming" || die "could not make $STAGE/incoming"
    part="$STAGE/incoming/bring.part"
    rm -f "$part"
    head -c "$1" > "$part" || { rm -f "$part"; die "could not read the list"; }
    [ "$(stat -c %s "$part")" = "$1" ] || { rm -f "$part"; refuse "the list arrived incomplete"; }
    # Every name first: a list that is not well formed changes nothing.
    list=""
    while read -r pkg rest; do
        [ -n "$pkg" ] || continue
        { is_package "$pkg" && [ -z "$rest" ]; } || { rm -f "$part"; refuse "the list names '$pkg'"; }
        in_list "$pkg" "$list" || list="$list $pkg"
    done < "$part"
    rm -f "$part"
    bring_dirs
    # Only the apps named are copied; the others brought before stay as they are.
    NEW="$STAGE/data/oneos_bring/.incoming"
    count=0
    for pkg in $list; do
        if bring_one "$pkg"; then count=$((count + 1)); fi
    done
    bring_drop "$NEW" || true
    # Copies a bring-add moved aside during a session go now that the guest is down.
    bring_drop "$STAGE/data/oneos_bring/.aside" || true
    # The list build 102 kept beside the copies is not used any more.
    rm -f "$STAGE/data/oneos_bring/selected.list" "$STAGE/data/oneos_bring/selected.new"
    say "@@OK bring-collect $count"
}

# A session of this system is running now: its snapshot (persist_session.active,
# written by guest_props.sh seconds after launch and removed by the return) holds
# this boot's id. The stricter half of session_starting: a session that only
# just began (current.json, no snapshot yet) does not count, the guest is not up.
session_running() {
    a="$STAGE/persist_session.active"
    [ -f "$a" ] && [ ! -L "$a" ] || return 1
    [ "$(sed -n 's/^boot_id=//p' "$a" | head -n 1)" = "$(boot_id)" ]
}

# Bring one app of the catalog while a session runs (the guest asked for it, the
# session's watcher calls this): the same copy as bring-collect (bring_one), for
# a package the catalog offers. Refused when no session is running; the lock is
# free because launch ends once it started the switch. A copy brought before is
# moved aside inside the bring folder (bring_clearout) rather than deleted.
do_bring_add() {
    [ $# -eq 1 ] || usage "bring-add <package>"
    is_package "$1" || usage "bring-add '$1'"
    read_marker || refuse "no system is set up (prepare one first)"
    session_running || refuse "no session of this system is running: bring apps from inside the guest while it runs"
    [ ! -L "$STAGE/data" ] || refuse "${STAGE#$T}/data is a link"
    [ -d "$STAGE/data/oneos_bring_catalog" ] && mine "$STAGE/data/oneos_bring_catalog" || refuse "no catalog of apps (start this system from the OneOS app)"
    catf="$STAGE/data/oneos_bring_catalog/catalog.tsv"
    [ -f "$catf" ] && [ ! -L "$catf" ] || refuse "no catalog of apps (start this system from the OneOS app)"
    mine "$catf" || refuse "the catalog is not root's"
    app_type=$(awk -F '\t' -v p="$1" '$1 == p { if ($4 == "system") print "system"; else print "user"; exit }' "$catf")
    [ -n "$app_type" ] || refuse "$1 is not in the catalog"
    [ "$app_type" != system ] || BRING_SYSTEM=1
    BRING_LIVE=1
    bring_dirs
    NEW="$STAGE/data/oneos_bring/.incoming"
    bring_one "$1" || refuse "$1 was not brought: $BRING_WHY"
    bring_clearout "$NEW" || true
    say "@@OK bring-add 1"
}

# The apps One UI offers, for the guest's own screen: stdin is the catalog, one
# "<package> TAB <label> TAB <base64 of a PNG icon>" line per user app or
# "<package> TAB <label> TAB - TAB system" per system app. Every line is
# checked before anything is written (a bad line changes nothing), then the file
# is written beside its place and renamed in. The guest reads it at
# /data/oneos_bring_catalog/catalog.tsv (folder 0755, file 0644: not secret).
do_bring_catalog() {
    [ $# -eq 1 ] || usage "bring-catalog <bytes>"
    is_dec "$1" && ge 4194304 "$1" || usage "bring-catalog size $1"
    read_marker || refuse "no system is set up (prepare one first)"
    idle_or_refuse
    [ ! -L "$STAGE/data" ] || refuse "${STAGE#$T}/data is a link"
    mkdir_mine "$STAGE/incoming" || die "could not make $STAGE/incoming"
    part="$STAGE/incoming/catalog.part"
    rm -f "$part"
    head -c "$1" > "$part" || { rm -f "$part"; die "could not read the catalog"; }
    [ "$(stat -c %s "$part")" = "$1" ] || { rm -f "$part"; refuse "the catalog arrived incomplete"; }
    tab=$(printf '\t')
    list=""
    n=0
    user_apps=0
    system_apps=0
    while IFS= read -r line || [ -n "$line" ]; do
        n=$((n + 1))
        [ "$n" -le 1600 ] || { rm -f "$part"; refuse "the catalog has more than 1600 apps"; }
        case "$line" in *"$tab"*"$tab"*) ;; *) rm -f "$part"; refuse "catalog line $n is not package, label, icon" ;; esac
        pkg=${line%%"$tab"*}
        rest=${line#*"$tab"}
        label=${rest%%"$tab"*}
        icon=${rest#*"$tab"}
        is_package "$pkg" || { rm -f "$part"; refuse "catalog line $n names '$pkg'"; }
        in_list "$pkg" "$list" && { rm -f "$part"; refuse "catalog line $n repeats $pkg"; }
        list="$list $pkg"
        [ -n "$label" ] && [ ${#label} -le 320 ] || { rm -f "$part"; refuse "catalog line $n: label is empty or too long"; }
        case "$label" in *[[:cntrl:]]*) rm -f "$part"; refuse "catalog line $n: label has control characters" ;; esac
        if [ "$icon" = "-${tab}system" ]; then
            system_apps=$((system_apps + 1))
        else
            user_apps=$((user_apps + 1))
            [ "$user_apps" -le 400 ] || { rm -f "$part"; refuse "the catalog has more than 400 user apps"; }
            [ -n "$icon" ] && [ ${#icon} -le 262144 ] || { rm -f "$part"; refuse "catalog line $n: icon is empty or too large"; }
            case "$icon" in *[!A-Za-z0-9+/=]*) rm -f "$part"; refuse "catalog line $n: icon is not base64" ;; esac
        fi
    done < "$part"
    if [ "$system_apps" -gt 0 ]; then
        # The host-only path snapshot, written whole in the stage's incoming folder (root's own, made by this
        # verb's mkdir_mine) and then put in place, 0600.
        rm -f "$STAGE/incoming/bring-system.new"
        bring_system_records > "$STAGE/incoming/bring-system.new" && own "$STAGE/incoming/bring-system.new" 0600 &&
            mv -f "$STAGE/incoming/bring-system.new" "$STAGE/bring-system-apps" || {
                rm -f "$STAGE/incoming/bring-system.new" "$part"
                die "could not write the host system app list"
            }
    fi
    # Prepare the restore script even when the first request comes from the guest.
    bring_dirs
    mkdir_mine "$STAGE/data/oneos_bring_catalog" || die "could not make the catalog folder"
    mv "$part" "$STAGE/data/oneos_bring_catalog/catalog.new" || die "could not write the catalog"
    own "$STAGE/data/oneos_bring_catalog/catalog.new" 0644 || die "could not write the catalog"
    mv "$STAGE/data/oneos_bring_catalog/catalog.new" "$STAGE/data/oneos_bring_catalog/catalog.tsv" || die "could not put the catalog in place"
    say "@@RESULT catalog $n"
    say "@@OK bring-catalog $n"
}

# Debloater (0.5.32): the apps to hide in the system set up now, from its Debloat screen. stdin is
# "<package><TAB><folder>" per line (folders as the image names them, 600 lines at most); empty = hide
# nothing (Restore all). Written to $STAGE/debloat.list (root's, 0644), which guest_prepare.sh reads at
# the next start and checks again; the image itself is never changed. Only an app's own folder may be
# named: one under an app, priv-app, del-app, del-app-pre or data-app folder, plain characters, no
# "." part, never a shared folder such as overlay (the same rule as guest_prepare.sh's).
debloat_path_ok() {
    case "$1" in /*) ;; *) return 1 ;; esac
    [ ${#1} -le 200 ] || return 1
    case "$1" in *[!A-Za-z0-9._/+-]*|*//*|*/.*|*/) return 1 ;; esac
    case "$1" in */app/?*|*/priv-app/?*|*/del-app/?*|*/del-app-pre/?*|*/data-app/?*) ;; *) return 1 ;; esac
    _top=${1#/}; case "${_top%%/*}" in data|dev|proc|sys|mnt|storage|apex|vendor|odm|cache|metadata|sdcard|debug_ramdisk) return 1 ;; esac
    case "${1##*/}" in app|priv-app|del-app|del-app-pre|data-app|overlay|framework|lib|lib64|bin|etc|apex|system|product|system_ext|vendor) return 1 ;; esac
    return 0
}
do_debloat() {
    [ $# -eq 1 ] || usage "debloat <bytes>"
    is_dec "$1" && ge 262144 "$1" || usage "debloat size $1"
    read_marker || refuse "no system is set up (prepare one first)"
    # Like launch (which follows it): only a session still running refuses, not one that returned this boot.
    if session_starting launch; then refuse "a session is starting or running: return to One UI first"; fi
    mkdir_mine "$STAGE/incoming" || die "could not make $STAGE/incoming"
    part="$STAGE/incoming/debloat.part"
    rm -f "$part"
    head -c "$1" > "$part" || { rm -f "$part"; die "could not read the list"; }
    [ "$(stat -c %s "$part")" = "$1" ] || { rm -f "$part"; refuse "the list arrived incomplete"; }
    tab=$(printf '\t')
    n=0
    while IFS= read -r line || [ -n "$line" ]; do
        n=$((n + 1))
        [ "$n" -le 600 ] || { rm -f "$part"; refuse "the list has more than 600 folders"; }
        case "$line" in *"$tab"*"$tab"*) rm -f "$part"; refuse "list line $n is not package, folder" ;; *"$tab"*) ;; *) rm -f "$part"; refuse "list line $n is not package, folder" ;; esac
        pkg=${line%%"$tab"*}
        dir=${line#*"$tab"}
        is_package "$pkg" || { rm -f "$part"; refuse "list line $n names '$pkg'"; }
        debloat_path_ok "$dir" || { rm -f "$part"; refuse "list line $n: '$dir' is not an app's own folder"; }
    done < "$part"
    if [ "$n" -eq 0 ]; then
        rm -f "$part" "$STAGE/debloat.list" || die "could not remove the list"
        say "@@RESULT debloat 0"
        say "@@OK debloat 0"
        return 0
    fi
    [ ! -L "$STAGE/debloat.list" ] || refuse "${STAGE#$T}/debloat.list is a link"
    mv "$part" "$STAGE/debloat.new" || die "could not write the list"
    own "$STAGE/debloat.new" 0644 || die "could not write the list"
    mv "$STAGE/debloat.new" "$STAGE/debloat.list" || die "could not put the list in place"
    say "@@RESULT debloat $n"
    say "@@OK debloat $n"
}

# Remove one brought app (idle only): its copy in the stage goes, the way
# bring-clear removes them (bring_drop: root's own folders only, anything else
# is left and refused, nothing is followed through a link), and the package is
# recorded in $STAGE/data/oneos_bring/.forget (one per line, root's, 0600) for
# the guest's next start to uninstall there. A missing copy still records the
# forget: the guest may have the app installed already. One UI is not touched.
do_bring_forget() {
    [ $# -eq 1 ] || usage "bring-forget <package>"
    is_package "$1" || usage "bring-forget '$1'"
    read_marker || refuse "no system is set up (prepare one first)"
    idle_or_refuse
    [ ! -L "$STAGE/data" ] || refuse "${STAGE#$T}/data is a link"
    bring_dirs
    copy="$STAGE/data/oneos_bring/$1"
    forget=1
    if [ -f "$copy/system" ] && [ ! -L "$copy/system" ]; then
        stamp=$(bring_mark "$copy/stamp")
        [ -n "$stamp" ] && [ "$(bring_mark "$copy/applied")" = "$stamp" ] || forget=0
    fi
    kb=$(du -sk "$copy" 2>/dev/null | cut -f1)
    is_dec "$kb" || kb=0
    # Its own partials only (".<pkg>" and ".<pkg>-<suffix>"; a package name has no "-"):
    # ".<pkg>"* or ".<pkg>".* would also take another package's whose name starts with
    # this one (com.foo and com.foobar, com.foo and com.foo.bar).
    for dst in "$STAGE/data/oneos_bring/$1" "$STAGE"/data/oneos_bring/."$1" "$STAGE"/data/oneos_bring/."$1"-* "$STAGE"/data/oneos_bring/.aside/"$1"-*; do
        case "${dst##*/}" in .forget|.forget.new|.incoming|.aside) continue ;; esac
        bring_drop "$dst" || refuse "${dst#$STAGE/} is not root's own folder; nothing was removed"
    done
    dst="$STAGE/data/oneos_bring/.forget"
    part="$STAGE/data/oneos_bring/.forget.new"
    {
        if [ -f "$dst" ] && [ ! -L "$dst" ] && mine "$dst"; then cat "$dst"; fi
        [ "$forget" != 1 ] || echo "$1"
    } | while read -r line; do
        if is_package "$line"; then echo "$line"; fi
    done | sort -u > "$part"
    own "$part" 0600 && mv "$part" "$dst" || die "could not record the forget"
    say "@@RESULT forgot $1 $kb"
    say "@@OK bring-forget"
}

# Read only (no lock, nothing written): each brought app the stage holds, when
# it was copied, what became of it in the guest (the restore script's marks:
# waiting, installed, or failed with the installer's reason) and whether One UI
# has moved on since: the app itself (pm names another APK than the stamp
# does), or its data (a file in its two data folders, cache aside, is newer
# than the copy's since mark). A copy from build 102 has no marks: its date is
# 0 and its data counts as newer. Then the end of the guest's own log.
do_bring_status() {
    [ $# -eq 0 ] || usage "bring-status"
    count=0
    if [ ! -L "$STAGE/data" ] && [ -d "$STAGE/data/oneos_bring" ] && mine "$STAGE/data/oneos_bring"; then
        for dst in "$STAGE"/data/oneos_bring/*; do
            [ -d "$dst" ] && [ ! -L "$dst" ] || continue
            pkg=${dst##*/}
            is_package "$pkg" || continue
            stamp=$(bring_mark "$dst/stamp")
            if ! is_dec "$stamp"; then
                if [ -e "$dst/since" ] || [ -e "$dst/stamp" ]; then continue; fi
                stamp=0
            fi
            state=waiting
            why=$(bring_mark "$dst/failed")
            if [ "$(bring_mark "$dst/applied")" = "$stamp" ]; then
                state=installed
            else
                case "$why" in
                    "$stamp "*) state=failed ;;
                    *) [ -d "$dst/apk" ] || continue ;;
                esac
            fi
            change=same
            was=""
            if [ -f "$dst/stamp" ] && [ ! -L "$dst/stamp" ]; then was=$(sed -n 2p "$dst/stamp" 2>/dev/null); fi
            system=0
            if [ -f "$dst/system" ] && [ ! -L "$dst/system" ]; then
                system=1
                now=$(bring_resolve_system_apk "$(system_apk_of "$pkg")")
            else
                now=$(apk_of "$pkg")
                bring_sources
            fi
            if [ -z "$now" ]; then
                change=gone
            elif [ -n "$was" ] && [ "$now" != "$was" ]; then
                change=app
            elif [ "$system" = 1 ]; then
                [ "$now" -nt "$dst/stamp" ] && change=app
            elif [ ! -f "$dst/since" ] || [ -L "$dst/since" ]; then
                change=data
            else
                ref="$dst/since"
                newer=$(find "$BCE" "$BDE" -newer "$ref" -type f 2>/dev/null | grep -v -e /cache/ -e /code_cache/ | head -n 1)
                [ -z "$newer" ] || change=data
            fi
            say "@@RESULT app $pkg $stamp $state $change"
            [ "$state" != failed ] || say "@@RESULT why $pkg ${why#* }"
            count=$((count + 1))
        done
    fi
    if [ -f "$STAGE/data/oneos_bring.log" ] && [ ! -L "$STAGE/data/oneos_bring.log" ]; then
        tail -n 40 "$STAGE/data/oneos_bring.log" 2>/dev/null | tr -c 'A-Za-z0-9 ._:,()=/\n-' ' ' | cut -c1-240 | sed 's/^/@@INFO log /'
    fi
    say "@@OK bring-status $count"
}

do_bring_clear() {
    [ $# -eq 0 ] || usage "bring-clear"
    idle_or_refuse
    bring_drop "$STAGE/data/oneos_bring" || refuse "${STAGE#$T}/data/oneos_bring is not root's own folder; nothing was removed"
    say "@@OK bring-clear"
}

# --- Main ---------------------------------------------------------------------
[ -n "$T" ] || [ "$(id -u)" = 0 ] || refuse "not root"
verb=$1
case "$verb" in
    begin|receive|keep-raw|keep-files|table|env|finish|launch|recover|restore|remove|remove-system|reset-data|selfupdate|guest-runtime|guest-module|guest-module-state|bring-collect|bring-clear|bring-forget|bring-catalog|debloat) migrate_legacy stage ;;
    old-list|purge) migrate_legacy copies ;;
esac
[ -d "$STAGE" ] && mine "$STAGE" || refuse "$STAGE is not root's folder"
[ -d "$STAGE/bin" ] && mine "$STAGE/bin" || refuse "$STAGE/bin is not root's folder"
case "$verb" in
    begin|receive|keep-raw|keep-files|table|env|finish|launch|recover|restore|remove|remove-system|reset-data|tool-app|purge|selfupdate|guest-module|guest-module-state|bring-collect|bring-clear|bring-forget|bring-catalog|bring-add|debloat|guest-fp-clear) take_lock ;;
esac
[ $# -gt 0 ] && shift
case "$verb" in
    guest-runtime) do_guest_runtime "$@" ;;
    guest-module) do_guest_module "$@" ;;
    guest-module-state) do_guest_module_state "$@" ;;
    begin) do_begin "$@" ;;
    receive) do_receive "$@" ;;
    keep-raw) do_keep_raw "$@" ;;
    keep-files) do_keep_files "$@" ;;
    table) do_table "$@" ;;
    env) do_env "$@" ;;
    finish) do_finish "$@" ;;
    launch) do_launch "$@" ;;
    recover) do_recover "$@" ;;
    old-list) do_old_list "$@" ;;
    purge) do_purge "$@" ;;
    restore) do_restore "$@" ;;
    remove) do_remove "$@" ;;
    remove-system) do_remove_system "$@" ;;
    tool-app) do_tool_app "$@" ;;
    reset-data) do_reset_data "$@" ;;
    guest-fp-clear) do_guest_fp_clear "$@" ;;
    selfupdate) do_selfupdate "$@" ;;
    bring-collect) do_bring_collect "$@" ;;
    bring-clear) do_bring_clear "$@" ;;
    bring-status) do_bring_status "$@" ;;
    bring-forget) do_bring_forget "$@" ;;
    bring-catalog) do_bring_catalog "$@" ;;
    bring-add) do_bring_add "$@" ;;
    debloat) do_debloat "$@" ;;
    *) usage "unknown verb '$verb'" ;;
esac
