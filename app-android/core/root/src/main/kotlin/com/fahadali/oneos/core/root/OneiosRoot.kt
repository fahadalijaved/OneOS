package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosChecks
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosKb
import com.fahadali.oneos.core.model.OneiosKind
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosManifests
import com.fahadali.oneos.core.model.OneiosStaged
import com.fahadali.oneos.core.model.OneiosSystem

/**
 * The OneiOS root script (`app/src/full/assets/root/oneios_root.sh`) and its
 * launcher, built like [RootScript]'s: every root command for the iOS 27
 * (OneiOS) system is `su -c "<launcher>"`, a fixed text with only the verb's
 * arguments, the script's pinned SHA-256 and its length filled in. The
 * launcher runs `$STAGE/bin/oneios_root.sh` only when the stage, its `bin` and
 * the script are root's and the script has the pinned hash; `status`, `begin`
 * and `remove` may install it first (the app writes it to su's stdin).
 * `status` on a phone without a stage answers without making one.
 */
object OneiosRoot {
    const val ASSET = "root/oneios_root.sh"
    const val STAGE = OneiosSystem.STAGE

    /** The session scripts root stages beside the runtime and the image (switcher/assets). */
    val SESSION_SCRIPTS: List<String> = listOf("oneios_switch.sh", "oneios_return.sh")

    /**
     * OneOS's boot screen (the Android guests' own: its script, its renderer and the OneOS icon), which the
     * switch shows from the stop of One UI's framework until iOS draws. Root stages them in the stage's `bin/`.
     */
    val BOOT_SCREEN_FILES: List<String> = listOf("boot_status.sh", "OneOSBootStatus.dex", "oneos_boot_icon.png")

    /** Everything the `script` verb takes: staged with every import and before every switch. */
    val SESSION_FILES: List<String> = SESSION_SCRIPTS + BOOT_SCREEN_FILES

    enum class Stdin { NONE, SCRIPT, DATA }

    enum class Verb(val word: String, val stdin: Stdin) {
        STATUS("status", Stdin.SCRIPT),
        BEGIN("begin", Stdin.SCRIPT),
        RECEIVE("receive", Stdin.DATA),
        SCRIPT("script", Stdin.DATA),
        FINISH("finish", Stdin.NONE),
        REPAIR_IKERNEL("repair-ikernel", Stdin.NONE),
        UPDATE_IKERNEL("update-ikernel", Stdin.NONE),

        /** The iOS copy the 27.3 update replaced, deleted once 27.3 is installed and whole. */
        REMOVE_OLD_IOS("remove-old-ios", Stdin.NONE),

        /** Prepare the separate experimental macOS root (`$STAGE/ikernel-macos-root`). Never touches iOS. */
        PREPARE_MACOS("prepare-macos", Stdin.NONE),
        GUNYAH_PREPARE("gunyah-prepare", Stdin.NONE),
        /** The Gunyah guest, its data and what a failed setup left, deleted. The installed iOS image stays. */
        GUNYAH_RESET("gunyah-reset", Stdin.NONE),
        IKERNEL_STORAGE("ikernel-storage", Stdin.NONE),

        /** What iOS uses on the phone ([OneiosUsage]), or its old files deleted. */
        STORAGE("storage", Stdin.NONE),
        SWITCH("switch", Stdin.NONE),

        /** Back to One UI: runs oneios_return.sh; nothing happens without an open session. */
        RETURN("return", Stdin.NONE),
        REMOVE("remove", Stdin.SCRIPT),

        /** One hardware check ([OneiosChecks]): a tool of the staged runtime, beside One UI, with a time limit. */
        CHECK("check", Stdin.NONE),

        /** The put-back step of a check alone, when its root command had to be ended. */
        UNCHECK("uncheck", Stdin.NONE),

        /** The picture a camera check wrote, in base64. */
        CHECKFILE("checkfile", Stdin.NONE),

        /** Read only: the session logs in the stage ([OneiosLogs]), each with its size, time and last lines. */
        LOGS("logs", Stdin.NONE),

        /** Read-only stream. After @@OK switchlog, all lines are untrusted text, never RootReply. */
        SWITCHLOG("switchlog", Stdin.NONE),

        /** Read only: up to 1 MiB of one log, whole lines, ending at a byte offset (0 = the file's end). */
        LOGFILE("logfile", Stdin.NONE),

        /** One kernel-build input file into the stage ([OneiosKb]). */
        KBINPUT("kbinput", Stdin.DATA),

        /** Apple's kernelcache the phone's tool fetched from Apple and decoded (`make-kernel/kernelcache.macho`) into `kb/`, when it is the pinned one. */
        KBCACHE("kbcache", Stdin.NONE),

        /** The kernel update's work folder (`make-kernel/`) removed; the cached kernelcache in `kb/` stays. */
        KBCLEAN("kbclean", Stdin.NONE),

        /** Back to the kept kernel set after a kernel update. */
        RESTORE("restore", Stdin.NONE),

        /** One flow of OneiOS's Rust tools: the staged runtime's bin/oneios-tool serve on this command's pipe ([OneiosToolSession]). */
        TOOL("tool", Stdin.NONE),

