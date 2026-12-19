package com.fahadali.oneos.core.model

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/**
 * The session logs of the iOS 27 (OneiOS) system (docs/oneios.md, "Session
 * logs"): what `oneios_root.sh logs` and `logfile` print, and the reading of
 * an xnuhost log: how far the boot got, the kernel panic, the processes that
 * died, how the session ended.
 *
 * The log's format is xnuhost's (`runtime/xnuhost/src/log.c` in OneiOS, and
 * its `docs/booter.md`): `[seconds.millis] xnuhost I|E|D text` are the host's
 * lines, `[seconds.millis] guest     text` the iOS kernel's console, and
 * `xnuhost !! text 0x.. 0x..` (no time) is written from a signal handler.
 * Every marker below is a line xnuhost's sources print or one the kernel
 * printed in OneiOS's boot logs on the PC; none is a guess at a format.
 */
data class OneiosLogFile(
    val id: String,
    val bytes: Long,
    /** Seconds since 1970 of the file's last write: for a session log, when the session's last line was written. */
    val modified: Long,
    /** Its last lines (40 at most, each cut at 400 characters). */
    val tail: List<String> = emptyList(),
) {
    /** An xnuhost log (this session's or the last one's, or an earlier one), not a script's or a helper's. */
    val session: Boolean get() = id == OneiosLogs.SESSION || id.startsWith("xnuhost-")
}

enum class OneiosLogFilter(val label: String) { ERRORS("E"), SIGNAL("!!"), PANIC("panic"), GUEST("guest") }

enum class OneiosBootStage(val title: String) {
    HOST("xnuhost started"),
    KERNEL_ENTERED("kernel entered"),
    KERNEL("kernel start (Darwin banner)"),
    ROOT("root mount (BSD root)"),
    INIT("launchd loading"),
    LAUNCHD("launchd running"),
    BACKBOARDD("backboardd"),
    SPRINGBOARD("SpringBoard"),
    READY("ready: first frame (session/ready)"),
}

enum class OneiosEndKind { GUEST_OFF, GUEST_RETURN, STOP_SIGNAL, PANIC, KERNEL_FAULT, HOST_FAULT, RESTART_FAILED, SETUP, HOST_STOP, UNKNOWN }

object OneiosLogs {
    /** Use readFully on every supported Android version. Never accept a partial redaction manifest. */
    fun checkRedactionManifest(input: InputStream, size: Long) {
        check(size in 1..(128 * 1024L)) { "Missing or invalid redaction manifest." }
        val bytes = ByteArray(size.toInt())
        try {
            DataInputStream(input).readFully(bytes)
        } catch (e: EOFException) {
            throw IllegalStateException("The redaction manifest was cut short. Collect the logs again.", e)
        }
        check(input.read() == -1) { "The redaction manifest size changed. Collect the logs again." }
        check(": kept as is (" !in bytes.toString(Charsets.UTF_8)) {
            "A log could not be redacted. Update OneiOS before sharing."
        }
    }

    const val SESSION = "session"

    /** The other logs of the stage: the switch's, the return's and the watcher's, the display helper's, the watchdog feeder's. */
    val OTHERS: List<String> = listOf("switch", "return", "display", "feeder")

    /** The last Gunyah session's: the session script, crosvm, the guest's console and the hardware bridge. Its stage is not iOS's. */
    val GUNYAH: Map<String, String> = linkedMapOf(
        "gunyah-session" to "kms-session.log",
        "gunyah-crosvm" to "crosvm.log",
        "gunyah-console" to "console.log",
        "gunyah-bridge" to "hw-bridge.log",
    )

    /** Earlier session logs kept by the switch, and shown. */
    const val EARLIER = 5

    /** The most `logfile` hands over in one call (LOG_CHUNK_MAX in oneios_root.sh). */
    const val CHUNK_MAX = 1_048_576

    /** The first read of a log: its end. */
    const val FIRST_CHUNK = 262_144

    private val EARLIER_ID = Regex("^xnuhost-[0-9]{1,18}$")

    /** Kernel-update receipts (`logs/update-<epoch>.log`, `-<n>` when two share a second), written by root's `finish kernel` and `restore kernel`. */
    private val UPDATE_ID = Regex("^update-[0-9]{1,18}(-[0-9]{1,18})?$")

