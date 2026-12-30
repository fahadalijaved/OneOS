package com.fahadali.oneos.core.model

import java.util.Locale

/**
 * The system an image is a build of. Guest data stays with its own system:
 * a stage's ColorOS data is never kept for the Pixel image, nor Pixel data
 * for a ColorOS image (StageStatus.beginModes, root's `begin keep`, 0.3.7).
 * Infinity-X (0.4.27) is its own: its data has OPPO's and LineageOS's
 * packages too, and its updater, com.infinity.updater, tells it apart.
 */
/** PIXELOS (0.5.35): the PixelOS custom ROM, its own system (card, artwork, guest data), never Google's Pixel builds. */
enum class SystemFamily { COLOROS, PIXEL, INFINITYX, HYPEROS, NOTHING, OXYGENOS, ORIGINOS, LINEAGE, ONEUI, PIXELOS, MOTOROLA }

/**
 * One OneOS OS image as friends download it (a gzip of the ext4 system
 * image) and as root stages it (`$STAGE/system.raw`). Both hashes are pinned:
 * the app checks the .gz, root checks the unpacked bytes (AA4, XP2).
 */
data class ImageRef(
    val id: String,
    /** "ColorOS 17, Find X9 Ultra build": the technical label (All checks, the findings). */
    val label: String,
    /** "Find X9 Ultra": tells the builds of one system apart in technical messages. */
    val shortName: String,
    /**
     * The system's name as the user sees it, `{system}` in every plain text:
     * "ColorOS 17", "Pixel 11 Fold". Brand names live only here, in the
     * credits and in the legal line.
     */
    val name: String,
    /** Tells two images of the same [name] apart on the cards: "Find N6 global build", "Find X9 Ultra build"; null = none needed. */
    val variant: String?,
    /** One line for its card: "Google's Pixel software." */
    val blurb: String,
    /** The shared link "Download" opens in the browser (no in-app download yet); null = none. */
    val downloadUrl: String?,
    /** Guest SDK; must equal the host's (a guest shares One UI's system services). */
    val sdk: Int,
    val buildId: String,
    /** File name of the upload. */
    val gzName: String,
    val gzBytes: Long,
    val gzSha256: String,
    /** Unpacked size and SHA-256, as staged in `$STAGE/system.raw`. */
    val rawBytes: Long,
    val rawSha256: String,
    /** Where a session has run with it; null = untested. */
    val testedOn: String?,
    /** CPU features the image may not start without (missing = WARN). */
    val cpuRequired: List<String>,
    /** CPU features only some OPPO app and media libraries use (missing = WARN that those features may crash). */
    val cpuUsedByApps: List<String>,
    /**
     * Play services and the Play Store are in the image (the Pixel image; the
     * ColorOS CN builds have none). The image's card says so; a launch may hide
     * them only when [gmsHideable].
     */
    val googleServices: Boolean,
    /**
     * Sessions present the image's own GmsCore: its file sets stage
     * `gmssystem_payload.img`, which guest_prepare.sh mounts and presents
     * (docs/pixel-guest.md, "Google services"). Then Google services cannot be
     * hidden for a launch: oneos_switch.sh refuses `ONEOS_GUEST_HIDE_GMS=1`
     * next to that payload while `ONEOS_GUEST_GMS` is on, and session.env
     * cannot turn that off. [PackageSetsTest] keeps this equal to the sets.
     */
    val presentsGms: Boolean = false,
    /** Whose system it is: its guest data is kept only for an image of the same family. */
    val family: SystemFamily,
) {
    /**
     * The image's own download on the SourceForge mirror (0.4.59, project oneos-mirror, folder
     * images/): one file, resumable, from a mirror near the user. [downloadUrl] (the Drive
     * folder) stays the fallback.
     */
    val mirrorUrl: String get() = "${Images.MIRROR_FILES_URL}$gzName/download"

    /**
     * A launch may hide Google services (`ONEOS_GUEST_HIDE_GMS=1`, [SessionEnv],
     * root's `IMAGES_GMS`): the image has them and its sessions do not present them.
     */
    val gmsHideable: Boolean get() = googleServices && !presentsGms

    /** "Pixel 11 Fold (Android 17)", "ColorOS 17 · Find N6 global build (Android 17)": unique on a phone ([ImagesTest]). */
    val displayName: String
        get() = "$nameWithVariant (Android ${AndroidRelease.name(sdk)})"

    /** "ColorOS 17 · Find N6 global build", or just [name] when there is no [variant]. */
    val nameWithVariant: String get() = listOfNotNull(name, variant).joinToString(" · ")

    /** The gzip ISIZE trailer: the unpacked size mod 2^32 (RFC 1952), an early check before the hash. */
    val gzIsize: Long get() = rawBytes and 0xffff_ffffL

    fun gzMatches(bytes: Long, sha256: String): Boolean =
        bytes == gzBytes && sha256.lowercase(Locale.ROOT) == gzSha256

    fun rawMatches(bytes: Long, sha256: String): Boolean =
        bytes == rawBytes && sha256.lowercase(Locale.ROOT) == rawSha256
}

/**
 * The built-in image table. Sizes and hashes verified on the server on
 * 2026-10-22 (the Pixel 11 Fold image on 2026-10-24): the gunzip of each
 * upload is byte-identical to the server image. 0.3.7 dropped the Find X9
 * Ultra IN build (`coloros17-findx9u-in`); 0.4.11 takes it again.
 */
object Images {
    /**
     * The owner's shared folder the images are downloaded from (owner, 2026-10-24: no in-app download yet).
     * 0.4.41: the owner's Google Drive ("safer and easier for users"); 0.4.42: every image is there
     * (scripts/gofile-to-drive.py checked each against its pinned size and SHA-256).
     */
    const val SHARED_FOLDER_URL = "https://drive.google.com/drive/folders/1KuyNegquzVGxX3WfqyjQW5NErAYNEsUv"
    /** The SourceForge mirror's image folder (0.4.59); [ImageRef.mirrorUrl] adds `<gzName>/download`. */
    const val MIRROR_FILES_URL = "https://sourceforge.net/projects/oneos-mirror/files/images/"

    /** The gofile folder every image up to 0.4.40 was uploaded to; a manual mirror now, not linked from the app. */
    const val GOFILE_FOLDER_URL = "https://github.com/fahadalijaved/OneOS#where-the-images-come-from"

    /** What fixed texts say when no image is known: they never name a system. */
    const val OTHER_SYSTEM = "the other system"