        /** The backstop: ends every process of the staged bin/oneios-tool serve. */
        UNTOOL("untool", Stdin.NONE),

        /**
         * xnuhost's switches (docs/oneios.md, "UI (2026-11-25)"): the separate mutable $STAGE/config/xnuhost.conf
         * (outside image/ and manifest.json, overriding the image's defaults), read and changed through the staged
         * bin/oneios-tool on root's copy in $STAGE/conf; the changes are installed atomically into config/ without
         * touching image/, manifest.json, image.sha256, image.ids or kernel.prev/ ([OneiosConf]). Its one word is the
         * operation ([CONF_OPS]); stdin carries `set`'s and `unset`'s names, or the text of `write` and `check`
         * (empty for the others).
         */
        CONF("conf", Stdin.DATA),

        /**
         * The FairPlay kit onto the staged image set ([OneiosCorefp], docs/corefp.md): the installed Apple
         * Music package's APKs (`sourceDir` plus any Play Store `splitSourceDirs`, the app's own read of it),
         * or the stage's fetched folder (`$STAGE/corefp-fetch`). The staged runtime's
         * `oneios-tool image corefp-place` writes `overlay/userland/corefp/...` and a manifest into root's scratch
         * folder; root checks every file line and moves them in, rewriting image.sha256, image.ids and
         * manifest.json. Never during a session.
         */
        COREFP_PLACE("corefp-place", Stdin.NONE),

        /**
         * Read only: what the staged set and its runtime carry of the FairPlay, Apple ID shim and SAPD pieces
         * ([OneiosPatches]): the staged runtime's `oneios-tool image patches --stage STAGE`, one
         * `@@RESULT patch <id> <state> <detail>` line per item and `@@RESULT patches <applied> <missing> <unknown>`.
         * Root writes nothing. Refuses during a session.
         */
        PATCHES("patches", Stdin.NONE),

        /**
         * The staged runtime's add-on into the image set (`oneios-tool image addon-merge --stage STAGE --out DIR
         * [--replace]`): `kernel.kc.gpuaddon`, `overlay/userland/owner-trust.json` and the set's `manifest.json`,
         * checked and moved in as `corefp-place` does. `args` may carry `replace`, taking the runtime's members
         * over the sidecar's stale ones. Never during a session; a refusal leaves the set as it was.
         */
        ADDON_MERGE("addon-merge", Stdin.NONE),

        /**
         * The SAPD kit of a folder of the stage into the image set (`oneios-tool image sapd-place --stage STAGE
         * --out DIR --kit KITDIR`): the same three files as [ADDON_MERGE]. Never during a session.
         */
        SAPD_PLACE("sapd-place", Stdin.NONE),

        /**
         * The SAPD kit into a folder of the stage (`oneios-tool sapd kit-fetch --out DIR`): root checks every
         * `@@KIT file:` line against what the tool wrote. Never during a session.
         */
        SAPD_KIT("sapd-kit", Stdin.NONE),

        /**
         * Apple Music's APK/XAPK into a folder of the stage (`oneios-tool corefp fetch --out DIR`), when Apple
         * Music is not installed on this phone: root checks every `@@APKFET file:` line against what the tool
         * wrote. Never installed; [COREFP_PLACE] extracts only `libCoreFP.so` and removes the folder. Never
         * during a session.
         */
        COREFETCH("corefetch", Stdin.NONE);
    }

    /** The folder of the stage the app fetches the SAPD kit into ([SAPD_KIT]) and places from ([SAPD_PLACE]). */
    const val SAPD_KIT_DIR = "$STAGE/sapd-kit"

    /** The folder of the stage the app fetches Apple Music's APK into ([COREFETCH]) and places from ([COREFP_PLACE]). */
    const val COREFP_FETCH_DIR = "$STAGE/corefp-fetch"

    /** What the launcher's checks look at: the phone, or a fake root in the tests. */
    data class Layout(val stage: String, val sh: String, val proc: String, val uid: String, val owner: String) {
        companion object {
            val PHONE = Layout(STAGE, "/system/bin/sh", "/proc", "0", "0:0")
        }
    }

    private val TOKEN = Regex("^[A-Za-z0-9/+][A-Za-z0-9._+,/~=-]{0,310}$")
    private val DEC = Regex("^[0-9]{1,18}$")

    /** `conf`'s operations: read (load: the catalog and the file; show; check: stdin's text, nothing written) and write (including `engine`). */
    val CONF_OPS: List<String> = listOf("load", "show", "check", "set", "unset", "write", "write-force", "restore", "engine")

    /** The switch verb's optional third word: the session mode (oneios_switch.sh, "THE SESSION MODE"). */
    val SESSION_MODES: Set<String> = setOf(OneiosSystem.MODE_HOSTED, OneiosSystem.MODE_TAKEOVER)