    fun validId(id: String): Boolean = id == SESSION || id in OTHERS || id in GUNYAH || EARLIER_ID.matches(id) || UPDATE_ID.matches(id)

    /** The file's name on the phone and in a shared zip. */
    fun fileName(id: String): String = when (id) {
        SESSION -> "xnuhost.log"
        "feeder" -> "watchdog_feeder.log"
        else -> "$id.log"
    }

    /** Where the log is, under the stage. */
    fun path(id: String): String = when (id) {
        SESSION -> "session/xnuhost.log"
        "display" -> "control/display.log"
        "feeder" -> "control/watchdog_feeder.log"
        "switch", "return" -> "$id.log"
        in GUNYAH -> "../oneos-ios/logs/${GUNYAH[id]}"
        else -> "logs/$id.log"
    }

    // --- What root prints ---------------------------------------------------------

    data class Listing(val sessionOpen: Boolean, val files: List<OneiosLogFile>) {
        val sessions: List<OneiosLogFile> get() = files.filter { it.session }
        val others: List<OneiosLogFile> get() = files.filterNot { it.session }
    }

    /** `logs`: `@@RESULT session open|none`, `@@RESULT log <id> <bytes> <mtime>` and `| <id> <line>` for the last lines. */
    fun parseList(results: List<String>, lines: List<String>): Listing {
        val tails = HashMap<String, MutableList<String>>()
        for (l in lines) {
            if (!l.startsWith("| ")) continue
            val rest = l.substring(2)
            val id = rest.substringBefore(' ')
            if (validId(id)) tails.getOrPut(id) { mutableListOf() } += rest.substringAfter(' ', "")
        }
        var open = false
        val files = mutableListOf<OneiosLogFile>()
        for (r in results) {
            val w = r.trim().split(' ')
            when (w.firstOrNull()) {
                "session" -> open = w.getOrNull(1) == "open"
                "log" -> {
                    val id = w.getOrNull(1) ?: continue
                    val bytes = w.getOrNull(2)?.toLongOrNull() ?: continue
                    val modified = w.getOrNull(3)?.toLongOrNull() ?: continue
                    if (w.size == 4 && validId(id) && files.none { it.id == id }) files += OneiosLogFile(id, bytes, modified, tails[id].orEmpty())
                }
            }
        }
        val earlier = files.filter { it.id.startsWith("xnuhost-") }.sortedByDescending { it.id.removePrefix("xnuhost-").toLong() }.take(EARLIER)
        return Listing(open, files.filter { it.id == SESSION } + earlier + (OTHERS + GUNYAH.keys).mapNotNull { id -> files.firstOrNull { it.id == id } })
    }

    /** One read of a log: the bytes [[start], [end]) of a file of [size] bytes, as whole lines. */
    data class Chunk(val id: String, val size: Long, val start: Long, val end: Long, val lines: List<String>) {
        /** Nothing of the file is before this chunk. */
        val first: Boolean get() = start == 0L
    }

    /** `logfile <id> <end> <bytes>`: `@@RESULT chunk <id> <size> <start> <end>` and the lines, each after `| `. */
    fun parseChunk(id: String, results: List<String>, lines: List<String>): Chunk? {
        val w = results.firstOrNull { it.startsWith("chunk $id ") }?.trim()?.split(' ') ?: return null
        if (w.size != 5) return null
        val size = w[2].toLongOrNull() ?: return null
        val start = w[3].toLongOrNull() ?: return null
        val end = w[4].toLongOrNull() ?: return null
        if (start < 0 || start > end || end > size || end - start > CHUNK_MAX) return null
        return Chunk(id, size, start, end, lines.filter { it.startsWith("| ") || it == "|" }.map { it.removePrefix("|").removePrefix(" ") })
    }

    // --- Lines ----------------------------------------------------------------------

    enum class Source { HOST_INFO, HOST_ERROR, HOST_DEBUG, SIGNAL, GUEST, OTHER }

    private val STAMP = Regex("""^\[ *\d+\.\d{3}] """)

    /** The line without its time. */
    fun body(line: String): String = if (line.startsWith("[")) STAMP.find(line)?.let { line.substring(it.range.last + 1) } ?: line else line