    const val ID_FIND_N6 = "coloros17-findn6"
    const val ID_FIND_X9U_IN = "coloros17-findx9u-in"
    const val ID_FIND_X9U_IN_1105 = "coloros17-findx9u-in-1105"
    const val ID_PIXEL_YOGI = "pixel11fold-yogi"
    const val ID_PIXEL_KODIAK = "pixel11pro-kodiak"
    const val ID_HYPEROS_LHASA = "hyperos-lhasa"
    /** Starts with "hyper": switcher/assets/boot_status.sh names the boot splash from it. */
    const val ID_HYPEROS_HONGKONG = "hyperos-hongkong"
    const val ID_PIXEL_KOMODO = "pixel9proxl-komodo"
    const val ID_INFINITYX = "infinityx41-findx9u"
    const val ID_NOTHING_METROID = "nothingos5-metroid"
    const val ID_NOTHING_ASTEROIDS = "nothingos5-asteroids"
    const val ID_OXYGEN16 = "oxygenos16-cph2745"
    const val ID_OXYGEN17_PAD = "oxygenos17-opd2514"
    const val ID_ORIGINOS7 = "originos7-pd2609ma"
    /** Starts with "lineage": switcher/assets/boot_status.sh names the boot splash from it. */
    const val ID_LINEAGE = "lineage24-infiniti"
    /** Starts with "oneui": switcher/assets/boot_status.sh names the boot splash from it. */
    const val ID_ONEUI95 = "oneui95-s948b"
    const val ID_PIXELOS_ONYX = "pixelos17-onyx"
    const val ID_EVOX_GARNET = "evox17-garnet"
    const val ID_ANDROID18_GSI = "android18-gsi"
    const val ID_PIXEL18_PANTHER = "pixel18-panther"
    const val ID_HELLOUI17 = "helloui17-wukong"

    /** Where root stages the unpacked image. */
    const val STAGE_NAME = "system.raw"

    /** The ext4 superblock magic 0xEF53, little endian at byte 1080 of the unpacked image. */
    const val EXT4_MAGIC_OFFSET = 1080L
    const val EXT4_MAGIC = 0xEF53

    val FIND_N6 = ImageRef(
        id = ID_FIND_N6,
        label = "ColorOS 17, Find N6 global build",
        shortName = "Find N6",
        name = "ColorOS 17",
        variant = "Find N6 global build",
        blurb = "OPPO's global system from the Find N6, with Google Play, Live Alerts and the Dynamic Island.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        // 0.4.38: CPH2765_17.0.0.101(EX01) built without MysticGSI's debloat (UMS, Aod,
        // Metis, LockAssistant kept), replacing the CN build. Same base as the Find
        // X9 Ultra IN build (one vold, service.incremental and surfaceflinger).
        gzName = "OneOS_ColorOS17_FindN6_Global.img.gz",
        gzBytes = 7_213_271_568L,
        gzSha256 = "b3061160ab3fdb37cd491e94c05e41238898320c1a5efb016debabc20991f3ee",
        rawBytes = 14_829_686_784L,
        rawSha256 = "eec6c10581657b17f3164d6f964c749b351c4a7ec07233840da5f6a0ce28a47c",
        testedOn = "Galaxy Z Fold8 Ultra",
        cpuRequired = emptyList(),
        cpuUsedByApps = listOf("sve2", "sme"),
        googleServices = true,
        family = SystemFamily.COLOROS,
    )

    /**
     * The global (India) build of the same phone, back in 0.4.11 (0.3.3-0.3.6
     * took it; 0.3.7 dropped it when its server build was deleted for space):
     * Google's mainline modules, Play services and the Play Store in
     * my_product (owner: "IN build is just better"; friends run it). The
     * upload of 2026-10-25 is the 0.3.3 file, byte for byte. 0.4.38: rebuilt
     * from the same OTA (CPH2841IN) without MysticGSI's debloat, like the
     * Find N6 build (UMS, Aod, Metis kept: the Dynamic Island, Live Alerts).
     */
    val FIND_X9U_IN = ImageRef(
        id = ID_FIND_X9U_IN,
        label = "ColorOS 17, Find X9 Ultra IN build",
        shortName = "Find X9 Ultra IN",
        name = "ColorOS 17",
        variant = "global build",
        blurb = "OPPO's global system from the Find X9 Ultra, with Google Play, Live Alerts and the Dynamic Island.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_ColorOS17_FindX9Ultra_IN_Full.img.gz",
        gzBytes = 7_071_596_999L,
        gzSha256 = "c2eadd7e4ca2a136a91aa28f806fd99498b829d45929ff3d6fb6865d66f89bab",
        rawBytes = 14_669_168_640L,
        rawSha256 = "92c7cd8485dd6ef80d1f5c734ea13a8744510c15b77a18471eb11078df84ddb6",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = listOf("sve2", "sme"),
        googleServices = true,
        family = SystemFamily.COLOROS,
    )

    /**
     * 0.5.02: the newer Find X9 Ultra IN OTA (CPH2841IN, OPPO's bug fixes, security patch 2026-11-01),
     * offered next to [FIND_X9U_IN] on the same phones, untested (the owner's Fold cannot take the
     * IN build). Since 0.5.10 the only Find X9 Ultra IN build; a stage of the first one keeps its ColorOS
     * data when its phone moves to it ([DATA_UPGRADES]). Built
     * without debloat (`--type=coloros --no-debloat`); its set has its own surfaceflinger and vold pins.
     */
    val FIND_X9U_IN_1105 = ImageRef(
        id = ID_FIND_X9U_IN_1105,
        label = "ColorOS 17, Find X9 Ultra IN build (November update)",
        shortName = "Find X9 Ultra IN (Nov)",
        name = "ColorOS 17",
        variant = "global build, November update",
        blurb = "OPPO's newer global build from the Find X9 Ultra, with OPPO's latest fixes. Untested: try it and send a report.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_ColorOS17_FindX9Ultra_IN_1105.img.gz",
        gzBytes = 7_102_560_387L,
        gzSha256 = "43eeb00bcb7105c406d5fe299259fb8e84568c6631e6c8d763bb3ff23b1d0d20",
        rawBytes = 14_782_214_144L,
        rawSha256 = "6c089f2d043d60f34b40dd58ad44f88621163163c1664121753311a115da8d7c",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = listOf("sve2", "sme"),
        googleServices = true,
        family = SystemFamily.COLOROS,
    )

    /**
     * Google's Pixel 11 Fold system (yogi, `google/yogi/yogi:17/CD1A.261005.003.B1`),
     * built with MysticGSI (`scripts/build-gsi.sh --type pixel`,
     * `out/oneos-pixel-yogi.img`; docs/pixel-guest.md). Runs 41-44 booted it on
     * the Z Fold (F8U) from scripts/deploy-phone.sh; its set stages GmsCore.
     */
    val PIXEL_YOGI = ImageRef(
        id = ID_PIXEL_YOGI,
        label = "Pixel 11 Fold, yogi build",
        shortName = "Pixel 11 Fold",
        name = "Pixel 11 Fold",
        variant = null,
        blurb = "Google's system from the Pixel 11 Fold, with Google Play and Google's apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CD1A.261005.003.B1",
        gzName = "OneOS_Pixel11Fold_Full_ZFold8.img.gz",
        gzBytes = 3_288_346_862L,
        gzSha256 = "8fbe950c47629c439af0807fc6bbb2afa29308c65c215849bcfa7a01f6b9290d",
        rawBytes = 6_559_223_808L,
        rawSha256 = "8b303c37916288545b3b4a317c368d89680b5c3ce09873dc764381ddd0e32830",
        testedOn = "Z Fold (F8U)",
        // Disassembly of the image's /system/bin/bootstrap/linker64 (2026-10-24,
        // llvm-objdump; MysticGSI's build warning names MOPS and SME there, SVE/SVE2
        // in /system/bin/init): unguarded SVE in the loader itself (__linker_init,
        // ElfReader::Load, load_library, linker_memcpy) and SVE2 (MATCH in
        // android::base::Split, EOR3, XAR), so the image is built for an SVE2 CPU.
        // SME only in compiler-rt's SME state routines, each behind the CPU feature
        // bit, and MOPS only in the memmove/memset ifunc variants: it booted on the
        // F8U's SM8850, which has SVE, SVE2 and SME but no MOPS or SME2. No app or
        // library scan beyond the loader.
        cpuRequired = listOf("sve", "sve2"),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.PIXEL,
    )

