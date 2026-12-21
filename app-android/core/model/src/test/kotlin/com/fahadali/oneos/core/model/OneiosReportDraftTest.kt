package com.fahadali.oneos.core.model

import com.fahadali.oneos.core.model.OneiosReportDraft.DeviceCheck
import com.fahadali.oneos.core.model.OneiosReportDraft.GpuResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosReportDraftTest {
    @Test
    fun deviceTestsNeedExplicitObservationsAndNeverGuessAcceleration() {
        assertTrue(runCatching {
            OneiosReportDraft.deviceTest("SM8650", "pineapple", "qcom", emptySet(), GpuResult.UNKNOWN)
        }.isFailure)
        val partial = OneiosReportDraft.deviceTest(
            "SM8650", "pineapple", "qcom", setOf(DeviceCheck.DISPLAY, DeviceCheck.TOUCH), GpuResult.UNKNOWN,
        )
        assertTrue(partial.deviceTest)
        assertEquals(OneiosReportDraft.ProblemStatus.READY, OneiosReportDraft.problemStatus(partial.broken))
        assertTrue(partial.broken.startsWith("[Device support]"))
        assertTrue("Display: passed" in partial.works && "Touch: passed" in partial.works)
        assertTrue("Home Screen: unconfirmed" in partial.works && "Return to Android: unconfirmed" in partial.works)
        assertTrue("GPU: unknown" in partial.works)
        assertFalse("verified" in partial.works)
        assertTrue("software rendering only" in OneiosReportDraft.deviceTest(
            "", "", "", setOf(DeviceCheck.BOOT), GpuResult.SOFTWARE,
        ).works)
    }

    @Test
    fun deviceTestDetailsSurviveEditingAndBothReportRoutes() {
        val versions = OneiosReportDraft.deviceTestVersions(OneiosBugReport.Versions(
            "0.5.217", 346, "SM-A576B", "a57x", "17", "CP2A.260605.016", "0.1.112",
            imageBuild = "24B156", engine = "ikernel",
        ))
        val draft = OneiosReportDraft.deviceTest(
            "s5e8865", "erd8865", "exynos", DeviceCheck.entries.toSet(), GpuResult.ACCELERATED,
            automatic = true, panel = "1080x2340 at 120 Hz",
        ).copy(changed = "Tested at 60 Hz")
        val preview = draft.markdown(versions, listOf("display-hz=60"))
        assertTrue("### Device support request" in preview && "### Device test results" in preview)
        assertFalse("What’s broken" in preview)
        val payload = OneiosTrackerReport.payloadFrom(
            versions, listOf("display-hz=60"), draft.works, draft.broken, draft.changed,
        )
        val body = OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8)
        for (content in listOf(preview, body)) {
            for (field in listOf(
                "[Device support]", "SM-A576B", "a57x", "Android 17", "0.1.112", "24B156", "ikernel",
                "SoC: s5e8865", "Board: erd8865", "Hardware: exynos", "Return to Android: passed",
                "Current profile: automatic", "Android display mode: 1080x2340 at 120 Hz",
                "GPU: hardware acceleration verified", "Tested at 60 Hz", "display-hz=60",
            )) assertTrue(field, field in content)
        }
    }

    @Test
    fun deviceTestRejectsUnsafeBuildPropertiesInThePreviewAndTracker() {
        val versions = OneiosReportDraft.deviceTestVersions(OneiosBugReport.Versions(
            "1", 1, "Phone\r\n# secret", "[secret](https://example.com)", "17", "secret@example.com",
            statusKnown = false,
        ))
        val draft = OneiosReportDraft.deviceTest(
            "secret\n- Boot: passed", "123456789012345", "secret" + "a".repeat(100),
            setOf(DeviceCheck.TOUCH), GpuResult.UNKNOWN,
        )
        val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), draft.works, draft.broken, "")
        for (content in listOf(draft.markdown(versions, emptyList()), OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8))) {
            assertTrue("SoC: unknown" in content && "Board: unknown" in content && "Hardware: unknown" in content)
            assertFalse("secret" in content || "123456789012345" in content || "example.com" in content)
        }
    }

    @Test
    fun knownAppleIssuesNeedEditingBeforePreview() {
        assertEquals(OneiosReportDraft.ProblemStatus.EMPTY, OneiosReportDraft.problemStatus(" \n"))
        for (problem in listOf(
            "Apple ID verification fails", "appleid login fails", "Apple-Account sign-in hangs",
            "Stuck on FAIRPLAY", "fair play fails", "Fair-Play setup stalls",
            "Wi-Fi drops after boot. Apple\u00a0ID verification also fails.",
            "Speaker is silent; FairPlay fails too.",
        )) {
            assertEquals(problem, OneiosReportDraft.ProblemStatus.KNOWN_APPLE_ISSUE, OneiosReportDraft.problemStatus(problem))
        }
        for (problem in listOf("Wi-Fi drops after boot.", "Speaker is silent", "Apple Maps crashes", "unfairplayback")) {
            assertEquals(problem, OneiosReportDraft.ProblemStatus.READY, OneiosReportDraft.problemStatus(problem))
        }
    }

    @Test
    fun selectedLogsReportTheirOwnVersionNumbersWithoutCopyingLogText() {
        val file = java.io.File.createTempFile("report-", ".zip")
        try {
            val line = "[ 50655.387] xnuhost I versions: runtime 0.1.92 (git [mac:1]), " +
                "kernel xnu-12377.121.6-ios-27.2.1-24B156-[mac:2], kernel.kc [mac:3], " +
                "image iOS 27.2.1 24B156 format 1, app versionCode 312, engine ikernel"
            java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, text) in listOf(
                    "report.md" to line,
                    "xnuhost-session.log" to "private\n$line\n",
                    "xnuhost-1234.log" to line.replace("0.1.92", "0.1.90"),
                    "xnuhost-1000.log" to "no header",
                )) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            assertEquals(listOf(
                "latest-runtime=0.1.92 / iOS 27.2.1 (24B156) / XNU 12377.121.6 / app 312 / ikernel",
                "log-2-runtime=0.1.90 / iOS 27.2.1 (24B156) / XNU 12377.121.6 / app 312 / ikernel",
                "log-3-versions=unknown",
            ), OneiosReportDraft.sessionVersions(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun aProblemIsRequiredWithOrWithoutLogsAndOtherFieldsAreOptional() {
        val versions = OneiosBugReport.Versions("0.5.183", 312, "SM-S928B", "e3q", "16", "BUILD")
        for (invalid in listOf("", "   ", "\n\t", "\u00a0")) {
            assertFalse(OneiosReportDraft.hasProblem(invalid))
            assertTrue(runCatching { OneiosReportDraft.markdown(versions, emptyList(), "Boots", invalid, "Updated") }.isFailure)
            val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), "Boots", invalid, "Updated")
            assertTrue(runCatching { OneiosTrackerReport.jsonBody(payload) }.isFailure)
            assertTrue(runCatching { OneiosTrackerReport.rawMetadataHeader(payload) }.isFailure)
        }
        val draft = OneiosReportDraft.markdown(versions, emptyList(), "  ", " Weather freezes ", "")
        assertTrue(draft.contains("Weather freezes"))
        assertFalse(draft.contains("What works"))
        assertFalse(draft.contains("What changed"))
    }

    @Test
    fun installedVersionsAppearInDraftAndBothTrackerFormatsEvenWithoutSettings() {
        val kernel = "xnu-12377.121.6-ios-27.2.1-24B156-529782de4370"
        val versions = OneiosBugReport.Versions(
            "0.5.183", 312, "SM-S928B", "e3q", "16", "BUILD", "0.1.92", "24B156", "24B156",
            kernel, "xnu-other", "ikernel", "2", 36, OneiosBugReport.hostKernelRelease("6.1.118-android14-private"),
        )
        val draft = OneiosReportDraft.markdown(versions, emptyList(), "", "Weather freezes", "")
        val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), "", "Weather freezes", "")
        val body = OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8)
        val attached = java.util.Base64.getDecoder().decode(OneiosTrackerReport.rawMetadataHeader(payload))
        assertEquals(body, attached.toString(Charsets.UTF_8))
        assertFalse(body.contains("\"works\""))
        assertTrue("current installation" in draft && "versions:" in draft)
        assertTrue("Current:" in body)
        for (text in listOf(draft, body)) {
            for (value in listOf("OneOS 0.5.183 (versionCode 312)", "0.1.92", "iOS 27.2.1 (24B156)", kernel,
                "xnu-other", "ikernel", "SM-S928B", "e3q", "Android 16", "BUILD", "6.1.118-android14")) {
                assertTrue(value, value in text)
            }
            assertFalse("private" in text)
        }
        val telemetry = OneiosTrackerReport.payloadFrom(versions, emptyList(), "", "", "", metricsJson = "{}")
        assertEquals("0.5.183 (312)", telemetry.appVersion)
        assertEquals("0.1.92", telemetry.runtimeVersion)
        assertTrue(telemetry.settings.isEmpty())
    }

    @Test
    fun anUnknownInstallationNeverDefaultsToTheRecommendedImage() {
        val unknown = OneiosBugReport.Versions("1", 1, "phone", "device", "16", "build", statusKnown = false)
        assertEquals("unknown", unknown.imageLabel)
        assertEquals("unknown", unknown.runtimeLabel)
        assertEquals("iOS 16.5 (20F66)", unknown.copy(imageBuild = "20F66").imageLabel)
        assertEquals("iOS 27.0.1 (24A446)", unknown.copy(imageBuild = "24A446").imageLabel)
        assertEquals("iOS unknown (99Z999)", unknown.copy(imageBuild = "99Z999").imageLabel)
    }

    @Test
    fun publicReportUsesOnlyAllowlistedSwitchesAndValues() {
        val conf = OneiosConf.Show(
            path = "/data/private/device-id",
            text = "identity-imei=private",
            set = mapOf("display" to "drm", "identity-imei" to "private", "gpu-level" to "deadline",
                "scale" to "3", "display-hz" to "secret-here", "sensors-hz" to "99999999", "boot-args-add" to "not-public"),
            bootArgsAdd = mapOf("oneios-screenrec" to "1", "oneios-prewarm" to "account-secret", "token" to "not-public"),
            unknown = emptyList(),
            errors = emptyList(),
        )
        val settings = OneiosReportDraft.settings(conf)
        assertEquals(listOf("display=drm", "gpu-level=deadline", "scale=3", "oneios-screenrec=1"), settings)
        assertEquals(emptyList<String>(), OneiosReportDraft.settings(conf.copy(errors = listOf(OneiosConf.LineError(1, "private")))))
        val versions = OneiosBugReport.Versions("1", 1, "TestPhone", "test", "17", "test-build", "1", "27", "test-ios")
        val draft = OneiosReportDraft.markdown(versions, settings, "Boots", "Gets warm", "Since last week")
        for (expected in listOf("TestPhone", "iOS 27", "Boots", "Gets warm", "Since last week", "gpu-level=deadline"))
            assertTrue(expected, expected in draft)
        for (secret in listOf("identity-imei", "private", "secret-here", "account-secret", "not-public"))
            assertFalse(secret, secret in draft)
    }

    @Test
    fun validatesIssueNumbersAndBoundsLocalHistory() {
        assertEquals(153, OneiosReportDraft.issueNumber(" #153 "))
        for (invalid in listOf("", "0", "-5", "5/../foo", "1?access_token=x", "1234567890")) {
            assertNull(invalid, OneiosReportDraft.issueNumber(invalid))
        }
        assertEquals(listOf(5, 1, 2, 3, 4, 6, 7, 8), OneiosReportDraft.rememberIssue((1..10).toList(), 5))
    }

    @Test
    fun sanitizedConfSettingsIncludesAllOperationalArgsAndStripsAllIdentityAndSecrets() {
        val conf = OneiosConf.Show(
            path = "/data/local/tmp/oneios/config/xnuhost.conf",
            text = "",
            set = mapOf(
                "engine" to "ikernel",
                "session-mode" to "takeover",
                "ikernel-features" to "-port-limit,-frame-hint",
                "ikernel-hdr" to "1",
                "display-hz" to "120",
                "ram" to "8G",
                "sensors" to "auto",
                "oneios-hid-lock-key-delay" to "0",
                // All of the following MUST be stripped:
                "identity" to "/data/local/tmp/id",
                "identity-serial" to "C02FAKE12345",
                "identity-mlb" to "C02MLB12345678901",
                "identity-imei" to "352099001761481",
                "identity-ecid" to "0x1234567890abcdef",
                "identity-model" to "iPhone18,2",
                "identity-udid-version" to "2",
                "identity-production-fuses" to "1",
                "ios16-serial" to "F2LSECRET999",
                "keystore-tee-alias" to "secret_alias_1",
                "host-props" to "/storage/emulated/0/props.txt",
                "host-root" to "/data/user/0/me",
                "ikernel-carplay-display-uuid" to "123e4567-e89b-12d3-a456-426614174000",
                "custom-email" to "owner@example.com",
            ),
            bootArgsAdd = mapOf(
                "oneios-screenrec" to "1",
                "oneios-hid-lock-key-delay" to "0",
                "identity-serial" to "LEAKED",
            ),
            unknown = emptyList(),
            errors = emptyList(),
        )
        val settings = OneiosReportDraft.sanitizedConfSettings(conf)
        for (expected in listOf(
            "engine=ikernel",
            "session-mode=takeover",
            "ikernel-features=-port-limit,-frame-hint",
            "ikernel-hdr=1",
            "display-hz=120",
            "ram=8G",
            "sensors=auto",
            "oneios-hid-lock-key-delay=0",
            "boot-args-add=oneios-hid-lock-key-delay=0 oneios-screenrec=1",
        )) {
            assertTrue("missing $expected in $settings", expected in settings)
        }
        val joined = settings.joinToString("\n")
        for (forbidden in listOf(
            "identity", "C02FAKE", "C02MLB", "352099001761481", "1234567890abcdef",
            "F2LSECRET", "secret_alias", "host-props", "host-root", "carplay-display-uuid",
            "owner@example.com", "LEAKED",
        )) {
            assertFalse("leaked $forbidden in $joined", forbidden in joined)
        }

        // Plain-text fallback works the same way.
        val plain = OneiosConf.Show.plain(
            """
            # comment
            engine=ikernel
            ikernel-features=-queued-present
            identity-serial=SECRET123
            boot-args-add=oneios-prewarm=1 serial=BAD
            """.trimIndent(),
        )
        val plainSettings = OneiosReportDraft.sanitizedConfSettings(plain)
        assertTrue("engine=ikernel" in plainSettings)
        assertTrue("ikernel-features=-queued-present" in plainSettings)
        assertTrue("boot-args-add=oneios-prewarm=1" in plainSettings)
        assertFalse(plainSettings.joinToString("\n").contains("SECRET123"))
        assertFalse(plainSettings.joinToString("\n").contains("BAD"))
    }

    @Test
    fun prefillFromFailureFormatsSanitizedOperationDetails() {
        val failure = OneiosFailure(
            step = "Gunyah setup",
            reason = "crosvm exited with code 1 at /storage/emulated/0/secret.bin",
            advice = "Check Gunyah logs",
            detail = "token=mysecretvalue123456",
        )
        val prefill = OneiosReportDraft.prefillFromFailure(failure, secret = "mysecretvalue123456")
        assertTrue(prefill.broken.contains("Operation failed: Gunyah setup"))
        assertTrue(prefill.broken.contains("Error: crosvm exited"))
        assertFalse(prefill.broken.contains("/storage/emulated/0/secret.bin"))
        assertFalse(prefill.broken.contains("mysecretvalue123456"))
    }
}