    /** The switch verb's optional fourth word: the runtime engine (`xnu` or `ikernel`). */
    val ENGINES: Set<String> = setOf(OneiosEngine.XNU.word, OneiosEngine.IKERNEL.word, OneiosEngine.GUNYAH.word)
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val WORD = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")
    private val BID = Regex("^xnu-[A-Za-z0-9._-]{1,85}$")
    private val FORMATS = Regex("^[0-9]{1,4}(,[0-9]{1,4}){0,15}$")

    /** The pairing files of another Apple build than 24A446 (`kb-24B156`): `kbinput`'s, `kbcache`'s and `finish kernel`'s last word. */
    private val KBDIR = Regex("^kb-[0-9A-Z]{3,20}$")
    private val XNU = Regex("^kernel/(?:[A-Za-z0-9._-]{1,40}/)?xnu\\.macho$")
    private val KINDS = OneiosKind.entries.map { it.word }.toSet()

    /** Problems with these arguments for [verb]; empty = the launcher may carry them. */
    fun problems(verb: Verb, args: List<String>): List<String> {
        val p = mutableListOf<String>()
        if (verb != Verb.PREPARE_MACOS) {
            args.filterNot(TOKEN::matches).forEach { p += "argument '${it.take(40)}' is not a plain word" }
        }
        fun need(n: Int) {
            if (args.size != n) p += "${verb.word} takes $n arguments, got ${args.size}"
        }
        fun arg(i: Int, re: Regex, what: String) {
            val a = args.getOrNull(i) ?: return
            if (!re.matches(a)) p += "${verb.word}: '${a.take(40)}' is not $what"
        }
        fun kind(i: Int) {
            args.getOrNull(i)?.let { if (it !in KINDS) p += "${verb.word}: '${it.take(40)}' is not runtime or image" }
        }
        fun path(i: Int) {
            args.getOrNull(i)?.let { if (!OneiosManifests.validPath(it)) p += "${verb.word}: '${it.take(40)}' is not a plain relative path" }
        }
        when (verb) {
            Verb.STATUS -> if (args.isNotEmpty() && args != listOf(OneiosSystem.AUTOMATIC_ENGINE)) {
                p += "status takes only an optional ikernel-metal"
            }
            Verb.REMOVE, Verb.RETURN, Verb.LOGS, Verb.UNTOOL, Verb.KBCLEAN,
            Verb.REPAIR_IKERNEL, Verb.UPDATE_IKERNEL, Verb.REMOVE_OLD_IOS, Verb.GUNYAH_PREPARE, Verb.GUNYAH_RESET -> need(0)
            Verb.PREPARE_MACOS -> {
                if (args.size > 1) p += "prepare-macos takes at most 1 argument, got ${args.size}"
                args.getOrNull(0)?.let {
                    val okUrl = MACOS_IPSW_URL.matches(it) && ".." !in it
                    val okPath = MACOS_IPSW_PATH.matches(it) && ".." !in it && "//" !in it
                    if (!okUrl && !okPath) p += "prepare-macos: '${it.take(40)}' is not an HTTPS URL or local .ipsw path"
                }
            }
            Verb.STORAGE -> when (args.firstOrNull()) {
                "show" -> need(1)
                "clean" -> {
                    if (args.size < 2) p += "storage clean takes what to delete"
                    args.drop(1).forEach { id ->
                        if (OneiosUsage.PLAIN.none { it.id == id }) p += "storage clean: '${id.take(40)}' cannot be deleted here"
                    }
                }
                else -> p += "storage takes show or clean"
            }
            Verb.IKERNEL_STORAGE -> {
                need(1)
                arg(0, Regex("show|auto|[1-9][0-9]{0,9}"), "show, auto or a positive number of GiB")
            }
            Verb.SWITCHLOG -> { need(1); arg(0, DEC, "a byte offset") }
            Verb.LOGFILE -> {
                need(3)
                args.getOrNull(0)?.let { if (!OneiosLogs.validId(it)) p += "logfile: '${it.take(40)}' is not a session log" }
                arg(1, DEC, "an offset")
                args.getOrNull(2)?.let { if ((it.toLongOrNull() ?: 0) !in 1..OneiosLogs.CHUNK_MAX) p += "logfile: 1 to ${OneiosLogs.CHUNK_MAX} bytes a call" }
            }
            Verb.BEGIN -> { need(1); kind(0) }
            Verb.CONF -> {
                need(1)
                args.getOrNull(0)?.let { if (it !in CONF_OPS) p += "conf: '${it.take(40)}' is not one of ${CONF_OPS.joinToString(", ")}" }
            }
            Verb.TOOL -> {
                need(1)
                args.getOrNull(0)?.let { if (it != "work" && it != "read") p += "tool: '${it.take(40)}' is not work or read" }
            }
            Verb.RECEIVE -> {
                need(5); kind(0); path(1); arg(2, DEC, "a size"); arg(3, HEX64, "a SHA-256")
                args.getOrNull(4)?.let { if (it != "0644" && it != "0755") p += "receive: mode '$it'" }
            }
            Verb.SCRIPT -> {
                need(3)
                args.getOrNull(0)?.let { if (it !in SESSION_FILES) p += "script: '${it.take(40)}' is not a session script" }
                arg(1, DEC, "a size"); arg(2, HEX64, "a SHA-256")
            }
            Verb.FINISH -> when (args.getOrNull(0)) {
                OneiosKind.RUNTIME.word -> {
                    need(10); arg(1, DEC, "a file count"); arg(2, WORD, "a version"); arg(3, DEC, "a session ABI")
                    path(4); arg(5, FORMATS, "a list of image formats")
                    args.getOrNull(6)?.let { if (it != "0" && it != "1") p += "finish: placeholder is 0 or 1" }
                    args.getOrNull(7)?.let { if (it != "none" && !BID.matches(it)) p += "finish: kernel build id" }
                    args.getOrNull(8)?.let { if (it != "none" && !HEX64.matches(it)) p += "finish: kernel SHA-256" }
                    args.getOrNull(9)?.let { if (it != "none" && !WORD.matches(it)) p += "finish: kernel xnu" }
                    val kb = args.drop(7).take(3)
                    if (kb.size == 3 && (kb.any { it == "none" } && kb.any { it != "none" })) {
                        p += "finish: the kernel facts come together or not at all"
                    }
                }
                OneiosKind.IMAGE.word -> {
                    need(5); arg(1, DEC, "a file count"); arg(2, DEC, "a format"); arg(3, WORD, "a version"); arg(4, WORD, "a build")
                }
                "kernel" -> {
                    // Explicit pairing folder (`kb` or `kb-<BUILD>`) and runtime xnu path (`kernel/xnu.macho` or `kernel/<dir>/xnu.macho`).
                    if (args.size != 3 && args.size != 5) p += "finish kernel takes 3 or 5 arguments, got ${args.size}"
                    arg(1, HEX64, "a kernel SHA-256"); arg(2, BID, "a build id")
                    args.getOrNull(3)?.let { if (it != "kb" && !KBDIR.matches(it)) p += "finish: '${it.take(40)}' is not kb or kb-<BUILD>" }
                    args.getOrNull(4)?.let { if (!OneiosManifests.validPath(it) || !XNU.matches(it)) p += "finish: '${it.take(40)}' is not a kernel/xnu.macho or kernel/<dir>/xnu.macho path" }
                }
                else -> p += "finish: runtime, image or kernel"
            }
            Verb.KBINPUT -> {
                if (args.size != 3 && args.size != 4) p += "kbinput takes 3 or 4 arguments, got ${args.size}"
                args.getOrNull(0)?.let { if (it != "kernelcache.macho") p += "kbinput: '${it.take(40)}' is not kernelcache.macho" }
                arg(1, DEC, "a size"); arg(2, HEX64, "a SHA-256"); arg(3, KBDIR, "kb-<BUILD>")
            }
            Verb.KBCACHE -> {
                if (args.size != 2 && args.size != 3) p += "kbcache takes 2 or 3 arguments, got ${args.size}"
                arg(0, DEC, "a size"); arg(1, HEX64, "a SHA-256"); arg(2, KBDIR, "kb-<BUILD>")
            }
            Verb.RESTORE -> {
                need(1)
                args.getOrNull(0)?.let { if (it != "kernel") p += "restore: '${it.take(40)}' is not restorable" }
            }
            Verb.CHECK, Verb.UNCHECK -> {
                need(1)
                args.getOrNull(0)?.let { if (OneiosChecks.byId(it) == null) p += "${verb.word}: '${it.take(40)}' is not a hardware check" }
            }
            Verb.CHECKFILE -> {
                need(1)
                args.getOrNull(0)?.let { if (OneiosChecks.byId(it)?.picture != true) p += "checkfile: '${it.take(40)}' has no picture" }
            }
            Verb.SWITCH -> {
                // Optional third word: session mode (hosted|takeover); optional fourth word: runtime engine (xnu|ikernel).
                if (args.size !in 2..4) p += "${verb.word} takes 2 to 4 arguments, got ${args.size}"
                arg(0, DEC, "a versionCode")
                args.getOrNull(1)?.let { if (it != "0" && it != "1") p += "switch: the tick is 0 or 1" }
                args.getOrNull(2)?.let { if (it !in SESSION_MODES) p += "switch: the session mode is hosted or takeover" }
                args.getOrNull(3)?.let {
                    if (it == OneiosSystem.AUTOMATIC_ENGINE) {
                        if (args[2] != OneiosSystem.MODE_TAKEOVER) p += "switch: an automatic profile needs takeover"
                    } else if (it !in ENGINES) p += "switch: the engine is xnu, ikernel or gunyah"
                }
            }
            Verb.COREFP_PLACE -> {
                // Either the fetched folder of the stage ($STAGE/corefp-fetch) as a single argument, or 1..64
                // installed package APK paths (/data/app/~~.../com.apple.android.music-.../base.apk plus any
                // Play Store split APKs): plain absolute paths without `..`; root checks stage or package ownership.
                if (args.isEmpty() || args.size > 64) {
                    p += "corefp-place takes 1 stage folder or 1..64 APK paths, got ${args.size}"
                } else if (args.size == 1 && STAGE_DIR.matches(args[0]) && ".." !in args[0]) {
                    // Single stage folder (or plain APK path without `~`/`=`).
                } else {
                    args.forEach {
                        if (!APK.matches(it) || ".." in it) {
                            p += "corefp-place: '${it.take(40)}' is not an APK or stage folder path"
                        }
                    }
                }
            }
            Verb.PATCHES -> need(0)
            Verb.ADDON_MERGE -> {
                if (args.size != 0 && args != listOf("replace")) p += "addon-merge takes no arguments or replace, got ${args.size}"
            }
            Verb.SAPD_KIT -> {
                // A folder of the stage (the app's /data/local/tmp/oneios/sapd-kit), optionally followed by `replace`
                // to atomically refresh an existing kit when a newer runtime requires added members (oneios-anisetted).
                if (args.size != 1 && !(args.size == 2 && args[1] == "replace")) {
                    p += "sapd-kit takes 1 argument or <dir> replace, got ${args.size}"
                }
                args.getOrNull(0)?.let {
                    if (!STAGE_DIR.matches(it) || ".." in it) p += "${verb.word}: '${it.take(40)}' is not a plain folder path"
                }
            }
            Verb.SAPD_PLACE, Verb.COREFETCH -> {
                // A folder of the stage (the app's /data/local/tmp/oneios/sapd-kit or corefp-fetch): a plain
                // absolute path, never a `..`; root checks that it is inside the stage.
                need(1)
                args.getOrNull(0)?.let {
                    if (!STAGE_DIR.matches(it) || ".." in it) p += "${verb.word}: '${it.take(40)}' is not a plain folder path"
                }
            }
        }
        return p
    }