    /**
     * Google's Pixel 11 Pro system (kodiak, `CD1A.261005.003.B1`, the same build
     * as the Pixel 11 Fold's), from 0.4.10 for the Galaxy S26 Ultra: the factory
     * image, MysticGSI `--type pixel --no-debloat`, then Pixel Camera,
     * PixelCameraServices, PixelDisplayService and grilservice removed, as for the
     * Fold's full image. Its system code uses SVE in every process (RefBase's
     * constructor), so only SM8850 phones take it. Untested.
     */
    val PIXEL_KODIAK = ImageRef(
        id = ID_PIXEL_KODIAK,
        label = "Pixel 11 Pro, kodiak build",
        shortName = "Pixel 11 Pro",
        name = "Pixel 11 Pro",
        variant = null,
        blurb = "Google's system from the Pixel 11 Pro, with Google Play and Google's apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CD1A.261005.003.B1",
        gzName = "OneOS_Pixel11Pro_Full_S26U.img.gz",
        gzBytes = 3_266_985_222L,
        gzSha256 = "ee9b6005a086627220841618ea2edaa278c4e153460f7f947fc7fc9dea8d727c",
        rawBytes = 6_529_871_872L,
        rawSha256 = "ac661a520263fa73a2b9996f19763350457b1558863d1dc15326a365ce1784c6",
        testedOn = null,
        cpuRequired = listOf("sve", "sve2"),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.PIXEL,
    )

    /**
     * Google's Pixel 9 Pro XL system (komodo, `google/komodo/komodo:17/CP3A.261005.005`),
     * from 0.4.22 for the phones without SVE (Galaxy S25 Ultra, S25, S25+, S24
     * Ultra): the factory image (owner's link), MysticGSI `--type pixel
     * --no-debloat`, then Pixel Camera, PixelCameraServices, PixelDisplayService
     * and grilservice removed, as for the Pixel 11 images. Disassembly
     * (llvm-objdump, 2026-10-26) finds no SVE in libutils, libbinder, libhwui,
     * libgui, libandroid_runtime, init, surfaceflinger, servicemanager,
     * app_process64 or the boot image; the loader's only SVE (two cntd, which
     * MysticGSI's build warning names) is in compiler-rt's SME state routines,
     * behind the CPU feature bit. No app or library scan beyond those. Untested.
     */
    val PIXEL_KOMODO = ImageRef(
        id = ID_PIXEL_KOMODO,
        label = "Pixel 9 Pro XL, komodo build",
        shortName = "Pixel 9 Pro XL",
        name = "Pixel 9 Pro XL",
        variant = null,
        blurb = "Google's system from the Pixel 9 Pro XL, with Google Play and Google's apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP3A.261005.005",
        gzName = "OneOS_Pixel9ProXL_Full_S25U.img.gz",
        gzBytes = 2_925_465_896L,
        gzSha256 = "b49a3f8e8825241083d564c6e49118e59049f5bc887443e19411909e6d770266",
        rawBytes = 5_837_496_320L,
        rawSha256 = "2ef2dfe164dc6cac44c574696da474e71a01d9a769eda9c1a265d018c1d45a5c",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.PIXEL,
    )

    /**
     * Project Infinity-X 4.1 for the Find X9 Ultra (lighthouse,
     * `infinity_lighthouse-user`, CP2A.260605.016), from 0.4.27 on every phone:
     * a custom Android 17 built from source on LineageOS, with Google's apps
     * (Play services in a product gmssystem APEX, as Pixel 17 keeps it, so its
     * set stages the payload and sessions present it) and OPPO's framework jars of
     * ColorOS 16 (oplus-fwk.jar, oplus-services.jar) for its camera port. The
     * unofficial 2026-10-18 GAPPS build, made with MysticGSI (which takes it
     * for ColorOS) and not changed. Its own vold and service.incremental.so
     * (make-overlays.sh pins them for the guest vold as gvld); its duress-PIN
     * wipe and OPPO's extended wipe never run in the guest
     * (guest_no_wipe_secrets.py). Disassembly (llvm-objdump, 2026-10-29) finds
     * no SVE or SME in libutils, libbinder, libhwui, libgui,
     * libandroid_runtime, libc++, surfaceflinger, servicemanager,
     * app_process64 or init; only the loader's compiler-rt routines (cntd,
     * rdsvl), behind the CPU feature bit. OPPO's camera and gallery libraries
     * were not scanned. Untested.
     */
    val INFINITYX = ImageRef(
        id = ID_INFINITYX,
        label = "Infinity-X 4.1, Find X9 Ultra build",
        shortName = "Infinity-X",
        name = "Infinity-X 4.1",
        variant = null,
        blurb = "A custom Android 17 system made for the Find X9 Ultra, with Google Play and Google's apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_InfinityX_FindX9Ultra.img.gz",
        gzBytes = 3_321_412_981L,
        gzSha256 = "608bb8602dcc0c85fc80127a2f9713a695508438b8c2d31eef3df25d23109bb5",
        rawBytes = 6_677_426_176L,
        rawSha256 = "899ce57a069959b6463263074f35e5aadadeb7bb46f0c0a756d2ba64168545e2",
        testedOn = "Galaxy Z Fold8 Ultra", // 0.5.15: the owner's own runs
        cpuRequired = emptyList(),
        cpuUsedByApps = listOf("sve2", "sme"),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.INFINITYX,
    )

    /**
     * Xiaomi's HyperOS from the Xiaomi 18 Fold (lhasa, CN OTA OS4.0.26.0.XPNCNXM,
     * `CP2A.260605.016`), MysticGSI's HyperOS patch set
     * (`mysticgsi/out/oneos-hyperos-lhasa`). Local builds only up to 0.4.30;
     * from 0.4.31 on every phone (owner, 2026-10-29: "Allow all users to try",
     * made for the Z Fold8 Ultra and Z Fold8). Guarded like the other images,
     * plus Xiaomi's own framework (docs/hyperos.md); no gvld pins yet, so Back
     * to One UI restarts the phone. The CPU scan found MOPS only in the linker
     * and libc ifunc variants, as in the Find N6 image. Untested.
     */
    val HYPEROS_LHASA = ImageRef(
        id = ID_HYPEROS_LHASA,
        label = "HyperOS, Xiaomi 18 Fold build",
        shortName = "Xiaomi 18 Fold",
        name = "HyperOS",
        variant = null,
        blurb = "Xiaomi's system from the Xiaomi 18 Fold. No Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_HyperOS_Xiaomi18Fold_ZFold8.img.gz",
        gzBytes = 4_666_011_150L,
        gzSha256 = "745e43c2d116c4277af06b65c5d8fbaefec11731dcc23f0c067631fce04554a3",
        rawBytes = 7_749_939_200L,
        rawSha256 = "269309b8869d4de41c5c852d230b4b7075b8ff733d9244f4fb868ec7109baeac",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = false,
        family = SystemFamily.HYPEROS,
    )

