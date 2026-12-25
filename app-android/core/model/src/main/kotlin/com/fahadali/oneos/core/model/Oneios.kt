package com.fahadali.oneos.core.model

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * The iOS 27 (OneiOS) system (docs/oneios.md): not an Android guest, so it is
 * not an [ImageRef]. Three things differ:
 *  - its runtime (xnuhost, the program that runs iOS on One UI's kernel) is a
 *    package from OneiOS's GitHub releases ([OneiosReleases]);
 *  - its image set is built by the user from Apple's firmware with OneiOS's
 *    scripts and imported from a file, never downloaded ([OneiosKind.IMAGE]);
 *  - its session is `oneios_switch.sh` / `oneios_return.sh`, in its own stage.
 * Both the runtime package and the image set are a `.tar.zst` with a manifest
 * of sizes and SHA-256s ([OneiosManifests], [OneiosPackage]).
 */
object OneiosSystem {
    const val ID = "oneios-ios27"

    /** The system's name on its card and in every text about it. */
    const val NAME = "iOS 27 (OneiOS)"
    const val SHORT_NAME = "iOS 27"

    /**
     * The name of what the staged image set starts: "iOS 16.5" for the A56's 20F66 set, the whole version of an iOS 27
     * set ("iOS 27.0.1", "iOS 27.2.1": two builds can be staged, OneOS 2026-11-25), [SHORT_NAME] when no set is
     * staged. The page title, the Switch button and the switching line use it: on the A56 they all said "iOS 27" over
     * an iOS 16.5 set (OneiOS issue 73, 2026-11-24).
     */
    fun shortName(imageVersion: String?): String {
        val v = imageVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return SHORT_NAME
        if (!Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){0,3}$").matches(v)) return SHORT_NAME
        return if (isIos27(v)) "iOS " + v.split('.').take(3).joinToString(".") else "iOS " + v.split('.').take(2).joinToString(".")
    }

    /** The set is iOS 27 (or none is staged): the iOS 27 artwork shows over it. */
    fun isIos27(imageVersion: String?): Boolean =
        imageVersion?.trim()?.takeIf { it.isNotEmpty() }?.substringBefore('.')?.let { it == "27" } ?: true

    /** [shortName] with "(OneiOS)", as [NAME]. */
    fun name(imageVersion: String?): String = "${shortName(imageVersion)} (OneiOS)"

    const val BLURB = "Apple's iOS 27 on this phone's own kernel, run by OneiOS's xnuhost. " +
        "You build the image yourself from Apple's firmware; OneOS never downloads it."

    /** Root's stage for it: separate from the Android guests' ([Images.STAGE_NAME]'s folder). */
    const val STAGE = "/data/local/tmp/oneios"

    /** The session contract between the session scripts and xnuhost (OneiOS's oneos/interface.md). */
    const val SESSION_ABI = 1

    /** The manifest `format` of both a runtime package and an image set this build reads. */
    const val FORMAT = 1

    /**
     * The phones that get the iOS card in Systems and the iOS page's setup steps: the Galaxy S24 Ultra; the Galaxy S26
     * (base) on its three profiles only (SM-S942 m1q SM8850, the docomo SC-51G, the Exynos SM-S942 m1s s5e9965; OneiOS
     * galaxy-s26 / galaxy-s26-exynos host rows, burugou05-wq/OneOS d8d58e64), which makes iOS 27; and the Galaxy A56
     * (SM-A566, a56x, s5e8855; OneiOS issue 73), which makes and starts iOS 16.5 (20F66), not iOS 27
     * ([OneiosImageChoice.of]); the Galaxy A55 (SM-A556, a55x, s5e8845) shares that image, using its own
     * experimental hosted runtime profile. Since OneiOS issue 100 also the Galaxy S25 Ultra (SM-S938, pa3q), S25+ (SM-S936, pa2q),
     * S25 (SM-S931, pa1q; all SM8750) and S26 Ultra (SM-S948, m3q, SM8850), which have OneiOS host rows
     * (galaxy-s25-ultra, galaxy-s25-plus, galaxy-s25, galaxy-s26-ultra) and make iOS 27; and since OneiOS issue 111 the
     * Galaxy S23 (SM-S911, dm1q, SM8550), which has the galaxy-s23 host row (1080x2340@120) and makes iOS 27. A phone no profile matches
     * (an SM-S941, an SCG36) is not offered. Only the S24 Ultra path has run through this app here; every other phone
     * is untested on hardware through it and warned by [gate].
     */
    val PROFILE_IDS: Set<String> = setOf(
        Profiles.ID_S_ULTRA_8650,
        Profiles.ID_S_ULTRA_8750,
        Profiles.ID_S_PLUS_8750,
        Profiles.ID_S_8750,
        Profiles.ID_S_8550,
        Profiles.ID_S_PLUS_8550,
        Profiles.ID_S_ULTRA_8550,
        Profiles.ID_S_ULTRA_8850,
        Profiles.ID_S_8850,
        Profiles.ID_S_8850_JP,
        Profiles.ID_S_9965,
        Profiles.ID_FLIP5,
        Profiles.ID_FLIP6,
        Profiles.ID_FLIP7,
        Profiles.ID_FOLD5,
        Profiles.ID_FOLD6,
        Profiles.ID_FOLD7,
        Profiles.ID_A56,
        Profiles.ID_A55,
        Profiles.ID_S25_FE,
    )

    /**
     * The phone it is mainly tested and working on: the Galaxy S24 Ultra (SM-S928, e3q, SM8650); every other phone,
     * the A56 of [PROFILE_IDS] too, is warned, not refused (the owner, 2026-11-16) by [gate]. Every S24 Ultra model
     * number is this profile: the owner's SM-S928B, the US SM-S928U and U1, the Canadian SM-S928W (its stock firmware
     * has the US bootloader and vendor model: [CustomRomRule] takes it), the Korean SM-S928N and the Chinese SM-S9280
     * (OneiosTest).
     */
    val TESTED_PROFILE_IDS: Set<String> = setOf(Profiles.ID_S_ULTRA_8650)

    const val R_NOT_THIS_PHONE = "oneios-not-this-phone"
    const val R_EXPERIMENTAL = "oneios-experimental"
    const val GATE_ID = "gate-oneios"

    /** The not-this-phone warning's tick (OneiosSwitchConfirm's box; the owner's 2026-11-16 decision). */
    const val NOT_THIS_PHONE_ACK = "I understand that iOS 27 (OneiOS) is mainly tested and working on the Galaxy S24 Ultra 5G " +
        "(SM-S928B); on this phone it may be unstable, miss pieces, or not come back to One UI, and that One UI stops while it runs."

    /**
     * Per-phone warning note: comes from OneiOS's `devices.json` (`HostDeviceRow.note`), with a short fallback when
     * offline and no cached/staged `devices.json` is available yet.
     */
    fun notThisPhoneNote(profile: PhoneProfile?, hostDevice: HostDeviceRow? = null): String? =
        hostDevice?.note?.takeIf { it.isNotBlank() } ?: when (profile?.id) {
            Profiles.ID_A56 -> "On the Galaxy A56 this app makes and starts iOS 16.5 (20F66), not iOS 27; this path has not run on an A56 yet. A return that fails restarts the phone into One UI."
            Profiles.ID_A55 -> "The Galaxy A55 uses a OneiOS runtime with the galaxy-a55 profile and iOS 16.5 (20F66). The contributor reported boot and brightness on SM-A556E. This app and runtime combination still needs a hardware retest."
            null, Profiles.ID_S_ULTRA_8650 -> null
            else -> if (profile.id in PROFILE_IDS) "This phone is not verified on hardware through this switch yet. A return that fails restarts the phone into One UI." else null
        }

    /** What the experimental tick says. */
    const val ACK = "I understand that iOS 27 (OneiOS) is experimental, has never been tested on a phone like this one, " +
        "and that One UI stops while it runs. Volume Up + Volume Down for 3 seconds brings One UI back."

    /** The session modes (docs/oneios.md, "Android takeover"; OneiOS's oneos/interface.md 4a): [MODE_HOSTED], the session
     * as it always was, and [MODE_TAKEOVER], the opt-in Android takeover. Root's switch verb takes the mode as its third
     * word; the switch also reads `session-mode=` from the image's xnuhost.conf.
     */
    const val MODE_HOSTED = "hosted"
    const val MODE_TAKEOVER = "takeover"

    /** The runtime engine words (`xnuhost.conf`'s `engine=` key; OneiOS `docs/booter.md` 2.10). */
    const val ENGINE_XNU = "xnu"
    const val ENGINE_IKERNEL = "ikernel"

    /**
     * The Gunyah engine word. Not an `xnuhost.conf` value: the app keeps the choice itself and passes the word on the
     * switch verb. The switch then starts OneiOS's Gunyah session (by Cris; `runtime/scripts/oneios_gunyah.sh`,
     * `docs/gunyah.md` section 9 there) and not xnuhost.
     */
    const val ENGINE_GUNYAH = "gunyah"
    const val GUNYAH_TITLE = "Gunyah (native VM)"

    /** Where OneiOS's `oneios-tool build gunyah stage` puts the Gunyah images and boot disk (ONEIOS_GUNYAH_STAGE). */
    const val GUNYAH_STAGE = "/data/local/tmp/oneos-ios"

    /**
     * Only the base Galaxy S25 (SM-S931*) has a phone-verified Gunyah boot (Cris on SM-S931B).
     * Gunyah is still very experimental and buggy right now and is never selected by default on any phone;
     * iKernel is the recommended default on iOS 27 phones ([ikernelRecommendedOn]).
     */
    fun gunyahTestedOn(model: String?): Boolean = model?.trim()?.uppercase(Locale.ROOT)?.startsWith("SM-S931") == true

    /** Gunyah asks once on every phone before first opt-in because it is very experimental and buggy right now. */
    @Suppress("UNUSED_PARAMETER")
    fun gunyahNeedsDisclaimer(model: String?, accepted: Boolean): Boolean = !accepted

    /**
     * Whether iKernel (Native) is the recommended default engine on this phone: true on iOS 27 devices with
     * iKernel support (Galaxy S24 Ultra, S25/S25+/S25 Ultra, S26/S26 Ultra, S23 series, Z Fold5/6/7, Z Flip5/7, etc.),
     * false on hosted-only devices (Galaxy A35, A55, A56, S22+) or when an iOS 16.5 (20F66) image is staged.
     */
    fun ikernelRecommendedOn(
        profile: PhoneProfile?,
        imageBuild: String? = null,
        model: String? = null,
    ): Boolean {
        if (imageBuild == OneiosImageChoice.IOS_16_5_A56.build) return false
        if (profile?.id in setOf(Profiles.ID_A35, Profiles.ID_A55, Profiles.ID_A56)) return false
        val m = model?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (m.startsWith("SM-A356") || m.startsWith("SM-A556") || m.startsWith("SM-A566") || m.startsWith("SM-S906")) {
            return false
        }
        return true
    }

    /**
     * The engine a switch uses. [gunyahChoice] is the user's explicit opt-in pick (true: Gunyah, false: the
     * xnuhost.conf engine, null: no Gunyah pick). Gunyah is never auto-selected by default on any phone.
     */
    @Suppress("UNUSED_PARAMETER")
    fun engineFor(
        model: String?,
        confEngine: OneiosEngine,
        gunyahChoice: Boolean?,
        gunyahReady: Boolean = false,
    ): OneiosEngine = when (gunyahChoice) {
        true -> OneiosEngine.GUNYAH
        false, null -> confEngine
    }

    /** Plain-text labels for the native iKernel runtime engine option. */
    const val IKERNEL_TITLE = "iKernel (Native)"
    const val IKERNEL_SUMMARY = "Native iKernel engine (xnuhost --mode ikernel). Automatically uses takeover mode " +
        "with full CPU, GPU, and RAM allocation (no reserved RAM limit)."
    const val IKERNEL_UNAVAILABLE = "Not included in the staged runtime (bin/ikernel missing). " +
        "Update to a OneiOS runtime built with iKernel."

    /**
     * The phones whose profile offers the Android takeover's toggle: the Galaxy S24 Ultra (the owner's) and the Galaxy
     * S26 Ultra (where YMGPwcca/OneOS's Framework-takeover experiment it comes from ran). The same two rows of OneiOS's
     * host table allow `session-mode=takeover`; the switch asks xnuhost (`--host-info`) before it stops anything.
     */
    val TAKEOVER_PROFILE_IDS: Set<String> = setOf(Profiles.ID_S_ULTRA_8650, Profiles.ID_S_ULTRA_8850)

    /** The toggle's title and its warning, on the Switch sheet. */
    const val TAKEOVER_TITLE = "Android takeover (faster, experimental)"
    const val TAKEOVER_WARNING = "iOS gets this phone's touchscreen for itself (One UI cannot read it until the session " +
        "ends), the switch stops Android services no iOS bridge uses (the camera service, media extractor and metrics, " +
        "the TV tuner, perfmond, wificond) so iOS gets their memory, and it caps the CPUs' top speed only when the " +
        "battery gets hot (50 C and up; at 55 C it returns to One UI). Everything it " +
        "changes is put back when One UI comes back. The way back is the same: Volume Up + Volume Down for 3 seconds " +
        "returns to One UI in place; only when the return in place cannot put One UI back does the phone restart into " +
        "One UI. Not tried on a phone yet."

    /** The tick the Switch sheet asks for when the Android takeover runs on a phone where it was not tested. */
    const val TAKEOVER_UNTESTED_ACK = "The Android takeover is not tested on this phone. I understand that the touchscreen " +
        "grab, the service stops and the way back to One UI may not work here, and that the phone may need a restart " +
        "to get back to One UI."

    /**
     * Whether the Switch sheet offers the Android takeover's toggle on this phone: on every phone since 2026-12-18
     * (OneiOS's runtime runs it everywhere and warns where its host table has not tested it). Where
     * [takeoverTestedOn] is false, the sheet adds the [TAKEOVER_UNTESTED_ACK] tick before a takeover switch.
     */
    @Suppress("UNUSED_PARAMETER")
    fun takeoverOfferedOn(profile: PhoneProfile?, hostDevice: HostDeviceRow? = null): Boolean = true

    /**
     * Whether the Android takeover was tested on this phone: its row of OneiOS's host table (`devices.json`) says
     * `takeover: true`, or its profile is one of [TAKEOVER_PROFILE_IDS].
     */
    fun takeoverTestedOn(profile: PhoneProfile?, hostDevice: HostDeviceRow? = null): Boolean =
        (hostDevice?.takeover == true) || (profile != null && profile.enabled && profile.id in TAKEOVER_PROFILE_IDS)

    /** An A55 switch requires the image the experimental hosted profile was designed for. */
    fun a55ImageProblem(profile: PhoneProfile?, imageBuild: String?): String? =
        if (profile?.id == Profiles.ID_A55 && imageBuild != OneiosImageChoice.IOS_16_5_A56.build) {
            "The Galaxy A55 requires iOS 16.5 (20F66). Use Make iOS image or import a compatible image set."
        } else null

    /** An A35 switch is limited to the companion runtime's exact hosted profile and the 20F66 image. */
    fun a35ImageProblem(profile: PhoneProfile?, hostDevice: HostDeviceRow?, imageBuild: String?): String? = when {
        profile?.id != Profiles.ID_A35 && hostDevice?.name != "galaxy-a35" -> null
        hostDevice?.name != "galaxy-a35" -> "The Galaxy A35 requires the OneiOS SM-A356B host profile."
        imageBuild != OneiosImageChoice.IOS_16_5_A56.build ->
            "The Galaxy A35 requires iOS 16.5 (20F66). Use Make iOS image or import a compatible image set."
        else -> null
    }

    /** A switch request that also requires the matching runtime to enforce hardware Metal. */
    const val AUTOMATIC_ENGINE = "ikernel-metal"

    /**
     * Root's switch verb's arguments: the versionCode, the tick, the mode (takeover for Android takeover or whenever
     * [engine] is [OneiosEngine.IKERNEL]), and the engine word only for [OneiosEngine.IKERNEL] (hosted XNU: two or
     * three words, unchanged). [OneiosEngine.GUNYAH]: hosted and the engine word, since the Gunyah session stops One
     * UI itself.
     */
    fun switchArgs(versionCode: Int, takeover: Boolean, engine: OneiosEngine = OneiosEngine.XNU, automatic: Boolean = false): List<String> = when {
        automatic -> listOf(versionCode.toString(), "1", MODE_TAKEOVER, AUTOMATIC_ENGINE)
        engine == OneiosEngine.IKERNEL -> listOf(versionCode.toString(), "1", MODE_TAKEOVER, engine.word)
        engine == OneiosEngine.GUNYAH -> listOf(versionCode.toString(), "1", MODE_HOSTED, engine.word)
        else -> listOf(versionCode.toString(), "1") + if (takeover) listOf(MODE_TAKEOVER) else emptyList()
    }

    enum class Offer { LISTED, AUTOMATIC, UNAVAILABLE }

    /** Only the iOS card may be offered experimentally. Never synthesize an Android ROM profile. */
    fun offer(facts: DeviceFacts, devices: Set<HostDeviceRow>?): Offer =
        offer(Profiles.resolve(facts), devices, facts.model, facts.device, facts.socProps.model, facts.abis64)

    internal fun offer(
        resolution: ProfileResolution, devices: Set<HostDeviceRow>?, model: String, device: String, soc: String, abis64: List<String>,
    ): Offer {
        val profile = resolution.profile
        if (profile?.enabled == false) return Offer.UNAVAILABLE
        if (offeredOn(profile, devices, model, soc, device)) return Offer.LISTED
        // Do not bypass a rejected variant, an ambiguous match or a narrowly scoped manifest entry.
        if (resolution.mismatches.isNotEmpty() || devices?.any { it.matches(model) } == true ||
            profile?.id in setOf(Profiles.ID_A35, Profiles.ID_S_PLUS_8450, Profiles.ID_S_PLUS_9925)
        ) return Offer.UNAVAILABLE
        if ("arm64-v8a" !in abis64 || listOf(model, device).any { it.isBlank() || it.trim().equals("unknown", true) }) {
            return Offer.UNAVAILABLE
        }
        return Offer.AUTOMATIC
    }

    fun offeredOn(profile: PhoneProfile?): Boolean = profile != null && profile.enabled && profile.id in PROFILE_IDS

    /** The phone itself, by the three ids a profile matches on. */
    fun offeredOn(model: String, device: String, soc: String, profiles: List<PhoneProfile> = Profiles.BUILT_IN): Boolean =
        offeredOn(Profiles.resolve(model, device, soc, profiles).profile)

    /** The phone it is mainly tested on ([TESTED_PROFILE_IDS]): false means the not-this-phone warning and its tick. */
    fun testedOn(profile: PhoneProfile?, hostDevice: HostDeviceRow? = null): Boolean =
        hostDevice?.tested ?: (profile != null && profile.enabled && profile.id in TESTED_PROFILE_IDS)

    /**
     * The system-kind gate. On the Galaxy S24 Ultra: a WARN the user has to tick
     * ([ACK]) before every switch, as for an untested profile, and OK once [ticked]. On any other
     * phone, the Galaxy A56 included (the owner, 2026-11-16: they may try it): a WARN that says what to expect,
     * with what is known of it ([notThisPhoneNote] / `devices.json`), until [notThisPhoneTicked] ([NOT_THIS_PHONE_ACK]
     * on the confirm screen), then OK.
     */
    fun gate(profile: PhoneProfile?, ticked: Boolean, notThisPhoneTicked: Boolean = false, hostDevice: HostDeviceRow? = null): Finding = when {
        !testedOn(profile, hostDevice) && !notThisPhoneTicked -> Finding(
            GATE_ID, Level.WARN, "$NAME is mainly for the Galaxy S24 Ultra",
            "$NAME is mainly tested and working on the Galaxy S24 Ultra 5G (SM-S928B)" +
                (profile?.let { "; this phone is the ${it.label}" } ?: "; this phone is unknown") +
                ": on it the code may be unstable, miss pieces, or not come back to One UI." +
                (notThisPhoneNote(profile, hostDevice)?.let { " $it" } ?: ""),
            R_NOT_THIS_PHONE,
        )
        !testedOn(profile, hostDevice) -> Finding(GATE_ID, Level.OK, "$NAME: not the phone it is mainly tested on, acknowledged")
        !ticked -> Finding(GATE_ID, Level.WARN, "$NAME is experimental", ACK, R_EXPERIMENTAL)
        else -> Finding(GATE_ID, Level.OK, "$NAME: experimental, acknowledged")
    }

    /**
     * The supported OneiOS host devices, read from a `devices.json` manifest — the file
     * `oneios-tool devices --json` writes from the OneiOS repo's `runtime/bridges/hw/host_device.rs` (the source of
     * truth): every runtime package carries it (`lib/devices.json`, [OneiosKind]), OneiOS commits it at the repo root
     * for the app's fetch ([OneiosHostDevices.REMOTE_URL]). Null on a manifest that does not parse.
     */
    fun hostDevicesOf(json: String): Set<HostDeviceRow>? {
        val root = runCatching { JsonRead.parse(json) }.getOrNull() as? Map<*, *> ?: return null
        val list = root["devices"] as? List<*> ?: return emptySet()
        return list.mapNotNull { row ->
            val m = row as? Map<*, *> ?: return@mapNotNull null
            val name = m["name"] as? String ?: return@mapNotNull null
            val models = (m["models"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val socs = (m["socs"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val takeover = m["takeover"] as? Boolean ?: false
            val tested = m["tested"] as? Boolean ?: false
            val note = (m["note"] as? String)?.takeIf { it.isNotBlank() }
            val images = (m["images"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            HostDeviceRow(name, models, socs, takeover, tested, note, images)
        }.toSet()
    }

    /** Whether this OneiOS host-device row covers [model] (`ro.product.model`; the models are prefixes). */
    fun HostDeviceRow.matches(model: String): Boolean =
        models.any { model.trim().uppercase(Locale.ROOT).startsWith(it.uppercase(Locale.ROOT)) }

    /** The first matching OneiOS host-device row for this phone's model and SoC, or null. */
    fun hostDeviceFor(devices: Set<HostDeviceRow>?, model: String, soc: String, device: String = ""): HostDeviceRow? =
        devices?.firstOrNull {
            when (it.name) {
                "galaxy-a35" -> model.trim().equals("SM-A356B", ignoreCase = true) &&
                    device.equals("a35x", ignoreCase = true) && soc.equals("s5e8835", ignoreCase = true)
                "galaxy-s25-fe" -> it.matches(model) &&
                    device.equals("r13s", ignoreCase = true) && soc.equals("s5e9945", ignoreCase = true)
                else -> it.matches(model) && it.socs.any { s -> s.equals(soc, ignoreCase = true) }
            }
        }

    /** Whether any OneiOS host-device row covers this phone's model and SoC (the manifest's `matches` gate for [offeredOn]). */
    fun offeredOnHost(devices: Set<HostDeviceRow>, model: String, soc: String, device: String = ""): Boolean =
        hostDeviceFor(devices, model, soc, device) != null

    /**
     * Whether this phone is offered the system: the built-in profiles ([offeredOn] above), or, when a resolved
     * devices.json list stands ([OneiosHostDevices] — the fetch, its cache or the staged runtime's copy), a matching
     * OneiOS host row ([offeredOnHost]): a phone OneiOS's host table offers is offered even when this build's
     * built-in profiles do not know it yet, and [gate] warns it all the same. With no list (the offline fallback
     * before any fetch, cache or staged runtime) this is [offeredOn] alone, exactly as before.
     */
    fun offeredOn(profile: PhoneProfile?, devices: Set<HostDeviceRow>?, model: String, soc: String, device: String = ""): Boolean =
        offeredOn(profile) || (devices != null && offeredOnHost(devices, model, soc, device))
}

/** One OneiOS host-device row from `lib/devices.json` (see [OneiosSystem.hostDevicesOf]). */
data class HostDeviceRow(
    val name: String,
    val models: List<String>,
    val socs: List<String>,
    val takeover: Boolean = false,
    val tested: Boolean = false,
    val note: String? = null,
    val images: List<String> = emptyList(),
)

/** The two things OneOS stages for iOS; [word] is root's name for it, [manifestName] the file at its top. */
enum class OneiosKind(val word: String, val manifestName: String, val label: String) {
    RUNTIME("runtime", "runtime.json", "OneiOS runtime"),
    IMAGE("image", "manifest.json", "iOS image set"),
}

/**
 * The runtime engine that runs iOS (`xnuhost.conf`'s `engine=` key; OneiOS `docs/booter.md` 2.10):
 *  - [XNU]: default hosted XNU (`engine=xnu`), running the source-built XNU kernel in userspace.
 *  - [IKERNEL]: native iKernel (`engine=ikernel`, `xnuhost --mode ikernel`), automatically using takeover mode with
 *    full CPU, GPU, and RAM allocation (no reserved RAM limit or hosted-XNU RAM caps).
 */
enum class OneiosEngine(val word: String, val label: String) {
    XNU(OneiosSystem.ENGINE_XNU, "Hosted XNU"),
    IKERNEL(OneiosSystem.ENGINE_IKERNEL, OneiosSystem.IKERNEL_TITLE),
    GUNYAH(OneiosSystem.ENGINE_GUNYAH, OneiosSystem.GUNYAH_TITLE);

    companion object {
        /** Relative path of the iKernel executable inside a staged runtime package. */
        const val IKERNEL_BIN = "bin/ikernel"

        /** Optional GPU host executable paired with iKernel inside a staged runtime package. */
        const val IKERNEL_GPUHOST_BIN = "bin/ikernel-gpuhost"

        /** Hosted-XNU RAM reserve/cap overrides cleared when selecting [IKERNEL] so iOS gets full RAM. */
        val IKERNEL_CLEARED_RAM_KEYS: List<String> = listOf(
            "ram",
            "ram-percent",
            "ram-session-reserve",
            "ram-giveback",
        )

        fun of(word: String?): OneiosEngine = parseOrNull(word) ?: XNU

        fun parseOrNull(word: String?): OneiosEngine? = when (word?.trim()?.lowercase(Locale.ROOT)) {
            XNU.word -> XNU
            IKERNEL.word -> IKERNEL
            GUNYAH.word -> GUNYAH
            else -> null
        }
    }
}

/** One file a manifest lists. [mode] is `0644` or `0755`. */
data class OneiosFile(val path: String, val size: Long, val sha256: String, val mode: String = "0644")

/** The kernel a runtime package carries (`runtime.json`'s `kernel`): our own XNU the phone pairs with Apple's kernelcache. Null when the runtime has none. */
data class OneiosKernel(
    /** `kernel/xnu.macho` in the package (what runs is `runtime.json`'s `xnuhost`-sibling path; this build reads this one). */
    val path: String,
    /** `xnu-<xnu version>-<profile>-<first 12 hex of the series hash>` (`oneios-tool kernel build-record`). */
    val buildId: String,
    val sha256: String,
    /** `xnu-12377.121.6`. */
    val xnu: String,
    /** `ios-27.0.1-24A446`. */
    val profile: String,
    /** `kernel/xnu.macho.build.json` in the package. */
    val record: String,
    /** `runtime.json`'s `kernels[]` entry: the Apple build it pairs ("24A446", "24B156"); null for `kernel` itself. */
    val build: String? = null,
)

/**
 * A checked `runtime.json` or `manifest.json`. [files] never names the manifest
 * itself. The runtime's own fields are null for an image set and the other way round.
 */
data class OneiosManifest(
    val kind: OneiosKind,
    val format: Int,
    val version: String,
    val files: List<OneiosFile>,
    /** Runtime: the session contract it speaks, the path of xnuhost, the image formats it boots. */
    val sessionAbi: Int? = null,
    val xnuhost: String? = null,
    val imageFormats: List<Int> = emptyList(),
    /** Runtime: its xnuhost is OneiOS's stand-in that only says "not built yet" (`"placeholder": true`): it stages, and the switch refuses it. */
    val placeholder: Boolean = false,
    /** Runtime: the lowest version of this fork that can run it (`min_oneos_fork`); null = any. */
    val minOneosFork: String? = null,
    /** Runtime: the kernel it carries ([OneiosKernel]); null = `runtime.json` has no `kernel` (nothing to rebuild from). */
    val kernel: OneiosKernel? = null,
    /**
     * Runtime: one kernel per Apple build it pairs (`runtime.json`'s `kernels`, OneiOS 2026-11-25: 24A446 at
     * `kernel/xnu.macho`, as [kernel], and 24B156 at `kernel/24B156/xnu.macho`); empty for a runtime before it.
     */
    val kernels: List<OneiosKernel> = emptyList(),
    /** Runtime: prelink pairing folders bundled under `lib/kb/<build>/` (`runtime.json`'s `kbs`), by Apple build. */
    val kbs: Map<String, OneiosKb> = emptyMap(),
    /** Image set: Apple's build ("24A..."), the device it is of ("iPhone18,2"), "iOS". */
    val build: String? = null,
    val device: String? = null,
    val os: String? = null,
) {
    val bytes: Long get() = files.sumOf { it.size }
    fun file(path: String): OneiosFile? = files.firstOrNull { it.path == path }

    /** Runtime: whether `runtime.json` lists an executable `bin/ikernel` (`mode == "0755"`). */
    val hasIkernel: Boolean get() = kind == OneiosKind.RUNTIME && file(OneiosEngine.IKERNEL_BIN)?.mode == "0755"

    /** Runtime: whether `runtime.json` lists an executable `bin/ikernel-gpuhost` (`mode == "0755"`). */
    val hasIkernelGpuHost: Boolean get() = kind == OneiosKind.RUNTIME && file(OneiosEngine.IKERNEL_GPUHOST_BIN)?.mode == "0755"

    /**
     * Runtime: its kernel for a set whose kexts are [kernelBuild]'s ([OneiosImageChoice.kernelBuildOf]): [kernel] for
     * 24A446, exactly as before (a runtime without `kernels` too); the `kernels[]` entry of that build for another
     * one, null when it has none (a runtime too old for that build: "get the latest OneiOS runtime").
     */
    fun kernelFor(kernelBuild: String): OneiosKernel? {
        val listed = kernels.firstOrNull { it.build == kernelBuild }
        if (listed != null && (kernel == null || listed.path != kernel.path)) return listed
        if (kernelBuild == OneiosImageChoice.IOS_27.build && kernel != null &&
            (kernels.isEmpty() || kernels.any { it.build == kernelBuild && it.path == kernel.path })
        ) return kernel
        return listed ?: kernel?.takeIf { it.build == kernelBuild }
    }
}

/** What was really there for one path: what the app read, or what root wrote. */
data class OneiosSeen(val path: String, val size: Long, val sha256: String)

object OneiosManifests {
    /** A manifest is small: a list of files. */
    const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024

    /** One file of a package: root's `receive` takes at most this. */
    const val MAX_FILE_BYTES = 16L * 1024 * 1024 * 1024
    const val MAX_FILES = 4096

    private val SEGMENT = Regex("^[A-Za-z0-9_][A-Za-z0-9._+-]*$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val WORD = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")

    /** A relative path of plain segments (what root's `receive` accepts). */
    fun validPath(path: String): Boolean =
        path.length in 1..200 && !path.contains("..") && path.split('/').all { SEGMENT.matches(it) }

    /**
     * The manifest [text] says, or why it is not one. Unknown keys are ignored
     * (the image builder may add its own); everything this app acts on is checked.
     */
    fun parse(kind: OneiosKind, text: String): Result<OneiosManifest> = runCatching {
        val name = kind.manifestName
        if (text.length > MAX_MANIFEST_BYTES) error("$name is too long")
        val root = JsonRead.parse(text) as? Map<*, *> ?: error("$name is not a JSON object")
        fun int(key: String): Int? = when (val v = root[key]) {
            null -> null
            is Long -> if (v in 0..Int.MAX_VALUE.toLong()) v.toInt() else error("$name: $key is out of range")
            else -> error("$name: $key is not a whole number")
        }
        fun word(key: String, required: Boolean): String? = when (val v = root[key]) {
            null -> if (required) error("$name has no $key") else null
            is String -> if (WORD.matches(v)) v else error("$name: $key '${v.take(40)}' is not a plain word")
            else -> error("$name: $key is not a string")
        }
        val format = int("format") ?: error("$name has no format")
        if (format != OneiosSystem.FORMAT) {
            error("$name is format $format; this version of OneOS reads format ${OneiosSystem.FORMAT}" +
                if (format > OneiosSystem.FORMAT) " (update OneOS)" else "")
        }
        val version = word("version", required = true)!!
        val want = if (kind == OneiosKind.RUNTIME) "oneios-runtime" else "oneios-image"
        root["name"]?.let { if (it != want) error("$name is a '${it.toString().take(40)}', not a $want") }
        val list = root["files"] as? List<*> ?: error("$name has no files list")
        if (list.isEmpty()) error("$name lists no files")
        if (list.size > MAX_FILES) error("$name lists ${list.size} files (at most $MAX_FILES)")
        val seen = HashSet<String>()
        val files = list.mapIndexed { i, item ->
            val o = item as? Map<*, *> ?: error("$name: files[$i] is not an object")
            val path = o["path"] as? String ?: error("$name: files[$i] has no path")
            if (!validPath(path)) error("$name: '${path.take(80)}' is not a plain relative path")
            if (path == name) error("$name lists itself")
            if (!seen.add(path)) error("$name lists $path twice")
            // A file where another entry needs a folder ("a" and "a/b").
            val size = o["size"] as? Long ?: error("$name: $path has no size")
            if (size !in 0..MAX_FILE_BYTES) error("$name: $path has size $size")
            val sha = (o["sha256"] as? String)?.lowercase(Locale.ROOT) ?: error("$name: $path has no sha256")
            if (!HEX64.matches(sha)) error("$name: $path has a malformed sha256")
            val mode = when (val m = o["mode"]) {
                null -> "0644"
                "0644", "0755" -> m as String
                else -> error("$name: $path has mode '$m' (0644 or 0755)")
            }
            OneiosFile(path, size, sha, mode)
        }
        for (f in files) {
            var dir = f.path.substringBeforeLast('/', "")
            while (dir.isNotEmpty()) {
                if (dir in seen) error("$name: $dir is both a file and a folder")
                dir = dir.substringBeforeLast('/', "")
            }
        }
        when (kind) {
            OneiosKind.RUNTIME -> {
                val abi = int("session_abi") ?: error("$name has no session_abi")
                val x = root["xnuhost"] as? String ?: error("$name names no xnuhost: this runtime cannot start iOS yet")
                val xf = files.firstOrNull { it.path == x } ?: error("$name: xnuhost '$x' is not one of its files")
                if (xf.mode != "0755") error("$name: xnuhost $x is not mode 0755")
                val arch = root["arch"]
                if (arch != null && arch != "arm64") error("$name: arch '$arch' is not arm64")
                val formats = (root["image_formats"] as? List<*> ?: error("$name has no image_formats")).map {
                    (it as? Long)?.takeIf { v -> v in 0..9999 }?.toInt() ?: error("$name: image_formats holds '$it'")
                }
                if (formats.isEmpty()) error("$name: image_formats is empty")
                val placeholder = when (val v = root["placeholder"]) {
                    null -> false
                    is Boolean -> v
                    else -> error("$name: placeholder is not true or false")
                }
                OneiosManifest(
                    kind, format, version, files, sessionAbi = abi, xnuhost = x, imageFormats = formats.distinct(),
                    placeholder = placeholder, minOneosFork = word("min_oneos_fork", required = false),
                    kernel = kernelOf(root, name), kernels = kernelsOf(root, name), kbs = kbsOf(root, name),
                )
            }
            OneiosKind.IMAGE -> OneiosManifest(
                kind, format, version, files,
                build = word("build", required = false),
                device = (root["device"] as? String)?.take(40),
                os = (root["os"] as? String)?.take(40),
            )
        }
    }

    /**
     * Verifies what was found ([seen]) against [manifest]: every listed file
     * present once with its size and SHA-256, and nothing else. Empty = verified.
     */
    fun verify(manifest: OneiosManifest, seen: List<OneiosSeen>): List<String> {
        val problems = mutableListOf<String>()
        val byPath = HashMap<String, OneiosSeen>()
        for (s in seen) {
            if (s.path == manifest.kind.manifestName) continue
            if (byPath.put(s.path, s) != null) problems += "${s.path} is there twice"
            val want = manifest.file(s.path)
            when {
                want == null -> problems += "${s.path} is not in ${manifest.kind.manifestName}"
                want.size != s.size -> problems += "${s.path} is ${s.size} bytes, ${manifest.kind.manifestName} says ${want.size}"
                want.sha256 != s.sha256.lowercase(Locale.ROOT) ->
                    problems += "${s.path} does not match its SHA-256 (${s.sha256.take(12)}..., expected ${want.sha256.take(12)}...)"
            }
        }
        for (f in manifest.files) if (f.path !in byPath) problems += "${f.path} is missing"
        return problems
    }

    /**
     * "0.4.74" against a runtime's `min_oneos_fork`: [have] is at least [need], number by number
     * (a suffix such as "-s25" is not counted). A version that does not parse is not enough.
     */
    fun versionAtLeast(have: String, need: String): Boolean {
        fun parts(v: String): List<Int>? = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
        val h = parts(have) ?: return false
        val n = parts(need) ?: return false
        for (i in 0 until maxOf(h.size, n.size)) {
            val a = h.getOrElse(i) { 0 }
            val b = n.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return true
    }

    /**
     * `runtime.json`'s `kernel` object, or null when it has none. Unknown keys
     * are ignored (the packer may add its own); everything a kernel update acts
     * on is checked. A present but malformed object refuses the manifest: a
     * kernel the app cannot name must never be staged as updatable.
     */
    private fun kernelOf(root: Map<*, *>, name: String): OneiosKernel? =
        root["kernel"]?.let { kernelObject(it, name, "kernel", build = false) }

    /**
     * `runtime.json`'s `kernels` array (OneiOS 2026-11-25): one object per Apple build, each shaped like `kernel`
     * plus its `build` ("24A446", "24B156"), each build once. Empty when there is none (every runtime before it);
     * malformed refuses the manifest, as a malformed `kernel` does.
     */
    private fun kernelsOf(root: Map<*, *>, name: String): List<OneiosKernel> {
        val list = root["kernels"] ?: return emptyList()
        list as? List<*> ?: error("$name: kernels is not a list")
        if (list.size > 16) error("$name: kernels holds ${list.size} kernels (at most 16)")
        val got = list.mapIndexed { i, o -> kernelObject(o, name, "kernels[$i]", build = true) }
        got.groupBy { it.build }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { error("$name: kernels names $it twice") }
        return got
    }

    /**
     * `runtime.json`'s `kbs` object: one entry per Apple build whose pairing files are bundled under `lib/kb/<build>/`.
     * Empty for older runtimes before runtime-bundled kb; malformed refuses the manifest.
     */
    private fun kbsOf(root: Map<*, *>, name: String): Map<String, OneiosKb> {
        val raw = root["kbs"] ?: return emptyMap()
        val obj = raw as? Map<*, *> ?: error("$name: kbs is not an object")
        val out = LinkedHashMap<String, OneiosKb>()
        for ((k, v) in obj) {
            val build = k as? String ?: error("$name: kbs key is not a string")
            if (!BUILD.matches(build)) error("$name: kbs key '$build' is not an Apple build")
            val o = v as? Map<*, *> ?: error("$name: kbs.$build is not an object")
            val path = o["path"] as? String ?: error("$name: kbs.$build has no path")
            if (!validPath(path)) error("$name: kbs.$build path '$path' is not a plain relative path")
            val device = (o["device"] as? String)?.takeIf { it.length in 1..40 } ?: error("$name: kbs.$build has no device")
            val pin = (o["kernelcache_sha256"] as? String)?.lowercase(Locale.ROOT) ?: error("$name: kbs.$build has no kernelcache_sha256")
            if (!HEX64.matches(pin)) error("$name: kbs.$build kernelcache_sha256 is malformed")
            out[build] = OneiosKb(build, device, pin, path)
        }
        return out
    }

    private val BUILD = Regex("^[0-9A-Z]{3,20}$")

    private fun kernelObject(v: Any?, name: String, what: String, build: Boolean): OneiosKernel {
        val o = v as? Map<*, *> ?: error("$name: $what is not an object")
        fun text(key: String, max: Int = 120): String {
            val s = o[key] as? String ?: error("$name: $what has no $key")
            if (s.length !in 1..max || s.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it !in "._-/+" }) {
                error("$name: $what $key '${s.take(40)}' is not plain")
            }
            return s
        }
        return OneiosKernel(
            path = text("path").also { if (!validPath(it)) error("$name: $what path '$it' is not a plain relative path") },
            buildId = text("build_id"),
            sha256 = text("sha256", 64).lowercase(Locale.ROOT).also { if (!HEX64.matches(it)) error("$name: $what sha256 is malformed") },
            xnu = text("xnu"),
            profile = text("profile"),
            record = text("record").also { if (!validPath(it)) error("$name: $what record '$it' is not a plain relative path") },
            build = if (build) text("build", 20).also { if (!BUILD.matches(it)) error("$name: $what build '$it' is not an Apple build") } else null,
        )
    }

    /**
     * Whether the staged pair can start a session, as `oneios_switch.sh` decides it
     * again as root: the runtime speaks this build's session ABI and boots the
     * image set's format. null = yes; else the one line why not.
     */
    fun pairProblem(runtime: OneiosManifest?, image: OneiosManifest?): String? = when {
        runtime == null -> "No OneiOS runtime is staged: xnuhost, the program that runs iOS, comes with it."
        runtime.sessionAbi != OneiosSystem.SESSION_ABI ->
            "The runtime ${runtime.version} speaks session ABI ${runtime.sessionAbi}, this OneOS speaks ${OneiosSystem.SESSION_ABI}."
        runtime.placeholder -> "The runtime ${runtime.version} carries a placeholder instead of xnuhost: OneiOS has not built xnuhost yet."
        image == null -> "No iOS image set is staged: import the one you built with OneiOS's scripts."
        image.format !in runtime.imageFormats ->
            "The image set is format ${image.format}; the runtime ${runtime.version} boots format(s) ${runtime.imageFormats.joinToString(", ")}."
        else -> null
    }

    /**
     * Whether a phone-built kernel.kc may be activated for the staged image
     * set (docs/oneios.md, "Kernel updates"): the app's fail-fast check with a
     * plain message. null = yes. Root's `finish kernel` checks the rest itself,
     * where both sides live independently: the collection's build record names
     * the xnu and the kernelcache it was paired from, against the staged
     * runtime's list and the staged kernelcache. What has no versioned surface
     * in OneiOS's oneos/interface.md is not checked anywhere: the switch's
     * command line is fixed (no per-kernel boot-args or tunables exist) and
     * the bridges ship inside the runtime, so a kernel from the staged
     * runtime's xnu needs no config change; a new runtime carries its own
     * session ABI, image formats and `min_oneos_fork`, which [pairProblem] and
     * the staging checks already enforce.
     */
    fun kernelProblem(
        /** Apple's build of the staged image set (`manifest.json`'s `build`), e.g. "24A446"; null = none staged. */
        imageBuild: String?,
        /** The prelink inputs the app carries for the set's kernel build (`kb/kb.json`, `kb-24B156/kb.json`): the Apple build they pair. */
        kb: OneiosKb,
        /** SHA-256 of the staged `kb/kernelcache.macho` (or `kb-<BUILD>/`'s, root's `kbset` line); null = not staged. */
        kernelcacheSha256: String?,
        /** The staged runtime carries a kernel for that build (`kernel`, or its `kernels[]` entry). */
        runtimeHasKernel: Boolean,
    ): String? = updateProblem(imageBuild, kb, runtimeHasKernel) ?: when {
        kernelcacheSha256 == null -> "Apple's kernelcache is not staged: run Update the kernel, which downloads it from Apple."
        !kernelcacheSha256.equals(kb.kernelcacheSha256, ignoreCase = true) ->
            "The staged kernelcache is not the ${kb.build} one the profile pins: run Update the kernel, which downloads it from Apple."
        else -> null
    }

    /**
     * Whether Update the kernel may start ([kernelProblem] without the kernelcache: the update downloads it from
     * Apple itself). null = yes. [kb] is the app's pairing files of the staged set's kernel build
     * ([OneiosImageChoice.kernelBuildOf]: `kb/` for 24A446 and the A56's 20F66, `kb-24B156/` for iOS 27.2.1);
     * [runtimeHasKernel]: the staged runtime carries a kernel for that build (`kernel` for 24A446, its `kernels[]`
     * entry for another one).
     */
    fun updateProblem(imageBuild: String?, kb: OneiosKb, runtimeHasKernel: Boolean): String? = when {
        imageBuild == null -> "No iOS image set is staged: import the one you built with OneiOS's scripts."
        OneiosImageChoice.kernelBuildOf(imageBuild) != kb.build ->
            "The prelink inputs pair Apple's build ${kb.build}, but the staged image set is $imageBuild: a kernel built from them must never boot it."
        !runtimeHasKernel && kb.build == OneiosImageChoice.IOS_27.build ->
            "The staged runtime carries no kernel (its runtime.json has no kernel): update the runtime first."
        !runtimeHasKernel -> noBuildKernel(imageBuild)
        else -> null
    }

    /**
     * A staged runtime with no kernel for a set of [imageBuild] (one before `runtime.json`'s `kernels`, or one whose
     * `kernels` has no entry of it), in the words the app has for a runtime too old for something.
     */
    fun noBuildKernel(imageBuild: String): String {
        val name = OneiosImageChoice.ofBuild(imageBuild)?.title ?: imageBuild
        return "The staged OneiOS runtime has no kernel for $name (its runtime.json has no kernels entry for it): get the latest OneiOS runtime."
    }

    /** The staged runtime's kernel build id against a release's: null when nothing newer is offered, else the one line what it carries. */
    fun kernelUpdate(stagedBuildId: String?, latest: OneiosKernel?): String? = when {
        latest == null -> "The release's runtime carries no kernel: there is nothing to rebuild from."
        stagedBuildId == null -> "The release's runtime carries kernel ${latest.buildId} (${latest.xnu}): stage that runtime, then rebuild the kernel on this phone."
        stagedBuildId == latest.buildId -> null
        else -> "The release's runtime carries kernel ${latest.buildId} (${latest.xnu}); the staged one is $stagedBuildId."
    }
}

/**
 * The prelink pairing inputs bundled in the OneiOS runtime (`runtime/lib/kb/<build>/kb.json`, indexed by `runtime.json`'s
 * `kbs` and reported by root's `status` `rtkb` lines): the Apple build they pair, the device, the pinned decoded
 * kernelcache SHA-256, and their runtime-relative folder (`lib/kb/<build>`).
 */
data class OneiosKb(
    val build: String,
    val device: String,
    val kernelcacheSha256: String,
    val path: String = "lib/kb/$build",
) {
    companion object {
        /** The pairing files' format (`kb.json`'s `kb`): 2 (matcher fixtures only, no Python). */
        const val FORMAT = 2
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        fun parse(text: String, path: String? = null): Result<OneiosKb> = runCatching {
            val root = JsonRead.parse(text) as? Map<*, *> ?: error("kb.json is not a JSON object")
            if (root["kb"] != FORMAT.toLong()) error("kb.json has no kb $FORMAT")
            val build = root["build"] as? String ?: error("kb.json has no build")
            if (!Regex("^[0-9A-Z]{3,20}$").matches(build)) error("kb.json build '$build' is not plain")
            val device = root["device"] as? String ?: error("kb.json has no device")
            if (device.length !in 1..40) error("kb.json device is not plain")
            val pin = (root["kernelcache_sha256"] as? String)?.lowercase(java.util.Locale.ROOT)
                ?: error("kb.json has no kernelcache_sha256")
            if (!HEX64.matches(pin)) error("kb.json kernelcache_sha256 is malformed")
            OneiosKb(build, device, pin, path ?: "lib/kb/$build")
        }
    }
}
/** The runtime package of one OneiOS release: the asset to download and the file holding its SHA-256. */
data class OneiosRelease(
    val tag: String,
    val version: String,
    val assetName: String,
    val assetUrl: String,
    val assetBytes: Long,
    val sha256Url: String,
)

/**
 * OneiOS's releases (github.com/akshaynexus/OneiOS): they carry only OneiOS's
 * own code. The runtime is the asset `oneios-runtime-<version>-arm64.tar.zst`
 * with `<that name>.sha256` beside it. The latest release, or a pinned tag.
 */
object OneiosReleases {
    const val REPO = "akshaynexus/OneiOS"
    const val PAGE_URL = "https://github.com/$REPO/releases"
    const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** Larger than any runtime package (xnuhost, the stub, the host drivers' user side). */
    const val MAX_ASSET_BYTES = 512L * 1024 * 1024

    val ASSET = Regex("^oneios-runtime-([0-9A-Za-z][0-9A-Za-z._-]{0,39})-arm64\\.tar\\.zst$")
    private val TAG = Regex("^[0-9A-Za-z][0-9A-Za-z._-]{0,63}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    fun validTag(tag: String): Boolean = TAG.matches(tag) && !tag.contains("..")

    /** The API address of the release to read: [tag]'s, or the latest when null or blank. */
    fun apiUrl(tag: String?): String {
        val t = tag?.trim().orEmpty()
        if (t.isEmpty()) return LATEST_API
        require(validTag(t)) { "'$t' is not a release tag" }
        return "https://api.github.com/repos/$REPO/releases/tags/$t"
    }

    /** What to say when GitHub answers 404 for [tag] (null: the latest). */
    fun noRelease(tag: String?): String =
        if (tag.isNullOrBlank()) "OneiOS has not published a release yet, so there is no runtime to download. " +
            "If you built one yourself, use \"I have the file\"."
        else "OneiOS has no release named $tag."

    /**
     * The runtime package in GitHub's release JSON [text], or why there is none.
     * Only assets of this repository's own releases are taken.
     */
    fun parse(text: String): Result<OneiosRelease> = runCatching {
        val root = JsonRead.parse(text) as? Map<*, *> ?: error("the release answer is not a JSON object")
        parse(root).getOrThrow()
    }

    internal fun parse(root: Map<*, *>): Result<OneiosRelease> = runCatching {
        val tag = root["tag_name"] as? String ?: error("the release answer names no tag")
        if (!validTag(tag)) error("release tag '${tag.take(40)}'")
        val assets = (root["assets"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        fun url(a: Map<*, *>): String? = (a["browser_download_url"] as? String)?.takeIf { it.startsWith(DOWNLOAD_PREFIX) }
        val candidates = assets.filter { a -> (a["name"] as? String)?.let(ASSET::matches) == true }
        if (candidates.isEmpty()) error("release $tag has no runtime package (oneios-runtime-<version>-arm64.tar.zst)")
        if (candidates.size > 1) error("release $tag has ${candidates.size} runtime packages")
        val a = candidates.single()
        val name = a["name"] as String
        val bytes = a["size"] as? Long ?: error("$name has no size")
        if (bytes !in 1..MAX_ASSET_BYTES) error("$name is $bytes bytes")
        val assetUrl = url(a) ?: error("$name is not a file of $REPO's releases")
        val sha = assets.firstOrNull { it["name"] == "$name.sha256" } ?: error("release $tag has no $name.sha256")
        val shaUrl = url(sha) ?: error("$name.sha256 is not a file of $REPO's releases")
        OneiosRelease(tag, ASSET.matchEntire(name)!!.groupValues[1], name, assetUrl, bytes, shaUrl)
    }

    /**
     * The SHA-256 in a `.sha256` file: one `sha256sum` line (`<hex>  <name>`), or
     * the bare hash. A line naming another file than [assetName] is not it.
     */
    fun parseSha256(text: String, assetName: String): String? {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        if (lines.size != 1) return null
        val parts = lines[0].split(Regex("\\s+"))
        val hex = parts[0].lowercase(Locale.ROOT)
        if (!HEX64.matches(hex)) return null
        return when (parts.size) {
            1 -> hex
            2 -> hex.takeIf { parts[1].removePrefix("*").substringAfterLast('/') == assetName }
            else -> null
        }
    }
}

/**
 * A strict reader for the small JSON files this app is handed (a manifest,
 * GitHub's release answer): objects as `Map<String, Any?>` (a key twice is an
 * error), arrays as `List<Any?>`, strings, whole numbers as `Long`, others as
 * `Double`, `true`/`false`/`null`. No serialization library in :core:model.
 */
object JsonRead {
    private const val MAX_DEPTH = 32

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) p.fail("text after the value")
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun fail(what: String): Nothing = throw IllegalArgumentException("JSON: $what at ${i.coerceAtMost(s.length)}")

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nested too deep")
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected '$c'")
            }
        }

        private fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("unexpected text")
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a key")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                ws()
                if (out.containsKey(k)) fail("key '$k' twice")
                out[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> { i--; fail("expected ',' or '}'") }
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val out = ArrayList<Any?>()
            i++
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out += value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> { i--; fail("expected ',' or ']'") }
                }
            }
        }

        private fun str(): String {
            val out = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated escape")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> out.append(e)
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'u' -> {
                                if (i + 4 > s.length) fail("short \\u escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("bad \\u escape")
                                out.append(code.toChar())
                                i += 4
                            }
                            else -> { i--; fail("bad escape") }
                        }
                    }
                    c < ' ' -> { i--; fail("control character in a string") }
                    else -> out.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && s[i] in '0'..'9') i++
            var whole = true
            if (i < s.length && s[i] == '.') {
                whole = false
                i++
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                whole = false
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val t = s.substring(start, i)
            return if (whole) t.toLongOrNull() ?: run { i = start; fail("number out of range") }
            else t.toDoubleOrNull() ?: run { i = start; fail("bad number") }
        }
    }
}

/**
 * A streaming tar reader for the two packages (ustar, with pax `x`/`g` headers
 * and GNU long names): regular files and folders only. A link, a device or any
 * other member is an error, never skipped.
 */
class TarReader(private val input: InputStream) {
    class Entry(val name: String, val size: Long, val directory: Boolean)

    private var remaining = 0L
    private var padding = 0L

    /** The next member, or null at the end of the archive. Skips what is left of the one before. */
    fun next(): Entry? {
        skipFully(remaining + padding)
        remaining = 0
        padding = 0
        var longName: String? = null
        var paxPath: String? = null
        var paxSize: Long? = null
        while (true) {
            val h = ByteArray(512)
            if (!readBlock(h)) return null
            if (h.all { it.toInt() == 0 }) return null
            checksum(h)
            val size = number(h, 124, 12)
            val type = h[156].toInt().toChar()
            val pad = (512 - size % 512) % 512
            when (type) {
                'x', 'g', 'L' -> {
                    if (size > 1024 * 1024) throw IOException("tar: an extended header of $size bytes")
                    val body = ByteArray(size.toInt())
                    readFully(body)
                    skipFully(pad)
                    when (type) {
                        'L' -> longName = body.toString(Charsets.UTF_8).trimEnd('\u0000')
                        'x' -> for ((k, v) in pax(body)) {
                            if (k == "path") paxPath = v
                            if (k == "size") paxSize = v.toLongOrNull() ?: throw IOException("tar: pax size '$v'")
                        }
                    }
                }
                '0', '\u0000', '5' -> {
                    val prefix = text(h, 345, 155)
                    val base = text(h, 0, 100)
                    val name = paxPath ?: longName ?: if (prefix.isEmpty()) base else "$prefix/$base"
                    val dir = type == '5' || name.endsWith("/")
                    val real = if (dir) 0L else paxSize ?: size
                    remaining = real
                    padding = (512 - real % 512) % 512
                    return Entry(name.removePrefix("./").trimEnd('/'), real, dir)
                }
                else -> throw IOException("tar: '${text(h, 0, 100).take(80)}' is a link or a special file (type '$type'); only files and folders are allowed")
            }
        }
    }

    /** The current member's bytes: ends after its size. Read it before [next], or it is skipped. */
    fun data(): InputStream = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("tar: the archive ends inside a file")
            remaining -= n
            return n
        }
    }

    private fun pax(body: ByteArray): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i < body.size) {
            var j = i
            while (j < body.size && body[j] != ' '.code.toByte()) j++
            val len = String(body, i, j - i, Charsets.US_ASCII).toIntOrNull() ?: throw IOException("tar: malformed pax header")
            if (len <= j - i + 1 || i + len > body.size) throw IOException("tar: malformed pax header")
            val rec = String(body, j + 1, len - (j - i) - 2, Charsets.UTF_8)
            val eq = rec.indexOf('=')
            if (eq > 0) out += rec.substring(0, eq) to rec.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun checksum(h: ByteArray) {
        val want = number(h, 148, 8)
        var sum = 0L
        for (i in 0 until 512) sum += if (i in 148..155) 32 else (h[i].toInt() and 0xff)
        if (sum != want) throw IOException("tar: bad header checksum (not a tar archive, or damaged)")
    }

    private fun text(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end].toInt() != 0) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    /** Octal, or GNU's base-256 for sizes over 8 GiB. */
    private fun number(h: ByteArray, off: Int, len: Int): Long {
        if (h[off].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in off + 1 until off + len) {
                if (v > (Long.MAX_VALUE shr 8)) throw IOException("tar: number too large")
                v = (v shl 8) or (h[i].toLong() and 0xff)
            }
            return v
        }
        val t = text(h, off, len).trim()
        if (t.isEmpty()) return 0
        return t.toLongOrNull(8) ?: throw IOException("tar: malformed number '$t'")
    }

    private fun readBlock(b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) {
            val k = input.read(b, n, b.size - n)
            if (k < 0) {
                if (n == 0) return false
                throw EOFException("tar: the archive ends inside a header")
            }
            n += k
        }
        return true
    }

    private fun readFully(b: ByteArray) {
        var n = 0
        while (n < b.size) {
            val k = input.read(b, n, b.size - n)
            if (k < 0) throw EOFException("tar: the archive ends inside a header")
            n += k
        }
    }

    private fun skipFully(count: Long) {
        var left = count
        val buf = ByteArray(1 shl 16)
        while (left > 0) {
            val k = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (k < 0) throw EOFException("tar: the archive ends inside a file")
            left -= k
        }
    }
}

