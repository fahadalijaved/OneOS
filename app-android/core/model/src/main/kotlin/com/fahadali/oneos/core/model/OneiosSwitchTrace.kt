package com.fahadali.oneos.core.model

/**
 * The switch launcher and the detached process do separate checks. Never confuse a launcher
 * acknowledgement, an earlier log entry or even "Session running" with the first iOS frame.
 * Consume only progress, refusals and specific failure messages, never dumps of the baseline.
 */
class OneiosSwitchTrace(private val attempt: Attempt, private val secret: String = "") {
    data class Attempt(val id: String, val offset: String)
    data class Snapshot(
        val lines: List<String> = emptyList(),
        val failure: String? = null,
        val launched: Boolean = false,
        val ended: Boolean = false,
    )

    private var matched = false
    private var state = Snapshot()
    private var extraction: String? = null
    private var lastWasCount = false

    /** Input after the switchlog protocol header. Null means no visible change. */
    fun accept(record: String): Snapshot? {
        if (state.ended || !record.startsWith("| ")) return null
        val line = record.removePrefix("| ").trim()
        if (!matched) {
            matched = line == "=== OneOS switch attempt ${attempt.id} ==="
            return null
        }
        if (line.startsWith("=== OneOS app switch ") || line.startsWith("=== OneOS switch attempt ")) {
            state = state.copy(ended = true)
            return state
        }
        val refused = line.startsWith("PREFLIGHT REFUSED:")
        val failed = refused || line.startsWith("!!! ") || line.startsWith("nsenter:") || line.startsWith("setsid:")
        val launched = line == "=== ONEIOS SESSION LAUNCHED ==="
        // fwprep's extraction counters restart at zero for the OS cryptex. They are
        // bytes and files for that volume, never a percentage of the whole switch.
        val progress = COUNTS.matchEntire(line)?.takeIf { extraction != null }
        val event = when {
            progress != null -> "$extraction · ${Units.bytes(progress.groupValues[1].toLong())} · ${progress.groupValues[2]} files"
            line in PREP -> PREP.getValue(line)
            refused -> line.substringAfter(':').trim().ifEmpty { "PREFLIGHT REFUSED" }
            line.startsWith("!!! xnuhost did not start") -> line.substringBefore(";")
            failed -> line.removePrefix("!!! ")
            line.startsWith("CHECKING: ") -> line.removePrefix("CHECKING: ")
            line.startsWith("iKernel: ") || line == "iKernel guest updated" || line == "iKernel root prepared" -> line
            line.startsWith("Preflight passed (") -> "Preflight passed"
            STAGE.matches(line) -> line.removePrefix("=== ").removeSuffix(" ===")
            launched -> "Session launched"
            else -> return null
        }
        if (progress == null) extraction = event.takeIf { line == "step system" || line == "step cryptex" }
        val safe = if (progress != null) event else OneiosFailure("", event, "").sanitized(secret).reason
        if (safe.isBlank() || safe == state.lines.lastOrNull() && !failed && !launched) return null
        val previous = if (lastWasCount && progress != null) state.lines.dropLast(1) else state.lines
        lastWasCount = progress != null
        state = Snapshot((previous + safe).takeLast(24), safe.takeIf { failed }, launched, failed || launched)
        return state
    }

    companion object {
        private val COUNTS = Regex("""progress ([0-9]{1,18}) ([0-9]{1,18})""")
        private val PREP = mapOf(
            "step system" to "Extracting the iOS system",
            "step cryptex" to "Extracting the OS cryptex",
            "step cache" to "Preparing the shared cache",
            "step registry" to "Installing the device registry",
            "step data" to "Preparing iOS data",
            "step done" to "System files extracted",
        )
        private val ATTEMPT = Regex("""switch-attempt ([0-9]{1,18}\.[0-9]{1,10}) ([0-9]{1,18})""")
        private val STAGE = Regex("""=== \[[1-5]/5] \d\d:\d\d:\d\d .+ ===""")

        fun attempt(results: List<String>): Attempt? {
            val row = results.singleOrNull { it.startsWith("switch-attempt ") } ?: return null
            val match = ATTEMPT.matchEntire(row) ?: return null
            return Attempt(match.groupValues[1], match.groupValues[2])
        }
    }
}
