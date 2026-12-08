package com.fahadali.oneos.core.model

/**
 * The hardware checks of the iOS 27 (OneiOS) system (docs/oneios.md, "Hardware
 * checks"): OneiOS's own phone tools, which come in its runtime package
 * (`bin/bridgectl`, `gpuctl`, `displayctl`, `brightctl`, `camctl`), each run
 * as root beside a running One UI by `oneios_root.sh check <id>`. No check
 * starts a session or stops anything of One UI's.
 *
 * This file is the list (what the root script runs for each id is written
 * there; the two are compared by a test) and the reading of each tool's
 * output: pass, fail or skipped, and the one line the row shows. What each
 * tool prints is in its README in OneiOS (`runtime/bridges`, `runtime/display`,
 * `runtime/bridges/brightness`, `runtime/bridges/camera`, `docs/gpu.md`).
 */
enum class OneiosCheckOutcome(val word: String) { PASS("pass"), FAIL("fail"), SKIPPED("skipped") }

data class OneiosCheck(
    val id: String,
    val title: String,
    /** The file under the runtime's `bin/`. */
    val tool: String,
    /** Its arguments, as the root script passes them (`@BIN@` and `@OUT@` are the stage's folders). */
    val args: String,
    /** Seconds until root ends a tool that has not finished. */
    val limitSeconds: Int,
    /** What the owner sees, hears or has to do: said before the check runs. Null: nothing to notice. */
    val notice: String? = null,
    /** Not part of Run all. */
    val experimental: Boolean = false,
    /** The check writes a picture root can hand back (`checkfile <id>`). */
    val picture: Boolean = false,
) {
    val command: String get() = "$tool $args".trim()
}

data class OneiosCheckResult(val outcome: OneiosCheckOutcome, val line: String, val hint: String? = null)

object OneiosChecks {
    const val BLUETOOTH = "bt"
    const val LEVELS = "levels"

    val ALL: List<OneiosCheck> = listOf(
        OneiosCheck("cpu", "CPU layout", "bridgectl", "cpu", 15),
        OneiosCheck("gpu", "GPU", "gpuctl", "", 120),
        OneiosCheck(
            "display", "Display layer", "displayctl", "test", 30,
            "Colour bars with a moving white square cover the whole screen for 5 seconds, then One UI is back.",
        ),
        OneiosCheck("haptic", "Haptics", "bridgectl", "haptic 200 1000", 10, "The phone buzzes once."),
        OneiosCheck("haptic-pattern", "Haptics pattern", "bridgectl", "haptic-pattern", 15, "The phone buzzes: three taps, then a ramp."),
        OneiosCheck("audio", "Audio", "bridgectl", "audio @BIN@/oneios-audio", 20, "A 440 Hz tone plays for 2 seconds at the media volume."),
        OneiosCheck(
            BLUETOOTH, "Bluetooth", "bridgectl", "bt", 45,
            "Bluetooth has to be off in One UI: the check takes the controller, and One UI's Bluetooth would lose it.",
        ),
        OneiosCheck("brightness", "Brightness", "brightctl", "info", 10),
        OneiosCheck(
            LEVELS, "Brightness steps", "brightctl", "levels", 30,
            "Adaptive brightness has to be off in One UI. The screen steps from very dim to full and back for 12 seconds, then returns to where it was.",
        ),
        OneiosCheck("als", "Light sensor", "brightctl", "als 10", 25, "It reads the sensor on the back for 10 seconds: cover the back, then point it at a light."),
        OneiosCheck("camera-list", "Cameras", "camctl", "--backend ndk list", 30),
        OneiosCheck(
            "camera", "Camera", "camctl", "--backend ndk --camera wide --frames 90 --out @OUT@/camera.png capture", 45,
            "The wide camera is used for a few seconds and one picture is kept on this phone. Close One UI's Camera app first.",
            picture = true,
        ),
        OneiosCheck("camera-hal-list", "Cameras by the HAL (experimental)", "camctl", "--backend hal list", 30, experimental = true),
        OneiosCheck(
            "camera-hal", "Camera by the HAL (experimental)", "camctl",
            "-v --backend hal --camera wide --frames 90 --out @OUT@/camera-hal.png capture", 45,
            "The wide camera is opened through Samsung's camera HAL directly, which has never been tried on this phone, and one picture is kept. " +
                "Close One UI's Camera app first.",
            experimental = true, picture = true,
        ),
    )

    fun byId(id: String): OneiosCheck? = ALL.firstOrNull { it.id == id }

    /** The checks of Run all, in order. */
    val RUN_ALL: List<OneiosCheck> = ALL.filterNot { it.experimental }

    /**
     * What `oneios_root.sh check <id>` reported: the tool was not in the
     * runtime ([missing]), it was ended at the limit ([timeoutSeconds]), or it
     * ended by itself with [exit]; [output] is everything it printed, and
     * [verdict] is the verdict computed by `oneios-tool checks classify` when
     * the staged runtime provides it.
     */
    data class Run(
        val missing: String? = null,
        val exit: Int? = null,
        val timeoutSeconds: Int? = null,
        val output: List<String> = emptyList(),
        val verdict: OneiosCheckResult? = null,
    )

