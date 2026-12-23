package com.fahadali.oneos.core.model

import java.util.Locale

/** What a staged file is for; decides its mode and how the scripts use it (guest_prepare.sh). */
enum class FileRole {
    /** services / oplus-services: carry the storage, installd, sysrq and the other guards; pinned by guards.txt. */
    GUARD_JAR,
    /**
     * `vold_patched`: the guest's own vold registered as "gvld" (run 44,
     * docs/inplace-return.md), bound over the guest's /system/bin/vold; pinned
     * by guards.txt together with [GUARD_LIBRARY] and the guarded services.jar
     * (both binaries or none); executable.
     */
    GUARD_EXECUTABLE,
    /** `service.incremental_patched.so`: looks up "gvld"; pinned by guards.txt with [GUARD_EXECUTABLE]. */
    GUARD_LIBRARY,
    /** Other patched framework jars (bound over the guest's). */
    FRAMEWORK_JAR,
    /** `guards.txt`: SHA-256 of the guard files, checked by guest_prepare.sh before anything is bound. */
    GUARDS,
    /** The guest surfaceflinger with the QTI composer skip; executable. */
    SURFACEFLINGER,
    /** An APEX payload loop-mounted read-only for the guest. */
    APEX_PAYLOAD,
    /** A resource overlay copied into the guest (its /oem/overlay). */
    RRO,
    /** `OneOSGuest.apk` (app-android/guest): OneOS inside the guest, Back to One UI; copied into the guest's /oem/app. */
    GUEST_APP,
    /**
     * `oneos-telephony.jar`: the signal poll TeleService's own
     * TelephonyComponentFactory injection loads, from a read-only overlay layer
     * on the guest's system_ext (docs/pixel-guest.md, "Signal bars").
     */
    INJECTION_JAR,
    /**
     * `oneos-telephony.sha256`: the guest's telephony-common.jar and
     * TeleService.apk the jar was built and checked against; guest_prepare.sh
     * uses the jar only while both still match.
     */
    INJECTION_SHA256,
    /**
     * A Galaxy Z Fold8 fix for the Find N6 image (n6-f8, 0.4.14, ported from
     * pull request #1): the patched SystemUI bound over the image's, the
     * hinge-angle relay dex, and OPPO's AOD, UMS and Instant APKs from the
     * same firmware, installed in the guest (switcher/assets/fold8_coloros.sh).
     * In hyper-f8u: socket_exec (guest_start.sh starts hyos_spawner with it)
     * and libaudiohal_aidl_patched.so (bound over the image's). Never run in
     * One UI.
     */
    GUEST_FIX,
}

/** One file of a set, by its flat name in `$STAGE`. */
data class PackageFile(val name: String, val role: FileRole) {
    /**
     * Mode in `$STAGE`: surfaceflinger_patched and vold_patched are executable
     * (as scripts/deploy-phone.sh pushes them; guest_prepare.sh binds them over
     * the guest's binaries), everything else 0644. Root's `file_mode` agrees.
     */
    val mode: String get() = if (role in EXECUTABLE) "0755" else "0644"

    companion object {
        private val EXECUTABLE = setOf(FileRole.SURFACEFLINGER, FileRole.GUARD_EXECUTABLE)

        /** What guards.txt pins: the guard jars and the guest vold's two binaries. */
        val GUARDED: Set<FileRole> = setOf(FileRole.GUARD_JAR, FileRole.GUARD_EXECUTABLE, FileRole.GUARD_LIBRARY)
    }
}

/**
 * The patched files staged next to one image (AA6), as data: flat names and
 * roles only. The SHA-256 of each file is in the checked-in
 * `app-android/packages/<id>.sha256` (the packaging task fails when a built
 * file differs), so this list and that file must name the same files; see
 * [check].
 */
data class PackageSet(
    val id: String,
    /** [ImageRef.id] the overlays were built from; never mix sets and images. */
    val imageId: String,
    /** Server folder the packaging task imports, relative to the repo root. */
    val sourceDir: String,
    val files: List<PackageFile>,
    /** Files in [sourceDir] this set leaves out on purpose. */
    val omitted: List<String>,
    /** Total bytes of [files] (the Pixel set of 2026-10-24, the ColorOS sets of 2026-10-25), for the free-space gate. */
    val approxBytes: Long,
    /**
     * The set stages OneOS's in-guest app (Back to One UI in the other
     * system), so the Switch dialog may say so: guest_prepare.sh copies a
     * staged `OneOSGuest.apk` into the guest's /oem/app (`ONEOS_GUEST_APP`,
     * default on, which session.env cannot set) and oneos_switch.sh's watcher
     * takes its request. True exactly when the set carries
     * [PackageSets.GUEST_APP] (the Pixel set since 0.3.7, the ColorOS sets since 0.4.8).
     */
    val hasReturnApp: Boolean = false,
) {
    val names: List<String> get() = files.map { it.name }

    fun file(name: String): PackageFile? = files.firstOrNull { it.name == name }

    /**
     * Problems with a `<sha256>  <name>` list for this set (the checked-in
     * packages/<id>.sha256 or a built folder's sha256sum); empty = it names
     * exactly [files], once each, with well-formed hashes.
     */
    fun check(shaList: String): List<String> {
        val parsed = ShaList.parse(shaList)
        val p = parsed.problems.toMutableList()
        val listed = parsed.entries.keys
        for (n in names) if (n !in listed) p += "$id: $n missing"
        for (n in listed) {
            when {
                n in omitted -> p += "$id: $n is left out of this set"
                file(n) == null -> p += "$id: $n is not in this set"
            }
        }
        return p
    }

    /**
     * Problems with this set's guards.txt against the set's own hashes: it
     * must list every guard file ([PackageFile.GUARDED]: the guard jars and
     * the guest vold's vold_patched and service.incremental_patched.so),
     * nothing else, with the file's SHA-256
     * (what oneos_switch.sh and guest_prepare.sh check before binding them).
     * A set with the GmsCore payload also needs guards.txt's comment lines to
     * name the guards Google services need ([PackageSets.GMS_GUARDS]), or
     * every switch with it would be refused.
     */
    fun checkGuards(guardsText: String, shaList: String): List<String> {
        val guards = ShaList.parse(guardsText)
        val shas = ShaList.parse(shaList).entries
        val p = guards.problems.map { "guards.txt: $it" }.toMutableList()
        val jars = files.filter { it.role in PackageFile.GUARDED }.map { it.name }
        for (j in jars) {
            val g = guards.entries[j]
            when {
                g == null -> p += "guards.txt: $j missing"
                shas[j] == null -> p += "$j has no hash in the set list"
                g != shas[j] -> p += "guards.txt: $j is ${g.take(12)}..., the set has ${shas[j]!!.take(12)}..."
            }
        }
        for (n in guards.entries.keys) if (n !in jars) p += "guards.txt: $n is not a guard jar of $id"
        if (file(PackageSets.GMS_PAYLOAD) != null) {
            // As the scripts read them: any comment line, whole words (grep -w).
            val words = guardsText.lineSequence().map { it.removeSuffix("\r") }.filter { it.startsWith("#") }
                .flatMap { it.split(Regex("[^A-Za-z0-9_]+")) }.toSet()
            for (t in PackageSets.GMS_GUARDS) if (t !in words) p += "guards.txt does not name the $t guard Google services need"
        }
        return p
    }
}

object PackageSets {
    /** 0.5.37: One UI 9.5 phones' camera codes (host_camera_oneui95.txt), bound in place of the One UI 9.0 ones there. */
    private val CAM95: List<PackageFile> = listOf(
        PackageFile("framework_patched_oneui95.jar", FileRole.GUARD_JAR),
        PackageFile("libcamera_client_patched_oneui95.so", FileRole.GUARD_LIBRARY),
    )
    private val CAM95_FW: List<PackageFile> = CAM95.take(1)

    const val ID_N6_F8U = "n6-f8u"
    const val ID_X9U_IN_SULTRA = "x9u-in-sultra"
    const val ID_X9U_IN_1105_SULTRA = "x9u-in-1105-sultra"
    const val ID_X9U_IN_1105_A16 = "x9u-in-1105-a16"
    const val ID_PIXEL_F8U = "pixel-f8u"
    const val ID_PIXEL_F8 = "pixel-f8"
    const val ID_PIXEL_SULTRA = "pixel-sultra"
    const val ID_HYPER_F8U = "hyper-f8u"
    const val ID_HYPER_HK = "hyper-hk"
    const val ID_PIXEL9_SULTRA = "pixel9-sultra"
    const val ID_INFINITYX = "infinityx"
    const val ID_NOTHING_F8U = "nothing-f8u"
    const val ID_NOTHING_A = "nothing-a"
    const val ID_NOTHING_A_A16 = "nothing-a-a16"
    const val ID_HYPER_HK_A16 = "hyper-hk-a16"
    const val ID_ORIGINOS_A16 = "originos-a16"
    const val ID_OXYGEN16 = "oxygen16"
    const val ID_ORIGINOS = "originos"
    const val ID_LINEAGE = "lineage"
    const val ID_ONEUI95 = "oneui95"
    const val ID_ONEUI95_F8 = "oneui95-f8"
    const val ID_ONEUI95_A16 = "oneui95-a16"
    const val ID_OXYGEN17_PAD = "oxygen17pad"
    const val ID_PIXELOS = "pixelos"
    const val ID_EVOX = "evox"
    const val ID_ANDROID18 = "android18"
    const val ID_PIXEL18 = "pixel18"
    const val ID_HELLOUI17 = "helloui17"
    const val ID_EVOX_A16 = "evox-a16"
    const val ID_PIXEL18_A16 = "pixel18-a16"
    const val ID_LINEAGE_A16 = "lineage-a16"
    const val ID_LINEAGE_A15 = "lineage-a15"
    const val ID_PIXELOS_A16 = "pixelos-a16"
    const val ID_INFINITYX_A16 = "infinityx-a16"

    /** Never mounted (guest_prepare.sh only keeps the host module); left out of every set. */
    const val TETHERING = "tethering_payload.img"

    /** Fold-only wallpaper grid (guest_prepare.sh binds it only for the fold form). */
    const val WALLPAPER_GRID_RRO = "OneOSWallpapersFoldGrid.apk"

    /**
     * The ColorOS images' Theme Store with its brand check answering yes (0.4.47), reporting OPPO and the
     * Find N6 model to OPPO's theme server (0.4.48: an empty store for brand samsung); guest_prepare.sh binds it.
     */
    const val THEME_STORE_APK = "KeKeThemeSpace_patched.apk"
    /** 0.4.63: OPPO's AI engine (libaiboost.so and delegates) from the Find X9 Ultra's odm, laid over the guest's /odm. */
    const val ODM_AI = "oplus_odm_ai.tar"

    /**
     * Google's mainline cellbroadcast module (the Pixel image; the CN builds have
     * CellBroadcastService as an app and no payload). guest_prepare.sh mounts it
     * when it is staged, and refuses an app session whose image has the module
     * but no staged payload, except a module built from source
     * (com.android.cellbroadcast.*, Infinity-X): One UI's stays then, the
     * android.uid.networkstack group has One UI's signer ([PackageSets.INFINITYX]).
     */
    const val CELLBROADCAST = "cellbroadcast_payload.img"

    /** The Pixel image's GmsCore (its product gmssystem APEX); guest_prepare.sh presents it ([ImageRef.presentsGms]). */
    const val GMS_PAYLOAD = "gmssystem_payload.img"

    /** OneOS inside the guest (app-android/guest): Back to One UI from its screen or tile ([PackageSet.hasReturnApp]). */
    const val GUEST_APP = "OneOSGuest.apk"

    /**
     * The guards guards.txt's comment lines must name before a session
     * presents Google services (guest_prepare.sh and oneos_switch.sh refuse
     * otherwise): the phone's gatekeeper, FRP partition and apexd stay One
     * UI's, and guest apps get app ids from 15000.
     */
    val GMS_GUARDS: List<String> = listOf("gatekeeper", "pdb", "apexd", "appid15000")

    /** The APEX payloads every set carries (guest_prepare.sh mounts each one). */
    private val COMMON_PAYLOADS: List<String> = listOf(
        "art", "i18n", "runtime", "sdkext", "crashrecovery", "extservices", "permission", "wifi",
        "appsearch", "mediaprovider", "adservices", "rkpd", "healthfitness", "ondevicepersonalization",
        "configinfrastructure",
    )

