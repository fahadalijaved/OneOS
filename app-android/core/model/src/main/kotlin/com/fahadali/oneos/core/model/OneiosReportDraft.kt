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
        "ikernel-os" to setOf("auto", "ios", "macos"),
        "ikernel-input" to setOf("auto", "trackpad", "touch-mouse"),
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
        val deviceChecks: Set<DeviceCheck>? = null,
        val gpuResult: GpuResult? = null,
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
    private val AUTO_HOST_INFO_KEYS = listOf(
        "device",
        "form-factor",
        "base",
        "base-by",
        "gpu-probe",
        "panel",
        "panels",
        "backend",
        "haptics",
        "isa",
        "touch",
        "ram-mib",
        "udmabuf",
        "backlight",
        "wifi",
        "soc",
        "platform",
        "engine",
        "metal",
    )
    private val AUTO_HOST_INFO_KEY_SET = AUTO_HOST_INFO_KEYS.toSet()
    private val AUTO_VALUE = Regex("""^[A-Za-z0-9._:,+/-]{1,90}$""")
    private val UNSAFE_PATH_PREFIX = Regex("""(?i)^(?:data|storage|sdcard|mnt|home|users|var|private|proc|sys|dev|etc)/""")
    private val PANEL_VALUE = Regex("""^[0-9]{2,5}x[0-9]{2,5}(?:@[0-9]{1,4}Hz| at [0-9]{1,4} Hz)?(?:/[0-9]{2,4}dpi)?$""")
    private val DISPLAY_VALUE = Regex("""^[0-9]{2,5}x[0-9]{2,5}(?:@[0-9]{1,4}Hz)?(?:/[0-9]{2,4}dpi)?$""")
    private val ABI_VALUE = Regex("""^[A-Za-z0-9._-]{1,32}$""")
    private val VULKAN_VERSION_VALUE = Regex("""^[0-9]{1,3}\.[0-9]{1,3}(?:\.[0-9]{1,3})?$""")

    /** Safe, non-personal public hardware facts read from Android without root. */
    data class HardwareFacts(
        val manufacturer: String = "",
        val brand: String = "",
        val model: String = "",
        val device: String = "",
        val board: String = "",
        val hardware: String = "",
        val soc: String = "",
        val socManufacturer: String = "",
        val abis64: List<String> = emptyList(),
        val ramMib: Long? = null,
        val vulkanVersion: String? = null,
        val vulkanLevel: Int? = null,
        val gpuRenderer: String? = null,
        val panel: String? = null,
        val displays: List<String> = emptyList(),
    )

    private fun safeHardware(value: String): String? =
        value.trim().takeIf { it.isNotEmpty() && hardwareValue.matches(it) && !longNumber.containsMatchIn(it) }

    private fun safeAutoValue(value: String): String? =
        value.trim().takeIf {
            it.isNotEmpty() &&
                AUTO_VALUE.matches(it) &&
                !longNumber.containsMatchIn(it) &&
                !it.startsWith("/") &&
                "//" !in it &&
                ".." !in it &&
                "://" !in it &&
                !SENSITIVE_VALUE_PATH.containsMatchIn(it) &&
                !UNSAFE_PATH_PREFIX.containsMatchIn(it)
        }

    private fun safePanel(value: String?): String? {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (longNumber.containsMatchIn(trimmed)) return null
        return trimmed.takeIf { PANEL_VALUE.matches(it) || hardwareValue.matches(it) }
    }

    private fun hardware(value: String) = safeHardware(value) ?: "unknown"

    /**
     * Parses allowlisted automatic host-profile diagnostics from `xnuhost --host-info` (and optional
     * non-personal Android hardware facts) into `auto-*` settings lines.
     *
     * Emits nothing for normal listed phones unless [automatic], `device=automatic`, or
     * [includeHardwareFacts] is active so listed phones (e.g. S24 Ultra) stay uncluttered.
     */
    fun autoProfileSettings(
        hostInfo: String?,
        automatic: Boolean,
        soc: String = "",
        board: String = "",
        androidHardware: String = "",
        panel: String? = null,
        facts: HardwareFacts? = null,
        includeHardwareFacts: Boolean = false,
    ): List<String> {
        val raw = hostInfo?.trim().orEmpty()
        val parsed = LinkedHashMap<String, String>()
        if (raw.isNotEmpty()) {
            val body = raw.removePrefix("host-info:").trim()
            val tokenPart = body.substringBefore('(').trim()
            for (token in tokenPart.split(Regex("""\s+"""))) {
                val eq = token.indexOf('=')
                if (eq <= 0 || eq == token.lastIndex) continue
                val key = token.substring(0, eq)
                if (key !in AUTO_HOST_INFO_KEY_SET) continue
                val value = safeAutoValue(token.substring(eq + 1)) ?: continue
                parsed[key] = value
            }
        }
        val detectedAuto = parsed["device"] == "automatic"
        val isAutoContext = automatic || detectedAuto
        if (!isAutoContext && !includeHardwareFacts) return emptyList()

        val out = LinkedHashMap<String, String>()
        if (isAutoContext) {
            val status = when {
                detectedAuto -> "yes"
                raw.contains("host-device=none: detection off", ignoreCase = true) -> "blocked(host-device=none)"
                else -> "not-detected"
            }
            out["auto-profile"] = status
        }
        for (key in AUTO_HOST_INFO_KEYS) {
            parsed[key]?.let { out["auto-$key"] = it }
        }

        val effSoc = soc.ifBlank { facts?.soc.orEmpty() }
        val effBoard = board.ifBlank { facts?.board.orEmpty() }
        val effHardware = androidHardware.ifBlank { facts?.hardware.orEmpty() }
        val effPanel = panel?.takeIf { it.isNotBlank() } ?: facts?.panel

        if (facts != null) {
            safeHardware(facts.manufacturer)?.let { out.putIfAbsent("auto-manufacturer", it) }
            safeHardware(facts.brand)?.let { b ->
                val m = out["auto-manufacturer"]
                if (m == null || !b.equals(m, ignoreCase = true)) out.putIfAbsent("auto-brand", b)
            }
            safeHardware(facts.model)?.let { out.putIfAbsent("auto-model", it) }
            safeHardware(facts.device)?.let { out.putIfAbsent("auto-codename", it) }
        }
        if ("soc" !in parsed || parsed["soc"] == "unknown") {
            safeHardware(effSoc)?.let { out["auto-soc"] = it }
        }
        facts?.socManufacturer?.let(::safeHardware)?.let { out.putIfAbsent("auto-soc-vendor", it) }
        safeHardware(effBoard)?.let { out.putIfAbsent("auto-board", it) }
        safeHardware(effHardware)?.let { out.putIfAbsent("auto-hardware", it) }
        if (facts != null) {
            val abis = facts.abis64.mapNotNull { a -> a.trim().takeIf { ABI_VALUE.matches(it) } }.distinct()
            if (abis.isNotEmpty()) out.putIfAbsent("auto-abi", abis.joinToString(","))
            if ("ram-mib" !in parsed) {
                facts.ramMib?.takeIf { it in 256L..1_048_576L }?.let { out["auto-ram-mib"] = it.toString() }
            }
            val vkVer = facts.vulkanVersion?.trim()?.takeIf { VULKAN_VERSION_VALUE.matches(it) }
            val vkLvl = facts.vulkanLevel?.takeIf { it in 0..10 }
            if (vkVer != null || vkLvl != null) {
                val vk = buildList {
                    vkVer?.let { add(it) }
                    vkLvl?.let { add("level=$it") }
                }.joinToString(",")
                out.putIfAbsent("auto-vulkan", vk)
            }
            facts.gpuRenderer?.let(::safeHardware)?.let { out.putIfAbsent("auto-gpu-renderer", it) }
        }
        if (("panel" !in parsed || parsed["panel"] == "unknown") && "panels" !in parsed) {
            safePanel(effPanel)?.let { out.putIfAbsent("auto-android-panel", it) }
        }
        if (facts != null && facts.displays.isNotEmpty()) {
            val cleanDisplays = facts.displays.mapNotNull { d ->
                d.trim().takeIf { DISPLAY_VALUE.matches(it) && !longNumber.containsMatchIn(it) }
            }.distinct().take(4)
            if (cleanDisplays.isNotEmpty() && (cleanDisplays.size > 1 || "panels" !in parsed)) {
                out.putIfAbsent("auto-android-displays", cleanDisplays.joinToString("+"))
            }
        }
        return out.entries.map { (k, v) -> OneiosTrackerReport.clip("$k=$v", OneiosTrackerReport.MAX_FIELD) }
    }

    /** Prepends automatic profile / hardware facts ahead of generic config entries, deduplicated, preserving order. */
    fun mergeSettings(autoSettings: List<String>, otherSettings: List<String>): List<String> {
        val merged = LinkedHashSet<String>()
        merged.addAll(autoSettings)
        merged.addAll(otherSettings)
        return merged.toList()
    }

    /**
     * Builds the structured, non-PII `profile_info` object sent to the iOSOnAnd tracker's private
     * admin-only API (`POST /api/device-profiles` and optional private sidecar on `POST /api/reports`).
     */
    fun privateProfileInfo(
        hostInfo: String?,
        automatic: Boolean,
        facts: HardwareFacts? = null,
        safeDefaults: List<String> = emptyList(),
    ): Map<String, Any?> {
        val raw = hostInfo?.trim().orEmpty()
        val parsed = LinkedHashMap<String, String>()
        if (raw.isNotEmpty()) {
            val body = raw.removePrefix("host-info:").trim()
            val tokenPart = body.substringBefore('(').trim()
            for (token in tokenPart.split(Regex("""\s+"""))) {
                val eq = token.indexOf('=')
                if (eq <= 0 || eq == token.lastIndex) continue
                val key = token.substring(0, eq)
                if (key != "takeover" && key !in AUTO_HOST_INFO_KEY_SET) continue
                val value = safeAutoValue(token.substring(eq + 1)) ?: continue
                parsed[key] = value
            }
        }
        val out = LinkedHashMap<String, Any?>()
        val device = parsed["device"] ?: if (automatic) "automatic" else null
        device?.let { out["device"] = it }
        parsed["takeover"]?.let { out["takeover"] = it }
        parsed["engine"]?.let { out["engine"] = it }
        parsed["metal"]?.let { out["metal"] = it }
        parsed["form-factor"]?.takeIf { it in setOf("slab", "fold-book", "fold-flip") }?.let { out["form_factor"] = it }
        parsed["base"]?.let { out["base"] = it }
        parsed["base-by"]?.let { out["base_by"] = it }
        facts?.manufacturer?.let(::safeHardware)?.let { out["manufacturer"] = it }
        facts?.brand?.let(::safeHardware)?.let { out["brand"] = it }
        facts?.model?.let(::safeHardware)?.let { out["model"] = it }
        facts?.device?.let(::safeHardware)?.let { out["codename"] = it }
        facts?.board?.let(::safeHardware)?.let { out["board"] = it }
        facts?.hardware?.let(::safeHardware)?.let { out["android_hardware"] = it }
        val soc = parsed["soc"]?.takeIf { it != "unknown" } ?: facts?.soc?.let(::safeHardware)
        soc?.let { out["soc"] = it }
        val platform = parsed["platform"]?.takeIf { it != "unknown" } ?: facts?.board?.let(::safeHardware)
        platform?.let { out["platform"] = it }
        val ramMib = parsed["ram-mib"]?.toLongOrNull()?.takeIf { it in 256L..1_048_576L }
            ?: facts?.ramMib?.takeIf { it in 256L..1_048_576L }
        ramMib?.let { out["ram_mib"] = it }
        parsed["udmabuf"]?.let { v ->
            when (v) {
                "yes", "1", "true" -> out["udmabuf"] = true
                "no", "0", "false" -> out["udmabuf"] = false
            }
        }
        parsed["isa"]?.let { out["isa"] = it }
        parsed["gpu-probe"]?.let { out["gpu_probe"] = it }
        facts?.vulkanVersion?.trim()?.takeIf { VULKAN_VERSION_VALUE.matches(it) }?.let { out["vulkan_version"] = it }
        facts?.vulkanLevel?.takeIf { it in 0..10 }?.let { out["vulkan_level"] = it }
        parsed["backlight"]?.let { out["backlight"] = it }
        parsed["wifi"]?.let { out["wifi"] = it }
        val panels = buildList {
            parsed["panels"]?.split(',', '+')?.mapNotNull(::safeAutoValue)?.forEach { add(it) }
            if (isEmpty()) parsed["panel"]?.takeIf { it != "unknown" }?.let { add(it) }
        }.distinct().take(4)
        if (panels.isNotEmpty()) out["panels"] = panels
        val touch = parsed["touch"]?.split(',')?.mapNotNull(::safeAutoValue)?.distinct()?.take(4).orEmpty()
        if (touch.isNotEmpty()) out["touch"] = touch
        val displayModes = facts?.displays?.mapNotNull { d ->
            d.trim().takeIf { DISPLAY_VALUE.matches(it) && !longNumber.containsMatchIn(it) }
        }?.distinct()?.take(4).orEmpty()
        if (displayModes.isNotEmpty()) out["display_modes"] = displayModes
        val cleanDefaults = safeDefaults.mapNotNull { entry ->
            val eq = entry.indexOf('=')
            if (eq <= 0 || eq == entry.lastIndex) return@mapNotNull null
            val k = entry.substring(0, eq).trim()
            val v = entry.substring(eq + 1).trim()
            if (!SAFE_KEY.matches(k) || isSensitiveConfKey(k)) return@mapNotNull null
            safeAutoValue(v)?.let { "$k=$it" }
        }.distinct().take(16)
        if (cleanDefaults.isNotEmpty()) out["safe_defaults"] = cleanDefaults
        if (parsed.isNotEmpty()) {
            val cleanRaw = buildString {
                append("host-info:")
                for ((k, v) in parsed) append(' ').append(k).append('=').append(v)
            }
            out["raw_host_info"] = OneiosTrackerReport.clip(cleanRaw, 400)
        } else if (raw.contains("host-device=none: detection off", ignoreCase = true)) {
            out["raw_host_info"] = "host-info: device=none (host-device=none: detection off)"
        }
        return out
    }

    /**
     * Builds the structured, non-PII `session_info` object sent to the iOSOnAnd tracker's private
     * admin-only API (`POST /api/device-profiles` and optional private sidecar on `POST /api/reports`).
     */
    fun privateSessionInfo(
        versions: OneiosBugReport.Versions,
        staged: Boolean,
        lastReturn: String? = null,
        activeSwitches: List<String> = emptyList(),
        deviceChecks: Set<DeviceCheck>? = null,
        gpuResult: GpuResult? = null,
    ): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["staged"] = staged
        out["runtime_label"] = OneiosTrackerReport.clip(versions.runtimeLabel, OneiosTrackerReport.MAX_FIELD)
        out["image_label"] = OneiosTrackerReport.clip(versions.imageLabel, OneiosTrackerReport.MAX_FIELD)
        versions.imageKernel?.takeIf { it.isNotBlank() }?.let { out["image_kernel"] = OneiosTrackerReport.clip(it, OneiosTrackerReport.MAX_FIELD) }
        versions.runtimeKernel?.takeIf { it.isNotBlank() }?.let { out["runtime_kernel"] = OneiosTrackerReport.clip(it, OneiosTrackerReport.MAX_FIELD) }
        versions.hostKernel?.takeIf { it.isNotBlank() }?.let { out["android_kernel"] = OneiosTrackerReport.clip(it, OneiosTrackerReport.MAX_FIELD) }
        safeHardware(versions.androidRelease)?.let { out["android_release"] = it }
        versions.androidSdk?.takeIf { it in 1..100 }?.let { out["android_api"] = it }
        versions.sessionAbi?.takeIf { it.isNotBlank() }?.let { out["session_abi"] = OneiosTrackerReport.clip(it, 16) }
        versions.engine?.takeIf { it.isNotBlank() }?.let { out["engine"] = OneiosTrackerReport.clip(it, 24) }
        lastReturn?.trim()?.takeIf { it.isNotEmpty() && SAFE_KEY.matches(it) }?.let { out["last_return"] = it }
        val cleanSwitches = activeSwitches.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("auto-") }
            .distinct()
            .take(64)
            .map { OneiosTrackerReport.clip(it, OneiosTrackerReport.MAX_FIELD) }
            .toList()
        if (cleanSwitches.isNotEmpty()) out["active_switches"] = cleanSwitches
        if (deviceChecks != null) {
            out["device_checks"] = linkedMapOf(
                "boot" to (DeviceCheck.BOOT in deviceChecks),
                "display" to (DeviceCheck.DISPLAY in deviceChecks),
                "touch" to (DeviceCheck.TOUCH in deviceChecks),
                "return" to (DeviceCheck.RETURN in deviceChecks),
            )
        }
        gpuResult?.let {
            out["gpu_result"] = when (it) {
                GpuResult.UNKNOWN -> "unknown"
                GpuResult.ACCELERATED -> "accelerated"
                GpuResult.SOFTWARE -> "software"
            }
        }
        return out
    }

    /** Extracts the `auto-*` diagnostic lines from a combined settings list for Markdown rendering. */
    fun autoProfileMarkdownLines(autoSettings: List<String>): List<String> =
        autoSettings.asSequence().map { it.trim() }.filter { it.startsWith("auto-") && '=' in it }.distinct().toList()

    fun deviceTestVersions(v: OneiosBugReport.Versions) = v.copy(
        phoneModel = hardware(v.phoneModel),
        phoneDevice = hardware(v.phoneDevice),
        androidRelease = hardware(v.androidRelease),
        androidBuild = hardware(v.androidBuild),
    )

    const val DEVICE_REQUEST = "[Device support] Review this phone for a OneiOS host profile"

    private val DEVICE_TEST_AUTO_SUMMARY_KEYS = setOf(
        "auto-profile",
        "auto-form-factor",
        "auto-base",
        "auto-base-by",
        "auto-gpu-probe",
        "auto-panels",
        "auto-backend",
        "auto-touch",
        "auto-ram-mib",
        "auto-udmabuf",
        "auto-isa",
        "auto-backlight",
        "auto-wifi",
    )

    /** The tracker indexes the first line of its required "broken" field as the issue title. */
    fun deviceTest(
        soc: String,
        board: String,
        androidHardware: String,
        passed: Set<DeviceCheck>,
        gpu: GpuResult,
        automatic: Boolean = false,
        panel: String? = null,
        autoProfile: List<String> = emptyList(),
    ): Prefill {
        require(DeviceCheck.entries.all { it in passed }) {
            "Confirm that iOS booted and display, touch, and return to Android all worked."
        }
        val highlightedAuto = autoProfileMarkdownLines(autoProfile).filter {
            it.substringBefore('=') in DEVICE_TEST_AUTO_SUMMARY_KEYS
        }
        return Prefill(
            deviceTest = true,
            deviceChecks = passed.toSet(),
            gpuResult = gpu,
            broken = DEVICE_REQUEST,
            works = buildString {
                appendLine("- SoC: ${hardware(soc)}")
                appendLine("- Board: ${hardware(board)}")
                appendLine("- Hardware: ${hardware(androidHardware)}")
                if (panel != null) appendLine("- Android display mode: ${safePanel(panel) ?: "unknown"}")
                if (automatic) appendLine("- Current profile: automatic (iKernel and hardware Metal required)")
                for (entry in highlightedAuto) appendLine("- $entry")
                for (check in DeviceCheck.entries) {
                    appendLine("- ${check.label}: passed")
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
        val autoLines = autoProfileMarkdownLines(settings)
        val switchLines = settings.filterNot { it.trim().startsWith("auto-") }
        if (autoLines.isNotEmpty()) {
            appendLine("\n### Automatic host profile & hardware facts")
            for (line in autoLines) appendLine("- `$line`")
        }
        appendLine("\n### Boot switches (current file, not necessarily the last boot)")
        if (switchLines.isEmpty()) appendLine("- No supported overrides available.")
        else for (line in switchLines) appendLine("- `$line`")
    }.trimEnd()

    fun issueNumber(raw: String): Int? =
        raw.trim().removePrefix("#").takeIf { it.length <= 9 && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it > 0 }

    fun rememberIssue(current: List<Int>, number: Int): List<Int> =
        (listOf(number) + current.filter { it != number }).take(8)
}