    /**
     * Reads root's answer for one check: [results] are its `@@RESULT` lines
     * (`check <id> missing <tool>`, `check <id> exit <n>`, `check <id> timeout <s>`,
     * and optional `verdict <id> <pass|fail|skipped> <line>` / `hint <id> <hint>`),
     * [lines] every other line; the tool's own output is the lines that begin with "| ".
     * Null when root gave no result for [id].
     */
    fun parseRun(id: String, results: List<String>, lines: List<String>): Run? {
        val output = lines.filter { it.startsWith("| ") || it == "|" }.map { it.removePrefix("|").removePrefix(" ").trimEnd('\r') }
        var verdictOutcome: OneiosCheckOutcome? = null
        var verdictLine: String? = null
        var verdictHint: String? = null
        for (r in results) {
            val t = r.trim()
            if (t.startsWith("verdict $id ")) {
                val rest = t.removePrefix("verdict $id ")
                val word = rest.substringBefore(' ')
                val line = rest.substringAfter(' ', "").trim()
                val outcome = OneiosCheckOutcome.entries.firstOrNull { it.word == word }
                if (outcome != null && line.isNotEmpty()) {
                    verdictOutcome = outcome
                    verdictLine = line.take(300)
                }
            } else if (t.startsWith("hint $id ")) {
                verdictHint = t.removePrefix("hint $id ").trim().takeIf { it.isNotEmpty() }?.take(300)
            }
        }
        val verdict = if (verdictOutcome != null && verdictLine != null) OneiosCheckResult(verdictOutcome, verdictLine, verdictHint) else null
        for (r in results) {
            val w = r.trim().split(' ')
            if (w.size < 4 || w[0] != "check" || w[1] != id) continue
            when (w[2]) {
                "missing" -> return Run(missing = w[3], output = output, verdict = verdict)
                "exit" -> w[3].toIntOrNull()?.let { return Run(exit = it, output = output, verdict = verdict) }
                "timeout" -> w[3].toIntOrNull()?.let { return Run(timeoutSeconds = it, output = output, verdict = verdict) }
            }
        }
        return null
    }

    /**
     * Pass, fail or skipped for [check], and the line its row shows. Prefers the verdict produced by the staged
     * runtime's `oneios-tool checks classify` ([Run.verdict]); falls back to generic exit-code handling when an
     * older runtime without `checks classify` ran the check.
     */
    fun classify(check: OneiosCheck, run: Run): OneiosCheckResult {
        run.verdict?.let { return it }
        val out = run.output.map { it.trimEnd() }.filter { it.isNotBlank() }
        val last = out.lastOrNull().orEmpty()
        fun pass(line: String) = OneiosCheckResult(OneiosCheckOutcome.PASS, line.take(300))
        fun fail(line: String, hint: String? = null) = OneiosCheckResult(OneiosCheckOutcome.FAIL, line.take(300), hint)

        run.missing?.let { return OneiosCheckResult(OneiosCheckOutcome.SKIPPED, "Not in this runtime: bin/$it") }
        run.timeoutSeconds?.let { s ->
            return fail("Ended after $s s: the tool did not finish" + if (last.isEmpty()) "" else " (last line: $last)", "What it changed was put back.")
        }
        val exit = run.exit ?: return fail("No result from root")
        if (exit == 2 && check.tool != "displayctl") return fail(last.ifEmpty { "exit 2" }, "This runtime's ${check.tool} does not take this command: stage a newer runtime.")
        if (exit > 128) return fail("${check.tool} was ended by signal ${exit - 128}" + if (last.isEmpty()) "" else " (last line: $last)")
        if (exit == 0) return pass(last.ifEmpty { "ok" })
        val prev = out.dropLast(1).lastOrNull()?.trim()
        val line = if (last == "failed" && prev != null) "failed: $prev" else last.ifEmpty { "exit $exit" }
        val hint = if (check.id == BLUETOOTH) "Is Bluetooth off in One UI's settings? The check cannot take a controller One UI holds." else null
        return fail(line, hint)
    }

    fun skipped(why: String) = OneiosCheckResult(OneiosCheckOutcome.SKIPPED, why)

    /** One check's log as text: its title, the verdict, the command and everything the tool printed. */
    fun log(check: OneiosCheck, result: OneiosCheckResult?, output: List<String>, maxChars: Int = 40_000): String = buildString {
        append("== ").append(check.title).append(" (").append(check.id).append("): ")
        append(result?.let { "${it.outcome.word.uppercase()}: ${it.line}" } ?: "not run").append('\n')
        result?.hint?.let { append("   ").append(it).append('\n') }
        append("$ ").append(check.command).append("   (limit ").append(check.limitSeconds).append(" s)\n")
        val text = output.joinToString("\n")
        if (text.length > maxChars) append(text, 0, maxChars).append("\n… (").append(text.length - maxChars).append(" more characters)")
        else append(text)
        if (output.isNotEmpty()) append('\n')
    }

    /** Every check's log in one text ("Share all"), under [header] (the app, the runtime, the phone). */
    fun report(header: List<String>, rows: List<Triple<OneiosCheck, OneiosCheckResult?, List<String>>>): String = buildString {
        append("OneiOS hardware checks\n")
        header.forEach { append(it).append('\n') }
        val done = rows.mapNotNull { it.second }
        append(done.count { it.outcome == OneiosCheckOutcome.PASS }).append(" passed, ")
        append(done.count { it.outcome == OneiosCheckOutcome.FAIL }).append(" failed, ")
        append(done.count { it.outcome == OneiosCheckOutcome.SKIPPED }).append(" skipped, ")
        append(rows.size - done.size).append(" not run\n\n")
        for ((c, r, o) in rows) append(log(c, r, o, 20_000)).append('\n')
    }
}
