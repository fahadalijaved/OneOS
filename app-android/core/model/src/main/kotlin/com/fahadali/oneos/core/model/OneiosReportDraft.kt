package com.fahadali.oneos.core.model

/** Public reports only include generated version fields and explicitly allowed configuration values. */
object OneiosReportDraft {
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

    fun markdown(versions: OneiosBugReport.Versions, settings: List<String>, works: String, broken: String, changed: String): String = buildString {
        appendLine("### What works")
        appendLine(works.trim().take(2000).ifEmpty { "Not specified." })
        appendLine("\n### What doesn't work")
        appendLine(broken.trim().take(2000).ifEmpty { "Not specified." })
        appendLine("\n### What changed since the last update")
        appendLine(changed.trim().take(2000).ifEmpty { "Not specified." })
        appendLine("\n### Environment")
        for (line in OneiosBugReport.versionLines(versions)) appendLine("- $line")
        appendLine("\n### Boot switches (current file, not necessarily the last boot)")
        if (settings.isEmpty()) appendLine("- No supported overrides available.")
        else for (line in settings) appendLine("- `$line`")
    }.trimEnd()

    fun issueNumber(raw: String): Int? =
        raw.trim().removePrefix("#").takeIf { it.length <= 9 && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it > 0 }

    fun rememberIssue(current: List<Int>, number: Int): List<Int> =
        (listOf(number) + current.filter { it != number }).take(8)
}