    /** The launcher text for `su -c`; [scriptSha256] and [scriptBytes] are the pinned values (BuildConfig). */
    fun launcher(verb: Verb, args: List<String>, scriptSha256: String, scriptBytes: Long, layout: Layout = Layout.PHONE): String {
        val p = problems(verb, args)
        require(p.isEmpty()) { p.joinToString("; ") }
        require(HEX64.matches(scriptSha256)) { "bad script hash" }
        require(scriptBytes in 1..1_048_576) { "bad script size" }
        for (v in listOf(layout.stage, layout.sh, layout.proc)) require(PATH.matches(v)) { "bad path $v" }
        require(Regex("^[0-9]{1,10}$").matches(layout.uid) && Regex("^[0-9]{1,10}:[0-9]{1,10}$").matches(layout.owner)) { "bad owner" }
        return TEMPLATE
            .replace("@ARGS@", (listOf(verb.word) + args).joinToString(" "))
            .replace("@STAGE@", layout.stage)
            .replace("@SH@", layout.sh)
            .replace("@PROC@", layout.proc)
            .replace("@UID@", layout.uid)
            .replace("@OWNER@", layout.owner)
            .replace("@SHA@", scriptSha256)
            .replace("@LEN@", scriptBytes.toString())
    }

    private val PATH = Regex("^/[A-Za-z0-9._/-]+$")