    /**
     * HyperOS 4 Global (0.5.27, tested on the Galaxy A36): Xiaomi's global build OS4.0.5.0.XFRMIXM
     * (`CP2A.260605.016`), MysticGSI's HyperOS patch set (`mysticgsi/out/oneos-hyperos-hongkong`). Google
     * services: GmsCore and the Play Store are ordinary priv-apps in its product partition (as in the Nothing
     * image), and its set also stages `gmssystem_payload.img`, so sessions present that GmsCore as on the
     * One UI 9.5 image ([presentsGms]): Google services cannot be hidden for a launch.
     */
    val HYPEROS_HONGKONG = ImageRef(
        id = ID_HYPEROS_HONGKONG,
        label = "HyperOS 4 Global",
        shortName = "HyperOS 4 Global",
        name = "HyperOS 4",
        variant = null,
        blurb = "Xiaomi's HyperOS 4 global build. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_HyperOS4_Global.img.gz",
        gzBytes = 5_626_496_228L,
        gzSha256 = "c9dbf413b8d4cd14387b2cac68b6d5a62a160c920f7b63dc55f07216828258b7",
        rawBytes = 10_482_176_000L,
        rawSha256 = "29083fa42c8144637066015d9648f9c927ddf761eefdf78989024e88f13e1721",
        testedOn = "Galaxy A36",
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.HYPEROS,
    )

    /**
     * Nothing OS 5.0 (0.4.33), from the Nothing Archive dump of the A024
     * "Metroid" (nothing_archive, Metroid_C5.0-260924-2115). Android 17 on a
     * Qualcomm qssi_64 system image, like the ColorOS and Infinity-X builds.
     *
     * It keeps Google services (GmsCore and the Play Store are ordinary
     * priv-apps in its product partition, not the APEX the Pixel images
     * present), so a launch may hide them. No CPU requirement (0.4.36): the
     * linker's and libc's SVE/SME instructions are the SME support routines,
     * run only when the CPU reports SME (the Pixel 9 Pro XL, which runs on the
     * S25 Ultra, has the same two), and of its ~1000 native files only
     * libraries that choose their code at run time (libjxl, BoringSSL) hold
     * SVE; the core libraries have none, unlike the Pixel 11 images'.
     */
    val NOTHING_METROID = ImageRef(
        id = ID_NOTHING_METROID,
        label = "Nothing OS 5.0, Metroid build",
        shortName = "Nothing OS",
        name = "Nothing OS 5.0",
        variant = null,
        blurb = "Nothing's system from the A024 (Metroid). With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "AQ3A.250924.001",
        gzName = "OneOS_NothingOS5_Metroid.img.gz",
        gzBytes = 3_276_156_748L,
        gzSha256 = "3026923ea476e998fd1ae828f441937106ffbe8fbaf613a316bce444998997bd",
        rawBytes = 6_067_867_648L,
        rawSha256 = "484f0e3a3dd2929f37b3201a57ceaf56aeca98b049a6a1f58558a2139f8a0b7b",
        testedOn = "Galaxy Z Fold8 Ultra", // 0.5.15: the owner's own runs
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        family = SystemFamily.NOTHING,
    )

    /**
     * Nothing OS 5.0 for the Galaxy A series (0.5.15, untested), from the Nothing Archive dump of the
     * Phone (3a) "Asteroids" (Asteroids_C5.0-261106-1007, CQ2A.260522.002-CP2A.260605.016, security
     * patch 2026-11-01): Nothing's mid-range build for mid-range Galaxies, the same Nothing banner. Its
     * core binaries hold no instruction past ARMv8.2 (the bionic linker's and libc's SVE/SME/MTE/MOPS
     * routines run only when the CPU reports them) and its boot image is compiled for plain ARMv8
     * (features a53 + crc), so it runs on the A-series chips (Cortex-A78/A55), unlike the Pixel images.
     */
    val NOTHING_ASTEROIDS = ImageRef(
        id = ID_NOTHING_ASTEROIDS,
        label = "Nothing OS 5.0, A series build",
        shortName = "Nothing OS",
        name = "Nothing OS 5.0",
        variant = "A series",
        blurb = "Nothing's system from the Phone (3a), for the Galaxy A series. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CQ2A.260522.002-CP2A.260605.016",
        gzName = "OneOS_NothingOS5_ASeries.img.gz",
        gzBytes = 3_065_595_491L,
        gzSha256 = "c64cddcff3c56c21a26c6fdb7350fddaa32b1a9c8b4edebdb713b20f52dce9fe",
        rawBytes = 5_972_463_616L,
        rawSha256 = "d21ded7b8b36b9cd8896e8159e7c274ae160f08de0f270eb17c14c63e66f6de6",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        // GmsCore in its product gmssystem APEX, Pixel's layout (the Metroid build's is a priv-app).
        presentsGms = true,
        family = SystemFamily.NOTHING,
    )

    /**
     * OxygenOS 16 (0.4.67, experimental): OnePlus's Android 16 system from the CPH2745 (OP611FL1,
     * 16.0.10.601(EX01), security patch 2026-09-01), for the Galaxies still on One UI 8.0/8.5 (SDK 36).
     * Its own family: its data must never reach an Android 17 ColorOS session, nor ColorOS 17's this
     * one. The core binaries hold no instruction past ARMv8.2 (only bti hints).
     */
    val OXYGEN16 = ImageRef(
        id = ID_OXYGEN16,
        label = "OxygenOS 16, OnePlus CPH2745 build",
        shortName = "OxygenOS 16",
        name = "OxygenOS 16",
        variant = null,
        blurb = "OnePlus's Android 16 system, for phones on One UI 8. Experimental. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 36,
        buildId = "BP2A.250605.015",
        gzName = "OneOS_OxygenOS16_CPH2745.img.gz",
        gzBytes = 6_169_117_525L,
        gzSha256 = "21e9b1fe37adb0ce4820610f017cdcce6373457c435aa242262b2e4ed214c5f0",
        rawBytes = 12_273_344_512L,
        rawSha256 = "dafbb026f97692b7d59b8f4ae2f46773e88e0d5bf0e1fee46b3636ff56b06e90",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        family = SystemFamily.OXYGENOS,
    )

    /**
     * ColorOS 17 for tablets (0.5.41, testing; called OxygenOS 17 until 0.5.42: OnePlus ships no OxygenOS 17,
     * the build is oplusrom 17.0, owner 2026-11-24): OnePlus's Android 17 system from the OnePlus Pad 4 OTA
     * (OPD2514 / OP657AL1, OPD2514_11.C.08_1080_202610220019, CP2A.260605.016, security patch 2026-09-01),
     * the only system Galaxy Tabs on One UI 9 are offered (owner, 2026-11-24). MysticGSI --no-debloat
     * --type=oxygenos from system, system_ext, product, odm and the eight my_* partitions. The bionic
     * linker's MOPS/SME/SVE2 routines run only when the CPU reports them.
     */
    val OXYGEN17_PAD = ImageRef(
        id = ID_OXYGEN17_PAD,
        label = "ColorOS 17, OnePlus Pad 4 build",
        shortName = "ColorOS 17",
        name = "ColorOS 17",
        variant = "tablet",
        blurb = "OnePlus's Android 17 tablet system, for Galaxy Tabs on One UI 9. Testing. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_OxygenOS17_Pad4.img.gz",
        gzBytes = 5_823_156_363L,
        gzSha256 = "015852af3c161867f764b47a18008de1d581681e300fac8f358a4e4ed8717183",
        rawBytes = 11_920_068_608L,
        rawSha256 = "3fd6ea6021333e942c985067e8d2fdf4ce6f28494cdfb182b07a76b07233c81c",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        // Still the OxygenOS family: its data has OnePlus's membership app (StageStatus.OXYGENOS_WORD,
        // oneos_root.sh data_family), and the ids and file names stay as hosted. Only the name and the
        // artwork (OsArtworkView, SystemsActivity) are ColorOS's.
        family = SystemFamily.OXYGENOS,
    )