/**
 * Reads a runtime package or an image set (the tar inside the `.tar.zst`; the
 * caller decompresses):
 *  1. the manifest, at the top or under one top folder: [manifestFirst] when it
 *     is the archive's first file (OneiOS packs both packages so), and the
 *     same reader then goes on, one pass; otherwise [readManifest], which finds
 *     it anywhere, and a second pass over the file;
 *  2. [unpack]: hands every listed file to the sink while hashing it, and
 *     refuses anything the manifest does not list, a wrong size, a wrong
 *     SHA-256 and a missing file.
 * Root checks each file's size and SHA-256 again as it writes it.
 */
object OneiosPackage {
    class Problem(message: String) : IOException(message)

    /** Where the manifest was found: [prefix] is "" or "<top folder>/". */
    data class Found(val prefix: String, val text: String)

    fun interface Sink {
        /** Must read [data] to its end; [file] is the manifest's entry for it. */
        fun file(file: OneiosFile, data: InputStream)
    }

    /**
     * Like [Sink], for a reader that hashes on its own (or leaves it to root):
     * returns the SHA-256 of what it read, or null when it did not hash, and then
     * root's check of the file is the only one.
     */
    fun interface Copier {
        fun file(file: OneiosFile, data: InputStream): String?
    }

    private fun manifestOf(reader: TarReader, e: TarReader.Entry, kind: OneiosKind): Found? {
        val parts = e.name.split('/')
        if (parts.last() != kind.manifestName || parts.size > 2) return null
        if (e.size > OneiosManifests.MAX_MANIFEST_BYTES) throw Problem("${kind.manifestName} is too long")
        val text = reader.data().readBytes().toString(Charsets.UTF_8)
        return Found(if (parts.size == 2) parts[0] + "/" else "", text)
    }

