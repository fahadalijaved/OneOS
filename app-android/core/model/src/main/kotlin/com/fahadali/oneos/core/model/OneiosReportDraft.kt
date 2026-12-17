package com.fahadali.oneos.core.model

/** Public reports only include generated version fields and explicitly allowed configuration values. */
object OneiosReportDraft {
    // Extract only version tokens from the redacted boot banner. Never publish
    // log text, archived timestamps, local paths, device IDs or git suffixes.
    private val sessionFile = Regex("""xnuhost-(?:session|[0-9]{1,18})\.log""")
    private val banner = Regex(
        """(?m)^\[\s*[0-9.]+] xnuhost I versions: runtime ([0-9.]{1,20}) [^\r\n]{0,96}, """ +
            """kernel xnu-([0-9.]{1,20})[^\r\n]{0,180}, image iOS ([0-9.]{1,18}) ([0-9]{2}[A-Z][0-9]{1,6}[a-z]?) """ +
            """format [0-9]+, app versionCode ([0-9]{1,10}), engine (ikernel|xnu)\b""",
    )

    fun sessionVersions(bundle: java.io.File): List<String> = java.util.zip.ZipFile(bundle).use { zip ->
        val buffer = ByteArray(64 * 1024)
        zip.entries().asSequence().filter { sessionFile.matches(it.name) }.take(32).mapIndexed { index, entry ->
            val count = entry.size.coerceIn(0L, buffer.size.toLong()).toInt()
            java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(buffer, 0, count) }
            val name = if (entry.name == "xnuhost-session.log") "latest" else "log-" + (index + 1)
            val values = banner.find(String(buffer, 0, count, Charsets.UTF_8))?.groupValues
            if (values == null) "$name-versions=unknown"
            else "$name-runtime=" + values[1] + " / iOS " + values[3] + " (" + values[4] +
                ") / XNU " + values[2] + " / app " + values[5] + " / " + values[6]
        }.toList()
    }

    private val fixed = mapOf(
        "session-mode" to setOf("takeover", "hosted"),
        "display" to setOf("drm", "shm", "off", "auto"),
        "display-resolution" to setOf("native", "balanced", "auto"),
        "display-hz" to setOf("60", "120", "auto"),
        "display-ack" to setOf("send", "done"),
        "gpu-level" to setOf("hold", "deadline", "governor"),
        "gpu-kgsl-ui-rb" to setOf("0", "1"),
        "frame-gap-probe" to setOf("0", "1"),
        "encoder" to setOf("auto", "off", "sim"),
    )
    private val numeric = mapOf(
        "gpu-anim-hold-ms" to (0..10_000),
        "cpu-ui-hold-ms" to (0..10_000),
        "sensors-hz" to (5..200),
        "scale" to (1..4),
        "thermal-cap-uclamp-max" to (1..1023),
        "thermal-cap-dwell-ms" to (0..600_000),
    )
    private val bootSwitches = listOf("oneios-screenrec", "oneios-prewarm", "oneios-prewarm-archive", "oneios-gpu-role")

    fun settings(conf: OneiosConf.Show?): List<String> = buildList {
        if (conf == null || conf.errors.isNotEmpty()) return@buildList
        for ((key, permitted) in fixed) conf.set[key]?.takeIf { it in permitted }?.let { add("$key=$it") }
        for ((key, range) in numeric) conf.set[key]?.toIntOrNull()?.takeIf { it in range }?.let { add("$key=$it") }
        for (key in bootSwitches) conf.bootArgsAdd[key]?.takeIf { it == "0" || it == "1" }?.let { add("$key=$it") }
    }

    fun hasProblem(broken: String): Boolean = broken.isNotBlank()

    enum class ProblemStatus { EMPTY, KNOWN_APPLE_ISSUE, READY }

    private val knownAppleIssue = Regex(
        """\b(?:apple[\s\p{Zs}_-]*(?:id|account)|fair[\s\p{Zs}_-]*play)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun problemStatus(broken: String): ProblemStatus = when {
        !hasProblem(broken) -> ProblemStatus.EMPTY
        knownAppleIssue.containsMatchIn(broken) -> ProblemStatus.KNOWN_APPLE_ISSUE
        else -> ProblemStatus.READY
    }

    fun markdown(versions: OneiosBugReport.Versions, settings: List<String>, works: String, broken: String, changed: String): String = buildString {
        require(hasProblem(broken)) { "Describe what’s broken." }
        appendLine("### What’s broken")
        appendLine(OneiosTrackerReport.clip(broken.trim(), OneiosTrackerReport.MAX_TEXT))
        if (works.isNotBlank()) {
            appendLine("\n### What works")
            appendLine(OneiosTrackerReport.clip(works.trim(), OneiosTrackerReport.MAX_TEXT))
        }
        if (changed.isNotBlank()) {
            appendLine("\n### What changed since the last update")
            appendLine(OneiosTrackerReport.clip(changed.trim(), OneiosTrackerReport.MAX_TEXT))
        }
        appendLine("\n### Environment (current installation, earlier sessions may differ)")
        for (line in OneiosBugReport.versionLines(versions)) appendLine("- $line")
        appendLine("\nFor archived sessions, see the `versions:` line in each attached xnuhost log when available.")
        appendLine("\n### Boot switches (current file, not necessarily the last boot)")
        if (settings.isEmpty()) appendLine("- No supported overrides available.")
        else for (line in settings) appendLine("- `$line`")
    }.trimEnd()

    fun issueNumber(raw: String): Int? =
        raw.trim().removePrefix("#").takeIf { it.length <= 9 && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it > 0 }

    fun rememberIssue(current: List<Int>, number: Int): List<Int> =
        (listOf(number) + current.filter { it != number }).take(8)
}