    /** An installed Apple Music package APK: a plain absolute path ending `.apk` (Android 11+ /data/app/~~...=... paths use `~` and `=`). */
    private val APK = Regex("^/[A-Za-z0-9._/~=-]{1,300}\\.apk$")

    /** A folder of the stage: a plain absolute path without `..` (root checks that it is inside the stage). */
    private val STAGE_DIR = Regex("^/[A-Za-z0-9._/-]{1,200}$")

    /** Local macOS IPSW path on the phone: plain absolute path ending `.ipsw`, no shell metacharacters. */
    private val MACOS_IPSW_PATH = Regex("^/[A-Za-z0-9._/-]{1,300}\\.ipsw$")

    /** HTTPS macOS IPSW URL: plain HTTPS URL without query/fragments or shell metacharacters. */
    private val MACOS_IPSW_URL = Regex("^https://[A-Za-z0-9.-]{1,128}/[A-Za-z0-9._/%+-]{1,300}$")

    const val TEMPLATE = $$"""umask 077
set -- @ARGS@
S=@STAGE@
F=$S/bin/oneios_root.sh
W=@SHA@
mine() {
    [ -L "$1" ] && return 1
    [ -e "$1" ] || return 1
    case "$(stat -c '%u %A' "$1" 2>/dev/null)" in
        "@UID@ "?????w*|"@UID@ "????????w*) return 1 ;;
        "@UID@ "*) return 0 ;;
    esac
    return 1
}
if mine "$S" && mine "$S/bin" && mine "$F" && [ "$(sha256sum "$F" 2>/dev/null | cut -d' ' -f1)" = "$W" ]; then
    exec @SH@ "$F" "$@"
fi
case "$1" in
    status)
        if [ ! -e "$S" ] && [ ! -L "$S" ]; then
            echo "@@RESULT stage none"
            echo "@@OK status"
            exit 0
        fi
        ;;
    begin) ;;
    remove)
        if [ ! -e "$S" ] && [ ! -L "$S" ]; then
            echo "@@OK remove nothing"
            exit 0
        fi
        ;;
    *)
        echo "@@REFUSED OneiOS's root script is not in the stage, or it changed: set up again"
        exit 2
        ;;
esac
for m in @PROC@/1/mountinfo @PROC@/self/mountinfo; do
    awk '$5 == "/" { f = 1 } END { exit !f }' "$m" 2>/dev/null || { echo "@@REFUSED could not read $m"; exit 2; }
done
if awk -v s="$S" '$5 == s || index($5, s "/") == 1 { f = 1 } END { exit !f }' @PROC@/1/mountinfo @PROC@/self/mountinfo; then
    echo "@@REFUSED something is mounted in the stage - restart the phone first"
    exit 2
fi
if [ -L "$S" ] || { [ -e "$S" ] && [ ! -d "$S" ]; }; then
    echo "@@REFUSED $S is not a folder"
    exit 2
fi
[ -d "$S" ] || mkdir "$S" || { echo "@@FAILED could not make the stage"; exit 4; }
chown @OWNER@ "$S" && chmod 0700 "$S" || { echo "@@FAILED could not make the stage root's"; exit 4; }
if [ -e "$S/bin" ] || [ -L "$S/bin" ]; then
    if [ -L "$S/bin" ] || [ ! -d "$S/bin" ] || ! mine "$S/bin"; then
        mv "$S/bin" "$S/bin.old-$(date +%s)-$$" || { echo "@@FAILED could not move the old bin aside"; exit 4; }
    fi
fi
[ -d "$S/bin" ] || mkdir "$S/bin" || { echo "@@FAILED could not make the stage's bin"; exit 4; }
chown @OWNER@ "$S/bin" && chmod 0700 "$S/bin" || { echo "@@FAILED could not make bin root's"; exit 4; }
rm -f "$F.new"
head -c @LEN@ > "$F.new" || { rm -f "$F.new"; echo "@@FAILED could not write the root script"; exit 4; }
if [ "$(sha256sum "$F.new" 2>/dev/null | cut -d' ' -f1)" != "$W" ]; then
    rm -f "$F.new"
    echo "@@REFUSED the root script did not arrive intact"
    exit 2
fi
chown @OWNER@ "$F.new" && chmod 0700 "$F.new" && mv -f "$F.new" "$F" || { echo "@@FAILED could not install the root script"; exit 4; }
exec @SH@ "$F" "$@"
"""
}

