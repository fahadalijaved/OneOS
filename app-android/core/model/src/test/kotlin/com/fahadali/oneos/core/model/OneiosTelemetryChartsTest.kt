package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OneiosTelemetryChartsTest {
    @Test fun projectsOnlyChartNumbersAndKeepsMissingSensorsAsGaps() {
        val metrics = """
            {"duration_s":30,"fps":{"samples":[{"t":20,"v":99.5},{"t":0,"v":0},{"t":31,"v":60}]},
            "temp":{"samples":[{"t":10,"soc":75,"case":40,"bat":35},{"t":20,"case":41},{"t":30,"soc":50}]},
            "faults":{"first_panic":"private text"},"config":["identity-secret=private text"]}
        """.trimIndent()
        val charts = requireNotNull(OneiosTelemetryCharts.fromMetrics(metrics))
        assertEquals(listOf(0L, 20L), charts.fps.map { it.seconds })
        assertEquals(listOf(0.0, 99.5), charts.fps.map { it.value })
        assertEquals(listOf(75.0, null, 50.0), charts.soc.map { it.value })
        assertEquals(listOf(40.0, 41.0, null), charts.case.map { it.value })
        assertEquals(listOf(35.0, null, null), charts.battery.map { it.value })
        assertFalse(charts.encode().contains("private text"))
        assertEquals(charts, OneiosTelemetryCharts.fromCache(charts.encode()))
    }

    @Test fun rejectsUnavailableOrInvalidInputWithoutInventingSamples() {
        assertNull(OneiosTelemetryCharts.fromMetrics(null))
        assertNull(OneiosTelemetryCharts.fromMetrics("invalid"))
        assertNull(OneiosTelemetryCharts.fromMetrics("""{"duration_s":0}"""))
        assertNull(OneiosTelemetryCharts.fromMetrics("""{"duration_s":10,"fps":{"samples":[{"t":1,"v":-1}]}}"""))
    }

    @Test fun validatesOnlyNumericAttestedPerformanceMetrics() {
        val metrics = """{"duration_s":30,"runtime_version":"0.1.82","fps":{"avg":100,"samples":[{"t":30,"v":100}]}}"""
        assertEquals(OneiosTelemetryCharts.Runtime("0.1.82", null), OneiosTelemetryCharts.performanceRuntime(metrics))
        assertNull(OneiosTelemetryCharts.performanceRuntime(metrics.replace("100}]", "\"log text\"}]")))
        assertNull(OneiosTelemetryCharts.performanceRuntime(metrics.dropLast(1) + ""","config":[]}"""))
        assertNull(OneiosTelemetryCharts.performanceRuntime(metrics.replace("0.1.82", "serial number")))
    }

    @Test fun runtimeEngineAcceptsOnlyAttestedKnownValues() {
        val metrics = """{"runtime_version":"0.1.82","duration_s":30,"fps":{"avg":100}"""
        for (engine in listOf("xnu", "gunyah", "ikernel")) {
            assertEquals(OneiosTelemetryCharts.Runtime("0.1.82", engine), OneiosTelemetryCharts.performanceRuntime("""$metrics,"runtime_engine":"$engine"}"""))
        }
        assertNull(OneiosTelemetryCharts.performanceRuntime("""$metrics,"runtime_engine":"unknown text"}"""))
        assertNull(OneiosTelemetryCharts.performanceRuntime("""$metrics,"runtime_engine":null}"""))
    }

    @Test fun nullPreviewEngineKeepsTheLatestSessionForFullLogAttestation() {
        val fingerprint = "e".repeat(64)
        val result = OneiosTool.parse(
            """{"ev":"ok","id":"1","cmd":"telemetry-sessions","sessions":[
                {"id":"session","runtime_version":null,"runtime_engine":null,"fingerprint":"$fingerprint"},
                {"id":"logs/xnuhost-42.log","runtime_version":"0.1.84","runtime_engine":"xnu"}
            ]}""",
        ) as OneiosTool.Event.Ok
        val sessions = requireNotNull(OneiosTool.telemetrySessions(result.raw))
        assertEquals(listOf("session", "logs/xnuhost-42.log"), sessions.map { it.id })
        val latest = sessions.first()
        assertNull(latest.runtimeEngine)
        val challenge = OneiosTrackerReport.Challenge("nonce", "sig", "expiry", 16)
        val keys = OneiosTool.reportAttestRequest(challenge, latest.id, latest.fingerprint).second
        assertEquals("session", keys["session_id"])
        assertEquals(fingerprint, keys["session_fingerprint"])
        val metrics = """{"duration_s":60,"runtime_version":"0.1.91","runtime_engine":"ikernel","fps":{"avg":55}}"""
        val runtime = requireNotNull(OneiosTelemetryCharts.performanceRuntime(metrics))
        assertEquals("ikernel", runtime.engine)
        val payload = OneiosTrackerReport.Payload(
            works = "", broken = "", changed = "", appVersion = "", runtimeVersion = runtime.version,
            deviceModel = "", metricsJson = metrics, attestationJson = """{"nonce":"nonce"}""",
        )
        val posted = JsonRead.parse(OneiosTrackerReport.telemetryJsonBody(payload).decodeToString()) as Map<*, *>
        assertEquals(metrics, posted["metrics"])
    }

    @Test fun historicalSessionSelectionNeverAcceptsArbitraryPathsAndPreservesChallengeFields() {
        val hash = "a".repeat(64)
        val list = OneiosTool.telemetrySessions(mapOf("sessions" to listOf(
            mapOf("id" to "session", "runtime_version" to "0.1.82", "fingerprint" to hash),
            mapOf("id" to "logs/xnuhost-42.log", "runtime_version" to "0.1.80", "runtime_engine" to "gunyah"),
            mapOf("id" to "logs/xnuhost-43.log", "runtime_version" to "0.1.80", "runtime_engine" to "invalid"),
            mapOf("id" to "../../private", "runtime_version" to "0.1.80"),
        )))
        assertEquals(listOf("session", "logs/xnuhost-42.log"), list?.map { it.id })
        assertEquals(listOf(null, "gunyah"), list?.map { it.runtimeEngine })
        val challenge = OneiosTrackerReport.Challenge("nonce", "sig", "expiry", 16)
        val legacy = OneiosTool.reportAttestRequest(challenge).second
        assertFalse(legacy.containsKey("performance_only"))
        val scoped = OneiosTool.reportAttestRequest(challenge, "session", hash).second
        assertEquals(legacy, scoped.filterKeys { it.startsWith("challenge_") })
        assertEquals( mapOf("session_id" to "session", "performance_only" to true, "session_fingerprint" to hash),
            scoped.filterKeys { !it.startsWith("challenge_") })
    }

    @Test fun acceptsFullAttestedSeriesAndNumericFaultDetails() {
        val fps = (0 until 300).joinToString(",") { """{"t":$it,"v":120}""" }
        val temp = (0 until 300).joinToString(",") { """{"t":$it,"soc":70,"case":40,"bat":35}""" }
        val metrics = """{"runtime_version":"0.1.82","duration_s":300,"fps":{"samples":[$fps]},"temp":{"samples":[$temp]},"faults":{"host_call_faults":2,"host_thread_faults":1}}"""
        assertEquals(OneiosTelemetryCharts.Runtime("0.1.82", null), OneiosTelemetryCharts.performanceRuntime(metrics))
        val charts = requireNotNull(OneiosTelemetryCharts.fromMetrics(metrics))
        assertEquals(listOf(300, 300, 300, 300), listOf(charts.fps, charts.soc, charts.case, charts.battery).map { it.size })
        assertEquals(charts, OneiosTelemetryCharts.fromCache(charts.encode()))
        assertNull(OneiosTelemetryCharts.performanceRuntime(metrics.replace(fps, """$fps,{"t":300,"v":120}""")))
        assertNull(OneiosTelemetryCharts.performanceRuntime(metrics.replace("\"host_thread_faults\":1", "\"first_panic\":\"private log\"")))
    }
}
