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

    /**
     * Exact keys and prefixes stripped from private tracker `xnuhost.conf` dumps so zero device
     * identifiers, personal paths, or secrets can leave the phone.
     */
    private val STRIPPED_CONF_KEYS = setOf(
        "identity",
        "identity-serial",
        "identity-mlb",
        "identity-imei",
        "identity-ecid",
        "identity-model",
        "identity-udid-version",
        "ios16-serial",
        "keystore-tee-alias",
        "host-props",
        "host-root",
        "ikernel-carplay-display-uuid",
        "ram-meminfo",
        "input-script",
        "a64-table",
        "runtime",
        "image",
        "data",
        "session",
        "kernel",
        "disk",
        "disk-rw",
        "data-store",
        "ikernel-bin",
        "ikernel-root",
        "ikernel-scratch",
        "ikernel-program",
        "ikernel-gpu-host",
        "ikernel-gpu-driver",
        "gunyah-crosvm",
        "text-fixup",
    )

    private val SENSITIVE_KEY_WORD = Regex(
        """(?i)(?:^|[-_.])(identity|serial|imei|imsi|meid|iccid|eid|mlb|ecid|udid|uuid|mac|bssid|ssid|token|secret|password|passwd|auth|cookie|account|email|phone|keystore|api[-_]?key|access[-_]?key|private[-_]?key)(?:$|[-_.])""",
    )
    private val SENSITIVE_VALUE_PATH = Regex("""(?i)(?:/(?:storage|sdcard|mnt|data/(?:user|media|data|app)|home|Users|private/var|var/mobile)/|\b(?:https?|ftp|file|content)://)""")
    private val SAFE_KEY = Regex("""^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$""")

    /** True when a `xnuhost.conf` key or boot-arg name may hold device identity or personal data. */
    fun isSensitiveConfKey(rawKey: String): Boolean {
        val key = rawKey.trim().lowercase()
        if (key.isEmpty()) return true
        if (key == "identity" || key.startsWith("identity-") || key.startsWith("identity_")) return true
        if (key in STRIPPED_CONF_KEYS) return true
        return SENSITIVE_KEY_WORD.containsMatchIn(key)
    }

    /**
     * Collects all active non-identity `xnuhost.conf` arguments for private tracker submissions and
     * automatic crash reports (including `engine`, `session-mode`, `ikernel-features`, `ikernel-*`,
     * `boot-args-add`, `ram*`, `display-*`, `gpu-*`, `sensors*`, etc.).
     *
     * Strictly strips every identity/secret/path key (`identity*`, `ios16-serial`, `keystore-tee-alias`,
     * `host-props`, `host-root`, UUIDs, paths, etc.) and redacts every remaining value via [Redactor].
     */
    fun sanitizedConfSettings(conf: OneiosConf.Show?, maxEntries: Int = 56): List<String> {
        if (conf == null) return emptyList()
        if (conf.set.isEmpty() && conf.bootArgsAdd.isEmpty() && conf.text.isNotBlank()) {
            return sanitizedConfSettingsFromText(conf.text, maxEntries)
        }
        val redactor = Redactor.forBundle()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in conf.set.entries.sortedBy { it.key }) {
            val key = k.trim()
            if (!SAFE_KEY.matches(key) || isSensitiveConfKey(key)) continue
            if (key == "boot-args-add" || key == "boot-args") {
                val safeArgs = sanitizeBootArgs(v, redactor)
                if (safeArgs.isNotEmpty()) out[key] = safeArgs
                continue
            }
            sanitizeConfValue(v, redactor)?.let { out[key] = it }
        }
        if (conf.bootArgsAdd.isNotEmpty() && "boot-args-add" !in out) {
            val parts = conf.bootArgsAdd.entries.sortedBy { it.key }.mapNotNull { (k, v) ->
                val key = k.trim()
                if (!SAFE_KEY.matches(key) || isSensitiveConfKey(key)) return@mapNotNull null
                val cleanVal = sanitizeConfValue(v, redactor) ?: return@mapNotNull null
                if (cleanVal.isEmpty()) key else "$key=$cleanVal"
            }
            if (parts.isNotEmpty()) out["boot-args-add"] = OneiosTrackerReport.clip(parts.joinToString(" "), OneiosTrackerReport.MAX_FIELD - 14)
        }
        return out.entries.take(maxEntries).map { (k, v) ->
            OneiosTrackerReport.clip("$k=$v", OneiosTrackerReport.MAX_FIELD)
        }
    }

    /** Fallback parser for plain `xnuhost.conf` text when `conf show --json` is unavailable. */
    fun sanitizedConfSettingsFromText(text: String, maxEntries: Int = 56): List<String> {
        if (text.isBlank()) return emptyList()
        val redactor = Redactor.forBundle()
        val parsed = LinkedHashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (!SAFE_KEY.matches(key) || isSensitiveConfKey(key)) continue
            if (key == "boot-args-add" || key == "boot-args") {
                val safeArgs = sanitizeBootArgs(value, redactor)
                if (safeArgs.isNotEmpty()) parsed[key] = safeArgs
                continue
            }
            sanitizeConfValue(value, redactor)?.let { parsed[key] = it }
        }
        return parsed.entries.take(maxEntries).map { (k, v) ->
            OneiosTrackerReport.clip("$k=$v", OneiosTrackerReport.MAX_FIELD)
        }
    }

    private fun sanitizeBootArgs(raw: String, redactor: Redactor): String {
        val kept = ArrayList<String>()
        for (token in raw.trim().split(Regex("""\s+"""))) {
            if (token.isEmpty()) continue
            val eq = token.indexOf('=')
            val key = if (eq > 0) token.substring(0, eq) else token.removePrefix("-")
            if (isSensitiveConfKey(key)) continue
            val clean = sanitizeConfValue(token, redactor) ?: continue
            if (clean.isNotEmpty()) kept += clean
        }
        return OneiosTrackerReport.clip(kept.joinToString(" "), OneiosTrackerReport.MAX_FIELD - 14)
    }

    private fun sanitizeConfValue(raw: String, redactor: Redactor): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || '\n' in trimmed || '\r' in trimmed) return null
        if (SENSITIVE_VALUE_PATH.containsMatchIn(trimmed)) return null
        val redacted = redactor.redactText(trimmed, "xnuhost.conf")
        if ("<" in redacted && ">" in redacted && redacted != trimmed) return null
        return OneiosTrackerReport.clip(redacted, OneiosTrackerReport.MAX_FIELD)
    }

    data class Prefill(
        val broken: String,
        val works: String = "",
        val changed: String = "",
        val deviceTest: Boolean = false,
    ) {
        fun markdown(versions: OneiosBugReport.Versions, settings: List<String>) =
            OneiosReportDraft.markdown(versions, settings, works, broken, changed, deviceTest)
    }

    enum class DeviceCheck(val label: String) {
        BOOT("iOS Home Screen"), DISPLAY("Display"), TOUCH("Touch"), RETURN("Return to Android"),
    }

    enum class GpuResult(val label: String) {
        UNKNOWN("unknown"), ACCELERATED("hardware acceleration verified"), SOFTWARE("software rendering only"),
    }

    // Only public, single-line Android build properties belong in a profile request.
    // Do not take arbitrary getprop output, paths, URLs, Markdown or long numeric identifiers.
    private val hardwareValue = Regex("""[A-Za-z0-9][A-Za-z0-9 .,_+-]{0,91}""")
    private val longNumber = Regex("""\d{12,}""")
    private fun hardware(value: String) =
        value.takeIf { hardwareValue.matches(it) && !longNumber.containsMatchIn(it) } ?: "unknown"

    fun deviceTestVersions(v: OneiosBugReport.Versions) = v.copy(
        phoneModel = hardware(v.phoneModel),
        phoneDevice = hardware(v.phoneDevice),
        androidRelease = hardware(v.androidRelease),
        androidBuild = hardware(v.androidBuild),
    )

    const val DEVICE_REQUEST = "[Device support] Review this phone for a OneiOS host profile"

    /** The tracker indexes the first line of its required "broken" field as the issue title. */
    fun deviceTest(
        soc: String,
        board: String,
        androidHardware: String,
        passed: Set<DeviceCheck>,
        gpu: GpuResult,
        automatic: Boolean = false,
        panel: String? = null,
    ): Prefill {
        require(passed.isNotEmpty()) { "Confirm at least one device test." }
        return Prefill(
            deviceTest = true,
            broken = DEVICE_REQUEST,
            works = buildString {
                appendLine("- SoC: ${hardware(soc)}")
                appendLine("- Board: ${hardware(board)}")
                appendLine("- Hardware: ${hardware(androidHardware)}")
                if (panel != null) appendLine("- Android display mode: ${hardware(panel)}")
                if (automatic) appendLine("- Current profile: automatic (iKernel and hardware Metal required)")
                for (check in DeviceCheck.entries) {
                    appendLine("- ${check.label}: " + if (check in passed) "passed" else "unconfirmed")
                }
                append("- GPU: ${gpu.label}")
            },
        )
    }

    /** Builds a prefilled, redacted report draft from a failing OneiOS operation ([OneiosFailure]). */
    fun prefillFromFailure(failure: OneiosFailure, secret: String = ""): Prefill {
        val safe = failure.sanitized(secret)
        val lines = buildList {
            if (safe.step.isNotBlank()) add("Operation failed: ${safe.step}")
            if (safe.reason.isNotBlank()) add("Error: ${safe.reason}")
            if (safe.detail.isNotBlank() && safe.detail != safe.reason) add("Details: ${safe.detail}")
        }
        val broken = OneiosTrackerReport.clip(lines.joinToString("\n"), OneiosTrackerReport.MAX_TEXT)
        return Prefill(broken = broken)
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

    fun markdown(
        versions: OneiosBugReport.Versions, settings: List<String>, works: String, broken: String, changed: String,
        deviceTest: Boolean = false,
    ): String = buildString {
        require(hasProblem(broken)) { "Describe what’s broken." }
        appendLine(if (deviceTest) "### Device support request" else "### What’s broken")
        appendLine(OneiosTrackerReport.clip(broken.trim(), OneiosTrackerReport.MAX_TEXT))
        if (works.isNotBlank()) {
            appendLine(if (deviceTest) "\n### Device test results" else "\n### What works")
            appendLine(OneiosTrackerReport.clip(works.trim(), OneiosTrackerReport.MAX_TEXT))
        }
        if (changed.isNotBlank()) {
            appendLine(if (deviceTest) "\n### Test notes" else "\n### What changed since the last update")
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
