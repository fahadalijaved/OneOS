package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosReportDraftTest {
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
