package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class OneiosTrackerReportTest {
    @Test
    fun aRawZipKeepsReportMetadataOutOfTheUploadBody() {
        val payload = OneiosTrackerReport.Payload("école", "wifi", "", "1.0", "0.1.82", "SM-S928B")
        val header = OneiosTrackerReport.rawMetadataHeader(payload)
        assertTrue(java.util.Base64.getDecoder().decode(header).contentEquals(OneiosTrackerReport.jsonBody(payload)))
        assertEquals(100_000_000L, OneiosTool.logBundleRequest().second["max_bytes"])
    }

    @Test
    fun multipartWritesTextFieldsBeforeFileAndExactContentLength() {
        val tmp = File.createTempFile("oneios-bundle-", ".zip")
        try {
            val zipBytes = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3, 4)
            tmp.writeBytes(zipBytes)
            val payload = OneiosTrackerReport.Payload(
                works = "boot, touch",
                broken = "Wi-Fi drops",
                changed = "updated to 0.1.72",
                appVersion = "0.5.135 (278)",
                runtimeVersion = "0.1.72 / iOS 27.2.1 (24B156)",
                deviceModel = "SM-S928B (e3q)",
                settings = listOf("display=drm", "display-hz=120"),
                redactions = mapOf("imei" to 1, "serial" to 4),
            )
            val (len, write) = OneiosTrackerReport.multipartBody("test-boundary", payload, tmp, "bundle.zip")
            val out = ByteArrayOutputStream()
            write(out)
            val bytes = out.toByteArray()
            assertEquals(len, bytes.size.toLong())
            val text = bytes.toString(Charsets.ISO_8859_1)
            val worksIdx = text.indexOf("name=\"works\"")
            val redactionsIdx = text.indexOf("name=\"redactions\"")
            val fileIdx = text.indexOf("name=\"file\"; filename=\"bundle.zip\"")
            assertTrue(worksIdx in 0 until fileIdx)
            assertTrue(redactionsIdx in 0 until fileIdx)
            assertTrue(text.contains("{\"imei\":1,\"serial\":4}"))
            assertTrue(text.contains("[\"display=drm\",\"display-hz=120\"]"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun parsesSubmittedReportAndErrors() {
        val ok201 = """{"report":{"id":42,"issue_number":180,"issue_url":"https://github.com/akshaynexus/OneiOS/issues/180","issue_state":"open","has_bundle":true}}"""
        val parsed = OneiosTrackerReport.parseSubmitResponse("https://hackios.appaiproxy.com", 201, ok201).getOrThrow()
        assertEquals(42, parsed.reportId)
        assertEquals("https://hackios.appaiproxy.com/reports/42", parsed.reportUrl)
        assertEquals(180, parsed.issueNumber)
        assertEquals("open", parsed.issueState)
        assertTrue(parsed.hasBundle)
        assertNull(parsed.warning)

        val ok202 = """{"report":{"id":43,"issue_number":null,"issue_url":"","issue_state":"unknown","has_bundle":false},"warning":"issue pending"}"""
        val pending = OneiosTrackerReport.parseSubmitResponse("https://hackios.appaiproxy.com/", 202, ok202).getOrThrow()
        assertEquals(43, pending.reportId)
        assertNull(pending.issueNumber)
        assertFalse(pending.hasBundle)
        assertEquals("issue pending", pending.warning)

        val err422 = """{"error":"bundle failed the identifier check","hint":"redact luhn-digit-run"}"""
        val failed = OneiosTrackerReport.parseSubmitResponse("https://hackios.appaiproxy.com", 422, err422)
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull()!!.message!!.contains("identifier check"))
    }

    @Test
    fun parsesReportStatusAndFormatsReferenceLine() {
        val json = """{"report":{"id":12,"issue_number":199,"issue_url":"https://github.com/akshaynexus/OneiOS/issues/199","issue_state":"completed","has_bundle":true,"broken_excerpt":"Audio stutters","created_at":"2026-12-11T05:00:00Z"}}"""
        val status = OneiosTrackerReport.parseReportStatus("https://hackios.appaiproxy.com", json).getOrThrow()
        assertEquals(12, status.reportId)
        assertEquals(199, status.issueNumber)
        assertEquals("completed", status.issueState)
        assertEquals("2026-12-11", status.createdAt)
        assertEquals(
            "Report #12 (GitHub #199): https://hackios.appaiproxy.com/reports/12",
            OneiosTrackerReport.referenceLine(12, "https://hackios.appaiproxy.com", 199),
        )
        assertEquals(
            "Report #12: https://hackios.appaiproxy.com/reports/12",
            OneiosTrackerReport.referenceLine(12, "https://hackios.appaiproxy.com/", null),
        )
    }

    @Test
    fun jsonBodyForTextOnlyReport() {
        val payload = OneiosTrackerReport.Payload(
            works = "boot",
            broken = "camera \"freezes\"\nline2",
            changed = "",
            appVersion = "0.5.135",
            runtimeVersion = "0.1.72",
            deviceModel = "SM-S928B",
            settings = listOf("display=drm"),
        )
        val parsed = JsonRead.parse(OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8)) as Map<*, *>
        assertEquals("boot", parsed["works"])
        assertEquals("camera \"freezes\"\nline2", parsed["broken"])
        assertNull(parsed["changed"])
        assertEquals(listOf("display=drm"), parsed["settings"])
    }

    @Test
    fun telemetryWorthSendingNeedsARunSessionWithSamples() {
        assertFalse(OneiosTrackerReport.telemetryWorthSending(null))
        assertFalse(OneiosTrackerReport.telemetryWorthSending(""))
        assertFalse(OneiosTrackerReport.telemetryWorthSending("not json"))
        // A phone without a session log: zero duration, no averages.
        assertFalse(OneiosTrackerReport.telemetryWorthSending("""{"duration_s":0,"fps":{"avg":null},"temp":{"soc_max_c":null}}"""))
        assertFalse(OneiosTrackerReport.telemetryWorthSending("""{"duration_s":120,"fps":{"avg":null},"temp":{},"battery":{}}"""))
        assertTrue(OneiosTrackerReport.telemetryWorthSending("""{"duration_s":120,"fps":{"avg":58.4}}"""))
        assertTrue(OneiosTrackerReport.telemetryWorthSending("""{"duration_s":120,"temp":{"soc_max_c":47.5}}"""))
        assertTrue(OneiosTrackerReport.telemetryWorthSending("""{"duration_s":120,"battery":{"discharge_avg_ma":820}}"""))
    }

    @Test
    fun telemetryBodyKeepsMetricsAndAttestationAsExactStringsAndNoFreeText() {
        val metrics = """{"duration_s":120,"fps":{"avg":58.4}}"""
        val att = """{"nonce":"abc","counter":7}"""
        val payload = OneiosTrackerReport.Payload(
            works = "should not be sent",
            broken = "should not be sent",
            changed = "",
            appVersion = "0.5.140 (290)",
            runtimeVersion = "v0.1.80 / iOS 27.2.1 (24B156)",
            deviceModel = "SM-S928B (e3q)",
            settings = listOf("display-hz=120"),
            metricsJson = metrics,
            attestationJson = att,
        )
        val body = String(OneiosTrackerReport.telemetryJsonBody(payload), Charsets.UTF_8)
        val parsed = JsonRead.parse(body) as Map<*, *>
        assertEquals(metrics, parsed["metrics"])
        assertEquals(att, parsed["attestation"])
        assertEquals("0.5.140 (290)", parsed["app_version"])
        assertEquals(listOf("display-hz=120"), parsed["settings"])
        assertFalse(body.contains("should not be sent"))
        assertNull(parsed["works"])
    }

    @Test
    fun telemetryResponseParsesStoredDuplicateAndErrors() {
        val stored = OneiosTrackerReport.parseTelemetryResponse(201, """{"session":{"id":42}}""").getOrThrow()
        assertEquals(42, stored.sessionId)
        assertFalse(stored.duplicate)
        val dup = OneiosTrackerReport.parseTelemetryResponse(200, """{"session":{"id":42},"duplicate":true}""").getOrThrow()
        assertTrue(dup.duplicate)
        val err = OneiosTrackerReport.parseTelemetryResponse(429, """{"error":"rate limited","hint":"later"}""")
        assertEquals("rate limited: later", err.exceptionOrNull()?.message)
        assertTrue(OneiosTrackerReport.parseTelemetryResponse(201, "{}").isFailure)
    }
}