    fun readManifest(tar: InputStream, kind: OneiosKind): Found = readManifest(TarReader(tar), kind)

    /** The manifest wherever it is from where [reader] stands; the reader stops behind it. */
    fun readManifest(reader: TarReader, kind: OneiosKind): Found {
        while (true) {
            val e = reader.next() ?: throw Problem("no ${kind.manifestName} in this file: it is not a ${kind.label}")
            if (e.directory) continue
            return manifestOf(reader, e, kind) ?: continue
        }
    }

    /**
     * The manifest when it is the archive's first file, as OneiOS packs both
     * packages: [reader] then stands behind it and [unpack] goes on from there,
     * so the archive is read (and decompressed) once. Null when another file
     * comes first: read the archive again with [readManifest].
     */
    fun manifestFirst(reader: TarReader, kind: OneiosKind): Found? {
        while (true) {
            val e = reader.next() ?: throw Problem("no ${kind.manifestName} in this file: it is not a ${kind.label}")
            if (e.directory) continue
            return manifestOf(reader, e, kind)
        }
    }

    /**
     * The text of one member called [name] (`lib/devices.json` of a runtime package; under the packer's one top
     * folder or not), read from where [reader] stands; null when the archive ends first. The reader stops behind the
     * member; a member over [max] bytes is a [Problem], like a manifest's.
     */
    fun memberText(reader: TarReader, name: String, max: Int = OneiosManifests.MAX_MANIFEST_BYTES): String? {
        while (true) {
            val e = reader.next() ?: return null
            if (e.directory) continue
            if (e.name != name && !e.name.endsWith("/$name")) continue
            if (e.size > max) throw Problem("$name is too long")
            return reader.data().readBytes().toString(Charsets.UTF_8)
        }
    }