    fun source(line: String): Source {
        val b = body(line)
        return when {
            b.startsWith("guest ") -> Source.GUEST
            b.startsWith("xnuhost I ") -> Source.HOST_INFO
            b.startsWith("xnuhost E ") -> Source.HOST_ERROR
            b.startsWith("xnuhost D ") -> Source.HOST_DEBUG
            b.startsWith("xnuhost !! ") -> Source.SIGNAL
            else -> Source.OTHER
        }
    }

    /** The word panic by itself: not `-no_slto_panic`, `ml-timeout-lock-panic-scale` or `gPanicBase` of the boot arguments and the early console. */
    private val PANIC_WORD = Regex("""(?<![\w-])panic(?![\w-])""", RegexOption.IGNORE_CASE)

    fun matches(line: String, filter: OneiosLogFilter): Boolean = when (filter) {
        OneiosLogFilter.ERRORS -> source(line) == Source.HOST_ERROR
        OneiosLogFilter.SIGNAL -> source(line) == Source.SIGNAL
        OneiosLogFilter.GUEST -> source(line) == Source.GUEST
        OneiosLogFilter.PANIC -> PANIC_WORD.containsMatchIn(line)
    }

    /** A line is shown when it has [query] (any case) and, with filters chosen, matches one of them. */
    fun shown(line: String, filters: Set<OneiosLogFilter>, query: String): Boolean =
        (filters.isEmpty() || filters.any { matches(line, it) }) && (query.isEmpty() || line.contains(query, ignoreCase = true))

    // --- The summary ------------------------------------------------------------------

    /** A process the kernel's console reported dead: how often, and by which signals (Darwin's numbers) where it said. */
    data class Death(val name: String, val count: Int, val signals: Map<Int, Int>) {
        val text: String
            get() {
                val by = signals.entries.sortedByDescending { it.value }.joinToString(", ") { (s, n) -> if (n == count) signalName(s) else "${signalName(s)} ×$n" }
                return "$name ×$count" + if (by.isEmpty()) "" else " ($by)"
            }
    }

    data class End(
        val kind: OneiosEndKind,
        /** One sentence. */
        val text: String,
        /** A few words, for a list row. */
        val short: String,
        /** xnuhost's `exit N` line; null when the log has none. */
        val exitCode: Int? = null,
        /** The stop signal, or the signal of a fault in xnuhost's own code. */
        val signal: Int? = null,
    )

    data class Summary(
        /** The furthest stage any boot in this log reached; null when not even xnuhost's first line is there. */
        val stage: OneiosBootStage?,
        val stages: Set<OneiosBootStage>,
        /** The furthest stage of the last boot, when the guest restarted in place. */
        val lastBootStage: OneiosBootStage?,
        /** The first panic string of the last boot that had one. */
        val panic: String?,
        val panics: Int,
        val deaths: List<Death>,
        val end: End,
        /** In-place restarts of the guest ("starting again"). */
        val restarts: Int,
        val lines: Int,
        val errors: Int,
        val signalLines: Int,
        /** False while only the end of the log has been read: earlier stages, panics and deaths may be missing. */
        val complete: Boolean,
        val returned: ReturnNote? = null,
    )

    private val PANIC = Regex("""^panic\(cpu \d+ caller 0x[0-9a-f]+\): (.*)$""")
    private val STOPPING = Regex("""^stopping: (.*) \(reason (\d+), code (\d+)\)$""")
    private val EXIT = Regex("""^exit (\d+)$""")

    private val SIGNALS = mapOf(
        1 to "SIGHUP", 2 to "SIGINT", 3 to "SIGQUIT", 4 to "SIGILL", 5 to "SIGTRAP", 6 to "SIGABRT", 7 to "SIGEMT", 8 to "SIGFPE",
        9 to "SIGKILL", 10 to "SIGBUS", 11 to "SIGSEGV", 12 to "SIGSYS", 13 to "SIGPIPE", 14 to "SIGALRM", 15 to "SIGTERM",
    )

    /** Darwin's name of a guest signal (the numbers up to 15 that a dying process shows). */
    fun signalName(signal: Int): String = SIGNALS[signal] ?: "signal $signal"

