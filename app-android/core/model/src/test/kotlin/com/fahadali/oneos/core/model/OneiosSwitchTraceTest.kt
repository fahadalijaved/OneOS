package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosSwitchTraceTest {
    private val start = requireNotNull(OneiosSwitchTrace.attempt(listOf("switch-attempt 1794300000.401 3729")))
    private val marker = "| === OneOS switch attempt ${start.id} ==="

    @Test fun validatesTheReceiptAndRejectsOldOrUnframedFailures() {
        assertEquals("3729", start.offset)
        for (bad in listOf("1 2", "1.2 -1", "1.2 3;id", "1.2 99999999999999999999")) {
            assertNull(OneiosSwitchTrace.attempt(listOf("switch-attempt $bad")))
        }
        assertNull(OneiosSwitchTrace.attempt(listOf("switch-attempt 1.2 4", "switch-attempt 1.2 5")))
        val trace = OneiosSwitchTrace(start)
        assertNull(trace.accept("| === OneOS switch attempt 1794300000.400 ==="))
        assertNull(trace.accept("| PREFLIGHT REFUSED: old problem"))
        assertNull(trace.accept(marker))
        assertNull(trace.accept("PREFLIGHT REFUSED: not a log record"))
        assertNull(trace.accept("| @@OK switch"))
        assertNull(trace.accept("| Baseline: boot private, SELinux Enforcing"))
        assertTrue(trace.accept("| === OneOS app switch 2026-12-15 ... ===")!!.ended)
        assertNull(trace.accept("| PREFLIGHT REFUSED: next attempt"))
    }

    @Test fun showsPreparationAndLateRefusalEvenWhenLaunchSucceeded() {
        val trace = OneiosSwitchTrace(start, "privateKey")
        trace.accept(marker)
        val preparing = trace.accept("| CHECKING: Preparing iKernel and guest services. Keep One UI running…")!!
        assertFalse(preparing.ended)
        val failed = trace.accept("| PREFLIGHT REFUSED: not enough space token=privateKey")!!
        assertTrue(failed.ended && !failed.launched)
        assertTrue(failed.failure!!.contains("not enough space"))
        assertFalse(failed.toString().contains("privateKey"))
        assertEquals(2, failed.lines.size)
        assertNull(trace.accept("| !!! Switch launcher exited with status 2"))
    }

    @Test fun limitsHistoryAndRecognisesFrameworkStopAndLaunch() {
        val trace = OneiosSwitchTrace(start)
        trace.accept(marker)
        repeat(50) { trace.accept("| CHECKING: Stage $it") }
        val stop = trace.accept("| === [3/5] 21:53:01 Stopping the One UI framework ===")!!
        assertEquals(24, stop.lines.size)
        assertTrue(stop.lines.last().contains("Stopping the One UI framework"))
        assertFalse(stop.launched)
        val result = trace.accept("| === ONEIOS SESSION LAUNCHED ===")!!
        assertTrue(result.ended && result.launched)
        assertNull(result.failure)
    }

    @Test fun noSessionDumpInFailureText() {
        for (record in listOf("!!! xnuhost did not start after 5 s; the last lines of /foo: private",
            "!!! The way back to One UI could not be armed", "nsenter: permission denied", "!!! Switch launcher exited with status 1")) {
            val trace = OneiosSwitchTrace(start)
            trace.accept(marker)
            val failure = trace.accept("| $record")!!.failure!!
            assertFalse("private" in failure)
        }
    }

    @Test fun extractionCountsReplacePreviousSampleAndResetForTheNextVolume() {
        val trace = OneiosSwitchTrace(start)
        trace.accept(marker)
        assertNull(trace.accept("| progress 100 99"))
        trace.accept("| step system")
        trace.accept("| progress 512 1")
        val system = trace.accept("| progress 64000000 222")!!
        assertEquals(2, system.lines.size)
        assertTrue("64 MB · 222 files" in system.lines.last())
        assertNull(trace.accept("| progress 1234 /private/path"))
        trace.accept("| step cryptex")
        val next = trace.accept("| progress 1024 2")!!
        assertTrue("cryptex" in next.lines.last() && "2 files" in next.lines.last())
        trace.accept("| step cache")
        assertNull(trace.accept("| progress 1234 2345"))
        assertFalse(trace.accept("| step done")!!.launched)
    }
}