    /** Returns what was unpacked (every listed file, verified). [progress] gets the bytes of files done so far. */
    fun unpack(
        tar: InputStream,
        manifest: OneiosManifest,
        prefix: String,
        sink: Sink,
        progress: (Long) -> Unit = {},
    ): List<OneiosSeen> = unpack(TarReader(tar), manifest, prefix, Copier { f, data ->
        val md = MessageDigest.getInstance("SHA-256")
        sink.file(f, object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = data.read(b, off, len)
                if (n > 0) md.update(b, off, n)
                return n
            }
        })
        Hashes.hex(md.digest())
    }, progress)

    /**
     * The same from where [reader] stands (behind the manifest of a single
     * pass, or at the start). Each listed member goes to [copier], which has to
     * read it to its end; a member the manifest does not list, one listed twice,
     * a wrong size, a wrong SHA-256 (when [copier] hashed) and a missing file
     * end it. The reader refuses links and devices by itself.
     */
    fun unpack(
        reader: TarReader,
        manifest: OneiosManifest,
        prefix: String,
        copier: Copier,
        progress: (Long) -> Unit = {},
    ): List<OneiosSeen> {
        val name = manifest.kind.manifestName
        val seen = ArrayList<OneiosSeen>()
        val done = HashSet<String>()
        var bytes = 0L
        while (true) {
            val e = reader.next() ?: break
            if (!e.name.startsWith(prefix) && e.name + "/" != prefix) {
                throw Problem("${e.name.take(80)} is outside ${prefix.trimEnd('/')}")
            }
            if (e.directory) continue
            val path = e.name.removePrefix(prefix)
            if (path == name) continue
            val want = manifest.file(path) ?: throw Problem("$path is not in $name")
            if (!done.add(path)) throw Problem("$path is in the file twice")
            if (e.size != want.size) throw Problem("$path is ${e.size} bytes, $name says ${want.size}")
            val raw = reader.data()
            val base = bytes
            var read = 0L
            val counting = object : InputStream() {
                override fun read(): Int {
                    val b = ByteArray(1)
                    return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = raw.read(b, off, len)
                    if (n > 0) {
                        read += n
                        progress(base + read)
                    }
                    return n
                }
            }
            val sha = copier.file(want, counting)
            if (read != want.size) throw Problem("$path was not read to its end")
            if (sha != null && sha != want.sha256) {
                throw Problem("$path does not match its SHA-256 (${sha.take(12)}..., expected ${want.sha256.take(12)}...)")
            }
            seen += OneiosSeen(path, read, sha ?: want.sha256)
            bytes += read
        }
        val problems = OneiosManifests.verify(manifest, seen)
        if (problems.isNotEmpty()) throw Problem(problems.first() + if (problems.size > 1) " (and ${problems.size - 1} more)" else "")
        return seen
    }
}