    /**
     * Reads the structured summary returned by `oneios-tool serve log-summary` (the canonical xnuhost/Darwin
     * parser in OneiOS `crates/oneios-log/src/app_summary.rs`). Appends [returned] to `end.text` when present.
     */
    fun parseSummaryJson(raw: Map<*, *>, returned: ReturnNote? = null): Summary? {
        fun stageOf(v: Any?): OneiosBootStage? = (v as? String)?.let { name -> OneiosBootStage.entries.firstOrNull { it.name == name } }
        fun num(v: Any?): Int? = (v as? Number)?.toInt()
        val endMap = raw["end"] as? Map<*, *> ?: return null
        val kind = (endMap["kind"] as? String)?.let { k -> OneiosEndKind.entries.firstOrNull { it.name == k } } ?: OneiosEndKind.UNKNOWN
        val baseText = (endMap["text"] as? String) ?: return null
        val short = (endMap["short"] as? String) ?: return null
        val end = End(
            kind = kind,
            text = baseText + (returned?.let { ". Return: ${it.text}" } ?: ""),
            short = short,
            exitCode = num(endMap["exit_code"]),
            signal = num(endMap["signal"]),
        )
        val stages = (raw["stages"] as? List<*>)?.mapNotNull(::stageOf)?.toSet().orEmpty()
        val deaths = (raw["deaths"] as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val name = m["name"] as? String ?: return@mapNotNull null
            val count = num(m["count"]) ?: return@mapNotNull null
            val sigs = (m["signals"] as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
                val s = k?.toString()?.toIntOrNull() ?: return@mapNotNull null
                val c = num(v) ?: return@mapNotNull null
                s to c
            }?.toMap().orEmpty()
            Death(name, count, sigs)
        }.orEmpty()
        return Summary(
            stage = stageOf(raw["stage"]),
            stages = stages,
            lastBootStage = stageOf(raw["last_boot_stage"]),
            panic = raw["panic"] as? String,
            panics = num(raw["panics"]) ?: 0,
            deaths = deaths,
            end = end,
            restarts = num(raw["restarts"]) ?: 0,
            lines = num(raw["lines"]) ?: 0,
            errors = num(raw["errors"]) ?: 0,
            signalLines = num(raw["signal_lines"]) ?: 0,
            complete = (raw["complete"] as? Boolean) ?: true,
            returned = returned,
        )
    }