    /**
     * The ColorOS sets' files (root's SET_COMMON). Since 0.4.8 (rebuilt
     * 2026-10-25 with every guard the Pixel set has) also the guest vold as
     * "gvld" for ColorOS 17 CP2A.260605.016 (vold_patched,
     * service.incremental_patched.so; oplus-services_patched.jar looks up
     * gvld too) and OneOS's in-guest app. 0.4.57: oplus-services_patched.jar keeps ColorOS's
     * resolution switch off on a panel without ColorOS's density tables (patches/oplus_resolution_tables.py).
     */
    /**
     * 0.5.05: oplus-framework.jar with outgoing calls over IMS where the carrier asks for VoLTE
     * provisioning (patches/oplus_ims_provision.py; Samsung's IMS answers 0 and ColorOS dialled GSM:
     * Z Fold8 Spectrum 295249c3). The Find N6 sets and the November X9U set only (owner: not the
     * older X9U build, not OxygenOS).
     */
    private val OPLUS_FRAMEWORK_IMS = PackageFile("oplus-framework_patched.jar", FileRole.GUARD_JAR)

    private val COMMON: List<PackageFile> = listOf(
        PackageFile("services_patched.jar", FileRole.GUARD_JAR),
        PackageFile("oplus-services_patched.jar", FileRole.GUARD_JAR),
        PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
        PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
        PackageFile(GUEST_APP, FileRole.GUEST_APP),
        PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
        PackageFile("oplus-telephony-common_patched.jar", FileRole.FRAMEWORK_JAR),
        PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
        PackageFile("guards.txt", FileRole.GUARDS),
    ) + COMMON_PAYLOADS.map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }

    val N6_F8U = PackageSet(
        id = ID_N6_F8U,
        imageId = Images.ID_FIND_N6,
        // 0.4.38: the Find N6 global image (CPH2765 EX01), on every Z Fold; the Z Fold8 too, whose
        // n6-f8 (pull request #1) patched the CN build's SystemUI. Its cell broadcast module, as the
        // other global build's (x9u-in-sultra).
        sourceDir = "out/overlays_n6g_r26",
        // 0.4.37: One UI's camera transaction codes (ColorOS's ICameraDeviceUser is one code off).
        files = COMMON + OPLUS_FRAMEWORK_IMS +
            PackageFile(WALLPAPER_GRID_RRO, FileRole.RRO) + PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD) +
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR) +
            // 0.4.39: the SMS service centre as an international number (guest_smsc_international.py).
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR) +
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY) +
            // 0.4.37: One UI's camera, rewritten for the Find N6 image (scripts/samsung-camera/build-cached.sh);
            // 0.4.57 (r8) with the system's camera icon in its notifications (fix_notification_icon.py).
            PackageFile("samcam.tar", FileRole.GUEST_FIX) +
            // 0.4.38: pull request #1's Fold8 SystemUI and hinge-angle relay, re-applied to the global
            // build (scripts/make-fold8-coloros.py --into); used on the Z Fold8 and Z Fold8 Ultra only.
            PackageFile("Fold8SystemUI.apk", FileRole.GUEST_FIX) + PackageFile("Fold8AngleRelay.dex", FileRole.GUEST_FIX) +
            // 0.4.98 (r18): the Folds without the Fold8 rules (Fold7, Fold6, Fold5) get AOD and wallpaper AOD
            // through this SystemUI (guest_prepare.sh binds it; the Fold8s keep Fold8SystemUI.apk).
            PackageFile("ColorPanoramicSystemUI.apk", FileRole.GUEST_FIX) +
            // 0.4.47: the image's Theme Store without its brand check (DeviceChecker refused the Galaxy's brand).
            PackageFile(THEME_STORE_APK, FileRole.GUEST_FIX) +
            // 0.4.63: OPPO's AI engine for the guest's /odm (lock screen depth effect, AI features).
            PackageFile(ODM_AI, FileRole.GUEST_FIX),
        omitted = listOf(TETHERING),
        approxBytes = 763_750_051L + 12_338_345L + 12_290L,
        hasReturnApp = true,
    )

    /** The upstream Find N6 set plus a no-op addon slot for opt-in contributor overlays. */
    val N6_GLOBAL_F8 = PackageSet(
        id = "n6-global-f8",
        imageId = Images.ID_FIND_N6,
        sourceDir = "out/fold8-global-r0531",
        files = N6_F8U.files + PackageFile("GlobalVerifiedAddons.tar", FileRole.GUEST_FIX),
        omitted = listOf(TETHERING, "OneOSFoldCutout.apk", "OneOSTabletQs.apk"),
        // n6-f8u's files and the 10 KB empty addon archive (a channel's archive is larger, but optional).
        approxBytes = N6_F8U.approxBytes + 10_240L,
        hasReturnApp = true,
    )

    /**
     * Find X9 Ultra IN image, the bar phones (0.4.11): the CN set's files and its cell broadcast module;
     * 0.4.37 One UI's camera transaction codes (framework_patched.jar, libcamera_client_patched.so): ColorOS's
     * ICameraDeviceUser is one code off from One UI's, and every camera open was refused ("access restricted").
     */
    // 0.5.10: retired with its image (Images.RETIRED); kept as the base the 1105 set is copied from.
    val X9U_IN_SULTRA = PackageSet(
        id = ID_X9U_IN_SULTRA,
        imageId = Images.ID_FIND_X9U_IN,
        sourceDir = "out/overlays_x9u_in_r75",
        files = COMMON + PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD) + PackageFile("framework_patched.jar", FileRole.GUARD_JAR) +
            // 0.4.39: the SMS service centre as an international number (guest_smsc_international.py).
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR) +
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY) +
            // 0.4.37: One UI's camera, rewritten for this image (scripts/samsung-camera); 0.4.55 (r59) the
            // Galaxy S26 Ultra's own camera, a bar phone's, instead of the Z Fold8 Ultra's; 0.4.57 (r61) with
            // the system's camera icon in its notifications (fix_notification_icon.py).
            PackageFile("samcam.tar", FileRole.GUEST_FIX) +
            // 0.4.47: the Theme Store without its brand check (the Find N6 global build's APK).
            PackageFile(THEME_STORE_APK, FileRole.GUEST_FIX) +
            // 0.4.63: OPPO's AI engine for the guest's /odm (lock screen depth effect, AI features).
            PackageFile(ODM_AI, FileRole.GUEST_FIX) +
            // 0.4.97 (r72): the image's SystemUI with wallpaper AOD without OPPO's display-panel HAL
            // (scripts/make-coloros-panoramic-aod.py; bound by guest_prepare.sh).
            PackageFile("ColorPanoramicSystemUI.apk", FileRole.GUEST_FIX),
        omitted = listOf(TETHERING, WALLPAPER_GRID_RRO),
        approxBytes = 634_332_311L + 116_537_002L,
        hasReturnApp = true,
    )

    /**
     * 0.5.02: the newer Find X9 Ultra IN build ([Images.FIND_X9U_IN_1105]): the same files as
     * [X9U_IN_SULTRA], built from that image (out/overlays_x9u_in_1105_r1: its own surfaceflinger and
     * vold pins, SystemUI and OPPO AI libraries; samcam.tar and the Theme Store are the older set's files).
     */
    val X9U_IN_1105_SULTRA = X9U_IN_SULTRA.copy(
        id = ID_X9U_IN_1105_SULTRA,
        imageId = Images.ID_FIND_X9U_IN_1105,
        // 0.5.20 (r3): fingerprint from One UI (services_patched.jar: removal guard, AIDL sensor, its place,
        // Samsung's touch request) and samcam_a.tar (the Galaxy A36's camera for this image, A and M phones).
        // 0.5.32 r8: OplusGestureUI_patched.apk, raise to wake from a Galaxy's pick-up sensor (coloros_lift_wake.py).
        // 0.5.33 r9: samcam.tar with fix_sensor_crop_tables.py (S24 FE front camera: no sensor crop table entry).
        sourceDir = "out/overlays_x9u_in_1105_r35", // 0.5.79 r32: OneOSSehTouch leaves the composer alone on MediaTek (bl_hwc_auto) and gives the level back on ColorOS's 0..1 scale (A34 R3688, A16 4G: brightness stuck at the lowest after a fingerprint unlock). 0.5.77 r31: OneOSSehTouch composer brightness, PR #535's fingerprint wave without the final mDuration write (S23+ SystemUI crash loop, #445, #467). // r30: ColorOS forced composer brightness skipped on MediaTek (persist.oneos.bl_hwc_auto; A24 One UI 9 panel at minimum). // 0.5.64 r24: the fingerprint wave's wake glyph set on the optical UI thread (dea443e7; S24 Ultra 45d7688f5172266b-73ff8264: SystemUI restarted at a double power press). 0.5.62 r23: O-Haptics wired and Auto-select 60-120 Hz in oplus-services (PR #456), the PR's OneOSFpTouch/OneOSSehTouch. 0.5.60: back to r21 (r22 face pause failed verification on ColorOS: S25 Ultra b3e0be8f). 0.5.58 r21: no system_server crash when the face HAL gives no session. 0.5.57 r20: fingerprint spot armed early, no second finger down, all-day wallpaper AOD; r19: the guest deletes its own face, Samsung's vendor face enrolment hints dropped (guest_face_own); r18: guest-only face (guest_face_own), face countdown in ColorOS steps; r17: enrolment countdown in ColorOS steps (coloros_fp_enroll_steps), total 20; r16: fingerprint enrolment total 100 in oplus-services (coloros_fp_enroll_total); r15: OPPO's RED logger cannot kill system_server (coloros_redlog_safe); r14: the guest's own fingerprint in services_patched.jar (A36 test); 0.5.51 r13: vdcoolok's fingerprint wave in ColorPanoramicSystemUI (ultrasonic only); 0.5.21 r5: video rotation in samcam_a; 0.5.20 r4: OneOSFpTouch
        // 0.5.05 (r2): oplus-framework_patched.jar right after the common files, as root's set_files lists it.
        files = COMMON + OPLUS_FRAMEWORK_IMS + X9U_IN_SULTRA.files.drop(COMMON.size) +
            PackageFile("samcam_a.tar", FileRole.GUEST_FIX) +
            PackageFile("OplusGestureUI_patched.apk", FileRole.GUEST_FIX) +
            PackageFile("OplusGestureUI_patched.apk.src_sha256", FileRole.GUEST_FIX) + CAM95,
        approxBytes = X9U_IN_SULTRA.approxBytes + 12_546_637L + 80_261_120L + 33_762_343L + 53123975L + 33_926L + 12_398L, // r23: +33,926 B (O-Haptics, VRR)
    )

    /** The Pixel sets' files (root's SET_PIXEL): the same for every Pixel image. */
    private val PIXEL_FILES: List<PackageFile> = listOf(
        PackageFile("services_patched.jar", FileRole.GUARD_JAR),
        // 0.4.24: the image's framework.jar with One UI's camera transaction codes (pixel_camera_abi.py);
        // 0.4.45 (r3) also Samsung IMS's framework members (guest_secims_members.py).
        PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
        // 0.4.45 (r3): the SMS service centre as an international number (guest_smsc_international.py),
        // with Samsung IMS (the secims carve-out in services_patched.jar): AT&T on a Z Fold8 had no IMS,
        // so no VoLTE and SMS refused (report d4c481b6).
        PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
        // 0.4.47 (r4): the image's native camera client with One UI's transaction codes (pixel_camera_native.py).
        PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
        PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
        PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
        PackageFile("guards.txt", FileRole.GUARDS),
        PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
        PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
        PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
        PackageFile("OneOSPixelStatusBar.apk", FileRole.RRO),
        // 0.4.59 (r11/r12): AOD, Pixel's doze service in a static framework overlay (switcher/overlays/pixel_doze).
        PackageFile("OneOSPixelDoze.apk", FileRole.RRO),
        PackageFile(GUEST_APP, FileRole.GUEST_APP),
        // 0.4.47 (r4): One UI's camera, rewritten for the image (scripts/samsung-camera/build-cached.sh);
        // 0.4.57 with the system's camera icon in its notifications (fix_notification_icon.py).
        PackageFile("samcam.tar", FileRole.GUEST_FIX),
    ) + (COMMON_PAYLOADS + listOf("cellbroadcast", "bt", "nfcservices", "telephonycore", "conscrypt", "profiling", "gmssystem"))
        .map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }

    /**
     * The fold hinge for a Pixel 11 Fold guest (pull request #1): Pixel's
     * SystemUIGoogle with the adapter that reads Samsung's folding-angle sensor
     * through the system-UID relay (fold8_pixel.sh), the relay, and an RRO
     * turning on the unfold transition and its hinge-angle gate.
     */
    /**
     * Double tap to sleep on the bar Pixel images (0.4.59): the image's own SystemUIGoogle with the
     * two hooks (switcher/patches/pixel-bar/build-systemui-bar.py) and its own Pixel Launcher
     * (pixel-launcher/build-launcher.py), bound by fold8_pixel.sh over the exact donors only.
     */
    private val PIXEL_DT2S: List<PackageFile> = listOf(
        PackageFile("OneOSPixelSystemUI.apk", FileRole.GUEST_FIX),
        PackageFile("OneOSPixelLauncher.apk", FileRole.GUEST_FIX),
    )

    private fun pixelHinge(unfoldRro: String): List<PackageFile> =
        listOf("Fold8PixelSystemUI.apk", "Fold8AngleRelay.dex", unfoldRro).map { PackageFile(it, FileRole.GUEST_FIX) } +
            // 0.4.59 (r11): the device state policy without tent mode (scripts/patch-yogi-tent.py: the inner
            // panel came on only fully open) and the boot animation on every panel
            // (scripts/patch-bootanim-multidisplay.py: folded, the cover stayed black).
            PackageFile("yogi-services_patched.jar", FileRole.FRAMEWORK_JAR) +
            PackageFile("libbootanimation_preapex_patched.so", FileRole.GUEST_FIX) +
            // 0.4.59 (r12): Pixel Launcher with double tap to sleep on the home screen
            // (switcher/patches/pixel-launcher; the lock screen's is in Fold8PixelSystemUI.apk).
            PackageFile("OneOSPixelLauncher.apk", FileRole.GUEST_FIX)

    /**
     * Pixel 11 Fold image, Z Fold (F8U) (0.3.7), from out/overlays_pixel_f8u
     * (out/overlays_pixel_yogi plus the hinge, scripts/make-fold8-pixel.py --variant f8u):
     * exactly what a Pixel session uses (guest_prepare.sh). Guarded:
     * services_patched.jar with the guest vold as "gvld" (vold_patched,
     * service.incremental_patched.so). The signal poll (oneos-telephony.jar,
     * its .sha256 and OneOSPhoneInjection.apk), Pixel's status bar padding RRO
     * and OneOSGuest.apk. 22 APEX payloads: the 15 of every set, Google's
     * cellbroadcast, bt and nfcservices modules, the image's own telephonycore,
     * conscrypt and profiling (it has no platform framework-telecom.jar), and
     * GmsCore. No oplus jars, surfaceflinger or fold grid: the image has no
     * oplus-services.jar, Google's surfaceflinger is not patched, the grid is
     * for ColorOS's wallpaper app.
     */
    val PIXEL_F8U = PackageSet(
        id = ID_PIXEL_F8U,
        imageId = Images.ID_PIXEL_YOGI,
        sourceDir = "out/overlays_pixel_f8u_r23",
        // 0.4.59 (r7): Nothing OS's per-panel cutout for this phone (switcher/overlays/fold_display_cutout):
        // without it Pixel's cover had no cutout, its icons in the camera band and app headers under it.
        files = PIXEL_FILES + pixelHinge("OneOSPixelUnfold.apk") + PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
        omitted = listOf(TETHERING),
        approxBytes = 708_239_363L,
        hasReturnApp = true,
    )

    /**
     * Pixel 11 Pro image, Galaxy S26 Ultra (0.4.10), from out/overlays_pixel_kodiak:
     * the Pixel set's files, built from that image (all the guards, the guest
     * vold as gvld, the signal poll, the status bar padding RRO, GmsCore).
     */
    val PIXEL_SULTRA = PackageSet(
        id = ID_PIXEL_SULTRA,
        imageId = Images.ID_PIXEL_KODIAK,
        sourceDir = "out/overlays_pixel_kodiak_r25",
        files = PIXEL_FILES + PIXEL_DT2S + CAM95,
        omitted = listOf(TETHERING),
        approxBytes = 695_159_961L + 49701625L,
        hasReturnApp = true,
    )

    /** Pixel's base payloads plus the hinge, with the Fold8's unfold RRO (its measured 48dp bar and AOD too). */
    val PIXEL_F8 = PackageSet(
        id = ID_PIXEL_F8,
        imageId = Images.ID_PIXEL_YOGI,
        sourceDir = "out/overlays_pixel_fold8_r23",
        files = PIXEL_FILES + pixelHinge("Fold8PixelUnfold.apk"),
        omitted = listOf(TETHERING),
        approxBytes = 708_230_732L,
        hasReturnApp = true,
    )

    /**
     * Pixel 9 Pro XL image, Galaxy S25 Ultra, S25, S25+ and S24 Ultra (0.4.22), from
     * out/overlays_pixel_komodo: the Pixel set's files, built from that image (all
     * the guards, the guest vold as gvld, the signal poll, the status bar padding
     * RRO, GmsCore). Its services.jar keeps the OneOS classes in a dex of their
     * own (scripts/make-overlays.sh: classes2 was past 65536 method references).
     */
    val PIXEL9_SULTRA = PackageSet(
        id = ID_PIXEL9_SULTRA,
        imageId = Images.ID_PIXEL_KOMODO,
        sourceDir = "out/overlays_pixel_komodo_r22",
        // 0.4.47: this image's libcameracompatbilityinfo.so needs One UI's codes too (the Pixel 11 images' agree).
        files = PIXEL_FILES + PIXEL_DT2S + PackageFile("libcameracompatbilityinfo_patched.so", FileRole.GUARD_LIBRARY),
        omitted = listOf(TETHERING),
        approxBytes = 703_551_633L,
        hasReturnApp = true,
    )

    /**
     * Infinity-X 4.1, the Find X9 Ultra build, on every phone (0.4.27), from
     * out/overlays_infinityx: an AOSP-built system with OPPO's framework jars, so
     * it takes from both sides. Guarded: services_patched.jar and
     * oplus-services_patched.jar with every guard (and the wipe guard, which its
     * duress-PIN wipe needs), the guest vold as gvld for its own vold build, and
     * One UI's camera transaction codes in framework_patched.jar and
     * libcamera_client_patched.so. The AOSP signal poll (no
     * oplus-telephony-common.jar), the IMS extension backoff, OneOSGuest.apk and
     * 21 APEX payloads: the 15 of every set, its bt and nfcservices modules, its
     * telephonycore, conscrypt and profiling (no platform framework-telecom.jar,
     * as Pixel) and GmsCore (its gmssystem APEX, Pixel's layout). No
     * surfaceflinger (no QTI composer client in it). Its cellbroadcast module is
     * left out (0.4.28): built from source, it is signed with the build's
     * networkstack key, and with One UI's tethering and NetworkStack in the
     * guest system_server died on "Signature mismatch on system package
     * com.android.cellbroadcastservice for shared user android.uid.networkstack"
     * (S25 Ultra session 26ea59af). The guest keeps One UI's, as for tethering.
     */
    val INFINITYX = PackageSet(
        id = ID_INFINITYX,
        imageId = Images.ID_INFINITYX,
        sourceDir = "out/overlays_infinityx_r27", // 0.5.64 r26: framework_patched.jar keeps only camera IDs 0 and 1 (camera_aux_id_filter.py: the flashlight tile greyed out on Samsung's camera 23, 75d807056ff06967-1ff44809)
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("oplus-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            // 0.4.55 (r4): the SMS service centre as an international number (guest_smsc_international.py).
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            // 0.4.33: the status bar's corner padding, as on the Pixel images (r2).
            PackageFile("OneOSPixelStatusBar.apk", FileRole.RRO),
            // 0.4.55 (r4): One UI's camera, the Galaxy S26 Ultra's, rewritten for this image; 0.4.57 (r5)
            // with the system's camera icon in its notifications (fix_notification_icon.py).
            PackageFile("samcam.tar", FileRole.GUEST_FIX),
            // 0.5.52 (r22): the lock screen fingerprint ring (vdcoolok's pull request #152; OneOSGlyphView placed from
            // ro.oneos.fp_glyph) in the image's SystemUI, and services_patched.jar with the biometric removal guard.
            PackageFile("SystemUI_glyph.apk", FileRole.GUEST_FIX),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices", "telephonycore", "conscrypt", "profiling", "gmssystem"))
            .map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } + CAM95,
        omitted = listOf(TETHERING, CELLBROADCAST),
        approxBytes = 616_237_045L + 45904223L + 66_685_890L + 474L, // r26: +474 B (camera ID filter, guards.txt)
        hasReturnApp = true,
    )

    /**
     * HyperOS image (docs/hyperos.md), made for the Z Fold (F8U) and from 0.4.31 on every phone, from
     * out/overlays_hyperos_r10: services_patched.jar and Xiaomi's two guarded
     * jars (miui-services, apprecovery.proinstaller), framework.jar with One
     * UI's camera status format, miui-wifi-service.jar with checked HAL
     * extension casts, miui-telephony-common.jar without an IMS phone, the signal poll, the QTI IMS bind backoff,
     * socket_exec (starts hyos_spawner, which runs the launcher; r9: with --seqpacket, unused since run 12),
     * libaudiohal_aidl_patched.so (the guest audioserver without an audio
     * HAL adapter vendor extension), OneOSGuest.apk and the 16 APEX payloads
     * guest_prepare.sh mounts from this image (the 15 of every set and bt).
     * r7: the guest vold as "gvld" (vold_patched, service.incremental_patched.so;
     * services and miui-services look up gvld), so Back to One UI returns in place.
     * r8: services.jar's second built-in panel (the fold's cover) neither private nor
     * own-content-only (patches/qti_builtin_display_public.py).
     * r10 (0.4.31): One UI's camera transaction codes in framework_patched.jar
     * (patches/pixel_camera_abi.py) and libcamera_client_patched.so, the native
     * camera client with them (patches/pixel_camera_native.py); OneOSGuest.apk 0.2.
     */
    val HYPER_F8U = PackageSet(
        id = ID_HYPER_F8U,
        imageId = Images.ID_HYPEROS_LHASA,
        sourceDir = "out/overlays_hyperos_r35", // 0.5.64 r34: framework_patched.jar keeps only camera IDs 0 and 1 (camera_aux_id_filter.py: the flashlight tile greyed out on Samsung's camera 23, 75d807056ff06967-1ff44809)
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("apprecovery.proinstaller_patched.jar", FileRole.GUARD_JAR),
            // 0.4.57 (r15): also Samsung IMS's framework members (guest_secims_members.py).
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-wifi-service_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            // 0.4.37: SurfaceFlinger with the mode group read whole (patches/hyperos_sf_group.py).
            PackageFile("libsurfaceflinger_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("socket_exec", FileRole.GUEST_FIX),
            PackageFile("libaudiohal_aidl_patched.so", FileRole.GUEST_FIX),
            // 0.4.33: the wallpaper app starts on a one-panel phone (r11).
            PackageFile("MiWallpaper_patched.apk", FileRole.GUEST_FIX),
            // 0.4.59 (r16): the SMS fixes every other system has (guest_smsc_international.py,
            // guest_sms_invalid_response.py), and Samsung Camera: the Z Fold8 Ultra's for the folds,
            // the Galaxy S26 Ultra's for the bar phones (guest_prepare.sh picks it by form).
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("samcam.tar", FileRole.GUEST_FIX),
            PackageFile("samcam_bar.tar", FileRole.GUEST_FIX),
            // 0.4.70 (r25): Xiaomi's VendorRIL takes a HIDL radio (patches/hyperos_hidl_radio.py; the
            // MediaTek A phones had no SIM, waiting for Xiaomi's AIDL rild).
            PackageFile("xiaomi-opt-telephony_patched.jar", FileRole.FRAMEWORK_JAR),
        ) + (COMMON_PAYLOADS + "bt").map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } + CAM95,
        omitted = listOf(TETHERING),
        approxBytes = 628_211_783L + 52133799L + 6_195_087L, // r34: +6,195,087 B (camera ID filter; its classes2.dex now stored, guards.txt)
        hasReturnApp = true,
    )

    /**
     * HyperOS 4 Global (0.5.27), out/overlays_hyperos_hk_r2: [Images.HYPEROS_HONGKONG], Xiaomi's OS4.0.5.0.XFRMIXM.
     * The HyperOS guards as in [HYPER_F8U] plus miui-framework.jar (DisplayFeatureManager without Xiaomi's
     * displayfeature service), the guest vold as gvld, SurfaceFlinger with the mode group read whole, One UI's
     * camera for the phones (samcam.tar, samcam_a.tar for the A and M phones, samcam_bar.tar) and its stub
     * app (OneOSCameraProcessingStub.apk), the fold cutout overlay, the apex requirement list, and the 18 APEX
     * payloads (the 15 of every set, bt, cellbroadcast and gmssystem: GmsCore, presented as on the One UI 9.5
     * image). Tethering never mounts.
     */
    val HYPER_HK = PackageSet(
        id = ID_HYPER_HK,
        imageId = Images.ID_HYPEROS_HONGKONG,
        sourceDir = "out/overlays_hyperos_hk_r12", // 0.5.64 r8: PR #454 HyperOS 4 Global on One UI 9.5: privacy display regions in SurfaceFlinger, back-gesture edge, privacy panel, gaze-alert shield bridge, face-enrolled gate; the guest's own fingerprint and face (guest_fp_own, hyperos_face_own), HyperOS's launcher on One UI 9.5 (cci_oneui95_app_parcel)
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("apprecovery.proinstaller_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-wifi-service_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("miui-framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libsurfaceflinger_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("socket_exec", FileRole.GUEST_FIX),
            PackageFile("libaudiohal_aidl_patched.so", FileRole.GUEST_FIX),
            PackageFile("OneOSCameraProcessingStub.apk", FileRole.GUEST_FIX),
            PackageFile("samcam.tar", FileRole.GUEST_FIX),
            PackageFile("samcam_a.tar", FileRole.GUEST_FIX),
            PackageFile("samcam_bar.tar", FileRole.GUEST_FIX),
        ) + (COMMON_PAYLOADS + listOf("bt", "cellbroadcast", "gmssystem")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } + CAM95,
        omitted = listOf(TETHERING),
        approxBytes = 866_589_706L + 52343413L + 17_757L, // r8: PR #454 patches (+17,757 B)
        hasReturnApp = true,
    )

    /**
     * Nothing OS 5.0 (0.4.33), out/overlays_nothing_r11. The smallest set so far:
     * Nothing's system is close enough to AOSP that only services.jar and
     * framework.jar need the guards. It does have a vendor framework jar,
     * nt-services.jar (system_server's class path, first run 2026-10-30), but
     * unlike oplus-services.jar and miui-services.jar nothing in it reaches
     * storage directly: its only "vold" is the property prefix "persist.vold."
     * in NtOnlineConfigHelper, and its one StorageManager use is the framework
     * API (checkPermissionReadImages in the lock-screen wallpaper), which goes
     * through the guarded StorageManagerService. So it is left as it is.
     * r2 adds the guest vold:
     * its build is in make-overlays.sh's table from 0.4.33, so the guest
     * registers "gvld" and Back to One UI returns in place, without a reboot.
     *
     * Not in it, each for a reason make-overlays.sh reported rather than failed on:
     * - gmssystem_payload.img: its GmsCore is an ordinary priv-app, not an APEX
     *   to present, so Google services are hideable ([ImageRef.gmsHideable]).
     * It is the first set to carry surfaceflinger_patched for a non-ColorOS image.
     */
    val NOTHING_F8U = PackageSet(
        id = ID_NOTHING_F8U,
        imageId = Images.ID_NOTHING_METROID,
        sourceDir = "out/overlays_nothing_r44", // 0.5.17 r36: fingerprint from One UI, removal guard
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            // 0.4.57 (r23): also Samsung IMS's framework members (guest_secims_members.py).
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("nt-telephony-common_patched.jar", FileRole.FRAMEWORK_JAR),
            // The split shade in portrait on a tablet-width panel, which this
            // image only has a landscape value for, and the two panels' own
            // cutouts (the inner one has none on this phone).
            PackageFile("OneOSTabletQs.apk", FileRole.RRO),
            // Quick settings at the screen's own density on the inner panel
            // (r12): Nothing draws them as if every screen were 420 dp wide,
            // 859 dpi there, and half the panel was off the screen.
            PackageFile("SystemUI_patched.apk", FileRole.GUEST_FIX),
            // The app drawer's category boxes per row from the width (r13): two
            // per row on any screen made boxes of about 1000 x 1100 px there.
            PackageFile("NothingLauncher3_patched.apk", FileRole.GUEST_FIX),
            // Nothing's ringtone kits from its own vendor image (r17): the
            // ringtone generator composes every ringtone from them.
            PackageFile("nothing_customringtone.tar", FileRole.GUEST_FIX),
            // Nothing's own sounds (ringtones, notifications, alarms, UI) from
            // its vendor image's product/media (r17); its haptic patterns are in
            // the ringtone kit tar.
            PackageFile("nothing_product_media.tar", FileRole.GUEST_FIX),
            // The boot animation on both panels (r17): built for the first
            // display only, it played on the inner panel with the phone folded.
            PackageFile("libbootanimation_preapex_patched.so", FileRole.GUEST_FIX),
            // The ringtone generator's haptic library reading an OneOS prop for
            // its Nothing device check (r17): the Fold's own name stopped it.
            PackageFile("NothingGenerateRingtoneService_patched.apk", FileRole.GUEST_FIX),
            // The signal poll (r11): Samsung's RIL sends no signal strength
            // indication, so the bar stayed at its first reading. The RRO goes
            // in /oem, the last in this guest's overlay order (run 10), where it
            // outranks the image's own product/overlay/TelephonyResCommon_Sys.apk
            // injection config (Qualcomm's factory, which crash-looped the phone).
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            // About phone with the phone's own hardware, cameras and picture (r17).
            PackageFile("OneOSNtAbout.apk", FileRole.RRO),
            // The same on the other Nothing phones (0.4.35): their own pictures and lenses.
            PackageFile("OneOSNtAboutFold8.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutPhone.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutS26U.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutFlip.apk", FileRole.RRO),
            // Essential Space on a double press of power (no Essential key here).
            PackageFile("OneOSNtEssentialKey.apk", FileRole.RRO),
            // One UI's brightness range for the slider (Nothing's reached 2600 nits).
            PackageFile("OneOSBrightnessRange.apk", FileRole.RRO),
            // One UI's camera, rewritten for this image (scripts/samsung-camera,
            // 0.4.35): guest_prepare.sh unpacks it into the stage's samcam_build.
            PackageFile("samcam.tar", FileRole.GUEST_FIX),
            // 0.4.55: the Galaxy S26 Ultra's camera for the bar phones and flips (guest_prepare.sh picks it by form).
            // 0.4.57 (r23): both with the system's camera icon in their notifications (fix_notification_icon.py).
            PackageFile("samcam_bar.tar", FileRole.GUEST_FIX),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
            + PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD) + CAM95,
        omitted = listOf(TETHERING),
        approxBytes = 908_819_304L + 50399950L,
        hasReturnApp = true,
    )

    /**
     * Nothing OS 5.0 for the Galaxy A series (0.5.15, untested): [Images.NOTHING_ASTEROIDS], the Phone
     * (3a) build. make-overlays.sh on that image (vold and SurfaceFlinger pinned for it; its
     * service.incremental.so and crashrecovery APEX are Metroid's), the same Nothing fixes as
     * [NOTHING_F8U] (SystemUI, launcher, About pages, signal poll, Essential key), and:
     * - no ringtone generator or kits: this build has no NothingGenerateRingtoneService; Nothing's
     *   sounds come from nothing_product_media.tar (Metroid's vendor product/media, the same family);
     * - OneOSBrightnessRange34.apk, the slider's range for panels at One UI brightnessMaximum about 3.4
     *   (guest_prepare.sh picks it from One UI's value; the Fold's range topped out at two thirds);
     * - samcam_a.tar, the Galaxy A36's own camera rewritten for this image (video without
     *   libmediaresourcehelper);
     * - GmsCore from its gmssystem APEX, presented as on the Pixel images.
     */
    val NOTHING_A = PackageSet(
        id = ID_NOTHING_A,
        imageId = Images.ID_NOTHING_ASTEROIDS,
        sourceDir = "out/overlays_nothing_a_r9", // 0.5.21 r6: video rotation in samcam_a; 0.5.18 r5: OneOSSehTouch (TEST, not uploaded yet); 0.5.17 r2: fingerprint from One UI, removal guard
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("nt-telephony-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("OneOSTabletQs.apk", FileRole.RRO),
            PackageFile("SystemUI_patched.apk", FileRole.GUEST_FIX),
            PackageFile("NothingLauncher3_patched.apk", FileRole.GUEST_FIX),
            PackageFile("nothing_product_media.tar", FileRole.GUEST_FIX),
            PackageFile("libbootanimation_preapex_patched.so", FileRole.GUEST_FIX),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("OneOSNtAbout.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutFold8.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutPhone.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutS26U.apk", FileRole.RRO),
            PackageFile("OneOSNtAboutFlip.apk", FileRole.RRO),
            PackageFile("OneOSNtEssentialKey.apk", FileRole.RRO),
            PackageFile("OneOSBrightnessRange.apk", FileRole.RRO),
            PackageFile("OneOSBrightnessRange34.apk", FileRole.RRO),
            PackageFile("samcam_a.tar", FileRole.GUEST_FIX),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices", "gmssystem")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
            + PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD),
        omitted = listOf(TETHERING),
        approxBytes = 924_702_781L,
        hasReturnApp = true,
    )

    /**
     * OxygenOS 16 for One UI 8 phones (0.4.67, experimental): ColorOS's common files (the image has
     * oplus-services.jar; make-overlays.sh with ONEOS_NO_CAMERA_ABI=1 and One UI 8.5's installd table),
     * the conscrypt and profiling payloads it carries, no camera bridge yet (no One UI 8 camera tables
     * on the server). r2 (0.4.69): the guest vold as "gvld" (vold_patched, service.incremental_patched.so,
     * the gvld lookups in both guard jars; make-overlays.sh pins the CPH2745 binaries), so the return no
     * longer reboots on "vold is not registered" (0.4.67 S22 Ultra 96977dcc, A34 deb8690c).
     */
    val OXYGEN16 = PackageSet(
        id = ID_OXYGEN16,
        imageId = Images.ID_OXYGEN16,
        sourceDir = "out/overlays_oxygen16_r4",
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("oplus-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("oplus-telephony-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
            PackageFile("guards.txt", FileRole.GUARDS),
        ) + (COMMON_PAYLOADS + listOf("cellbroadcast", "conscrypt", "profiling")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) },
        omitted = listOf(TETHERING, WALLPAPER_GRID_RRO, "OneOSFoldCutout.apk", "OneOSTabletQs.apk", "oneos-apex-requires.txt"),
        approxBytes = 335_237_611L,
        hasReturnApp = true,
    )

    /**
     * OxygenOS 17 for tablets (0.5.41, testing; [Images.OXYGEN17_PAD], the Galaxy Tab profiles only): make-overlays.sh on
     * the OnePlus Pad 4 image (out/overlays_oxygen17pad_r1, r2 + samcam.tar: the guard jars, the guest vold as gvld (the Find X9 Ultra IN
     * layout), SurfaceFlinger without the QTI composer client, One UI's camera codes, the SMS centre, OPPO's IMS
     * provisioning, raise to wake from a Galaxy's pick-up sensor, the OneOS app and 16 APEX payloads).
     */
    val OXYGEN17_PAD = PackageSet(
        id = ID_OXYGEN17_PAD,
        imageId = Images.ID_OXYGEN17_PAD,
        sourceDir = "out/overlays_oxygen17pad_r5", // 0.5.65 r2: samcam.tar, the S26 Ultra's Samsung Camera for this image (OPPO's camera died at start on its SDK, Tab S11 Ultra 8237b690daaa7ff2)
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("oplus-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("oplus-telephony-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
            PackageFile("guards.txt", FileRole.GUARDS),
            OPLUS_FRAMEWORK_IMS,
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("OplusGestureUI_patched.apk", FileRole.GUEST_FIX),
            PackageFile("OplusGestureUI_patched.apk.src_sha256", FileRole.GUEST_FIX),
            // 0.5.65 (r2): guest_prepare.sh unpacks it into the stage's samcam_build; OplusCamera is then hidden.
            PackageFile("samcam.tar", FileRole.GUEST_FIX),
        ) + (COMMON_PAYLOADS + listOf("cellbroadcast")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) },
        omitted = listOf(TETHERING, WALLPAPER_GRID_RRO, "OneOSFoldCutout.apk", "OneOSTabletQs.apk", "oneos-apex-requires.txt"),
        approxBytes = 520_379_164L + 12_290L,
        hasReturnApp = true,
    )

    /**
     * OriginOS 7 (0.4.73, experimental): vivo's CN PD2609MA build on the Snapdragon S25/S26 series and the
     * Z Fold7/8 phones (0.4.82: also the Snapdragon S24 and S23 phones, 0.4.83 the Exynos S24 and S24+, the same set). Set r18 (out/overlays_originos_cn_r18, 0.4.95: r17 with the guest's own screen lock in services_patched.jar; r17: make-overlays.sh with the CN vendor's
     * vivo_config.ini; vivo_guards.py, vivo_brightness.py and the other vivo patches; the fold cutout overlay
     * with the cover's lens): its own services, vivo-services, framework and telephony jars, the guest vold as
     * gvld, vivo's display/input/Bluetooth/composer libraries, the patched launcher, vivo's feature list, the
     * signal poll, the image's own APEX payloads (gmssystem: Play services) and the camera client.
     */
    val ORIGINOS = PackageSet(
        id = ID_ORIGINOS,
        imageId = Images.ID_ORIGINOS7,
        sourceDir = "out/overlays_originos_cn_r32", // r31: haptics one-shots (A36 HAL refuses prebaked), FingerprintUI_patched (biometrics crash loop); r30: vivo_ohaptics_wire (rich haptics); r29: vivo_sensor_nolock (deadlock); r28: vivo_sensor_null (first transition NPE) + vivo_haptics_map.
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vivo-services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vivo-telephony-common-platform-ex_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework-adapter_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("vivo-framework_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("vivo-service-wifi_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("vivo-service-wifi-ex-impl_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("framework-wifi_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("BBKLauncher2_patched.apk", FileRole.GUEST_FIX),
            PackageFile("BBKLauncher2_patched.apk.src_sha256", FileRole.GUEST_FIX),
            PackageFile("FingerprintUI_patched.apk", FileRole.GUEST_FIX),
            PackageFile("FingerprintUI_patched.apk.src_sha256", FileRole.GUEST_FIX),
            PackageFile("oneos-vivo-features.txt", FileRole.GUEST_FIX),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
            PackageFile("libandroid_servers_patched.so", FileRole.GUEST_FIX),
            PackageFile("libbluetooth_jni_patched.so", FileRole.GUEST_FIX),
            PackageFile("libcomposer_ext_patched.so", FileRole.GUEST_FIX),
            PackageFile("libinputflinger_patched.so", FileRole.GUEST_FIX),
            PackageFile("libinputservice_patched.so", FileRole.GUEST_FIX),
            PackageFile("libsensorservice_patched.so", FileRole.GUEST_FIX),
            PackageFile(GMS_PAYLOAD, FileRole.APEX_PAYLOAD),
            PackageFile(TETHERING, FileRole.APEX_PAYLOAD),
        ) + (COMMON_PAYLOADS + listOf("bt", "conscrypt", "crashrecovery", "profiling", "telephonycore", "wifi")).distinct()
            .map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } + CAM95,
        omitted = listOf(WALLPAPER_GRID_RRO, "OneOSTabletQs.apk"),
        approxBytes = 875_233_991L + 56044939L,
        hasReturnApp = true,
    )

    /**
     * LineageOS 24 (0.5.06, experimental), the OnePlus 15 (infiniti) nightly of 2026-11-11, on every phone that offers
     * it, from out/overlays_lineage_r1: a source-built AOSP system like Infinity-X, but without OPPO's jars (no
     * oplus-services_patched.jar) and with no samcam.tar. services_patched.jar and framework_patched.jar with
     * the guards and One UI's camera codes (libcamera_client_patched.so), the guest vold as gvld, the IMS extension
     * backoff, the AOSP signal poll, OneOSGuest.apk, the fold and tablet overlays and 20 APEX payloads (the
     * 15 of every set and the bt, nfcservices, telephonycore, conscrypt and profiling modules). No gmssystem
     * payload: the image has no Google apps, so guest_google.sh (FULL mode, keyed on this set's id) lays One UI's
     * Play services, Play Store and Services Framework over the guest's product partition at session time.
     * Neither tethering nor the cellbroadcast module (source-built, signed with the build's networkstack key; One UI's
     * stays, as for Infinity-X).
     */
    val LINEAGE = PackageSet(
        id = ID_LINEAGE,
        imageId = Images.ID_LINEAGE,
        sourceDir = "out/overlays_lineage_r25", // 0.5.64 r22: both framework jars keep only camera IDs 0 and 1 (camera_aux_id_filter.py LineageOS shape: the flashlight tile greyed out on Samsung's camera 23, 75d807056ff06967-1ff44809). 0.5.58 r20: no boot loop when the face HAL gives no session (S23). 0.5.21 r8: video rotation in samcam_a and samcam_bar
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("OneOSPixelStatusBar.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("OneOSTabletQs.apk", FileRole.RRO),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices", "telephonycore", "conscrypt", "profiling"))
            .map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } +
            // 0.5.06 r2: AOD (SystemUI's doze service at boot), the Pixel sets' overlay.
            PackageFile("OneOSPixelDoze.apk", FileRole.RRO) +
            // 0.5.07 r3: the boot animation on every panel (patch-bootanim-multidisplay.py, Lineage's form).
            PackageFile("libbootanimation_preapex_patched.so", FileRole.GUEST_FIX) +
            // 0.5.14 r6: Samsung Camera (guest_prepare.sh picks one per phone): the Galaxy A36's own for the A and M
            // phones (samcam_a.tar), the S26 Ultra's for the bar phones (samcam_bar.tar); and the current guest app,
            // which knows LineageOS (r5's showed the ColorOS artwork).
            PackageFile("samcam_a.tar", FileRole.GUEST_FIX) +
            PackageFile("samcam_bar.tar", FileRole.GUEST_FIX) + CAM95,
        omitted = listOf(TETHERING, CELLBROADCAST),
        approxBytes = 387_175_398L + 8_538L + 118_120L + 80_261_120L + 78_120_960L + 45756789L + 6963L + 3154L + 567L, // r22: camera ID filter
        hasReturnApp = true,
    )

    /**
     * One UI 9.5 for the phones on One UI 9 (0.5.22, untested): [Images.ONEUI95], the Galaxy S26 Ultra build
     * (S948BXXU6ZZKN). make-overlays.sh on that image (r1): the guard jars and One UI's camera codes, the
     * signal poll, OneOSGuest.apk, the 22 APEX payloads (the 15 of every set and bt, nfcservices, gmssystem,
     * npumanager, telephonycore, webapp and the cellbroadcast module), and oneui_floating_add.txt, the image's
     * software floating features for guest_prepare.sh's merge. No guest vold or SurfaceFlinger patch in
     * this set. Tethering never mounts. r2 (0.5.23): framework_patched.jar with Privacy Display off
     * (patches/oneui_no_privacy_display.py; the S26 Ultra panel feature, on in the image at build time).
     * r4: framework_patched.jar also turns the engmode client off where the phone's VINTF lacks
     * ISehEngmode/default (patches/oneui_engmode_undeclared.py; the S23 family waited forever for it).
     * r9 (0.5.32): samcam_a_oneui.tar, the Galaxy A36's own Samsung Camera (and the five libraries the image
     * lacks), bound by guest_prepare.sh over the image's S26 Ultra camera on Galaxy A and M phones (A17: the
     * S26 Ultra's camera died at launch in its resolution table).
     * r10 (0.5.33): the guest vold as "gvld" (vold_patched, service.incremental_patched.so, services_patched.jar
     * and framework_patched.jar through patches/guest_own_vold.py, --framework for Samsung's AppLockPolicy), so
     * One UI's vold keeps its names all session: every One UI 9.5 return had rebooted ("vold is not registered
     * now", 13 reports).
     */
    /** r14: the image's Samsung shell module, mounted on One UI 9 phones (beta 2 moved a framework call One UI 9's makes). */
    private val SHELL95 = PackageFile("samsung.shell_payload.img", FileRole.APEX_PAYLOAD)

    val ONEUI95 = PackageSet(
        id = ID_ONEUI95,
        imageId = Images.ID_ONEUI95,
        sourceDir = "out/overlays_oneui95_r19", // r17: Samsung Device Health Manager patched for the guest (SDHMS, Device Care); r18 (0.5.80): vibrator DEFAULT_AMPLITUDE, framework jars with guest_csc_spoof.py; 0.5.57 r13: One UI 9.5 beta 2 (S948BXXU6ZZKU); r14: its Samsung shell module; 0.5.78 r15: beta 3 (S948BXXU7ZZLC); 0.5.79 r16: Smart Suggestions (Now Brief) fallback + real-time audio threads for the root guest audioserver
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcameracompatbilityinfo_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
            PackageFile("oneui_floating_add.txt", FileRole.GUEST_FIX),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("OneOSPixelStatusBar.apk", FileRole.RRO),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            PackageFile("samcam_a_oneui.tar", FileRole.GUEST_FIX),
            // r17: One UI 9.5's SDHMS with patches/oneui_sdhms_guest.py, bound over the guest's; pinned by guards.txt.
            PackageFile("SamsungDeviceHealthManagerService_patched.apk", FileRole.GUARD_JAR),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices", "gmssystem", "npumanager", "telephonycore", "webapp")).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
            + PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD) + CAM95_FW + SHELL95,
        omitted = listOf(TETHERING),
        approxBytes = 584_720_823L + 77_086_720L + 1_542_200L + 1_813_456L + 58981151L + 372_736L + 13_621_233L, // r17: SDHMS
        hasReturnApp = true,
    )

    /**
     * One UI 9.5 on the Galaxy Z Fold8 only (0.5.35, Josh's pull request #328, r24): [ONEUI95]'s files with his Fold8
     * framework resources (Fold8OneUI95Framework.apk), SystemUI, Settings, Home and services.jar for the Fold8's two
     * panels, his framework_patched.jar (the Fold8's PDI fallback, gated on its model) and his guest app; the other
     * phones keep [ONEUI95] and never download these 333 MB (owner: "keep fold8 fixes fold8 only"). guest_prepare.sh
     * uses them only on profiles f8 and f8u (0.5.57, owner: "integrate the same f8 fixes for f8u") with the pinned
     * donor. Built from the r10 folder plus the files of release
     * thatjoshguy67/OneOS-files fold8-oneui95-r24, each checked against the pull request's pins.
     */
    val ONEUI95_F8 = ONEUI95.copy(
        id = ID_ONEUI95_F8,
        sourceDir = "out/overlays_oneui95_f8_r16", // r14 (0.5.80): r13 + SDHMS, the vibrator and CSC spoof patches; 0.5.78 r13: beta 3 (S948BXXU7ZZLC), Josh's jars and SystemUI, Settings and Home ported onto beta 3; 0.5.57 r4: beta 2, Josh's jars ported, F8U panel RRO; r5: the shell module; r6: Josh's SystemUI, Settings and Home ported to beta 2; r7: their signer blocks kept; r8: fold type from the phone (F8U is a FOLD); r9: inner-screen status bar chips; r10: inner rotation reversed (panel at 270); r11: taller inner status bar; 0.5.64 r12: the Fold8's inner rotation reversed too (Fold8OneUI95Framework.apk from source, SM-F971U d89e341c918e91c7-95ec47cc, 08a69b15807f0554-b828825c)
        files = listOf(
            PackageFile("Fold8OneUI95Framework.apk", FileRole.RRO),
            PackageFile("F8UOneUI95Framework.apk", FileRole.RRO),
            PackageFile("FoldOneUI95SystemUIChips.apk", FileRole.RRO),
            PackageFile("Fold8OneUI95SystemUI.apk", FileRole.GUEST_FIX),
            PackageFile("Fold8OneUI95Services.jar", FileRole.GUEST_FIX),
            PackageFile("Fold8OneUI95Settings.apk", FileRole.GUEST_FIX),
            PackageFile("Fold8OneUI95Home.apk", FileRole.GUEST_FIX),
        ) + (ONEUI95.files - CAM95_FW.toSet()),
        approxBytes = ONEUI95.approxBytes + 333_304_867L - 58981151L + 13_000L - 88_507_361L + 208_820L + 3_000L + 352L, // r12: guards.txt
    )

    /**
     * The image's own modules a One UI 8 phone (Android 16) cannot lend an Android 17 guest ([ONEUI95_A16]):
     * the S22's guest zygote died preloading libandroid.so on One UI 8's tethering module
     * ("cannot locate symbol AConnectivityNative_getNetworkBlockedReason", 0827ba2a), and the framework calls
     * the newer APIs of the others. oneui8test4: uprobestats too (bff57950: the zygote died in
     * SystemServiceRegistry on UprobestatsFrameworkInitializer, which only the image's module has on the boot class
     * path; the image's statsd needs its libuprobestats_client.so). One UI's adbd, virt and VNDK stay.
     * oneui8test5: not tethering. Its BPF maps are One UI's (One UI 8's module loaded them at boot; netd runs on
     * them), and the image's Android 17 train reads another layout: system_server died creating NetworkStatsService
     * on both S22s ("Cannot open ingress discard map", ValueSize, 21540664 and efae874f). One UI's module stays, with
     * [A17_CONNECTIVITY_NATIVE] for the one symbol the image's libandroid.so needs from it.
     */
    val A16_EXTRA_PAYLOADS: List<String> = listOf(
        "conscrypt", "profiling", "os.statsd", "media", "media.swcodec", "resolv", "ipsec", "uwb",
        "devicelock", "scheduling", "neuralnetworks", "tzdata", "uprobestats",
    )

    /**
     * Samsung's own system modules of the image for [ONEUI95_A16] (oneui8test4), staged as
     * samsung.<name>_payload.img and mounted on com.samsung.android.<name>: lifeguard and shell put One UI's jars on
     * the boot and system server class paths, the others are native libraries and linker configs built against
     * the image's system (imagecodec, spqr: the image's ART libraries). One UI 8's are One UI 8 builds.
     */
    /**
     * The image's libcom.android.tethering.connectivity_native.so for [ONEUI95_A16] (oneui8test5), bound over One UI's
     * in the guest's view of One UI's tethering module: the image's libandroid.so needs
     * AConnectivityNative_getNetworkBlockedReason, which One UI 8's module (360743340 on the S22s) does not have
     * (0827ba2a, and the A35 34c9856c). It needs only libc, libm, libdl, libbinder_ndk and the module's libc++.
     */
    const val A17_CONNECTIVITY_NATIVE = "tethering_connectivity_native_a17.so"

    val A16_SAMSUNG_PAYLOADS: List<String> = listOf(
        "lifeguard", "shell", "media.imagecodec.system", "spqr", "media.extractor", "media.swcodec.system",
        "mediacontextanalyzer",
    )

    /**
     * Tester builds only (-Poneos.a17OnA16=true, oneui8test3, r2 in oneui8test4, r3 in oneui8test5, r4 in oneui8test7: the image's
     * services, framework and telephony-common guard jars also patched by a16_connectivity_compat.py): One UI 9.5 on the phones held on One UI 8.0/8.5
     * ([Profiles.withOneUi95OnA16]). [ONEUI95]'s files plus the image's own [A16_EXTRA_PAYLOADS], which
     * guest_prepare.sh mounts only in such a session (A17_ON_A16): One UI 8's are Android 16 builds. Tethering
     * too, against the One UI 9 rule (its BPF maps are One UI's loader's), as the experiment.
     */
    /** Sets only a tester build's profiles offer (no APK series packs them; a tester build packs every set). */
    val TESTER_ONLY: Set<String> = setOf(ID_ONEUI95_A16, ID_X9U_IN_1105_A16, ID_EVOX_A16, ID_NOTHING_A_A16, ID_PIXEL18_A16, ID_LINEAGE_A16, ID_PIXELOS_A16, ID_INFINITYX_A16, ID_HYPER_HK_A16, ID_ORIGINOS_A16)

    val ONEUI95_A16 = ONEUI95.copy(
        id = ID_ONEUI95_A16,
        sourceDir = "out/overlays_oneui95_a16_r15", // r13 (0.5.80): r12 + SDHMS, the vibrator and CSC spoof patches; 0.5.78 r12: beta 3 (S948BXXU7ZZLC), r10's recipe; 0.5.58 r10: rebuilt from One UI 9.5 beta 2 (r9 was beta 1 against beta 2's libandroid_runtime: S22 Ultra outLen < MEMINFO_LIGHT_COUNT)
        // No One UI 9.5 camera codes (0.5.37's CAM95_FW): they are for One UI 9.5 phones. r7 (0.5.39): One UI 8's,
        // read on the S22 Ultra (host_camera_oneui8.txt, patches/a16_camera.py), which turn the camera on there.
        // r9 (0.5.45): One UI 8.5's (host_camera_oneui85.txt, read on the S23 FE): its cameraserver takes One UI 9.0's
        // CameraCompatibilityInfo where One UI 8 has an int; the One UI 8 jar's calls all failed there.
        files = (ONEUI95.files - CAM95_FW.toSet() - SHELL95) + A16_EXTRA_PAYLOADS.map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } +
            A16_SAMSUNG_PAYLOADS.map { PackageFile("samsung.${it}_payload.img", FileRole.APEX_PAYLOAD) } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR) + PackageFile("service-bluetooth_patched.jar", FileRole.GUARD_JAR),
        omitted = listOf(TETHERING),
        approxBytes = ONEUI95.approxBytes - 372_736L - 58981151L + 98672640L - 29175808L + 20684800L + 68848L + 58981599L + 58981391L + 1_246_869L + 613_511L, // r10: One UI 9.5 beta 2 files; r11: service-bluetooth_patched.jar
    )

    /**
     * ColorOS 17 (Find X9 Ultra IN) on the S22s held on One UI 8 (0.5.51, owner: "Since S22 can boot One UI 9.5 now, lets try
     * ColorOS 17 for them"; [Profiles.withColorOsOnA16]), as [ONEUI95_A16] does for One UI 9.5: [X9U_IN_1105_SULTRA]'s files
     * without One UI 9.5's camera codes, its services, framework and telephony-common guard jars also patched by
     * a16_connectivity_compat.py, the image's own [A16_EXTRA_PAYLOADS], its connectivity_native ([A17_CONNECTIVITY_NATIVE],
     * from its tethering module) and its framework with One UI 8's and One UI 8.5's camera codes (a16_camera.py).
     * guest_prepare.sh runs it as A17_ON_A16 (uprobestats_payload.img staged). Tethering stays One UI's (its BPF maps).
     */
    val X9U_A16_OWN_PAYLOADS: List<String> = listOf("nfcservices", "npumanager", "telephonycore", "webapp")

    /** The files of out/overlays_evox_a16_r7 without tethering_payload.img and cellbroadcast_payload.img, 0.5.57. */
    private const val EVOX_A16_APPROX_BYTES = 892_972_163L + 8_388_608L + 470L + 1_928L // r4: telephonycore grown 8 MiB; r6: camera ID filter; r7: OneOSSehTouch refresh

    /** Filled in when the set is built (out/overlays_x9u_in_1105_a16_r7). */
    private const val X9U_A16_APPROX_BYTES = 1_086_829_388L + 3_054L + 6_597L + 12_398L + 336L - 16L // r9: +32,668 B (O-Haptics, VRR); r10: OneOSSehTouch refresh; r11: guest fingerprint + HIDL screen status; r12: privacy password; r13: fp brightness flag; r17: forced composer brightness off (-16 B)

    val X9U_IN_1105_A16 = X9U_IN_1105_SULTRA.copy(
        id = ID_X9U_IN_1105_A16,
        sourceDir = "out/overlays_x9u_in_1105_a16_r27", // 0.5.79 r24: as x9u-in-1105 r32 (OneOSSehTouch composer brightness: not on MediaTek, level back on the 0..1 scale; A34 R3688, A16 4G). 0.5.77 r23 (r22 is lagtest2's): OneOSSehTouch's fingerprint brightness also through the composer (F55 panel ignored the sysfs boost, R3347). // r21: ColorOS forced composer brightness back, skipped only on MediaTek (persist.oneos.bl_hwc_auto; S23 FE/F55 open/close stutter from r17). r20: OneOSSehTouch sends the finger over HIDL as request 22 (S23 FE R3293, F55 R3309). r19: OneOSSehTouch circle at oneos_udfps (S23 FE R3285). r9: O-Haptics and Auto-select 60-120 Hz in oplus-services (PR #456)
        files = (X9U_IN_1105_SULTRA.files - CAM95.toSet()) +
            A16_EXTRA_PAYLOADS.map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR) +
            // r2: Android's NFC and NPU manager modules (oneui95_a16_r9's): ColorOS's SystemServiceRegistry calls their
            // initializers unguarded and One UI 8 has neither (both S22 testers: zygote died, NoClassDefFoundError).
            // r3: ColorOS's own telephonycore and webapp too (TelephonyServicesInitializer, WebAppFrameworkInitializer behind
            // flags ColorOS turns on; One UI 8 has neither module; abhera on coloros22test3: zygote still died).
            X9U_A16_OWN_PAYLOADS.map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) },
        approxBytes = X9U_A16_APPROX_BYTES,
    )

    /**
     * PixelOS 17 for the Galaxy A series (0.5.35, untested): [Images.PIXELOS_ONYX], the POCO F7 / Redmi Turbo 4 Pro build,
     * a source-built AOSP system with Google's apps that the ARMv8.2 A-series CPUs can run (Google's Pixel 9 Pro XL
     * build cannot: PAuth and RCpc2 in its linker). make-overlays.sh on that image (r1): the guard jars, the guest vold
     * as "gvld" (vold_patched, service.incremental_patched.so), One UI's camera codes, the signal poll, OneOSGuest.apk
     * and 21 APEX payloads, its gmssystem among them (presented, as on the Pixel images). Neither tethering nor the
     * cellbroadcast module (source-built, as for LineageOS). No Samsung Camera tar yet.
     */
    val PIXELOS = PackageSet(
        id = ID_PIXELOS,
        imageId = Images.ID_PIXELOS_ONYX,
        sourceDir = "out/overlays_pixelos_onyx_r13",
        files = listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("framework_patched.jar", FileRole.GUARD_JAR),
            PackageFile("vold_patched", FileRole.GUARD_EXECUTABLE),
            PackageFile("service.incremental_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("libcamera_client_patched.so", FileRole.GUARD_LIBRARY),
            PackageFile("telephony-common_patched.jar", FileRole.GUARD_JAR),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("ims-ext-common_patched.jar", FileRole.FRAMEWORK_JAR),
            PackageFile("oneos-telephony.jar", FileRole.INJECTION_JAR),
            PackageFile("oneos-telephony.sha256", FileRole.INJECTION_SHA256),
            PackageFile("OneOSPhoneInjection.apk", FileRole.RRO),
            PackageFile(GUEST_APP, FileRole.GUEST_APP),
            // 0.5.35 r2: AOD (owner, A36, 11-21: "AOD doesnt work"; getDozeComponent()=null), as for LineageOS.
            PackageFile("OneOSPixelDoze.apk", FileRole.RRO),
            // 0.5.35 r4: One UI's slider range (owner, A36: "Lowest brightness is still not very low"), as for Nothing OS.
            PackageFile("OneOSBrightnessRange.apk", FileRole.RRO),
            PackageFile("OneOSBrightnessRange34.apk", FileRole.RRO),
            PackageFile("OneOSPixelStatusBar.apk", FileRole.RRO),
            PackageFile("OneOSFoldCutout.apk", FileRole.RRO),
            PackageFile("OneOSTabletQs.apk", FileRole.RRO),
            PackageFile("oneos-apex-requires.txt", FileRole.GUEST_FIX),
        ) + (COMMON_PAYLOADS + listOf("bt", "nfcservices", "telephonycore", "conscrypt", "profiling", "gmssystem"))
            .map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } + CAM95,
        omitted = listOf(TETHERING, CELLBROADCAST),
        approxBytes = 515_455_466L + 3 * 8_538L + 46155307L + 3562L,
        hasReturnApp = true,
    )

    /**
     * Evolution X 12.4 for the Galaxy A36 (0.5.56, testing): [Images.EVOX_GARNET]. make-overlays.sh on that image (r1, the
     * guest vold as "gvld" for its pinned build) plus PixelOS r4's fingerprint patches on services_patched.jar and PixelOS's
     * AOD, brightness-range and tablet-QS overlays. Without the auxiliary-camera filter (its CameraManager is not one of
     * the shapes it knows) and without One UI 9.5's camera variants for now (the A36 is on One UI 9).
     * r3: Samsung Camera (owner, A36: "we need to bring over Samsung camera like PixelOS or InfinityX has"):
     * samcam_a.tar (the A36's own camera, A and M phones) and samcam_bar.tar (the S26 Ultra's, the other bar phones),
     * built by samsung-camera/build-cached.sh against this image, as for LineageOS.
     * r5 (0.5.57, owner: Evolution X on the flagships): One UI 9.5's camera variants (framework_patched_oneui95.jar with
     * the sixth CameraCompatibilityInfo field, libcamera_client_patched_oneui95.so), as the other Pixel-family sets.
     */
    val EVOX = PIXELOS.copy(
        id = ID_EVOX,
        imageId = Images.ID_EVOX_GARNET,
        sourceDir = "out/overlays_evox_garnet_r9",
        files = PIXELOS.files + PackageFile("samcam_a.tar", FileRole.GUEST_FIX) +
            PackageFile("samcam_bar.tar", FileRole.GUEST_FIX),
        approxBytes = 712_118_701L + 50_186_082L + 80L,
    )

    /**
     * Evolution X on the S22s held on One UI 8 (0.5.57, testers only; owner 12-03: "add evox to s22 this build", then
     * "post a test apk with EvoX in testing topic"; [Profiles.withAospOnA16]), as [X9U_IN_1105_A16] does for ColorOS 17:
     * [EVOX]'s files (r5's jars, every Evolution X patch kept) without One UI 9.5's camera codes, made by
     * scripts/make-a16-set.sh: its services, framework and telephony-common guard jars also patched by
     * a16_connectivity_compat.py (services: a16_call_listener_stub.py and a16_bootphase_connectivity.py too, then
     * LineageOS r19's guest_prox_hover, guest_seh_touch_refresh and guest_face_own; telephony-common: guest_signal_gate),
     * the image's own [A16_EXTRA_PAYLOADS] (its conscrypt and profiling were already in [EVOX]) and npumanager and webapp
     * (its SystemServiceRegistry calls their initializers, as ColorOS 17's: x9u r2/r3), its connectivity_native
     * ([A17_CONNECTIVITY_NATIVE]) and its framework with One UI 8's and One UI 8.5's camera codes (a16_camera.py).
     * guest_prepare.sh runs it as A17_ON_A16 (uprobestats_payload.img staged). Tethering stays One UI's; the source-built
     * cellbroadcast module stays out, as in [EVOX].
     */
    val EVOX_A16_OWN_PAYLOADS: List<String> = listOf("npumanager", "webapp")

    val EVOX_A16 = EVOX.copy(
        id = ID_EVOX_A16,
        // r2 (12-04): services_patched.jar with guest_face_own.py's null_session_guard (S23 LineageOS r19: the face HAL
        // gave no session for user 90 and system_server died at every boot).
        // r6 (0.5.64): the three framework jars keep only camera IDs 0 and 1 (camera_aux_id_filter.py, as evox r6: the
        // flashlight tile greyed out on Samsung's camera 23, A34 EvoX R1494, 75d807056ff06967-1ff44809).
        sourceDir = "out/overlays_evox_a16_r12",
        files = (EVOX.files - CAM95.toSet()) +
            (A16_EXTRA_PAYLOADS + EVOX_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
                .filter { it !in EVOX.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR),
        approxBytes = EVOX_A16_APPROX_BYTES + 360L,
    )

    /**
     * 0.5.69 (owner 12-11: "pixelOS, evoX and infinityX for OneUI 8 devices"): LineageOS 24, PixelOS 17 and Infinity-X 4.1 on the phones held
     * on One UI 8 ([Profiles.AOSP_A16_PROFILES], [Profiles.withAospOnA16]), made as [EVOX_A16] (scripts/make-a16-set.sh on
     * lineage r22 / pixelos_onyx r10 and their images): no One UI 9.5 camera files; the image's own [A16_EXTRA_PAYLOADS] and
     * npumanager, webapp; [A17_CONNECTIVITY_NATIVE]; framework with One UI 8's and One UI 8.5's camera codes. Untested.
     */
    private fun aospA16(base: PackageSet, id: String, dir: String, bytes: Long): PackageSet = base.copy(
        id = id,
        sourceDir = dir,
        files = (base.files - CAM95.toSet()) +
            (A16_EXTRA_PAYLOADS + EVOX_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
                .filter { it !in base.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR),
        approxBytes = bytes,
    )

    val LINEAGE_A16 = aospA16(LINEAGE, ID_LINEAGE_A16, "out/overlays_lineage_a16_r8", 717_710_958L + 1_256L + 3_534_848L + 376L) // r2: OneOSSehTouch refresh; r3: telephonycore telecom resources fix (+3_534_848 B)
    val PIXELOS_A16 = aospA16(PIXELOS, ID_PIXELOS_A16, "out/overlays_pixelos_a16_r8", 688_569_007L + 1_392L + 3_477_504L + 344L) // r2: OneOSSehTouch refresh; r3: telephonycore telecom resources fix (+3_477_504 B)
    /** Infinity-X 4.1 as [LINEAGE_A16] (infinityx r26 and its image); no OneOSSehTouch in its set, so no touch refresh patch. Untested. */
    val INFINITYX_A16 = aospA16(INFINITYX, ID_INFINITYX_A16, "out/overlays_infinityx_a16_r3", 854_142_983L + 3_559_424L) // r2: telephonycore telecom resources fix

    /**
     * Nothing OS 5 (the Phone (3a) build, [NOTHING_A]) on the S22s held on One UI 8 (0.5.59, pull request #416 by
     * ItsJustJoshDev, tested on the S22 S901E; [Profiles.withNothingOnA16]), as [X9U_IN_1105_A16] does for ColorOS 17:
     * [NOTHING_A]'s r8 files with its telephony-common_patched.jar also leaving out Phone.updateAllowedNetworkTypes'
     * setAllowedNetworkTypesBitmap call to the RIL (Nothing OS dropped IMS and LTE on the S22 with it), the Android 17
     * modules One UI 8 cannot lend ([A16_EXTRA_PAYLOADS] and npumanager, telephonycore, webapp), its connectivity_native
     * ([A17_CONNECTIVITY_NATIVE]) and qti-telephony-utils_patched.jar (the image's qti-telephony-utils.jar with
     * ims-ext-common_patched.jar's dex as classes2.dex, bound read-only by guest_prepare.sh only in such a session).
     * guest_prepare.sh runs it as A17_ON_A16 (uprobestats_payload.img staged) with NT_A16's own steps. r3 adds the One UI 8
     * camera jars. Tethering stays One UI's.
     */
    val NOTHING_A16_OWN_PAYLOADS: List<String> = listOf("npumanager", "telephonycore", "webapp")

    val NOTHING_A_A16 = NOTHING_A.copy(
        id = ID_NOTHING_A_A16,
        sourceDir = "out/overlays_nothing_a_a16_r8",
        files = NOTHING_A.files + (A16_EXTRA_PAYLOADS + NOTHING_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("qti-telephony-utils_patched.jar", FileRole.FRAMEWORK_JAR) +
            // r3: One UI 8 and 8.5 camera codes (a16_camera.py), as evox-a16 (S22U R1931: camera off without them).
            PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) + PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR) +
            // r4 (0.5.62 tester): Nothing's Settings with its Android 17 connectivity calls guarded
            // (nothing_settings_a16_connectivity.py; S22U b6b156cbb098bcfc: Settings crashed on shouldShowAvoidBadWifiToggle).
            PackageFile("NothingSettings_patched.apk", FileRole.GUEST_FIX) + PackageFile("NothingSettings_patched.apk.src_sha256", FileRole.GUEST_FIX),
        approxBytes = 1_231_255_165L + 3_264L + 392L, // r5: OneOSSehTouch refresh (services_patched.jar)
    )

    /**
     * Android 18 Developer Preview for the Galaxy A36 (testing, owner 12-05): [Images.ANDROID18_GSI], Google's GSI with
     * Google's apps. make-overlays.sh on that image (r1) with its vold build pinned (gvld at 0xe15e, try_start 0x6bd20,
     * service.incremental 0x9b0b), ONEOS_GUEST_FP_CHAIN=1 (One UI's enrolments kept, sensor place, optical touch, the
     * guest's own fingerprint) and its 22 APEX payloads from Google's .capex files (tethering and cellbroadcast left to
     * the host, as PixelOS); its framework_patched.jar with One UI 9.0's camera codes and the native camera client and
     * CameraCompatibilityInfo libraries. Generic files from [EVOX] (AOD, brightness range, Samsung Camera tars). No
     * ims-ext-common (the GSI has none), no gmssystem module (Google's apps are in its product partition) and no
     * One UI 9.5 camera variants (the A36 is on One UI 9).
     */
    val ANDROID18 = EVOX.copy(
        id = ID_ANDROID18,
        imageId = Images.ID_ANDROID18_GSI,
        // r2: the image's os.statsd and uprobestats (guest_prepare.sh mounts them for a preview image). r3: CameraStatus
        // without its sixth field (clientUserId) in framework_patched.jar and libcamera_client_patched.so (One UI 9.0 writes five).
        // r4: guest_face_own and the fingerprint chain named in guards.txt (fingerprint and face under uid 90).
        sourceDir = "out/overlays_android18_r8",
        files = EVOX.files.filter {
            it.name != "ims-ext-common_patched.jar" && it.name != "gmssystem_payload.img" && it !in CAM95
        } + PackageFile("libcameracompatbilityinfo_patched.so", FileRole.GUARD_LIBRARY) +
            PackageFile("libbootanimation_preapex_patched.so", FileRole.GUEST_FIX) +
            listOf("os.statsd", "uprobestats").map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) },
        approxBytes = 590_495_296L,
    )

    /**
     * Motorola Hello UI 17 for the Galaxy A36 (owner's test, 12-19): [Images.HELLOUI17]. make-overlays.sh on that image (r1):
     * Motorola's LocalDisplayAdapter register layout, SurfaceFlinger's QTI composer client skipped (0x469ff0), its vold
     * build pinned (gvld at 0xef26, try_start 0x6436c, service.incremental 0x643d0); PixelOS r13's AOD and brightness-range
     * overlays (framework-only, no Pixel SystemUI). Tethering and cellbroadcast stay One UI's, as for PixelOS.
     */
    val HELLOUI17 = PIXELOS.copy(
        id = ID_HELLOUI17,
        imageId = Images.ID_HELLOUI17,
        sourceDir = "out/overlays_helloui17_r5",
        // Google's own cellbroadcast module (com.google.android.cellbroadcast_compressed.apex, Google-signed like One UI's
        // networkstack) staged: guest_prepare.sh refuses to start an image with Google's module and no payload (first A36 run).
        // Motorola's own modules (com.motorola.enterprise, com.motorola.motosecure: framework-moto-*.jar on its boot class
        // path; without them the zygote died preloading SystemServiceRegistry, A36 12-20).
        // r5 (12-21, Hello UI on every One UI 9 phone): One UI 9.5 phones' camera files too (PIXELOS.files carries them).
        files = PIXELOS.files + PackageFile("surfaceflinger_patched", FileRole.SURFACEFLINGER) +
            PackageFile(CELLBROADCAST, FileRole.APEX_PAYLOAD) +
            PackageFile("motorola.enterprise_payload.img", FileRole.APEX_PAYLOAD) +
            PackageFile("motorola.motosecure_payload.img", FileRole.APEX_PAYLOAD) +
            // Face enrolment with Samsung's face HAL: SettingsMoto's preview no longer takes the HAL's camera
            // (moto_face_hal_camera.py, bound by guest_prepare.sh; owner's A36 12-20).
            PackageFile("SettingsMoto_patched.apk", FileRole.GUEST_FIX) +
            PackageFile("SettingsMoto_patched.apk.src_sha256", FileRole.GUEST_FIX) +
            // Lock screen fingerprint on every wake + Galaxy haptics (moto_systemui.py, bound by guest_prepare.sh;
            // owner's A36 12-20).
            PackageFile("SystemUIMoto_patched.apk", FileRole.GUEST_FIX) +
            PackageFile("SystemUIMoto_patched.apk.src_sha256", FileRole.GUEST_FIX),
        omitted = listOf(TETHERING),
        approxBytes = 842_801_052L,
    )

    /**
     * Android 18 Developer Preview, Pixel 7 build, for the Galaxy A36 (testing): [Images.PIXEL18_PANTHER]. make-overlays.sh
     * with its vold build pinned (try_start 0x6a054) and ONEOS_GUEST_FP_CHAIN=1, as [ANDROID18]; Evolution X r6's
     * generic files. Its Google apps live in its product partition (no gmssystem module).
     */
    val PIXEL18 = ANDROID18.copy(
        id = ID_PIXEL18,
        imageId = Images.ID_PIXEL18_PANTHER,
        // r2: its Google Play services module staged (gmssystem_payload.img; PrebuiltGmsCore with m only): without it
        // the package manager died on the unactivated /product/apex/com.google.android.gmssystem APEX.
        // r4: services_patched.jar with the face feature guard and Now Playing on the fake sound-trigger module; double tap
        // to sleep and the Now Playing line above the fingerprint circle (PIXEL_DT2S, fold8_pixel.sh); face enrolment
        // progress in Google's Settings (SettingsGoogle_patched.apk, pixel_face_enroll_pct.py, bound by guest_prepare.sh).
        // r5: the fake module keeps listening after a forced recognition (ASI's state check on screen wake stopped Now
        // Playing); the Now Playing line's lift added to Google's burn-in offset, per view (test14: still at the bottom).
        // r6: SystemUI without the AOD dimming (it made locking slow). r7 (0.5.62, Pixel 18 on every One UI 9 bar phone): One UI
        // 9.5 phones' camera codes (CAM95, as Evolution X r5) and the SystemUI-only restart (guest_sysui_restart.py).
        // r8: services_patched.jar with oneui_mmac_empty_signer.py (Android 18 form): the Galaxy A07's vendor_mac_permissions.xml
        // has <package>-only signer stanzas, and on r7 (0.5.62) system_server stopped right after the boot animation with
        // "Unable to load SELinux MMAC policy" (A075F d5aa03bfda3782a8, A075M 508656e3c29b3e99; GUEST_DEAD after 40-50 s).
        sourceDir = "out/overlays_pixel18_panther_r11",
        files = ANDROID18.files + PackageFile("gmssystem_payload.img", FileRole.APEX_PAYLOAD) + PIXEL_DT2S +
            PackageFile("SettingsGoogle_patched.apk", FileRole.GUEST_FIX) +
            PackageFile("SettingsGoogle_patched.apk.src_sha256", FileRole.GUEST_FIX) + CAM95,
        approxBytes = 986_020_000L, // r8: services_patched.jar with oneui_mmac_empty_signer.py (Android 18 MMAC, S22U e59d3ff6f114f4ab)
    )

    /**
     * Pixel 18 on the S22s held on One UI 8 (0.5.62 tester APK, owner 12-06: "Follow oneui 8 as tester"), as [EVOX_A16]
     * (scripts/make-a16-set.sh on out/overlays_pixel18_panther_r7): its jars with the One UI 8 patches (a16_bootphase_connectivity.py
     * in its Android 18 form), the image's own Android 17/18 modules One UI 8 cannot lend ([A16_EXTRA_PAYLOADS] it lacked,
     * npumanager and webapp), its connectivity_native ([A17_CONNECTIVITY_NATIVE], from Google's tethering module) and its
     * framework with One UI 8's and One UI 8.5's camera codes. No One UI 9.5 camera files. Tethering and cellbroadcast stay
     * One UI's, as in [PIXEL18].
     */
    val PIXEL18_A16_PAYLOADS: List<String> = listOf(
        "media", "media.swcodec", "resolv", "ipsec", "uwb", "devicelock", "scheduling", "neuralnetworks", "npumanager", "webapp",
        // r5: the image's time zone module (com.google.android.tzdata6.apex): with One UI 8's, the image's Android 18 ICU
        // found no TZVersion and Google's apps crashed at start (S22s on 0.5.62-p18oneui8test4, 563549282a8c7473, cf1c06810dc41fe5).
        "tzdata",
    )

    val PIXEL18_A16 = PIXEL18.copy(
        id = ID_PIXEL18_A16,
        // r6 (0.5.64): SettingsGoogle_patched.apk without One UI 8's missing connectivity call (nothing_settings_a16_connectivity.py;
        // S22 Ultra 76c80deb53d39ccd: Settings search crashed on shouldShowAvoidBadWifiToggle).
        sourceDir = "out/overlays_pixel18_a16_r12",
        files = (PIXEL18.files - CAM95.toSet()) +
            PIXEL18_A16_PAYLOADS.map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }.filter { it !in PIXEL18.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR) +
            // r4 (0.5.62 tester): Android 18's Telecom takes its resources/UI apps from /system/priv-app too
            // (a18_telecom_priv_app.py; S22U db979e9840332bcd: String resource ID #0x0 binding TelecomService).
            PackageFile("service-telecom_patched.jar", FileRole.GUEST_FIX) + PackageFile("service-telecom_patched.jar.src_sha256", FileRole.GUEST_FIX),
        approxBytes = 1_129_854_998L + 8_183_808L + 1_572L + 344L, // r7: OneOSSehTouch refresh (services_patched.jar); r6: SettingsGoogle_patched.apk with its classes3.dex appended (+8,183,808 B); r2: services_patched.jar with oneui_mmac_empty_signer.py (S22U: MMAC policy); r3: guards.txt comment no longer read as a guard line; r4: service-telecom_patched.jar; r5: tzdata_payload.img
    )

    /**
     * 0.5.73 (owner 12-12: "Lets add hyperos for s22 series next"): HyperOS 4 Global on the S22s held on One UI 8
     * ([Profiles.withHyperOsOnA16]), made by scripts/make-a16-set.sh from [HYPER_HK] r9 with the image's files pulled by
     * scripts/image-pull.py (A16_SKIP=guest_prox_hover.py: Xiaomi's proximity controller has no 250 ms debounce). The
     * image calls the nfcservices, npumanager, telephonycore and webapp initializers; it has no NFC module of its own,
     * so nfcservices_payload.img is LineageOS's (AOSP, the same CP2A.260605.016 build). Untested.
     */
    val HYPER_HK_A16_OWN_PAYLOADS: List<String> = listOf("nfcservices", "npumanager", "telephonycore", "webapp")

    val HYPER_HK_A16 = HYPER_HK.copy(
        id = ID_HYPER_HK_A16,
        sourceDir = "out/overlays_hyperos_hk_a16_r5",
        files = (HYPER_HK.files - CAM95.toSet()) +
            (A16_EXTRA_PAYLOADS + HYPER_HK_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
                .filter { it !in HYPER_HK.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR),
        approxBytes = 1_074_155_006L,
    )

    /** Official LineageOS 24.0 (OnePlus 15, CP2A.260605.016) overlay set for Galaxy S21 on One UI 7 (SDK 35). */
    val LINEAGE_A15 = LINEAGE.copy(
        id = ID_LINEAGE_A15,
        sourceDir = "out/overlays_lineage_a15",
        files = LINEAGE.files.filter {
            it !in CAM95 && it.name != "samcam_a.tar" && it.name != "samcam_bar.tar"
        } + (A16_EXTRA_PAYLOADS + EVOX_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
            .filter { it !in LINEAGE.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) +
            PackageFile("framework_patched_oneui7.jar", FileRole.GUARD_JAR) +
            PackageFile("libbinder64_ap3a.so", FileRole.GUARD_LIBRARY),
        approxBytes = 519_288_506L,
    )

    /**
     * 0.5.79 (owner 12-17: "Add originOS to S22 series and S23FE and all"): OriginOS 7 on the phones held on One UI 8
     * ([Profiles.withOriginOsOnA16]), made by scripts/make-a16-set.sh from [ORIGINOS] r31 with the image's files pulled by
     * scripts/image-pull.py: One UI 8 / 8.5 camera jars in place of One UI 9.5's, the image's Android 17 modules One UI 8
     * cannot lend and connectivity_native. Untested (no One UI 8 phone here).
     */
    val ORIGINOS_A16_OWN_PAYLOADS: List<String> = listOf("nfcservices", "npumanager", "telephonycore", "webapp")

    val ORIGINOS_A16 = ORIGINOS.copy(
        id = ID_ORIGINOS_A16,
        sourceDir = "out/overlays_originos_a16_r2",
        files = (ORIGINOS.files - CAM95.toSet() - PackageFile(TETHERING, FileRole.APEX_PAYLOAD)) + // One UI's tethering stays
            (A16_EXTRA_PAYLOADS + ORIGINOS_A16_OWN_PAYLOADS).map { PackageFile("${it}_payload.img", FileRole.APEX_PAYLOAD) }
                .filter { it !in ORIGINOS.files } +
            PackageFile(A17_CONNECTIVITY_NATIVE, FileRole.GUEST_FIX) + PackageFile("framework_patched_oneui8.jar", FileRole.GUARD_JAR) +
            PackageFile("framework_patched_oneui85.jar", FileRole.GUARD_JAR),
        omitted = ORIGINOS.omitted + TETHERING, // as the build leaves it out (PackagesTest)
        approxBytes = 1_066_602_440L,
    )

    val ALL: List<PackageSet> = listOf(N6_GLOBAL_F8, N6_F8U, X9U_IN_1105_SULTRA, PIXEL_F8U, PIXEL_SULTRA, PIXEL_F8, PIXEL9_SULTRA, INFINITYX, HYPER_F8U, HYPER_HK, NOTHING_F8U, NOTHING_A, OXYGEN16, OXYGEN17_PAD, ORIGINOS, LINEAGE, LINEAGE_A15, ONEUI95, ONEUI95_F8, ONEUI95_A16, X9U_IN_1105_A16, NOTHING_A_A16, PIXELOS, EVOX, ANDROID18, PIXEL18, EVOX_A16, PIXEL18_A16, LINEAGE_A16, PIXELOS_A16, INFINITYX_A16, HYPER_HK_A16, ORIGINOS_A16, HELLOUI17)

    fun byId(id: String, sets: List<PackageSet> = ALL): PackageSet? = sets.firstOrNull { it.id == id }
}

/**
 * `<sha256>  <name>` lines, as sha256sum prints them (a `*` before the name,
 * binary mode, is accepted). Used for packages/<set>.sha256, guards.txt and
 * `$STAGE/files.sha256`. Lines starting with `#` are comments; names are flat
 * (no `/`, no leading `.`, no spaces).
 */
object ShaList {
    data class Parsed(val entries: Map<String, String>, val problems: List<String>)

    private val LINE = Regex("""^([0-9a-fA-F]{64}) [ *](\S+)$""")
    private val NAME = Regex("""^[A-Za-z0-9_][A-Za-z0-9._+-]*$""")

    fun parse(text: String): Parsed {
        val entries = linkedMapOf<String, String>()
        val problems = mutableListOf<String>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.removeSuffix("\r")
            if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
            val m = LINE.matchEntire(line)
            if (m == null) {
                problems += "line ${i + 1} is not '<sha256>  <name>'"
                return@forEachIndexed
            }
            val name = m.groupValues[2]
            if (!NAME.matches(name)) {
                problems += "line ${i + 1}: '$name' is not a flat file name"
                return@forEachIndexed
            }
            if (name in entries) problems += "$name listed twice"
            entries[name] = m.groupValues[1].lowercase(Locale.ROOT)
        }
        return Parsed(entries, problems)
    }

    /** sha256sum layout, sorted by name, one trailing newline. */
    fun render(entries: Map<String, String>): String =
        entries.entries.sortedBy { it.key }.joinToString("") { "${it.value}  ${it.key}\n" }
}
