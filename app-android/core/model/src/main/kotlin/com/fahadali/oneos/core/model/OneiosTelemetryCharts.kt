package com.fahadali.oneos.core.model

/** Only the numeric chart projection is saved on-device; never keep the report's text or settings. */
data class OneiosTelemetryCharts(
    val durationSeconds: Long,
    val fps: List<Sample>,
    val soc: List<Sample>,
    val case: List<Sample>,
    val battery: List<Sample>,
) {
    data class Sample(val seconds: Long, val value: Double?)
    data class Summary(val version: String, val fps: Double?, val socC: Double?, val caseC: Double?, val batteryC: Double?)
    data class Runtime(val version: String, val engine: String?)

    fun summarize(version: String): Summary = Summary(
        version,
        fps.mapNotNull { it.value }.takeIf { it.isNotEmpty() }?.average(),
        soc.mapNotNull { it.value }.maxOrNull(),
        case.mapNotNull { it.value }.maxOrNull(),
        battery.mapNotNull { it.value }.maxOrNull(),
    )

    fun encode(): String {
        fun encodeSeries(samples: List<Sample>): String =
            samples.joinToString(prefix = "[", postfix = "]") { """{"t":${it.seconds},"v":${it.value}}""" }
        return """{"duration_s":$durationSeconds,"fps":${encodeSeries(fps)},"soc":${encodeSeries(soc)},"case":${encodeSeries(case)},"bat":${encodeSeries(battery)}}"""
    }

    companion object {
        private const val MAX_SAMPLES = 300
        private const val MAX_JSON_CHARS = 64 * 1024
        private val versionPattern = Regex("""v?[0-9]{1,8}\.[0-9]{1,8}\.[0-9]{1,8}(?:[-+][A-Za-z0-9.+_-]{1,32})?""")

        fun validVersion(value: Any?): String? = (value as? String)?.takeIf(versionPattern::matches)

        fun validEngine(value: Any?): String? = when (val value = value as? String) {
            "xnu", "gunyah", "ikernel" -> value
            else -> null
        }

        fun fromMetrics(json: String?): OneiosTelemetryCharts? = decode(json, projected = false)

        /** Validate the exact attested payload without changing its bytes or accepting free text. */
        fun performanceRuntime(json: String?): Runtime? {
            if (json.isNullOrBlank() || json.length > MAX_JSON_CHARS) return null
            val root = runCatching { JsonRead.parse(json) as? Map<*, *> }.getOrNull() ?: return null
            if (!root.keys.all { it in setOf("runtime_version", "runtime_engine", "duration_s", "fps", "temp", "battery", "faults") }) return null
            val version = validVersion(root["runtime_version"]) ?: return null
            val engine = validEngine(root["runtime_engine"])
            if (root.containsKey("runtime_engine") && engine == null) return null
            if ((root["duration_s"] as? Number)?.toLong()?.let { it > 0 } != true) return null
            fun numeric(value: Any?): Boolean = value == null || (value as? Number)?.toDouble()?.isFinite() == true
            fun section(name: String, numericFields: Set<String>, sampleFields: Set<String> = emptySet()): Boolean {
                if (!root.containsKey(name)) return true
                val map = root[name] as? Map<*, *> ?: return false
                return map.all { (key, value) ->
                    if (key == "samples" && sampleFields.isNotEmpty()) {
                        val samples = value as? List<*> ?: return@all false
                        samples.size <= MAX_SAMPLES && samples.all sampleLoop@{ sample ->
                            val p = sample as? Map<*, *> ?: return@sampleLoop false
                            p["t"] is Number && p.all { (k, v) -> k in sampleFields && numeric(v) }
                        }
                    } else key in numericFields && numeric(value)
                }
            }
            return Runtime(version, engine).takeIf {
                section("fps", setOf("avg", "min", "max"), setOf("t", "v")) &&
                    section("temp", setOf("soc_avg_c", "soc_max_c", "case_max_c", "battery_max_c"), setOf("t", "soc", "case", "bat")) &&
                    section("battery", setOf("discharge_avg_ma", "discharge_peak_ma"), setOf("t", "ma")) &&
                    section("faults", setOf("panics", "kernel_faults", "host_faults", "host_call_faults", "host_thread_faults", "jetsam", "crashes"))
            }
        }

        fun fromCache(json: String?): OneiosTelemetryCharts? = decode(json, projected = true)

        private fun decode(json: String?, projected: Boolean): OneiosTelemetryCharts? {
            if (json.isNullOrBlank() || json.length > MAX_JSON_CHARS) return null
            val root = runCatching { JsonRead.parse(json) as? Map<*, *> }.getOrNull() ?: return null
            val duration = (root["duration_s"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
            val fps = (root["fps"] as? Map<*, *>)?.get("samples")
            val temp = (root["temp"] as? Map<*, *>)?.get("samples")
            fun series(name: String, source: Any?, field: String, range: ClosedFloatingPointRange<Double>): List<Sample> {
                val raw = (if (projected) root[name] else source) as? List<*> ?: return emptyList()
                val valueKey = if (projected) "v" else field
                return raw.take(MAX_SAMPLES).mapNotNull { entry ->
                    val point = entry as? Map<*, *> ?: return@mapNotNull null
                    val time = (point["t"] as? Number)?.toLong()?.takeIf { it in 0..duration } ?: return@mapNotNull null
                    val value = (point[valueKey] as? Number)?.toDouble()?.takeIf { it.isFinite() && it in range }
                    Sample(time, value)
                }.sortedBy { it.seconds }.takeIf { points -> points.any { it.value != null } }.orEmpty()
            }
            return OneiosTelemetryCharts(
                duration,
                series("fps", fps, "v", 0.0..10000.0),
                series("soc", temp, "soc", -40.0..200.0),
                series("case", temp, "case", -40.0..200.0),
                series("bat", temp, "bat", -40.0..200.0),
            ).takeIf { it.fps.isNotEmpty() || it.soc.isNotEmpty() || it.case.isNotEmpty() || it.battery.isNotEmpty() }
        }
    }
}