    /**
     * Lightweight fallback summarizer used for list-row tails ([endLine]) or when no runtime with
     * `oneios-tool serve log-summary` is staged. Full stage/death/signal parsing lives in `oneios-tool`.
     */
    fun summarize(lines: Iterable<String>, complete: Boolean = true, returned: ReturnNote? = null): Summary {
        var count = 0
        val stages = HashSet<OneiosBootStage>()
        var panic: String? = null
        var panics = 0
        var errors = 0
        var signalLines = 0
        var stoppingWhy: String? = null
        var stoppingReason = -1
        var exit: Int? = null
        var restarts = 0
        for (line in lines) {
            count++
            val b = body(line)
            when {
                b.startsWith("guest ") -> {
                    val t = b.substring(6).trimStart()
                    when {
                        t.startsWith("Darwin Kernel Version") -> stages += OneiosBootStage.KERNEL
                        t.startsWith("BSD root: ") -> stages += OneiosBootStage.ROOT
                        t.startsWith("load_init_program: attempting to load") -> stages += OneiosBootStage.INIT
                        t.startsWith("com.apple.xpc.launchd|") -> stages += OneiosBootStage.LAUNCHD
                        t.startsWith("panic(") -> PANIC.find(t)?.let { panics++; if (panic == null) panic = it.groupValues[1].trim() }
                    }
                    if (t.contains("backboardd[")) stages += OneiosBootStage.BACKBOARDD
                    if (t.contains("SpringBoard[") || t.contains("crashed: SpringBoard.")) stages += OneiosBootStage.SPRINGBOARD
                }
                b.startsWith("xnuhost I ") -> {
                    val t = b.substring(10)
                    when {
                        t.startsWith("xnuhost: session ABI ") -> stages += OneiosBootStage.HOST
                        t.startsWith("cpu0: entering the kernel at ") -> stages += OneiosBootStage.KERNEL_ENTERED
                        t.startsWith("guest ready: first frame") -> stages += OneiosBootStage.READY
                        t.startsWith("the guest asked for a restart: starting again") -> restarts++
                        t.startsWith("stopping: ") -> STOPPING.find(t)?.let { stoppingWhy = it.groupValues[1]; stoppingReason = it.groupValues[2].toIntOrNull() ?: -1 }
                        t.startsWith("exit ") -> EXIT.find(t)?.let { exit = it.groupValues[1].toIntOrNull() }
                    }
                }
                b.startsWith("xnuhost E ") -> errors++
                b.startsWith("xnuhost !! ") -> signalLines++
            }
        }
        val sig = stoppingWhy?.takeIf { it.startsWith("signal ") }?.removePrefix("signal ")?.toIntOrNull()
        val (kind, baseText, baseShort) = when {
            sig != null -> Triple(OneiosEndKind.STOP_SIGNAL, "Stopped by ${signalName(sig)}", "stopped by ${signalName(sig)}")
            stoppingWhy != null && stoppingReason == 2 && stoppingWhy!!.startsWith("the guest halted") ->
                Triple(OneiosEndKind.PANIC, "Kernel panic" + (panic?.let { ": ${it.take(200)}" } ?: " ($stoppingWhy)"), "kernel panic")
            stoppingWhy != null && stoppingReason == 3 -> Triple(OneiosEndKind.GUEST_RETURN, "The guest asked to return to One UI", "the guest asked to return")
            stoppingWhy != null && stoppingReason == 0 -> Triple(OneiosEndKind.GUEST_OFF, "The guest shut down ($stoppingWhy)", "the guest shut down")
            stoppingWhy != null -> Triple(OneiosEndKind.HOST_STOP, "xnuhost stopped: $stoppingWhy", stoppingWhy!!.take(60))
            else -> Triple(OneiosEndKind.UNKNOWN, "The log has no stopping or exit line", "no end line")
        }
        val text = buildString {
            append(baseText)
            if (exit != null) append("; xnuhost exit $exit (${exitMeaning(exit!!)})")
            returned?.let { append(". Return: ${it.text}") }
        }
        val short = if (exit != null) "exit $exit · $baseShort" else baseShort
        return Summary(
            stage = stages.maxByOrNull { it.ordinal },
            stages = stages,
            lastBootStage = null,
            panic = panic,
            panics = panics,
            deaths = emptyList(),
            end = End(kind, text, short, exit, sig),
            restarts = restarts,
            lines = count,
            errors = errors,
            signalLines = signalLines,
            complete = complete,
            returned = returned,
        )
    }

    /** OneiOS docs/booter.md, the exit code table. */
    fun exitMeaning(code: Int): String = when (code) {
        0 -> "shut down, a stop signal, or a return asked from inside"
        2 -> "bad arguments or a failed setup"
        3 -> "a restart that could not be done"
        4 -> "kernel panic or kernel fault"
        5 -> "a fault in xnuhost's own code"
        else -> "not one of xnuhost's codes"
    }

    /** The words of a list row for a session log: how it ended, from its last lines. */
    fun endLine(tail: List<String>): String {
        val s = summarize(tail, complete = false)
        return if (s.end.kind == OneiosEndKind.UNKNOWN && s.end.exitCode == null && s.end.signal == null) {
            tail.lastOrNull { it.isNotBlank() }?.let { body(it).take(120) } ?: "empty"
        } else s.end.short
    }

    /** The summary as the lines shown above a log and put first in a shared one. */
    fun summaryLines(s: Summary): List<String> = buildList {
        val stage = s.stage
        add(
            "Boot got to: " + (stage?.let { "${it.title} (${it.ordinal + 1} of ${OneiosBootStage.entries.size})" } ?: "nothing of xnuhost's in what was read") +
                (s.lastBootStage?.takeIf { it != stage }?.let { "; the last boot got to ${it.title}" } ?: ""),
        )
        val missed = OneiosBootStage.entries.filter { stage != null && it.ordinal < stage.ordinal && it !in s.stages }
        if (missed.isNotEmpty() && s.complete) add("Not seen on the way: " + missed.joinToString(", ") { it.title })
        add("Kernel panic: " + (s.panic?.take(400) ?: "none") + if (s.panics > 1) " (${s.panics} panic lines)" else "")
        add("Processes that died: " + if (s.deaths.isEmpty()) "none reported" else s.deaths.joinToString(", ") { it.text })
        add("Ended: ${s.end.text}")
        if (s.restarts > 0) add("Guest restarts in place: ${s.restarts}")
        add("${s.lines} lines, ${s.errors} xnuhost errors (E), ${s.signalLines} lines from signal context (!!)")
        if (!s.complete) add("Only the end of the log has been read: earlier stages, panics and deaths may be missing.")
    }

