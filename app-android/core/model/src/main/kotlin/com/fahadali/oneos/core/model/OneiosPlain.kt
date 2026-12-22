package com.fahadali.oneos.core.model

/** Action an iOS 27 (OneiOS) screen offers for a refusal (ui/OneiosActions.kt); none changes what root checks. */
enum class OneiosFix {
    NONE,
    CHECK_AGAIN,
    REPAIR_IKERNEL,
    RUNTIME_ENGINE,
    GET_RUNTIME,
    DOWNLOAD_RUNTIME,
    IMPORT_RUNTIME,
    IMPORT_IMAGE,
    BACK_TO_ONE_UI,
    REMOVE,
    SESSION_LOGS,
}

/** Preflight order: this phone & root, runtime, image set, pre-switch phone state, or [OTHER] (root/app). */
enum class OneiosPart { PHONE, RUNTIME, IMAGE, SWITCH, OTHER }

/**
 * One refusal in plain words: short [title] (<= 40 chars), one [line] (<= 140 chars), [fix], [part],
 * and the script's own [detail]. [Level.INFO] is a normal next step, not a fault.
 */
data class OneiosMessage(
    val title: String,
    val line: String,
    val fix: OneiosFix,
    val part: OneiosPart,
    val level: Level = Level.BLOCK,
    val detail: String = "",
    /** The app has no specific interpretation. Offer the local reply instead of guessing at a fix. */
    val unrecognized: Boolean = false,
) {
    val fixLabel: String? get() = OneiosPlain.label(fix)
    val isNextStep: Boolean get() = level == Level.INFO
}

/** Plain-language mapping for OneiOS root/preflight/import/download refusals and `oneios-tool serve` stops. */
object OneiosPlain {
    const val MAX_TITLE = PlainMessage.MAX_TITLE
    const val MAX_LINE = PlainMessage.MAX_LINE

    fun label(fix: OneiosFix): String? = when (fix) {
        OneiosFix.NONE -> null
        OneiosFix.CHECK_AGAIN -> "Check again"
        OneiosFix.REPAIR_IKERNEL -> "Repair iKernel"
        OneiosFix.RUNTIME_ENGINE -> "Runtime engine"
        OneiosFix.GET_RUNTIME -> "Get the runtime"
        OneiosFix.DOWNLOAD_RUNTIME -> "Download again"
        OneiosFix.IMPORT_RUNTIME -> "Choose the runtime file"
        OneiosFix.IMPORT_IMAGE -> "Get the iOS image"
        OneiosFix.BACK_TO_ONE_UI -> "Back to One UI"
        OneiosFix.REMOVE -> "Remove the iOS files"
        OneiosFix.SESSION_LOGS -> "Session logs"
    }

    private val LIST_CHECK = Regex("^(runtime|image)(\\.sha256|\\.ids|/)")
    private val BATTERY_AT = Regex("battery at ([0-9]{1,3})%")
    private val WARM = Regex("too warm \\(([0-9]{1,3}) c\\)")
    private val LACKS_WORD = Regex(" lacks [a-z]+$")
    private val BYTE_SIZE = Regex(" is [0-9]+ bytes, ")
    private val NOT_IN = Regex("^[^ ]+ is not in ")
    private val WARN_CODES = setOf("network", "changed", "heat", "battery")
    private val REFUSAL_PREFIX = Regex("""^(?:(?:PREFLIGHT REFUSED|root refused):\s*)+""", RegexOption.IGNORE_CASE)
    private val NATIVE_SPACE = Regex("""ikernel needs ([0-9]{1,4}) gib free on /data \(([0-9]{1,4}) gib available\)""")
    private val OS_ERROR = Regex("""\bos error ([0-9]{1,3})\b""")
    private val CONF_LINE = Regex(
        """(?i)(?<![\w./-])(?:(?:${Regex.escape(OneiosSystem.STAGE)}/)?config/)?xnuhost\.conf(?:\s+line\s+|:\s*)(\d+)\b""",
    )
    private val IMAGE_CONF = Regex("""(?i)\b(?:image|overlay|userland|defaults?)\b[^\n]*xnuhost\.conf""")