    /**
     * OriginOS 7 (0.4.73, experimental): vivo's Android 17 system from the CN PD2609MA build
     * (CP2A.260605.016, 260919185055, security patch 2026-09-01; ro.vivo.os.build.display.id
     * "OriginOS 7"), for the Snapdragon S25/S26 series and the Z Fold7, Fold8 and Fold8 Ultra;
     * 0.4.82 also the Snapdragon S24 and S23 phones, 0.4.83 the Exynos S24 and S24+ (untested there, Profiles.kt). Play
     * services from the image's own gmssystem payload, the Play Store from One UI's copy (a CN
     * build has only the 2022 updater stub). Its own family: vivo's data is not ColorOS's. The
     * core binaries hold no SVE; libjxl, MediaTek's TFLite and some app libraries may use it
     * (docs/originos.md, the host check). Tested on the Z Fold8 Ultra (runs 13-24).
     */
    val ORIGINOS7 = ImageRef(
        id = ID_ORIGINOS7,
        label = "OriginOS 7, vivo PD2609MA build",
        shortName = "OriginOS 7",
        name = "OriginOS 7",
        variant = null,
        blurb = "vivo's Android 17 system, for the S23 to S26 series and the Z Fold7 and Fold8 phones. Experimental. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_OriginOS7_PD2609MA.img.gz",
        gzBytes = 8_548_707_904L,
        gzSha256 = "f55cf849b1c0510d633595bc7d74946c650da628d110a370684e390c8fdb61ad",
        rawBytes = 15_998_222_336L,
        rawSha256 = "9eab3c6de0938a8f31a96be0bfdc9d2c511198aa40704e0206bd633becfdd8ee",
        testedOn = "Galaxy Z Fold8 Ultra",
        cpuRequired = emptyList(),
        cpuUsedByApps = listOf("sve", "sve2"),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.ORIGINOS,
    )

    /**
     * LineageOS 24 (0.5.06, experimental): LineageOS's Android 17 (SDK 37) nightly of 2026-11-11 for the OnePlus 15
     * (infiniti; security patch 2026-11-01), built from source and prepared with MysticGSI. The image has no Google
     * apps: a session with Google services takes One UI's Play services, Play Store and Services Framework as
     * overlays on the guest's product partition (guest_google.sh, set id "lineage"). Its data has LineageOS's
     * packages (org.lineageos.), which other families' data has too. Untested. googleServices is true, as for the
     * ColorOS images whose Google apps also come from One UI: a launch may hide them (root IMAGES_GMS; guest_google.sh
     * then adds nothing). presentsGms stays false: no gmssystem payload in the set.
     */
    val LINEAGE24 = ImageRef(
        id = ID_LINEAGE,
        label = "LineageOS 24, OnePlus 15 build",
        shortName = "OnePlus 15",
        name = "LineageOS 24",
        variant = null,
        blurb = "LineageOS 24 (Android 17) from the OnePlus 15. Experimental. Google apps come from One UI.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_LineageOS24_OnePlus15.img.gz",
        gzBytes = 1_076_352_597L,
        gzSha256 = "20fdf29d8dae4579b28608b7d94b6355cc720964994a4c130d34bb6568354c33",
        rawBytes = 2_327_068_672L,
        rawSha256 = "f1ce7c1add2dae73c681b29ccb86068864d5f42886bc1c22d249891f3bdf6261",
        testedOn = "Galaxy Z Fold8 Ultra", // 0.5.15: the owner's own runs
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = false,
        family = SystemFamily.LINEAGE,
    )

    /**
     * One UI 9.5 (0.5.22, untested): Samsung's own Android 17 (SDK 37) system from the Galaxy S26 Ultra
     * (S948BXXU6ZZKN, ro.build.version.oneui 90500), for the phones on One UI 9. Its own family: Samsung's
     * data is not another system's. Google services from the image's own gmssystem payload, presented as on
     * the Pixel images. The session scripts already know a One UI image (guest_prepare.sh: the modules One UI 9.0
     * lacks, the phone's camera modes and software features, the Samsung apps that cannot work in a guest).
     * cpuRequired is empty until a session shows what the build's libraries need.
     */
    val ONEUI95 = ImageRef(
        id = ID_ONEUI95,
        label = "One UI 9.5, Galaxy S26 Ultra build",
        shortName = "Galaxy S26 Ultra",
        name = "One UI 9.5",
        variant = null,
        blurb = "Samsung's One UI 9.5 (Android 17) from the Galaxy S26 Ultra, for phones on One UI 9. With Google apps.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        // 0.5.78: One UI 9.5 beta 3 (S948BXXU7ZZLC, 2026-12-05 patch); beta 2 was S948BXXU6ZZKU (0.5.57), beta 1 S948BXXU6ZZKN.
        buildId = "S948BXXU7ZZLC",
        gzName = "OneOS_OneUI9.5b3_S26Ultra.img.gz",
        gzBytes = 7_921_090_602L,
        gzSha256 = "8531cabff7050aa449b0d74af059897883603ef4376aaf8853c61ce977827c7c",
        rawBytes = 14_266_609_664L,
        rawSha256 = "5f7c588d6c5d05be40efc7dc69cb0e3a24a8cfdda7a82794c16a5fc5feddadd2",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.ONEUI,
    )

    /**
     * 0.5.10: a stage whose guest data an image (key) made may keep it when its phone is set up with the
     * newer build of the same system (value), as an over-the-air update would: the first Find X9 Ultra IN
     * build is retired for the 1105 build (owner), and nothing else moves. Never the other way.
     */
    val DATA_UPGRADES: Map<String, String> = mapOf(ID_FIND_X9U_IN to ID_FIND_X9U_IN_1105)

