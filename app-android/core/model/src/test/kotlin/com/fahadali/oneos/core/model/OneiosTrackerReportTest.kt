package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosTrackerReportTest {
    @Test
    fun aRawZipKeepsReportMetadataOutOfTheUploadBody() {
        val payload = OneiosTrackerReport.Payload("école", "wifi", "", "1.0", "0.1.82", "SM-S928B")
        val header = OneiosTrackerReport.rawMetadataHeader(payload)
        assertTrue(java.util.Base64.getDecoder().decode(header).contentEquals(OneiosTrackerReport.jsonBody(payload)))
        val challenge = OneiosTrackerReport.Challenge("nonce", "sig", "expiry", 16)
        assertEquals(100_000_000L, OneiosTool.logBundleRequest(challenge = challenge).second["max_bytes"])
        assertEquals(Long.MAX_VALUE, OneiosTool.logBundleRequest().second["max_bytes"])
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
        assertEquals(429, (err.exceptionOrNull() as? OneiosTrackerReport.TelemetryHttpError)?.status)
        assertTrue(OneiosTrackerReport.parseTelemetryResponse(201, "{}").isFailure)
    }

    @Test
    fun longNotesAreCutWithoutSplittingAnEmoji() {
        val note = "a".repeat(OneiosTrackerReport.MAX_TEXT - 1) + "\uD83D\uDE00tail"
        val p = OneiosTrackerReport.payloadFrom(
            OneiosBugReport.Versions("OneOS", 1, "SM-S928B", "e3q", "16", "BUILD"), emptyList(), note, "", "",
        )
        assertEquals(OneiosTrackerReport.MAX_TEXT - 1, p.works.length)
        assertFalse(Character.isHighSurrogate(p.works.last()))
        assertEquals("ab", OneiosTrackerReport.clip("ab", 5))
        assertEquals("a\uD83D\uDE00", OneiosTrackerReport.clip("a\uD83D\uDE00b", 3))
        assertEquals("a", OneiosTrackerReport.clip("a\uD83D\uDE00b", 2))
    }

    @Test
    fun anOldRuntimesUnredactableLogRefusalIsRecognised() {
        assertTrue(
            OneiosTrackerReport.logsNeedRuntimeUpdate(
                "xnuhost-session.log cannot be safely redacted as a distinct UTF-8 log; nothing uploaded",
            ),
        )
        assertFalse(OneiosTrackerReport.logsNeedRuntimeUpdate("Tracker answered HTTP 500"))
        assertFalse(OneiosTrackerReport.logsNeedRuntimeUpdate(null))
    }

    @Test
    fun httpErrorsSayWhatTheTrackerAnswered() {
        assertEquals("expired: ask again", OneiosTrackerReport.httpError(403, """{"error":"expired","hint":"ask again"}"""))
        assertEquals("Tracker answered HTTP 502", OneiosTrackerReport.httpError(502, "<html>bad gateway</html>"))
        assertEquals("Tracker answered HTTP 404", OneiosTrackerReport.httpError(404, null))
    }

    @Test
    fun privateProfileAndSessionInfoSerializeForReportsAndStandaloneEndpoint() {
        val versions = OneiosBugReport.Versions(
            "0.5.221", 351, "SM-F976B", "q8q", "17", "BUILD", "0.1.114",
            imageBuild = "24C69", engine = "ikernel", sessionAbi = "1", androidSdk = 36,
            hostKernel = "6.6.30-android15",
        )
        val profileInfo = OneiosReportDraft.privateProfileInfo(
            hostInfo = "host-info: device=automatic takeover=untested engine=ikernel metal=required " +
                "form-factor=fold-book base=galaxy-fold7 base-by=fold-family gpu-probe=kgsl-adreno " +
                "udmabuf=yes panel=2504x2256 panels=DSI-1:2504x2256,DSI-2:1080x2520 backend=samsung " +
                "haptics=treble ram-mib=11470 isa=armv8.3+-pac soc=SM8850 platform=canoe " +
                "backlight=panel0-backlight:13510 wifi=wlan0 touch=sec_touchscreen,sec_touchscreen2",
            automatic = true,
            facts = OneiosReportDraft.HardwareFacts(
                manufacturer = "samsung",
                brand = "samsung",
                model = "SM-F976B",
                device = "q8q",
                board = "canoe",
                hardware = "qcom",
                soc = "SM8850",
                ramMib = 11470L,
                vulkanVersion = "1.3.279",
                vulkanLevel = 1,
                displays = listOf("2504x2256@120Hz/420dpi", "1080x2520@120Hz"),
            ),
            safeDefaults = listOf("hw-backend-haptics=treble", "hw-backend-fallback=1", "identity-serial=LEAK"),
        )
        val sessionInfo = OneiosReportDraft.privateSessionInfo(
            versions = versions,
            staged = true,
            lastReturn = "inplace",
            activeSwitches = listOf("auto-base=galaxy-fold7", "display-hz=120"),
            deviceChecks = OneiosReportDraft.DeviceCheck.entries.toSet(),
            gpuResult = OneiosReportDraft.GpuResult.ACCELERATED,
        )

        // Private sidecar inside POST /api/reports metadata header.
        val reportPayload = OneiosTrackerReport.payloadFrom(
            versions = versions,
            settings = listOf("display-hz=120"),
            works = "Boots",
            broken = "Touch inverted on inner panel",
            changed = "",
            attestationJson = """{"version":1,"nonce":"n","counter":3}""",
            profileInfo = profileInfo,
            sessionInfo = sessionInfo,
        )
        val reportJson = JsonRead.parse(OneiosTrackerReport.jsonBody(reportPayload).toString(Charsets.UTF_8)) as Map<*, *>
        val repProfile = reportJson["profile_info"] as Map<*, *>
        assertEquals("automatic", repProfile["device"])
        assertEquals("fold-book", repProfile["form_factor"])
        assertEquals("galaxy-fold7", repProfile["base"])
        assertEquals("fold-family", repProfile["base_by"])
        assertEquals(true, repProfile["udmabuf"])
        assertEquals(11470L, (repProfile["ram_mib"] as Number).toLong())
        assertEquals(listOf("DSI-1:2504x2256", "DSI-2:1080x2520"), repProfile["panels"])
        assertEquals(listOf("sec_touchscreen", "sec_touchscreen2"), repProfile["touch"])
        assertEquals(listOf("hw-backend-haptics=treble", "hw-backend-fallback=1"), repProfile["safe_defaults"])
        assertFalse(repProfile.toString().contains("LEAK"))
        val repSession = reportJson["session_info"] as Map<*, *>
        assertEquals(true, repSession["staged"])
        assertEquals("inplace", repSession["last_return"])
        assertEquals(listOf("display-hz=120"), repSession["active_switches"])
        assertEquals("accelerated", repSession["gpu_result"])
        assertEquals(mapOf("boot" to true, "display" to true, "touch" to true, "return" to true), repSession["device_checks"])

        // Standalone POST /api/device-profiles requires non-blank PoW attestation.
        assertTrue(runCatching {
            OneiosTrackerReport.deviceProfileJsonBody(
                OneiosTrackerReport.deviceProfilePayloadFrom(
                    kind = OneiosTrackerReport.ProfileKind.SESSION_PROFILE,
                    versions = versions,
                    attestationJson = "",
                    profileInfo = profileInfo,
                    sessionInfo = sessionInfo,
                ),
            )
        }.isFailure)

        val standalone = OneiosTrackerReport.deviceProfilePayloadFrom(
            kind = OneiosTrackerReport.ProfileKind.SESSION_PROFILE,
            versions = versions,
            attestationJson = """{"version":1,"nonce":"n","bundle_sha256":"abc","counter":9}""",
            redactions = mapOf("serial" to 1),
            profileInfo = profileInfo,
            sessionInfo = sessionInfo,
        )
        val header = OneiosTrackerReport.rawProfileHeader(standalone)
        val decoded = String(java.util.Base64.getDecoder().decode(header), Charsets.UTF_8)
        val parsed = JsonRead.parse(decoded) as Map<*, *>
        assertEquals("session_profile", parsed["kind"])
        assertEquals("""{"version":1,"nonce":"n","bundle_sha256":"abc","counter":9}""", parsed["attestation"])
        assertEquals(1L, ((parsed["redactions"] as Map<*, *>)["serial"] as Number).toLong())
        assertEquals("galaxy-fold7", (parsed["profile_info"] as Map<*, *>)["base"])
        assertEquals("inplace", (parsed["session_info"] as Map<*, *>)["last_return"])

        // Parse 201 verified response and 422 rejection.
        val ok = OneiosTrackerReport.parseDeviceProfileResponse(
            201,
            """{"profile":{"id":77,"boot_verified":true,"has_bundle":true,"bundle_sha256":"abc"},"verification":{"boot_verified":true,"returned_cleanly":true,"runtime_version":"0.1.114","runtime_engine":"ikernel","warnings":["note1"]}}""",
        ).getOrThrow()
        assertEquals(77, ok.profileId)
        assertTrue(ok.bootVerified)
        assertTrue(ok.returnedCleanly)
        assertTrue(ok.hasBundle)
        assertEquals("0.1.114", ok.runtimeVersion)
        assertEquals("ikernel", ok.runtimeEngine)
        assertEquals(listOf("note1"), ok.warnings)

        val rejected = OneiosTrackerReport.parseDeviceProfileResponse(
            422,
            """{"error":"boot not verified","hint":"boot iOS first"}""",
        )
        assertTrue(rejected.isFailure)
        assertEquals("boot not verified: boot iOS first", rejected.exceptionOrNull()?.message)
    }
}
