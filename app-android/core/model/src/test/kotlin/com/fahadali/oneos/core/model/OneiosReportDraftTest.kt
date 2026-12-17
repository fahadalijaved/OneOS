package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosReportDraftTest {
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
}