    /**
     * PixelOS 17 (0.5.35, untested): PixelOS's official Android 17 (SDK 37) build for the POCO F7 / Redmi Turbo 4 Pro
     * (onyx, PixelOS_onyx-17.0-20261115-0723, CP2A.260605.016, security patch 2026-11-01), a source-built AOSP system
     * with Google's apps and the Pixel launcher, prepared with MysticGSI (--type=custom: its build.prop keeps the
     * onyx tree's ro.miui.ui.version.* props, which made MysticGSI take it for MIUI; OneOS tells HyperOS by
     * miui-services.jar, which it lacks). The Pixel-style system for the ARMv8.2 Galaxy A series: Google's Pixel 9 Pro XL
     * build has PAuth retaa and RCpc2 ldapur in its linker and stops at once there, this one has neither (llvm-objdump on
     * linker64, libc, libutils, libbinder, libhwui, surfaceflinger, init). Google services from its own gmssystem payload,
     * presented as on the Pixel images. Pixel data is the family's (the Pixel launcher).
     */
    val PIXELOS_ONYX = ImageRef(
        id = ID_PIXELOS_ONYX,
        label = "PixelOS 17, POCO F7 build",
        shortName = "PixelOS",
        name = "PixelOS",
        variant = null,
        blurb = "PixelOS (Android 17): the Pixel experience with Google's apps, built for the Galaxy A series' CPUs.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_PixelOS17_POCOF7.img.gz",
        gzBytes = 2_556_059_879L,
        gzSha256 = "4362ae40bb217d9a51934d5e48f6678d460c0152327f74db654f3c4f9930f7ca",
        rawBytes = 5_046_312_960L,
        rawSha256 = "7913053cc74036ad5df18d188c4b47411856e4ea1b2b94389ce567f15489cdf3",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        // A custom ROM, not Google's Pixel software (owner, 11-21): a family, card and artwork of its own.
        family = SystemFamily.PIXELOS,
    )

    /**
     * Evolution X 12.4 (0.5.56, testing on the Galaxy A36): the Redmi Note 13 Pro 5G (garnet) build
     * EvolutionX-17.0-20261117-garnet-12.4-Official, LineageOS-based with Google's apps and the Pixel launcher, prepared
     * with MysticGSI (--type=custom --no-debloat). garnet's Snapdragon 7s Gen 2 has the A36's Cortex-A78/A55 cores (ARMv8.2):
     * no PAuth retaa or RCpc2 ldapur in linker64, libc, libutils, libbinder, libhwui, surfaceflinger, init or
     * libandroid_runtime (objdump). Google services from its own gmssystem payload. In the Pixel family for the A36 test
     * (the A36 has no other Pixel-family image); its data is told by org.evolution.updater (oneos_root.sh data_family).
     */
    val EVOX_GARNET = ImageRef(
        id = ID_EVOX_GARNET,
        label = "Evolution X 17, Redmi Note 13 Pro build",
        shortName = "Evolution X",
        name = "Evolution X",
        variant = null,
        blurb = "Evolution X (Android 17): Pixel style with deep customization, built for the Galaxy A series' CPUs.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "CP2A.260605.016",
        gzName = "OneOS_EvolutionX17_RedmiNote13Pro.img.gz",
        gzBytes = 3_224_316_422L,
        gzSha256 = "1eb2c32d932f4c0fbbee8624dcb02251aaa689a5e32c924eadea0d17a2beeb9f",
        rawBytes = 6_170_165_248L,
        rawSha256 = "1e6b04abd7bfcc6b5bc56171cc17f5f98f70db016f96eaa7118060ece3b8845b",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.PIXEL,
    )

    /**
     * Android 18 Developer Preview (testing on the Galaxy A36, owner 12-05: "Android18 is up. Wanna try it on A36"):
     * Google's own GSI with Google's apps, gsi_gms_arm64-exp-DP21.261120.006 from developer.android.com (SDK 37.2,
     * security patch 2026-11-05), prepared with MysticGSI (--type=custom, no debloat). Its linker64 carries MOPS, SME and
     * SVE paths behind runtime CPU checks, as PixelOS's did. In the Pixel family for its data (Google's launcher), with
     * a card of its own (its default wallpaper behind "18 Android").
     */
    val ANDROID18_GSI = ImageRef(
        id = ID_ANDROID18_GSI,
        label = "Android 18 Developer Preview, Google GSI",
        shortName = "Android 18",
        name = "Android 18",
        variant = null,
        blurb = "Android 18 Developer Preview: Google's own build with Google's apps. A preview: expect rough edges.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "DP21.261120.006",
        gzName = "OneOS_Android18_GSI_DP21.img.gz",
        gzBytes = 2_132_809_999L,
        gzSha256 = "9bb2391ff46e16ac10b4579782966c66d339a1584c3e282ac8d104defcacf532",
        rawBytes = 4_274_835_456L,
        rawSha256 = "276649ea4a7af0c2dc8bf540dc5c59eb130592601ae244eda170a5b4fdcbfa22",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        // Google's apps are in its product partition: no gmssystem module staged, nothing to present.
        presentsGms = false,
        family = SystemFamily.PIXEL,
    )

    /**
     * Android 18 Developer Preview for the Pixel 7 (testing on the Galaxy A36, owner 12-05: "this GSI seems very basic.
     * Could we maybe try Pixel's firmware"): Google's factory image panther_beta-dp21.261120.006 (system, system_ext,
     * product), prepared with MysticGSI (--type=pixel, no debloat). The Pixel 7's Tensor G2 has the A36's core generation
     * (Cortex-X1/A78/A55): no PAuth retaa/braa or RCpc2 ldapur in linker64, libc, libbinder, libhwui, surfaceflinger, init
     * or libandroid_runtime (the Pixel 9 builds stop on those). The same DP21 platform as [ANDROID18_GSI], so the same
     * preview handling; Google's apps from its product partition. Pixel family for its data, a card of its own.
     */
    val PIXEL18_PANTHER = ImageRef(
        id = ID_PIXEL18_PANTHER,
        label = "Pixel 18 (Android 18 Developer Preview, Pixel 7 build)",
        shortName = "Pixel 18",
        name = "Pixel 18",
        variant = null,
        blurb = "Android 18 Developer Preview with the full Pixel experience, from the Pixel 7's build. A preview: expect rough edges.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "DP21.261120.006",
        gzName = "OneOS_Pixel7_Android18_DP21.img.gz",
        gzBytes = 3_300_412_688L,
        gzSha256 = "ee241b04ddaf599c4a4f0458279fd810d87d129377bc33a0019896ac2cdba95e",
        rawBytes = 6_322_204_672L,
        rawSha256 = "8c3185baffaba2844286de8d9c8a1aaf5d7da3685b48abfb3a4bc866d68bc0e1",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        // Google Play services from its product APEX, staged as gmssystem_payload.img (as PixelOS).
        presentsGms = true,
        family = SystemFamily.PIXEL,
    )

    /**
     * Motorola Hello UI 17 (owner's A36 test, 12-19: "I wanna try HelloUI 17", "Its Motorolas new UI"): the motorola
     * signature 27 (wukong) build A172CW.36-35-1 (RETAIL, 2026-11-07), Android 17 with Google's apps and the new Hello UI
     * (12-20: the edge 70 fusion build booted but "doesnt have the new HelloUi UI that Moto Signature 27 has"). Its system,
     * system_ext and product made one image with MysticGSI (--no-debloat). Motorola's own family for its data
     * (com.motorola. packages), with Moto's boot visual as the card.
     */
    val HELLOUI17 = ImageRef(
        id = ID_HELLOUI17,
        label = "Hello UI 17, motorola signature 27 build",
        shortName = "Hello UI",
        name = "Hello UI 17",
        variant = null,
        blurb = "Motorola's Hello UI (Android 17) with Moto's own apps and gestures.",
        downloadUrl = SHARED_FOLDER_URL,
        sdk = 37,
        buildId = "A172CW.36-35-1",
        gzName = "OneOS_HelloUI17_Signature27.img.gz",
        gzBytes = 10_111_011_035L,
        gzSha256 = "69090d54bba7a020ba37599e1a56b3b120ff31b049bf4c19ba8b4ac89c86e8ba",
        rawBytes = 17_787_023_360L,
        rawSha256 = "678135b00a9e708f9e688b1358214d486cad0466dfa094c236669a496e785416",
        testedOn = null,
        cpuRequired = emptyList(),
        cpuUsedByApps = emptyList(),
        googleServices = true,
        presentsGms = true,
        family = SystemFamily.MOTOROLA,
    )

