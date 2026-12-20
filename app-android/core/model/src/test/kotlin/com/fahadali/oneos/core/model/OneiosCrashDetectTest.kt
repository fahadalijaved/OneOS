package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosCrashDetectTest {
    private val now = 1_765_000_000L

    @Test
    fun ignoresCleanUserReturnsAndOpenSessions() {
        val cleanLog = OneiosLogFile(
            id = OneiosLogs.SESSION,
            bytes = 4096,
            modified = now - 30,
            tail = listOf(
                "[  10.000] xnuhost I stopping: the guest asked to return (reason 3, code 0)",
                "[  10.100] xnuhost I exit 0",
            ),
        )
        assertNull(OneiosCrashDetect.detect("inplace", null, OneiosLogs.Listing(false, listOf(cleanLog)), nowEpochSec = now))
        assertNull(OneiosCrashDetect.detect("inplace", null, OneiosLogs.Listing(true, listOf(cleanLog)), nowEpochSec = now))

        val keysLog = OneiosLogFile(
            id = OneiosLogs.SESSION,
            bytes = 4096,
            modified = now - 30,
            tail = listOf(
                "[  20.000] xnuhost I stopping: signal 15 (reason 0, code 0)",
                "[  20.100] xnuhost I exit 0",
            ),
        )
        assertNull(OneiosCrashDetect.detect("inplace", null, OneiosLogs.Listing(false, listOf(keysLog)), nowEpochSec = now))
    }

    @Test
    fun detectsKernelPanicHostFaultNonZeroExitAndFailsafeAndRedactsSecrets() {
        val panicLog = OneiosLogFile(
            id = OneiosLogs.SESSION,
            bytes = 8192,
            modified = now - 15,
            tail = listOf(
                "[   5.000] guest     panic(cpu 0 caller 0xfffffe001234): vm fault at /private/var/me token=supersecret123",
                "[   5.100] xnuhost I stopping: the guest halted (reason 2, code 0)",
                "[   5.200] xnuhost I exit 4",
            ),
        )
        val detected = OneiosCrashDetect.detect(
            lastReturn = "inplace",
            lastReturnDetail = null,
            listing = OneiosLogs.Listing(false, listOf(panicLog)),
            nowEpochSec = now,
            secret = "supersecret123",
        )
        assertNotNull(detected)
        assertEquals(OneiosCrashDetect.CrashKind.PANIC, detected!!.kind)
        assertEquals("s:${now - 15}:8192", detected.sessionKey)
        assertFalse(detected.headline.contains("supersecret123"))
        assertFalse(detected.headline.contains("/private/var/me"))
        assertFalse(detected.reportBrokenText().contains("supersecret123"))

        // Old crash beyond 24h is skipped.
        assertNull(
            OneiosCrashDetect.detect(
                lastReturn = "inplace",
                lastReturnDetail = null,
                listing = OneiosLogs.Listing(false, listOf(panicLog.copy(modified = now - 90_000L))),
                nowEpochSec = now,
            ),
        )

        // Failsafe return is detected even without a session log.
        val failsafe = OneiosCrashDetect.detect(
            lastReturn = "failsafe",
            lastReturnDetail = "Gate A: vold changed",
            listing = OneiosLogs.Listing(false, emptyList()),
            nowEpochSec = now,
        )
        assertNotNull(failsafe)
        assertEquals(OneiosCrashDetect.CrashKind.FAILSAFE, failsafe!!.kind)
        assertTrue(failsafe.headline.contains("Gate A"))
    }

    @Test
    fun detectsGunyahSessionCrashAndDeduplicatesHandledKeys() {
        val gunyahLog = OneiosLogFile(
            id = "gunyah-crosvm",
            bytes = 2048,
            modified = now - 20,
            tail = listOf("crosvm: error: failed to start Gunyah VM: EPERM"),
        )
        val crash = OneiosCrashDetect.detect(
            lastReturn = "inplace",
            lastReturnDetail = null,
            listing = OneiosLogs.Listing(false, listOf(gunyahLog)),
            nowEpochSec = now,
            engine = OneiosEngine.GUNYAH,
        )
        assertNotNull(crash)
        assertEquals(OneiosCrashDetect.CrashKind.GUNYAH_CRASH, crash!!.kind)

        val keys = OneiosCrashDetect.rememberHandledKey(listOf("k1", "k2"), "k2", maxKeys = 2)
        assertEquals(listOf("k2", "k1"), keys)
        assertEquals(listOf("k2", "k1"), OneiosCrashDetect.parseHandledKeys("k2\nk1\nk2\n"))
    }
}