    // --- return.log -------------------------------------------------------------------

    /** One return in `return.log`: who started it, the watcher's or the key reader's reason, how it came out. */
    data class ReturnNote(
        /** `yyyy-MM-dd` when the watcher or a key reader wrote the line before it; the return's own lines carry no date. */
        val date: String?,
        /** Seconds into the day of the return's first line. */
        val secondOfDay: Int,
        /** watcher, app, keys-direct, manual, switch-not-armed. */
        val who: String,
        val why: String?,
        val result: String?,
    ) {
        val text: String
            get() {
                val by = when (who) {
                    "watcher" -> "the watcher" + (why?.let { ": $it" } ?: "")
                    "app" -> "Back to One UI in the app"
                    "keys-direct" -> "the volume keys, without the watcher" + (why?.let { " ($it)" } ?: "")
                    "manual" -> "oneios_return.sh run by hand"
                    "switch-not-armed" -> "the switch, which could not arm the way back"
                    else -> who
                }
                return by + (result?.let { "; $it" } ?: "")
            }

        /** The volume keys asked for it. */
        val keys: Boolean get() = who == "keys-direct" || why?.contains("keys:") == true
    }

    private val WATCHER = Regex("""^(\d{4}-\d\d-\d\d) (\d\d):(\d\d):(\d\d) watcher: (.*); returning to One UI$""")
    private val KEYS = Regex("""^(\d{4}-\d\d-\d\d) (\d\d):(\d\d):(\d\d) keys: the watcher did not start the return within 5 s of '(.*)'; starting it from the key reader$""")
    private val RETURN = Regex("""^(\d\d):(\d\d):(\d\d) === Return to One UI \(([A-Za-z0-9._-]+)\), session state '([^']*)'""")
    private val RESULT = Regex("""^\d\d:\d\d:\d\d (One UI restored in place.*|FAILSAFE: .*|GUARD: .*|Reboot return asked|The switch ended before One UI's framework was stopped.*)$""")

    private val NOTHING = Regex("""^\d\d:\d\d:\d\d (no open session \(|no session folder: |another return is already running )""")

    /** Every return `return.log` holds, oldest first (oneios_return.sh's `say` lines and the watcher's). */
    fun returns(returnLog: List<String>): List<ReturnNote> {
        val out = mutableListOf<ReturnNote>()
        var date: String? = null
        var why: String? = null
        for (l in returnLog) {
            (WATCHER.find(l) ?: KEYS.find(l))?.let { m ->
                date = m.groupValues[1]
                why = m.groupValues[5]
            }
            val r = RETURN.find(l)
            if (r != null) {
                val (h, m, s, who) = r.destructured
                out += ReturnNote(date, h.toInt() * 3600 + m.toInt() * 60 + s.toInt(), who, why, null)
                date = null
                why = null
                continue
            }
            if (out.isEmpty() || out.last().result != null) continue
            // A return that found nothing open, or another one already at work, returned from nothing.
            if (NOTHING.containsMatchIn(l)) out.removeAt(out.lastIndex)
            else RESULT.find(l)?.let { m -> out[out.lastIndex] = out.last().copy(result = m.groupValues[1].take(200)) }
        }
        return out
    }

    /**
     * The return that ended the session whose log was last written on [date]
     * (`yyyy-MM-dd`, the phone's time) at [secondOfDay]: one that started
     * within two minutes of it. For the newest log ([newest]) with no such
     * match, the last return in the file: a guest that had gone quiet writes
     * its last line long before the return.
     */
    fun returnFor(notes: List<ReturnNote>, date: String, secondOfDay: Int, newest: Boolean): ReturnNote? {
        val near = notes.lastOrNull { n ->
            val d = Math.floorMod(n.secondOfDay - secondOfDay, 86_400).let { if (it > 43_200) it - 86_400 else it }
            d in -120..120 && (n.date == null || n.date == date || secondOfDay < 120 || secondOfDay > 86_400 - 120)
        }
        return near ?: if (newest) notes.lastOrNull() else null
    }
}