    val ALL: List<ImageRef> = listOf(FIND_N6, FIND_X9U_IN_1105, PIXEL_YOGI, PIXEL_KODIAK, PIXEL_KOMODO, INFINITYX, HYPEROS_LHASA, HYPEROS_HONGKONG, NOTHING_METROID, NOTHING_ASTEROIDS, OXYGEN16, OXYGEN17_PAD, ORIGINOS7, LINEAGE24, ONEUI95, PIXELOS_ONYX, EVOX_GARNET, ANDROID18_GSI, PIXEL18_PANTHER, HELLOUI17)

    fun byId(id: String, images: List<ImageRef> = ALL): ImageRef? = images.firstOrNull { it.id == id }

    /**
     * Images earlier builds took and this one no longer sets up, for their
     * names only (an old stage's marker, a copy set aside, the last session, a
     * remembered download). None since 0.4.11: the Find X9 Ultra IN build,
     * dropped in 0.3.7, is back in [ALL].
     */
    val RETIRED: List<RetiredImage> = listOf(
        // 0.4.51: the debloated Find X9 Ultra build (0.4.11 to 0.4.50); the full IN build takes its phones.
        RetiredImage("coloros17-findx9u", "Find X9 Ultra", "OneOS_ColorOS17_FindX9Ultra_S26U.img.gz", 5_290_346_735L, 10_385_141_760L),
        // 0.5.10: the first Find X9 Ultra IN build (0.4.11 to 0.5.09); its 1105 build takes its phones, and a stage
        // of it keeps its data there (DATA_UPGRADES).
        RetiredImage(ID_FIND_X9U_IN, FIND_X9U_IN.shortName, FIND_X9U_IN.gzName, FIND_X9U_IN.gzBytes, FIND_X9U_IN.rawBytes),
    )

    /** "Find N6", a retired image's name, or the id itself when no build knew it. */
    fun shortName(id: String, images: List<ImageRef> = ALL, retired: List<RetiredImage> = RETIRED): String =
        byId(id, images)?.shortName ?: retired.firstOrNull { it.id == id }?.shortName ?: id

    /** The image whose .gz has exactly this size (`OpenableColumns.SIZE`). */
    fun byGzSize(bytes: Long, images: List<ImageRef> = ALL): ImageRef? = images.firstOrNull { it.gzBytes == bytes }

    fun byRawSize(bytes: Long, images: List<ImageRef> = ALL): ImageRef? = images.firstOrNull { it.rawBytes == bytes }

    /**
     * `{system}` in a plain text: [image]'s name ("ColorOS 17", "Pixel 11
     * Fold"), with its variant when [profile] takes another image of the same
     * name, so the two are never confused ("ColorOS 17 · Find N6 global build"); "the
     * other system" when no image is known.
     */
    fun systemName(image: ImageRef?, profile: PhoneProfile? = null, images: List<ImageRef> = ALL): String {
        if (image == null) return OTHER_SYSTEM
        val twin = profile?.images(images).orEmpty().any { it.id != image.id && it.name == image.name }
        return if (twin) image.nameWithVariant else image.name
    }
}

/** An image an earlier build took ([Images.RETIRED]): its name and sizes, so it is told apart from a file that is no OneOS image. */
data class RetiredImage(val id: String, val shortName: String, val gzName: String, val gzBytes: Long, val rawBytes: Long)

/** What the app knows about the file the user picked (ImageActivity, AA1). */
data class ImageFileCheck(
    /** `OpenableColumns.DISPLAY_NAME`, for messages only. */
    val displayName: String?,
    /** `OpenableColumns.SIZE`; null when the provider does not say. */
    val bytes: Long?,
    /** SHA-256 of the whole stream; null until "Check file" has run. */
    val sha256: String? = null,
    /** Bytes read while hashing; null until hashed. */
    val hashedBytes: Long? = null,
)

/** The stage's `system.raw` as root's read-only check found it ("Use the image already on this phone"). */
data class StagedRaw(
    /** Its size now; null = there is none. */
    val bytes: Long?,
    /**
     * The SHA-256 root checked when it staged the file (`system.raw.id`), only
     * while the file is unchanged since (same size and dev:inode:size:mtime);
     * null = not known.
     */
    val verifiedSha256: String? = null,
)

enum class ImageState {
    /** Size and SHA-256 are an image this phone accepts. */
    VERIFIED,
    /** Size matches an image this phone accepts; not hashed yet. */
    NOT_CHECKED,
    /** A OneOS image, but not one this phone accepts. */
    WRONG_FOR_PHONE,
    /** Size or SHA-256 differ: damaged or incomplete download. */
    DAMAGED,
    /** The unpacked image; the app stages only the .img.gz. */
    UNCOMPRESSED,
    /** Not a OneOS image, or the size is unknown. */
    UNKNOWN,
}

data class ImageIdentity(val state: ImageState, val image: ImageRef?, val finding: Finding)

/**
 * Identifies the picked file against the images the phone's profile accepts
 * ([PhoneProfile.choices]) and says which one it is: by size first (cheap,
 * before any hashing), then by SHA-256 after "Check file". Only
 * [ImageState.VERIFIED] is OK; everything else is a BLOCK, and an image the
 * phone does not accept names the ones it does. [profile] null skips the
 * "right image for this phone" check (the profile gate refuses that phone anyway).
 */
object ImageIdentifier {
    const val ID = "gate-image"

    /** [Finding.reason]s of the picked .gz ([identify]). */
    const val R_SIZE_UNKNOWN = "size-unknown"
    const val R_UNCOMPRESSED = "uncompressed"
    const val R_NOT_OURS = "not-ours"
    const val R_WRONG_PHONE = "wrong-phone"
    const val R_NOT_CHECKED = "not-checked"
    const val R_DAMAGED = "damaged"

    /** The .gz of an image an earlier build took ([Images.RETIRED]). */
    const val R_RETIRED = "retired"

    /** [Finding.reason]s of the stage's system.raw ([identifyStaged]). */
    const val R_NO_RAW = "no-raw"
    const val R_RAW_NOT_OURS = "raw-not-ours"
    const val R_RAW_WRONG_PHONE = "raw-wrong-phone"
    const val R_RAW_DAMAGED = "raw-damaged"

    /** "Z Fold (F8U) takes the Find N6 image (….gz) or the Pixel 11 Fold image (….gz)". */
    fun accepts(profile: PhoneProfile?, images: List<ImageRef> = Images.ALL): String {
        val want = profile?.images(images).orEmpty()
        return if (profile != null && want.isNotEmpty()) {
            "${profile.label} takes " + want.joinToString(" or ") { "the ${it.shortName} image (${it.gzName})" }
        } else {
            "the OneOS images are ${images.joinToString(" and ") { it.gzName }}"
        }
    }