    /** Only a line in the user's settings can be corrected in Edit file. Never point it at image defaults. */
    fun editableLine(detail: String): Int? {
        if (!detail.contains("xnuhost.conf", ignoreCase = true) || IMAGE_CONF.containsMatchIn(detail)) return null
        return CONF_LINE.find(detail)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65536 }
    }

    // Native checks run before the switch, often before there's a session log. Keep the short card
    // plain; the exact reply stays in [OneiosMessage.detail], which the failure dialog shows and
    // its Copy error button puts on the clipboard so the user can share what actually failed.
    private fun nativeRefusal(p: String, raw: String): OneiosMessage? {
        fun problem(title: String, line: String, fix: OneiosFix = OneiosFix.CHECK_AGAIN, part: OneiosPart = OneiosPart.SWITCH) =
            OneiosMessage(title, line, fix, part, detail = raw)
        fun runtime(title: String, line: String) = problem(title, line, OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
        NATIVE_SPACE.find(p)?.let {
            val (need, available) = it.destructured
            return problem("Not enough space for iKernel", "iKernel needs $need GiB free. You have $available GiB. Free up space in One UI, then check again.")
        }
        return when {
            "--repair" in p && ("unexpected argument" in p || "unrecognized" in p || "unknown option" in p) ->
                runtime("Update the runtime to repair iKernel", "Get the latest OneiOS runtime, then tap Repair iKernel again. Keep your iOS data.")
            "ikernel needs a runtime with bin/ikernel" in p ->
                runtime("iKernel components are missing", "iKernel and its GPU host must both be installed. Get the full runtime again, or select Hosted XNU.")
            "ikernel needs the matching runtime" in p || "ikernel root check returned an unexpected result" in p ||
                "running ikernel's native root check" in p || ("prepare-v54" in p && "unrecognized" in p) ->
                runtime("iKernel setup tool unavailable", "Get the latest runtime for the matching iKernel setup tool, then check again.")
            "incomplete ikernel guest kit" in p || "empty guest file" in p || "unverified runtime file" in p ||
                "missing native reims files" in p || "empty reims " in p ->
                runtime("iKernel guest files are incomplete", "Get the full runtime again to replace missing or unverified guest files. Keep your iOS data.")
            "no cached v54 tree" in p || "wrong v54 firmware profile" in p || "wrong 24b156 device tree" in p ->
                runtime("iKernel firmware profile unavailable", "Get the latest runtime with the 24B156 firmware profile, then check again.")
            "automatic ikernel preparation needs" in p ->
                problem("iKernel needs iOS build 24B156", "Select Hosted XNU under Runtime engine to keep this image, or prepare the 24B156 image for iKernel.")
            "unexpected os.img size" in p || "unexpected systemos.img size" in p ||
                ("unexpected 24b156" in p && "sha-256" in p) -> {
                val file = if ("systemos.img" in p) "systemos.img" else "os.img"
                val check = if ("sha-256" in p) "checksum" else "size"
                problem("iOS image failed the $check check", "The $check of $file doesn't match build 24B156. Make or import the original 24B156 image again.",
                    OneiosFix.IMPORT_IMAGE, OneiosPart.IMAGE)
            }
            "another ikernel preparation is running" in p ->
                problem("iKernel setup is already running", "Keep One UI running until setup finishes, then check again.")
            "previous native disks directory exists" in p ->
                problem("Earlier iKernel data found", "Existing disks have no matching iKernel installation. Keep them and restore the original installation before retrying.")
            "interrupted .ikernel-" in p || "rollback failed" in p && ".ikernel-" in p ->
                problem("iKernel setup was interrupted", "Keep the existing iOS files. Review the switch log before repairing the installation.", OneiosFix.SESSION_LOGS)
            "custom ikernel-root" in p || "ikernel-root must be" in p || "linked or non-directory ikernel root" in p ->
                problem("Invalid iKernel folder", "In Switches, correct or clear the ikernel-root override. It must point to an existing, prepared folder.")
            p.startsWith("ikernel repair (") ->
                problem("iKernel repair stopped", "Keep your iOS files. Review the error and choose Hosted XNU under Runtime engine if needed.", OneiosFix.RUNTIME_ENGINE)
            "incomplete ikernel root" in p ->
                problem("iKernel installation is incomplete", "Tap to repair supported firmware files without erasing iOS data, or choose Hosted XNU under Runtime engine.", OneiosFix.REPAIR_IKERNEL)
            "ikernel root is still missing" in p || "missing native launchd cache" in p || "unexpected ikernel devicetree" in p ->
                problem("iKernel installation is incomplete", "Keep your iOS files. Review the error or choose Hosted XNU under Runtime engine.", OneiosFix.RUNTIME_ENGINE)
            "ikernel preparation failed" in p ->
                problem("iKernel setup failed", "Open Session logs and choose Switch to see which preparation step failed. Keep your iOS files.", OneiosFix.SESSION_LOGS)
            "macos root is not prepared" in p ->
                problem("macOS root is not prepared", "Prepare the experimental macOS root first, or switch Guest OS back to iOS in Switches.")
            "macos prepare: ipsw file not found" in p ->
                problem("macOS IPSW file not found", "Check that the .ipsw file exists on this phone and is not a symlink, then try again.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            "macos prepare failed" in p ->
                problem("macOS setup failed", "Check free space and network access, then try preparing macOS root again. Your iOS files are unchanged.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "macos root could not be verified" in p ->
                problem("macOS root could not be verified", "Setup finished, but a valid macOS SystemVersion.plist was not found. Try preparing again.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            else -> null
        }
    }

    private fun gunyahRefusal(p: String, raw: String): OneiosMessage? {
        fun m(title: String, line: String, fix: OneiosFix, part: OneiosPart, level: Level = Level.BLOCK) =
            OneiosMessage(title, line, fix, part, level, raw)
        return when {
            "gunyah hugepages are still being reserved" in p ->
                m("Reserving Gunyah hugepages", "Early-boot hugepage reservation is still running. Wait a few seconds and check again.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH, Level.INFO)
            "installed gh-hugepage-reserve" in p ->
                m("Reboot to finish Gunyah setup", "Installed the gh-hugepage-reserve boot module. Perform a full reboot once, then switch to Gunyah again.", OneiosFix.NONE, OneiosPart.SWITCH, Level.INFO)
            "gunyah needs the gh-hugepage-reserve" in p ->
                m("Gunyah needs its boot module", "Tap Switch to install gh-hugepage-reserve, then perform a full reboot once so hugepages reserve at early boot.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH, Level.INFO)
            "gh-hugepage-reserve is staged" in p ->
                m("Reboot to reserve Gunyah hugepages", "gh-hugepage-reserve is installed but not loaded yet. Perform a full reboot once, then switch to Gunyah again.", OneiosFix.NONE, OneiosPart.SWITCH, Level.WARN)
            "of 2 mib hugepages are reserved" in p ->
                m("Not enough Gunyah hugepages", "Perform a full reboot once so gh-hugepage-reserve reserves enough 2 MiB hugepages, or switch Runtime engine to iKernel.", OneiosFix.RUNTIME_ENGINE, OneiosPart.SWITCH, Level.WARN)
            "has no /dev/gunyah" in p ->
                m("This phone has no Gunyah", "This phone's kernel has no /dev/gunyah hypervisor device. Select Hosted XNU or iKernel under Runtime engine.", OneiosFix.RUNTIME_ENGINE, OneiosPart.PHONE)
            "locked samsung sm8650 firmware refuses gunyah" in p ->
                m("Gunyah isn't supported here", "Locked Samsung SM8650 firmware refuses Gunyah VMs. Select Hosted XNU or iKernel under Runtime engine.", OneiosFix.RUNTIME_ENGINE, OneiosPart.PHONE)
            "restarted during its last gunyah start" in p ->
                m("Gunyah paused after a restart", "The phone restarted during its last Gunyah start. Select Hosted XNU or iKernel, or set gunyah-force=1 to retry.", OneiosFix.RUNTIME_ENGINE, OneiosPart.SWITCH)
            "refused the last gunyah vm" in p ->
                m("Firmware refused Gunyah VM", "This phone's firmware refused the last Gunyah VM. Select Hosted XNU or iKernel, or set gunyah-force=1 to retry.", OneiosFix.RUNTIME_ENGINE, OneiosPart.PHONE)
            "gunyah has host modules for android kernels" in p ->
                m("Kernel not supported by Gunyah", "Gunyah host modules support Android kernels 6.1, 6.6 and 6.12 only. Select Hosted XNU or iKernel under Runtime engine.", OneiosFix.RUNTIME_ENGINE, OneiosPart.PHONE)
            "has no gunyah session" in p || "gunyah runtime is incomplete" in p ->
                m("Gunyah runtime is incomplete", "Get the latest full OneiOS runtime built with Gunyah, or select Hosted XNU or iKernel under Runtime engine.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "gunyah guest files are not staged" in p ->
                m("Gunyah guest files are missing", "Prepare the Gunyah guest files first, or select Hosted XNU or iKernel under Runtime engine.", OneiosFix.RUNTIME_ENGINE, OneiosPart.IMAGE)
            "gunyah data disk is invalid" in p ->
                m("Gunyah data disk is invalid", "The Gunyah data disk is empty or invalid. Restore a backup or prepare Gunyah again before switching.", OneiosFix.RUNTIME_ENGINE, OneiosPart.IMAGE)
            else -> null
        }
    }

    /**
     * [problem] in plain words. [kind] names the package being staged (download/import) so damaged-file
     * messages name the right one; null for preflight, switch, return and remove.
     */
    fun refused(problem: String, kind: OneiosKind? = null): OneiosMessage {
        val raw = problem.trim().replaceFirst(REFUSAL_PREFIX, "")
        val p = raw.lowercase()
        val label = kind?.label ?: "file"
        val part = when (kind) {
            OneiosKind.RUNTIME -> OneiosPart.RUNTIME
            OneiosKind.IMAGE -> OneiosPart.IMAGE
            null -> OneiosPart.OTHER
        }
        val again = when (kind) {
            OneiosKind.RUNTIME -> OneiosFix.GET_RUNTIME
            OneiosKind.IMAGE -> OneiosFix.IMPORT_IMAGE
            null -> OneiosFix.CHECK_AGAIN
        }
        val pick = if (kind == OneiosKind.IMAGE) OneiosFix.IMPORT_IMAGE else OneiosFix.IMPORT_RUNTIME
        fun m(title: String, line: String, fix: OneiosFix, at: OneiosPart, level: Level = Level.BLOCK) =
            OneiosMessage(title, line, fix, at, level, raw)
        val listCheck = LIST_CHECK.find(p)?.groupValues?.get(1)
        val configLine = editableLine(raw)
        nativeRefusal(p, raw)?.let { return it }
        gunyahRefusal(p, raw)?.let { return it }
        return when {
            p.isEmpty() -> m("Root returned no reason", "Check again. If no reason appears, open Session logs.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            p.startsWith("usage:") || "for tests" in p || p.startsWith("test root") ->
                m("Root rejected the command", "Check that OneOS and the runtime are up to date, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "preflight gave no answer" in p ->
                m("The last check gave no answer", "Check again. If it stays, open Session logs and look at the switch log.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            p == "stopped" -> m("Stopped", "Nothing set up before was changed. Start again whenever you like.", again, part, Level.WARN)
            "is still running. wait for it to finish" in p ->
                m("Another task is running", "Wait for it to finish. Check again before repeating the step.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER, Level.WARN)

            p == "the step stopped reporting progress" ->
                m("This step stopped responding", "Start it again. Finished downloads are kept.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER, Level.WARN)

            // su timeout / refusal (OneiosJob.readStatus).
            p.startsWith("root did not answer within") -> m("Root didn't answer", "Open your root manager (KernelSU, Magisk or APatch), allow root for OneOS, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.PHONE)
            p.startsWith("root was refused") -> m("Root isn't allowed for OneOS", "Allow root for OneOS in your root manager (KernelSU, Magisk or APatch), then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.PHONE)

            // Android takeover preflight (session-mode=takeover).
            p.startsWith("session-mode") && "not supported on this phone" in p ->
                m("No Android takeover on this phone", "Switch without the Android takeover box; the image's xnuhost.conf must not ask for it either.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH)
            p.startsWith("session-mode") && "does not answer --host-info" in p ->
                m("This runtime has no Android takeover", "Get the latest OneiOS runtime, or switch without the Android takeover box.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            p.startsWith("session-mode") && ("no cpu policy" in p || "temperature" in p) ->
                m("The takeover's CPU cap can't run here", "Its CPU or temperature files are missing on this phone. Switch without the Android takeover box.", OneiosFix.CHECK_AGAIN, OneiosPart.PHONE)
            p.startsWith("session-mode") && "is not hosted or takeover" in p ->
                m("The session mode is not one OneOS knows", "session-mode= in the image's xnuhost.conf is hosted or takeover. Fix the image's setting, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)

            // Native iKernel engine preflight and root checks (engine=ikernel).
            "no bin/ikernel" in p || ("bin/ikernel" in p && ("missing" in p || "not the file" in p || "not executable" in p)) ->
                m("This runtime has no iKernel", "The staged runtime lacks bin/ikernel. Switch back to Hosted XNU, or get a runtime built with iKernel.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "engine=ikernel" in p && "display=drm" in p ->
                m("iKernel needs DRM takeover display", "Remove display=shm from xnuhost.conf so iKernel can use DRM takeover.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH)
            p.startsWith("engine") && ("not xnu or ikernel" in p || "not xnu, ikernel or gunyah" in p || "is not supported" in p) ->
                m("The runtime engine setting is invalid", "engine= in xnuhost.conf must be xnu, ikernel or gunyah. Fix it in Switches, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH)

            // App assets & root script delivery.
            "not the pinned one" in p || "not the pinned ones" in p ->
                m("This copy of OneOS is damaged", "Reinstall OneOS, then open iOS 27 again.", OneiosFix.NONE, OneiosPart.OTHER)
            "root script did not arrive intact" in p ->
                m("The root script didn't arrive", "OneOS's root script reached root damaged. Check again; if it stays, reinstall OneOS.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "root script is not in the stage" in p ->
                m("OneOS's root script changed", "Checking again puts this version's root script back.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)

            // Phone and root (preflight's first checks).
            "galaxy s24 ultra" in p ->
                m("iOS 27 isn't for this phone", "It runs on the Galaxy S24 Ultra (SM-S928), and experimentally on the Galaxy A55 (SM-A556) and A56 (SM-A566) with iOS 16.5.", OneiosFix.NONE, OneiosPart.PHONE)
            "not running as root" in p || "su could not be started" in p || p == "root did not answer in time" || p == "no answer from root" ||
                p == "stopped before it finished" || p.startsWith("exit ") ->
                m("Allow root access", "Open your root app and allow OneOS, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.PHONE)
            "no sha256sum" in p ->
                m("Your phone is missing a tool", "OneOS needs sha256sum to check the files. Update your root app, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.PHONE)
            "busybox" in p || "resetprop" in p || "lacks the applets" in p || LACKS_WORD.containsMatchIn(p) ->
                m(
                    "Your root app is missing a tool",
                    "OneOS needs a tool your root app doesn't have. Update KernelSU, Magisk or APatch.",
                    OneiosFix.CHECK_AGAIN,
                    if ("(/data/adb" in p || "resetprop" in p || "lacks" in p) OneiosPart.SWITCH else OneiosPart.PHONE,
                )

            // Not set up yet (next step, not a fault).
            "oneios is not set up on this phone" in p || "no oneios runtime is staged" in p ->
                m("Get the OneiOS runtime", "It holds xnuhost, the program that runs iOS. Download it from OneiOS's releases, or use your own file.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME, Level.INFO)
            "this runtime has no bin/oneios-tool" in p || "no image corefp-place" in p ||
                "bin/oneios-tool is not the file that was staged" in p || "carries no pairing files" in p ||
                "reads pairing files of format" in p || "carries no kernel" in p ->
                m("Get a newer OneiOS runtime", "Get the full runtime for this iOS build, then try the step again.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "needs a newer runtime" in p ->
                m("Get a newer OneiOS runtime", "The staged runtime's oneios-tool cannot do this yet. Get a newer OneiOS runtime, then try again.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "half in place" in p ->
                m("The update stopped partway through", "Do not switch yet. Check the staged files, then open Patches to see what still needs to be installed.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            "the patch list" in p || "patch list could not be read" in p ->
                m("The patch list didn't load", "The staged runtime's oneios-tool stopped with a reason. Check again; if it stays, open Session logs.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "the runtime add-on" in p || "the sapd placement" in p || "the sapd kit" in p ->
                m("The pieces didn't go in", "The staged runtime's oneios-tool stopped with a reason, and the image set is as it was. Check again; if it stays, open Session logs.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            "no ios image set is staged" in p || "no image set is staged" in p ->
                m("Make your iOS image", "Download iOS from Apple on this phone, or choose an image set you have.", OneiosFix.IMPORT_IMAGE, OneiosPart.IMAGE, Level.INFO)
            p.startsWith("corefp none") || p.startsWith("corefetch none") ->
                m("FairPlay kit unavailable", "Check that Apple Music supports this phone. Open Patches to review the missing kit and choose a source.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            p.startsWith("kit none") || p.startsWith("sapd none") || p.startsWith("addon none") ->
                m("No matching add-on files", "Check the runtime and iOS build in OneiOS. Get a matching runtime, then read the patch list again.", OneiosFix.GET_RUNTIME, OneiosPart.IMAGE)
            "no installed apple music package at" in p ->
                m("Apple Music is not installed", "Install Apple Music, open it once, then put the FairPlay kit in.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            "the fairplay kit" in p || "the apple music fetch" in p ->
                m("The FairPlay kit didn't go in", "The staged runtime's oneios-tool stopped with a reason. Check again; if it stays, open Session logs.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            ("oneios_switch.sh" in p || "oneios_return.sh" in p) && ("missing" in p || "not staged" in p || "not root's" in p) ->
                m("OneOS's switch files are missing", "Getting the runtime again puts them back on the phone.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)

            // Runtime & image stage checks.
            "session abi" in p ->
                m("This runtime doesn't fit this OneOS", "It speaks another session ABI than this OneOS (${OneiosSystem.SESSION_ABI}). Get a matching runtime, or update OneOS.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "placeholder" in p ->
                m("This runtime can't start iOS", "It has a stand-in instead of xnuhost. Get a OneiOS release that has xnuhost.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "needs oneos" in p && "or newer" in p ->
                m("Update OneOS first", "This runtime needs a newer OneOS. Update the app, then get the runtime again.", OneiosFix.NONE, OneiosPart.RUNTIME)
            "boots format" in p ->
                m("Image set and runtime don't match", "Make iOS image again for this runtime, or get a runtime that boots this set.", OneiosFix.IMPORT_IMAGE, OneiosPart.IMAGE)
            listCheck == "runtime" || "the staged runtime is not root's" in p ->
                m("The runtime changed on this phone", "A file of it no longer matches what root checked when it was set up. Get the runtime again.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            listCheck == "image" || "the staged image set is not root's" in p || "image set has no format number" in p ->
                m("The image set changed on this phone", "A file of it no longer matches what root checked when it was set up. Make it again.", OneiosFix.IMPORT_IMAGE, OneiosPart.IMAGE)

            // Open or unfinished session (before the generic "xnuhost" check).
            "returning to one ui is still finishing" in p || "still open (returning)" in p ->
                m("Finishing return to One UI", "One UI is back; the return check finishes in a few seconds.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH, Level.INFO)
            "ios session is running" in p || "ios session is already running" in p || "session of this boot is still open" in p ->
                m("An iOS session is still open", "Go back to One UI first. If Back to One UI does nothing, restart your phone.", OneiosFix.BACK_TO_ONE_UI, OneiosPart.SWITCH)
            "never returned" in p || "restart the phone" in p || "framework is not running" in p || "surfaceflinger is not running" in p ->
                m("Restart your phone first", "An earlier session or return didn't finish. Restart your phone, then check again.", OneiosFix.NONE, OneiosPart.SWITCH)
            "xnuhost.conf" in p && IMAGE_CONF.containsMatchIn(p) ->
                m("Check the image settings", "The setting comes from the image. Check the original image defaults before importing a corrected image.", OneiosFix.CHECK_AGAIN, OneiosPart.IMAGE)
            configLine != null ->
                m("Check the runtime settings", "Open Edit file, review line $configLine, save the correction and check again.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH)
            "xnuhost.conf" in p ->
                m("Check the runtime settings", "Open Switches and check xnuhost.conf for the setting in the error. Save your correction, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH)
            "xnuhost" in p ->
                m("This runtime can't start iOS", "Its xnuhost is missing, or not a program for this phone. Get the runtime again.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "mount namespace" in p ->
                m("OneOS can't reach One UI", "Root runs apart from One UI's own space. Restart your phone, then check again.", OneiosFix.NONE, OneiosPart.SWITCH)
            "has not finished starting" in p ->
                m("One UI is still starting", "Wait a minute after the phone starts, then check again.", OneiosFix.CHECK_AGAIN, OneiosPart.SWITCH, Level.WARN)

            // Pre-switch phone state.
            "getevent" in p || "volume up key" in p || "volume down key" in p || "no ps:" in p ->
                m("OneOS can't read the volume keys", "You need them to come back to One UI. Restart your phone, then check again.", OneiosFix.NONE, OneiosPart.SWITCH)
            "battery" in p && "not readable" in p ->
                m("OneOS can't read the battery", "Restart your phone, then check again.", OneiosFix.NONE, OneiosPart.SWITCH)
            "too warm" in p -> m(
                "Your phone is too warm",
                (WARM.find(p)?.groupValues?.get(1)?.let { "The battery is at $it °C. " } ?: "") + "Let it cool down, then check again.",
                OneiosFix.NONE, OneiosPart.SWITCH, Level.WARN,
            )
            "battery at" in p -> m(
                "Charge your phone",
                (BATTERY_AT.find(p)?.groupValues?.get(1)?.let { "The battery is at $it%. " } ?: "") + "Charge it to 30% or plug it in, then check again.",
                OneiosFix.NONE, OneiosPart.SWITCH, Level.WARN,
            )
            "free on /data" in p -> m("Free up space", "iOS needs 2 GB free for its data. Free up space in One UI, then check again.", OneiosFix.NONE, OneiosPart.SWITCH)
            "not enough free space" in p -> m("Not enough space for the $label", "Free up space in One UI, then try again. What was set up before is unchanged.", again, part)
            "wake_lock" in p -> m("This phone can't stay awake for iOS", "Its kernel has no wakelock for a session, so it can't run iOS.", OneiosFix.NONE, OneiosPart.SWITCH)
            "experimental tick" in p || "tick the box" in p ->
                m("Tick both boxes first", "Read how to get back to One UI, tick both boxes, then switch.", OneiosFix.NONE, OneiosPart.SWITCH, Level.WARN)
            " is a link" in p || " is a symlink" in p || "is not a folder" in p || "is missing or not root's" in p ||
                "is not root's or is writable by others" in p || "is mounted in the stage" in p -> m(
                if ("mounted" in p) "Restart your phone first" else "The iOS folder isn't safe to use",
                if ("mounted" in p) "Something is still mounted in the iOS folder. Restart your phone, then check again."
                else "Something changed it outside OneOS. Remove the iOS files, then set iOS up again.",
                if ("mounted" in p) OneiosFix.NONE else OneiosFix.REMOVE, OneiosPart.OTHER,
            )

            // Runtime download.
            "no space left on device" in p || "enospc" in p ->
                m("Storage is full", "Free up space in One UI, then try again.", OneiosFix.CHECK_AGAIN, part)
            "github answered 429" in p || "could not be downloaded (429)" in p ->
                m("Too many download requests", "Wait before downloading again, or choose a verified runtime file you already have.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME, Level.WARN)
            "no connection to github" in p -> m("No connection", "Connect to the internet, then download again.", OneiosFix.DOWNLOAD_RUNTIME, OneiosPart.RUNTIME, Level.WARN)
            "has not published a release" in p ->
                m("No runtime to download yet", "OneiOS has no release yet. If you built a runtime yourself, choose its file.", OneiosFix.IMPORT_RUNTIME, OneiosPart.RUNTIME, Level.WARN)
            "has no release named" in p || "is not a release tag" in p ->
                m("No release with that name", "Check the tag, or leave it empty for the latest release.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME, Level.WARN)
            "runtime package" in p || "release answer" in p || "is not a file of" in p || ("release" in p && ".sha256" in p && "has no" in p) ->
                m("This release has no runtime", "Choose another release, or use the runtime file you have.", OneiosFix.GET_RUNTIME, OneiosPart.RUNTIME)
            "github answered" in p || "could not be downloaded" in p || "download stopped" in p || "larger than its release says" in p ||
                "answer from github" in p || "does not hold its sha-256" in p ->
                m("The download didn't finish", "Download it again. What was set up before is unchanged.", OneiosFix.DOWNLOAD_RUNTIME, OneiosPart.RUNTIME, Level.WARN)

            // Import, receive & finish.
            "files were received" in p || "was not received" in p || "begin first" in p || "was already received" in p || "were received" in p ->
                m("The import didn't finish", "Root didn't get every file. Try again; what was set up before is unchanged.", again, part)
            "bytes arrived" in p -> m("The copy didn't finish", "Not all of a file reached root. Try again; what was set up before is unchanged.", again, part)
            "is too large" in p -> m("A file of it is too large", "One file of the $label is over 16 GB. Build it again with smaller files.", OneiosFix.NONE, part)
            "did not arrive intact" in p || "does not match its sha-256" in p || "damaged or incomplete" in p || "was not read to its end" in p ||
                "is in the file twice" in p || " is outside " in p || BYTE_SIZE.containsMatchIn(p) || NOT_IN.containsMatchIn(p) ->
                m("The $label is damaged", "It may not have finished copying or downloading. Get it again; nothing set up before changed.", again, part)
            "reads format" in p -> m("OneOS can't read this $label", "It is of a newer format. Update OneOS, or build it again for this version.", OneiosFix.NONE, part)
            "not a .tar.zst" in p || "is not a oneios runtime" in p || "is not a ios image set" in p || "it is not a " in p ||
                p.startsWith("runtime.json") || p.startsWith("manifest.json") -> m(
                if (kind == OneiosKind.IMAGE) "This isn't an iOS image set" else "This isn't a OneiOS runtime",
                if (kind == OneiosKind.IMAGE) "Choose an iOS image set (.tar.zst), or tap Make iOS image to make one on this phone."
                else "Choose a oneios-runtime-…-arm64.tar.zst file.",
                pick, part,
            )
            kind != null && ("cannot be opened" in p || "ioexception" in p || "content://" in p) ->
                m("Couldn't read the file", "Choose the file again. If it is in cloud storage, save a local copy first.", pick, part)
            "cannot be opened" in p -> m("Couldn't read the file", "Check the file and its permissions, then select it again.", OneiosFix.CHECK_AGAIN, part)
            p.startsWith("failed:") -> m("Root couldn't write the files", "Check that the phone has free space, then try again.", again, part)

            // Kernel update activation / restore.
            "fetched kernelcache" in p || "kernelcache was fetched" in p ->
                m("Apple's kernelcache didn't check out", "It isn't the one this OneiOS pins, so nothing was kept. Tap Update the kernel to download it again.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "must never boot it" in p ->
                m("This kernel is for another iOS", "It was built for another image set than the one staged here. Tap Update the kernel again, then activate it.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)
            "no phone-built kernel" in p || "run the kernel build" in p || "staged kernelcache" in p ||
                "kept kernel" in p || "kept set" in p || "no previous kernel set" in p ||
                "not from this runtime" in p || "not from the staged kernelcache" in p ||
                "stage a runtime with a kernel" in p || "import the kernelcache" in p || "run the kernel update" in p ||
                "run update the kernel" in p ->
                m("The phone-built kernel isn't ready", "Tap Update the kernel: it gets Apple's kernelcache from Apple and builds the kernel. Then activate it.", OneiosFix.CHECK_AGAIN, OneiosPart.OTHER)

            "permission denied" in p || "operation not permitted" in p ->
                m("Access denied", "Check OneOS root access and the installed files' permissions before trying again.", OneiosFix.CHECK_AGAIN, part)
            "read-only file system" in p -> m("Storage is read-only", "The phone couldn't write the files. Check the storage and root setup before retrying.", OneiosFix.CHECK_AGAIN, part)
            else -> {
                val title = when {
                    "ikernel" in p -> "iKernel check failed"
                    kind == OneiosKind.RUNTIME -> "Runtime setup failed"
                    kind == OneiosKind.IMAGE -> "iOS image setup failed"
                    else -> "OneiOS reported an error"
                }
                val code = OS_ERROR.find(p)?.groupValues?.get(1)?.let { "System error $it. " }.orEmpty()
                m(title, code + "Check Session logs for this step. Copy it with the error if you report the problem.", OneiosFix.SESSION_LOGS, part)
                    .copy(unrecognized = true)
            }
        }
    }

    /** A read-only CPU, file check or log request, including startup failures before the first event. */
    fun tool(view: OneiosToolFlow, startup: String? = null): OneiosMessage? {
        if (startup != null) return refused(startup)
        val end = view.end ?: return null
        if (end == OneiosToolFlow.End.OK) return null
        val raw = listOfNotNull(view.cmd, view.code, view.text).filter { it.isNotBlank() }.joinToString(": ")
        fun m(title: String, line: String, fix: OneiosFix = OneiosFix.NONE) =
            OneiosMessage(title, line, fix, OneiosPart.OTHER, detail = raw)
        return when {
            end == OneiosToolFlow.End.CANCELLED -> m("Stopped", "Run the check again when you are ready.")
            end == OneiosToolFlow.End.LOST -> m("The tool stopped responding", "Check root access for OneOS, then resume the request.")
            !view.plainTitle.isNullOrBlank() && !view.plainLine.isNullOrBlank() -> m(view.plainTitle, view.plainLine)
            view.code == "unknown" || view.code == "not-ported" ->
                m("This runtime cannot do that yet", "Get the latest OneiOS runtime and run the check again.", OneiosFix.GET_RUNTIME)
            view.code == "not-found" && view.cmd == OneiosTool.Cmd.SUMS ->
                m("Missing files", "Check which runtime and image are installed on the OneiOS page, then run the check again.")
            view.code == "not-found" && view.cmd in setOf(OneiosTool.Cmd.LOG, OneiosTool.Cmd.LOG_LIST, OneiosTool.Cmd.IOSLOG_SHOW, OneiosTool.Cmd.IOSLOG_BOOTS) ->
                m("Log unavailable", "Open Session logs and check that the session is still listed.", OneiosFix.SESSION_LOGS)
            view.code == "mismatch" -> m("File verification failed", "Check the file name below. Get a verified copy of the affected runtime or image before switching.")
            view.code == "session" -> m("An iOS session is open", "Return to One UI before running the check again.")
            else -> m("The tool could not finish", "Check the command and error below. If it happens again, copy the error into a report.")
        }
    }

    private fun serverPlain(title: String?, line: String?, code: String?, m: (String, String, Level) -> OneiosMessage): OneiosMessage? =
        if (!title.isNullOrBlank() && !line.isNullOrBlank()) {
            m(title.take(MAX_TITLE), line.take(MAX_LINE), if (code in WARN_CODES) Level.WARN else Level.BLOCK)
        } else null

    /** Shared `oneios-serve` error-code mapping used by [kernelUpdate] and [makeImage]; null falls through to step rules. */
    private fun serveError(
        code: String?,
        t: String,
        action: String,
        resumesLine: String,
        m: (String, String, Level) -> OneiosMessage,
        spaceTitle: String = "Not enough space",
        spaceLine: String = "Free up space in One UI (the report says how much), then $action.",
        changedKeep: String = "That part was not kept.",
        heatLine: String = "Let it cool down, then $action: it goes on from where it stopped.",
        batteryLine: String = "Plug it in, then $action: it goes on from where it stopped.",
        auditTitle: String = "The kernel didn't pass its checks",
        auditLine: String = "Nothing was changed. Open the report below for details.",
        mismatchTitle: String? = "Apple's files didn't check out",
        mismatchLine: String = "One isn't the file this OneiOS pins, so it was not kept. Tap Make iOS image again.",
        notFoundTitle: String? = "A file of the build is missing",
        notFoundLine: String = "Get the runtime again, then $action. The report names the file.",
        checkDecrypt: Boolean = false,
    ): OneiosMessage? {
        val actionCap = action.replaceFirstChar(Char::uppercase)
        return when {
            code == "space" -> m(spaceTitle, spaceLine, Level.BLOCK)
            code == "network" -> m("No connection to Apple", "Connect to Wi-Fi or mobile data. $resumesLine", Level.WARN)
            code == "changed" -> m("Apple's file changed while it came", "$changedKeep $actionCap to download it once more.", Level.WARN)
            code == "heat" -> m("Your phone is too warm", heatLine, Level.WARN)
            code == "battery" -> m("Charge your phone", batteryLine, Level.WARN)
            code == "session" || "session is running" in t -> m("An iOS session is still open", "Go back to One UI first, then $action.", Level.BLOCK)
            "not the pinned one" in t || "reinstall oneos" in t -> m("This copy of OneOS is damaged", "Reinstall OneOS, then open iOS 27 again.", Level.BLOCK)
            checkDecrypt && code == "not-ported" && "decrypt" in t ->
                m("This runtime can't decrypt iOS yet", "Its oneios-tool can't decrypt Apple's images (step decrypt). Try again with a newer OneiOS runtime.", Level.BLOCK)
            code == "not-ported" || code == "unknown" ->
                m("This runtime's tool is too old", "Its oneios-tool can't do this step. Get a newer OneiOS runtime, then try again.", Level.BLOCK)
            code == "usage" || code == "outside" ->
                m("OneOS and the runtime don't agree", "Update OneOS and get the newest OneiOS runtime, then try again.", Level.BLOCK)
            code == "audit" -> m(auditTitle, auditLine, Level.BLOCK)
            code == "auth" -> m("Apple's iOS image didn't check out", "Its key or a byte of it was not Apple's, so it was not used. $actionCap.", Level.BLOCK)
            mismatchTitle != null && code == "mismatch" -> m(mismatchTitle, mismatchLine, Level.BLOCK)
            notFoundTitle != null && code == "not-found" -> m(notFoundTitle, notFoundLine, Level.BLOCK)
            else -> null
        }
    }

    /** Update the kernel's stop in plain words (`fetch`, `im4p`, `prelink`, `kbinput`, `kbcache`). */
    fun kernelUpdate(
        step: String,
        end: OneiosToolFlow.End,
        code: String?,
        text: String?,
        cleaned: Boolean = false,
        plainTitle: String? = null,
        plainLine: String? = null,
    ): OneiosMessage {
        val raw = listOfNotNull(step, code, text).joinToString(": ")
        val t = text.orEmpty().lowercase()
        fun m(title: String, line: String, level: Level = Level.BLOCK) =
            OneiosMessage(title, line, OneiosFix.NONE, OneiosPart.OTHER, level, raw)
        serverPlain(plainTitle, plainLine, code, ::m)?.let { return it }
        val goesOn = "Tap Update the kernel again: the download goes on from where it stopped."
        val download = step == OneiosTool.Cmd.FETCH || step == OneiosTool.Cmd.IM4P || step == "kbcache"
        when (end) {
            OneiosToolFlow.End.CANCELLED -> return m(
                "Stopped",
                if (cleaned) "Nothing was changed, and what it downloaded is removed. Update again whenever you like."
                else "Nothing was changed. Update again whenever you like.",
                Level.WARN,
            )
            OneiosToolFlow.End.LOST -> return m("The update was interrupted", "Nothing was changed. $goesOn", Level.WARN)
            else -> Unit
        }
        serveError(
            code = code, t = t, action = "tap Update the kernel again", resumesLine = goesOn, m = ::m,
            spaceTitle = "Not enough space for the update",
            spaceLine = "Free up space in One UI (the update's report says how much), then tap Update the kernel again.",
            changedKeep = "Nothing was kept.",
            heatLine = "The update waits for it. Let it cool down, then tap Update the kernel again.",
            batteryLine = "The update needs more battery. Plug it in, then tap Update the kernel again.",
            auditTitle = "The new kernel didn't pass its checks",
            auditLine = "Nothing was changed; the kernel in use stays. Open the update's report for details.",
            mismatchTitle = if (download) "Apple's kernelcache didn't check out" else null,
            mismatchLine = "It isn't the one this OneiOS pins, so nothing was kept. Tap Update the kernel to download it again.",
            notFoundTitle = if (step == OneiosTool.Cmd.FETCH) "The runtime has no iOS profile" else null,
            notFoundLine = "Get the runtime again: its profile names Apple's files. Then update again.",
        )?.let { return it }
        return when {
            download && "pins" in t ->
                m("Apple's kernelcache didn't check out", "It isn't the one this OneiOS pins, so nothing was kept. Tap Update the kernel to download it again.")
            step == OneiosTool.Cmd.IM4P -> m("Apple's kernelcache couldn't be decoded", "Nothing was kept. Tap Update the kernel to download it again.")
            step == OneiosTool.Cmd.PRELINK -> m("The kernel couldn't be built", "Nothing was changed; the kernel in use stays. Open the update's report for details.")
            step == "kbinput" -> m("The pairing files didn't arrive", "Root didn't take a file of the update. Check again, then update again.")
            else -> m("The kernel update didn't finish", "Nothing was changed. Open the update's report for details.")
        }
    }

    /** Make iOS image's stop in plain words (`status`, `runtime`, `kbinput`, `begin`, `tool`, `make-image`, `finish`). */
    fun makeImage(
        step: String,
        end: OneiosToolFlow.End,
        code: String?,
        text: String?,
        need: Long? = null,
        free: Long? = null,
        plainTitle: String? = null,
        plainLine: String? = null,
    ): OneiosMessage {
        val raw = listOfNotNull(step, code, text).joinToString(": ")
        val t = text.orEmpty().lowercase()
        fun m(title: String, line: String, level: Level = Level.BLOCK) =
            OneiosMessage(title, line, OneiosFix.NONE, OneiosPart.IMAGE, level, raw)
        if (!(code == "space" && need != null && free != null)) {
            serverPlain(plainTitle, plainLine, code, ::m)?.let { return it }
        }
        val again = "Tap Make iOS image again: it goes on from what it downloaded."
        when {
            end == OneiosToolFlow.End.CANCELLED ->
                return m("Stopped", "Nothing was changed. What it downloaded stays for the next run; Remove the iOS files frees it.", Level.WARN)
            end == OneiosToolFlow.End.LOST -> return m("Make iOS image was interrupted", "Nothing was changed. $again", Level.WARN)
            code == "session" || "session is running" in t ->
                return m("An iOS session is still open", "Go back to One UI first, then tap Make iOS image again.")
            step == OneiosMakeImageSteps.RUNTIME && code == OneiosMakeImageSteps.NO_KERNEL ->
                return m("The runtime has no kernel yet", "Make iOS image needs a OneiOS runtime with a kernel (0.1.12 or newer). Try again when OneiOS releases one.")
            step == OneiosMakeImageSteps.RUNTIME && code == OneiosMakeImageSteps.NO_BUILD_KERNEL ->
                return m("This runtime has no kernel for this iOS", "Get the latest OneiOS runtime: this iOS needs one that carries its kernel. Until OneiOS releases one, make iOS 27.0.1 (24A446).")
            step == OneiosMakeImageSteps.RUNTIME && code == OneiosMakeImageSteps.NO_KB ->
                return m("This runtime has no pairing files for this iOS", "Get the latest OneiOS runtime: prelink pairing files ship inside the runtime package.")
            step == OneiosMakeImageSteps.RUNTIME && code == OneiosMakeImageSteps.NO_MAKE_IMAGE ->
                return m("This runtime can't make the image yet", "Its oneios-tool is older than Make iOS image. Try again when OneiOS releases a newer runtime.")
            step == OneiosMakeImageSteps.RUNTIME ->
                return m("Couldn't get the OneiOS runtime", "Check the connection to GitHub, then tap Make iOS image again.", Level.WARN)
            step == OneiosMakeImageSteps.STATUS -> return m("Root didn't answer", "Allow root for OneOS, then tap Make iOS image again.")
            "not the pinned one" in t || "reinstall oneos" in t -> return m("This copy of OneOS is damaged", "Reinstall OneOS, then open iOS 27 again.")
            step == OneiosMakeImageSteps.KBINPUT ->
                return m("The pairing files didn't arrive", "Root didn't take a file of the build. Check again, then tap Make iOS image again.")
            step == OneiosMakeImageSteps.TOOL ->
                return m("oneios-tool didn't start", "Get the runtime again (its tool comes with it), then tap Make iOS image again.")
        }
        val spaceLine = if (need != null && free != null) {
            "It needs ${Units.bytes(need)} free, this phone has ${Units.bytes(free)}. Free up space in One UI, then try again."
        } else {
            "Free up space in One UI (the report says how much), then tap Make iOS image again."
        }
        serveError(
            code = code, t = t, action = "tap Make iOS image again", resumesLine = again, m = ::m,
            spaceLine = spaceLine, checkDecrypt = true,
        )?.let { return it }
        return when {
            code == "exists" -> m("An earlier image is in the way", "Tap Make iOS image again: it clears the unfinished one first.", Level.WARN)
            code == "io" || (step == OneiosMakeImageSteps.BEGIN || step == OneiosMakeImageSteps.FINISH) && "could not" in t ->
                m("Couldn't write the image set", "Check that the phone has free space, then tap Make iOS image again.")
            step == OneiosMakeImageSteps.BEGIN || step == OneiosMakeImageSteps.FINISH ->
                m("The image set couldn't be put in place", "Root refused it. Check again, then tap Make iOS image again.")
            else -> m("The image couldn't be made", "Nothing was changed. Open the report below for details.")
        }
    }
}

/** Step names and codes of Make iOS image (mirrored from core:root's `OneiosMakeImage`). */
object OneiosMakeImageSteps {
    const val STATUS = "status"
    const val RUNTIME = "runtime"
    const val KBINPUT = "kbinput"
    const val BEGIN = "begin"
    const val TOOL = "tool"
    const val FINISH = "finish"
    const val NO_KERNEL = "no-kernel"
    const val NO_MAKE_IMAGE = "no-make-image"
    const val NO_BUILD_KERNEL = "no-build-kernel"
    const val NO_KB = "no-kb"
}

/**
 * Record of what the app checked when staging a package (size, file count, kernel metadata),
 * shown beside root's `status` only while root still reports the same version/build.
 */
data class OneiosStaged(
    val kind: OneiosKind,
    val version: String,
    val build: String?,
    val files: Int,
    val bytes: Long,
    val atMs: Long,
    val kernelPath: String? = null,
    val kernelBuildId: String? = null,
    val kernels: List<Kernel> = emptyList(),
) {
    data class Kernel(val build: String, val path: String, val buildId: String)

    fun encode(): String = (
        listOf(
            kind.word, version, build ?: "-", files.toString(), bytes.toString(), atMs.toString(),
            kernelPath ?: "-", kernelBuildId ?: "-",
        ) + if (kernels.isEmpty()) emptyList() else listOf(kernels.joinToString(",") { "${it.build}:${it.path}:${it.buildId}" })
        ).joinToString(" ")

    fun matches(version: String?, build: String? = null): Boolean =
        version == this.version && (kind == OneiosKind.RUNTIME || build == null || build == "unknown" || build == this.build)

    fun kernelFor(kernelBuild: String): Kernel? =
        kernels.firstOrNull { it.build == kernelBuild }
            ?: if (kernelBuild == OneiosImageChoice.IOS_27.build && kernels.isEmpty()) {
                kernelPath?.let { p -> kernelBuildId?.let { Kernel(kernelBuild, p, it) } }
            } else null

    companion object {
        private val WORD = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")
        private val PATH = Regex("^[A-Za-z0-9_][A-Za-z0-9._+/-]{0,199}$")
        private val BUILD = Regex("^[0-9A-Z]{3,20}$")
        private val BID = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$")

        fun of(manifest: OneiosManifest, atMs: Long): OneiosStaged = OneiosStaged(
            manifest.kind, manifest.version, manifest.build, manifest.files.size, manifest.bytes, atMs,
            manifest.kernel?.path, manifest.kernel?.buildId,
            manifest.kernels.mapNotNull { k -> k.build?.let { Kernel(it, k.path, k.buildId) } },
        )

        fun decode(text: String?): OneiosStaged? {
            val w = text?.trim()?.split(' ') ?: return null
            if (w.size != 6 && w.size != 8 && w.size != 9) return null
            val kind = OneiosKind.entries.firstOrNull { it.word == w[0] } ?: return null
            if (!WORD.matches(w[1]) || (w[2] != "-" && !WORD.matches(w[2]))) return null
            val files = w[3].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val bytes = w[4].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val at = w[5].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val kp = w.getOrNull(6)?.takeIf { it != "-" }?.takeIf { PATH.matches(it) } ?: run {
                if (w.size >= 8 && w[6] != "-") return null
                null
            }
            val kb = w.getOrNull(7)?.takeIf { it != "-" }?.takeIf { BID.matches(it) } ?: run {
                if (w.size >= 8 && w[7] != "-") return null
                null
            }
            val ks = w.getOrNull(8)?.split(',')?.map { e ->
                val p = e.split(':')
                if (p.size != 3 || !BUILD.matches(p[0]) || !PATH.matches(p[1]) || !BID.matches(p[2])) return null
                Kernel(p[0], p[1], p[2])
            }.orEmpty()
            return OneiosStaged(kind, w[1], w[2].takeIf { it != "-" }, files, bytes, at, kp, kb, ks)
        }
    }
}
