package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.AppInfo
import com.fahadali.oneos.core.model.Redactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

/** Logs shared while the session runs (docs/guest-live-spec.md 2.2): their outcome, their bundle and their trim. */
class LiveLogsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun at(s: String) = LocalDateTime.parse(s)

    @Test
    fun liveEndWindowIsTenMinutesBeforeTheNewestLine() {
        val log = "=== OneOS session 2026-12-20 14:00:00 epoch 1 ===\n" +
            "Sun Dec 20 14:20:00 CET 2026 guest requested a soft reboot (ksud:soft-reboot) after 1200s\n"
        // The soft reboot line is no end: the end is the newest captured line.
        val w = LogTrim.windows(log, at("2026-12-20T14:45:00"), LogTrim.LIVE_BEFORE_END)!!
        assertEquals(LogTrim.Window(at("2026-12-20T14:35:00"), at("2026-12-20T14:45:30")), w[1])
        assertEquals(LogTrim.Window(at("2026-12-20T14:43:00"), at("2026-12-20T14:45:30")), LogTrim.windows(log, at("2026-12-20T14:45:00"))!![1])
        // A real return still ends it.
        val ret = log + "Sun Dec 20 14:30:00 CET 2026 guest requested 'app:app' after 1800s, returning to One UI\n"
        assertEquals(at("2026-12-20T14:30:30"), LogTrim.windows(ret, at("2026-12-20T14:45:00"))!![1].to)
    }

    @Test
    fun liveOutcomeAndBundle() {
        val o = ReturnOutcome(OutcomeKind.LIVE, 125, null, null)
        assertTrue(o.detail("Hello UI 17").contains("while it was running"))
        assertTrue(!OutcomeKind.LIVE.good)
        val folder = File(tmp.root, "oneos-logs-0123456789abcdef-L2").apply { mkdirs() }
        File(folder, "capture").mkdirs()
        File(folder, "capture/live_logcat.txt").writeText("12-20 14:00:00.000  1  1 I x: y\n")
        val zip = LogBundle.build(
            LogBundleInput(
                AppInfo("com.fahadali.oneos", "0.5.70", 222, "OneOS"), "0123456789abcdef", "2026-12-20T14:00:00+01:00",
                "a36", null, null, false, o, "a".repeat(64), "b".repeat(64), emptyList(), 0, live = true,
            ),
            folder, Redactor.forBundle(), LogStats(),
        )
        assertEquals("oneos-logs-0123456789abcdef-L2.zip", zip.name)
        val report = File(folder, LogBundle.REPORT).readText()
        assertTrue(report, report.contains("\"live\": true"))
        assertTrue(report, report.contains("\"kind\": \"LIVE\""))
        assertTrue(File(folder, LogBundle.SUMMARY).readText().contains("Shared while the session was running"))
    }
}