    fun identify(
        check: ImageFileCheck,
        profile: PhoneProfile?,
        images: List<ImageRef> = Images.ALL,
        retiredImages: List<RetiredImage> = Images.RETIRED,
    ): ImageIdentity {
        val name = check.displayName?.takeIf { it.isNotBlank() }?.let { "'${it.take(120)}'" } ?: "This file"
        val size = check.hashedBytes ?: check.bytes
        val wantText = accepts(profile, images)

        if (size == null) {
            return ImageIdentity(
                ImageState.UNKNOWN, null,
                block("Image size unknown", "$name has no size. Tap Check file to read it; $wantText.", R_SIZE_UNKNOWN),
            )
        }
        val bySize = images.filter { it.gzBytes == size }
        if (bySize.isEmpty()) {
            val raw = Images.byRawSize(size, images)
            val retired = retiredImages.firstOrNull { it.gzBytes == size }
            return if (raw == null && retired != null) {
                ImageIdentity(
                    ImageState.UNKNOWN, null,
                    block(
                        "Image no longer supported",
                        "$name has the size of the ${retired.shortName} image (${retired.gzName}), which this version of OneOS no longer sets up: $wantText.",
                        R_RETIRED,
                    ),
                )
            } else if (raw != null) {
                val pick = if (profile == null || profile.choice(raw.id) != null) "pick ${raw.gzName}" else wantText
                ImageIdentity(
                    ImageState.UNCOMPRESSED, raw,
                    block("Pick the .img.gz file", "$name is the unpacked ${raw.shortName} image. OneOS unpacks the image itself: $pick.", R_UNCOMPRESSED),
                )
            } else {
                ImageIdentity(
                    ImageState.UNKNOWN, null,
                    block("Not a OneOS image", "$name (${Units.bytes(size)}) is not a OneOS image: $wantText.", R_NOT_OURS),
                )
            }
        }
        val accepted = if (profile == null) bySize else bySize.filter { profile.choice(it.id) != null }
        val sha = check.sha256?.lowercase(Locale.ROOT)
        // Hashed: the image whose size and SHA-256 both match, if any.
        val exact = sha?.let { h -> bySize.firstOrNull { it.gzMatches(size, h) } }
        if (accepted.isEmpty() || (exact != null && exact !in accepted)) {
            val other = exact ?: bySize.first()
            return ImageIdentity(
                ImageState.WRONG_FOR_PHONE, other,
                block("Wrong image for this phone", "This is the ${other.shortName} image; $wantText.", R_WRONG_PHONE),
            )
        }
        val image = exact ?: accepted.first()
        if (sha == null) {
            return ImageIdentity(
                ImageState.NOT_CHECKED, image,
                block("Check the file first", "$name has the size of the ${image.shortName} image. Tap Check file to verify it.", R_NOT_CHECKED),
            )
        }
        if (exact == null || (check.bytes != null && check.bytes != size)) {
            return ImageIdentity(
                ImageState.DAMAGED, image,
                block(
                    "The file is damaged or incomplete",
                    "$name does not match the ${image.shortName} image (SHA-256 ${sha.take(12)}..., expected " +
                        "${image.gzSha256.take(12)}...). Download it again.",
                    R_DAMAGED,
                ),
            )
        }
        return ImageIdentity(
            ImageState.VERIFIED, image,
            Finding(
                ID, Level.OK, "${image.shortName} image verified",
                "${image.label}: ${image.gzName}, ${Units.bytes(image.gzBytes)}, SHA-256 matches.",
            ),
        )
    }

    /**
     * "Use the image already on this phone": the stage's system.raw against the
     * images [profile] accepts, by size and, while root still vouches for the
     * file (system.raw.id), by SHA-256. Its size is enough to prepare (OK,
     * [ImageState.NOT_CHECKED]): root hashes it in keep-raw before anything
     * uses it, and moves it to the attic when it differs.
     */
    fun identifyStaged(
        raw: StagedRaw,
        profile: PhoneProfile?,
        images: List<ImageRef> = Images.ALL,
        retiredImages: List<RetiredImage> = Images.RETIRED,
    ): ImageIdentity {
        val wantText = accepts(profile, images)
        val size = raw.bytes ?: return ImageIdentity(
            ImageState.UNKNOWN, null,
            block("No image on this phone", "The stage has no system.raw. Pick the downloaded file instead: $wantText.", R_NO_RAW),
        )
        val bySize = images.filter { it.rawBytes == size }
        if (bySize.isEmpty()) {
            val retired = retiredImages.firstOrNull { it.rawBytes == size }
            return ImageIdentity(
                ImageState.UNKNOWN, null,
                if (retired != null) {
                    block(
                        "Image no longer supported",
                        "system.raw in the stage has the size of the ${retired.shortName} image, which this version of OneOS no longer sets up. " +
                            "Pick the downloaded file instead: $wantText.",
                        R_RAW_NOT_OURS,
                    )
                } else {
                    block(
                        "Not a OneOS image on this phone",
                        "system.raw in the stage (${Units.bytes(size)}) is not a OneOS image. Pick the downloaded file instead: $wantText.",
                        R_RAW_NOT_OURS,
                    )
                },
            )
        }
        val accepted = if (profile == null) bySize else bySize.filter { profile.choice(it.id) != null }
        val sha = raw.verifiedSha256?.lowercase(Locale.ROOT)
        val exact = sha?.let { h -> bySize.firstOrNull { it.rawMatches(size, h) } }
        if (accepted.isEmpty() || (exact != null && exact !in accepted)) {
            val other = exact ?: bySize.first()
            return ImageIdentity(
                ImageState.WRONG_FOR_PHONE, other,
                block(
                    "Wrong image on this phone",
                    "system.raw in the stage is the ${other.shortName} image; $wantText. Pick the downloaded file instead.",
                    R_RAW_WRONG_PHONE,
                ),
            )
        }
        val image = exact ?: accepted.first()
        return when {
            sha != null && exact == null -> ImageIdentity(
                ImageState.DAMAGED, image,
                block(
                    "Not the ${image.shortName} image",
                    "system.raw has the ${image.shortName} image's size, but root staged it with another SHA-256 " +
                        "(${sha.take(12)}...). Pick ${image.gzName} instead.",
                    R_RAW_DAMAGED,
                ),
            )
            exact != null -> ImageIdentity(
                ImageState.VERIFIED, image,
                Finding(
                    ID, Level.OK, "${image.shortName} image already on this phone",
                    "system.raw is the ${image.shortName} image (${Units.bytes(size)}), checked by root when it was staged. " +
                        "Prepare has root check its SHA-256 again (about a minute).",
                ),
            )
            else -> ImageIdentity(
                ImageState.NOT_CHECKED, image,
                Finding(
                    ID, Level.OK, "${image.shortName} image already on this phone",
                    "system.raw has the size of the ${image.shortName} image (${Units.bytes(size)}). Prepare has root " +
                        "check its SHA-256 (about a minute); if it differs, it is moved to the attic and you pick the .gz.",
                ),
            )
        }
    }

    private fun block(title: String, detail: String, reason: String) = Finding(ID, Level.BLOCK, title, detail, reason)
}