/**
 * What `status` printed (`@@RESULT` lines of oneios_root.sh): what is staged,
 * whether a session is open, how the last one returned, and whether a switch
 * would start now ([ready]) or the one line why not ([notReady]).
 */
data class OneiosStatus(
    val staged: Boolean = false,
    val runtime: Runtime? = null,
    val image: Image? = null,
    /** The staged runtime's own kernel (`runtime.json`'s `kernel`); null = none recorded. */
    val runtimeKernel: Kernel? = null,
    /** The staged image set's kernel.kc; null = none recorded. */
    val imageKernel: Kernel? = null,
    val sessionOpen: Boolean = false,
    val sessionState: String? = null,
    /** The staged kernel-build inputs of 24A446 (`kb/`). */
    val kb: Kb = Kb(null, 0),
    /** The staged kernel-build inputs of other Apple builds (`kb-<BUILD>/`, root's `kbset` lines), by build. */
    val kbs: Map<String, Kb> = emptyMap(),
    /** The prelink pairing tables bundled in the staged runtime (`runtime/lib/kb/<BUILD>/`, root's `rtkb` lines), by build. */
    val runtimeKbs: Map<String, OneiosKb> = emptyMap(),
    /** Additional kernels bundled on disk in the staged runtime (`runtime/kernel/<BUILD>/xnu.macho`, root's `rtkernel` lines), by build. */
    val runtimeKernels: Map<String, OneiosStaged.Kernel> = emptyMap(),
    /** Effective configured runtime engine (`xnu` or `ikernel`, root's `engine` line). */
    val engine: OneiosEngine = OneiosEngine.XNU,
    /** Whether the staged runtime lists and contains executable `bin/ikernel`. */
    val ikernelAvailable: Boolean = false,
    /** Whether the staged runtime lists and contains executable `bin/ikernel-gpuhost`. */
    val ikernelGpuHostAvailable: Boolean = false,
    /** Whether `$STAGE/ikernel-macos-root` exists, is root-owned, and contains a macOS SystemVersion.plist. */
    val macosRootReady: Boolean = false,
    /** Active guest OS from staged `config/xnuhost.conf` (`"ios"` default, or `"macos"` experimental). */
    val guestOs: String = GUEST_OS_IOS,
    /** "inplace", "failsafe" or "reboot": how the last session came back; null = none yet. */
    val lastReturn: String? = null,
    val lastReturnDetail: String? = null,
    val ready: Boolean = false,
    val notReady: String? = null,
    /**
     * Root has printed what is staged but its preflight (the `ready` line, the last) still runs: the screens show
     * the stage and "checking" for the last check ([partial]). Never set by [parse].
     */
    val checking: Boolean = false,
    /**
     * Native root identity, separate from the hosted image. "runtime" needs a newer verifier; "unprepared": no native
     * iOS yet, and the update makes it from the staged 24B156 image first.
     */
    val nativeBuild: String? = null,
    val nativeCompanionMissing: Boolean = false,
    /** The iOS copy the 27.3 update replaced is still on the phone. */
    val nativeOldCopy: Boolean = false,
    /** Root confirmed the Gunyah device, runtime and guest files. Older status output leaves this false. */
    val gunyahReady: Boolean = false,
    /** The phone has /dev/gunyah. Null: the staged root script is older and did not say. */
    val gunyahDevice: Boolean? = null,
    /** Why the phone probe keeps Gunyah off: `firmware`, `reset` or `refused`. Null: it may try, or no probe answered. */
    val gunyahBlocked: String? = null,
    /** The phone and staged runtime have the components for on-device Gunyah guest preparation. */
    val gunyahPrepareAvailable: Boolean = false,
    /** There is a Gunyah guest, or something a failed setup left, for [OneiosRoot.Verb.GUNYAH_RESET] to delete. */
    val gunyahFiles: Boolean = false,
    /** The staged runtime's `host-info:` summary (from preflight or `xnuhost --host-info`), when available. */
    val hostInfo: String? = null,
) {
    /** True only when a runtime and image are staged and at least one session has booted and returned. */
    val canSubmitDeviceTest: Boolean
        get() = staged && runtime != null && image != null && lastReturn != null
    /**
     * One UI is already back and `oneios_return.sh` is only finishing Gate C's post-unlock stability check
     * (`control/state` is `returning`): not a live iOS session, so the UI waits/rechecks instead of showing
     * "An iOS session is open" / "Back to One UI".
     */
    val sessionReturning: Boolean get() = sessionOpen && sessionState == "returning"

    /** The engine change and switch verify both executables against the staged hashes. */
    val ikernelReady: Boolean get() = ikernelAvailable && ikernelGpuHostAvailable

    /** True when iKernel is selected and configured to boot the experimental macOS guest OS. */
    val macosGuestActive: Boolean get() = engine == OneiosEngine.IKERNEL && guestOs == GUEST_OS_MACOS
    val canUpdateNative: Boolean
        get() = engine == OneiosEngine.IKERNEL && ikernelReady && runtime != null &&
            image?.build in setOf("24B156", "24C69") &&
            !sessionOpen && !checking && nativeBuild in setOf("24B156", "unprepared", "runtime")
    val needsNativeRuntime: Boolean get() = nativeBuild == "runtime" || (nativeBuild in setOf("24B156", "unprepared") && nativeCompanionMissing)
    val nativeUpdated: Boolean get() = engine == OneiosEngine.IKERNEL && nativeBuild == "24C69"

    /** Installed native iKernel iOS version, regardless of the currently selected engine; null if none. */
    val nativeVersion: String?
        get() = when (nativeBuild) {
            "24C69" -> "27.3"
            "24B156" -> "27.2.1"
            else -> null
        }

    /** True when iKernel already runs iOS 27.3 (24C69) while the staged Hosted XNU image is still an older build. */
    val hostedOlderThanNative: Boolean
        get() = image != null && nativeBuild == "24C69" && image.build != "24C69"

    /** True when the staged Hosted XNU image is already iOS 27.3 (24C69) while iKernel still holds 24B156. */
    val nativeOlderThanHosted: Boolean
        get() = image?.build == "24C69" && nativeBuild == "24B156"

    val bootVersion: String?
        get() = if (engine == OneiosEngine.IKERNEL && nativeVersion != null) nativeVersion else image?.version

    data class Runtime(val version: String, val sessionAbi: String, val xnuhost: String, val imageFormats: String, val placeholder: Boolean = false)

    data class Image(val format: String, val version: String, val build: String, val bytes: Long?)

    /** A staged kernel: its build id, and for an image's kernel.kc its SHA-256 and whether a fallback set is kept. */
    data class Kernel(val buildId: String, val xnu: String = "", val kcSha256: String = "", val hasFallback: Boolean = false)

    /** The kernel-build inputs: Apple's kernelcache SHA-256 (or null) and how many of the 13 inputs are staged. */
    data class Kb(val kernelcacheSha256: String?, val inputs: Int)

    /**
     * The inputs of a set of [kernelBuild]'s kexts ([com.fahadali.oneos.core.model.OneiosImageChoice.kernelBuildOf]):
     * [kb] for 24A446 (and the A56's 20F66), [kbs]' entry for another build (none staged: no kernelcache, 0 inputs).
     */
    fun kbOf(kernelBuild: String): Kb =
        if (kernelBuild == com.fahadali.oneos.core.model.OneiosImageChoice.IOS_27.build) kb else kbs[kernelBuild] ?: Kb(null, 0)

    companion object {
        const val GUEST_OS_IOS = "ios"
        const val GUEST_OS_MACOS = "macos"
        const val MACOS_ROOT_PATH = "${OneiosRoot.STAGE}/ikernel-macos-root"
        const val MACOS_SCRATCH_PATH = "${OneiosRoot.STAGE}/ikernel-macos-scratch"

        fun parse(results: List<String>): OneiosStatus {
            val native = results.singleOrNull { it.startsWith("native ") }?.removePrefix("native ")
            var s = OneiosStatus(
                nativeBuild = native?.takeIf { it in setOf("24B156", "24C69", "unprepared", "runtime") },
                nativeCompanionMissing = "native-companion missing" in results,
                nativeOldCopy = "native-old 1" in results,
            )
            for (line in results) {
                val w = line.trim().split(' ')
                val rest = { n: Int -> w.drop(n).joinToString(" ").takeIf { it.isNotBlank() } }
                when (w.firstOrNull()) {
                    "stage" -> s = s.copy(staged = w.getOrNull(1) == "present")
                    "runtime" -> if (w.size >= 5) s = s.copy(runtime = Runtime(w[1], w[2], w[3], w[4], w.getOrNull(5) == "1"))
                    "image" -> if (w.size >= 4 && w[1] != "none") s = s.copy(image = Image(w[1], w[2], w[3], w.getOrNull(4)?.toLongOrNull()))
                    "kernel" -> when (w.getOrNull(1)) {
                        "runtime" -> if (w.size >= 3 && w[2] != "none") s = s.copy(runtimeKernel = Kernel(w[2], w.getOrNull(3).orEmpty()))
                        "image" -> if (w.size >= 4 && w[2] != "none") s = s.copy(
                            imageKernel = Kernel(w[2], kcSha256 = w.getOrNull(3).orEmpty(), hasFallback = w.getOrNull(4) == "1"),
                        )
                    }
                    "kb" -> if (w.size >= 3) s = s.copy(
                        kb = Kb(w[1].takeIf { it != "none" }, w[2].toIntOrNull()?.coerceIn(0, 13) ?: 0),
                    )
                    "kbset" -> if (w.size >= 4 && Regex("^[0-9A-Z]{3,20}$").matches(w[1])) s = s.copy(
                        kbs = s.kbs + (w[1] to Kb(w[2].takeIf { it != "none" }, w[3].toIntOrNull()?.coerceIn(0, 999) ?: 0)),
                    )
                    "rtkb" -> if (w.size >= 3 && Regex("^[0-9A-Z]{3,20}$").matches(w[1]) && Regex("^[0-9a-f]{64}$").matches(w[2])) {
                        s = s.copy(runtimeKbs = s.runtimeKbs + (w[1] to OneiosKb(w[1], "iPhone18,2", w[2], "lib/kb/${w[1]}")))
                    }
                    "rtkernel" -> if (w.size >= 4 && Regex("^[0-9A-Z]{3,20}$").matches(w[1]) && w[2] == "kernel/${w[1]}/xnu.macho" && w[3].isNotBlank()) {
                        s = s.copy(runtimeKernels = s.runtimeKernels + (w[1] to OneiosStaged.Kernel(w[1], w[2], w[3])))
                    }
                    "gunyah" -> s = s.copy(gunyahReady = w.getOrNull(1) == "1")
                    "gunyah-device" -> s = s.copy(gunyahDevice = w.getOrNull(1) == "1")
                    "gunyah-blocked" -> s = s.copy(gunyahBlocked = w.getOrNull(1)?.takeIf { it in setOf("firmware", "reset", "refused") })
                    "gunyah-prepare" -> s = s.copy(gunyahPrepareAvailable = w.getOrNull(1) == "1")
                    "gunyah-files" -> s = s.copy(gunyahFiles = w.getOrNull(1) == "1")
                    "engine" -> if (w.size >= 3) s = s.copy(
                        engine = OneiosEngine.of(w[1]),
                        ikernelAvailable = w[2] == "1",
                        ikernelGpuHostAvailable = w.getOrNull(3) == "1",
                    )
                    "macos-root" -> s = s.copy(macosRootReady = w.getOrNull(1) == "ready")
                    "guest-os" -> w.getOrNull(1)?.takeIf { it == GUEST_OS_IOS || it == GUEST_OS_MACOS }?.let {
                        s = s.copy(guestOs = it)
                    }
                    "session" -> s = s.copy(sessionOpen = w.getOrNull(1) == "open", sessionState = w.getOrNull(2))
                    "outcome" -> if (w.getOrNull(1) in setOf("inplace", "failsafe", "reboot")) {
                        s = s.copy(lastReturn = w[1], lastReturnDetail = rest(3))
                    }
                    "host-info" -> s = s.copy(hostInfo = rest(1))
                    "ready" -> s = s.copy(ready = w.getOrNull(1) == "1", notReady = if (w.getOrNull(1) == "1") null else rest(2))
                }
            }
            return s
        }

        /**
         * What `status` has printed so far, once it has said everything but the preflight's `ready` line (its last,
         * after `outcome`): the stage as it is, [checking] set. Null before that, and for a stage that is not there
         * (`stage none`: the whole answer, no preflight follows).
         */
        fun partial(results: List<String>): OneiosStatus? {
            if (results.none { it.startsWith("outcome") } || results.any { it.startsWith("ready") }) return null
            return parse(results).takeIf { it.staged }?.copy(checking = true)
        }
    }
}
