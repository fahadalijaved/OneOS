package com.fahadali.oneos.core.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotfixRevertTest {
    private val launch = 1_000_000_000_000L

    private fun decide(
        kind: OutcomeKind,
        after: Int? = null,
        serial: Long? = 5,
        sid: String? = "s1",
        handled: String? = null,
        boot: Long? = null,
    ) = HotfixRevert.decide(serial, sid, handled, kind, after, launch, boot)

    @Test fun prepareFailedAndBootTimeoutAlwaysCount() {
        assertEquals(HotfixRevert.Decision(5, "PREPARE_FAILED (session s1)"), decide(OutcomeKind.PREPARE_FAILED))
        // The not-booted line says ONEOS_RETURN_MAX (600 s by default), past the window: still a failed start.
        assertEquals(HotfixRevert.Decision(5, "BOOT_TIMEOUT after 600s (session s1)"), decide(OutcomeKind.BOOT_TIMEOUT, 600))
    }

    @Test fun blackScreenAndGuestDeadOnlyWithinTheWindow() {
        assertEquals(5L, decide(OutcomeKind.BLACK_SCREEN, 150)?.serial)
        assertEquals(5L, decide(OutcomeKind.GUEST_DEAD, 180)?.serial)
        assertNull(decide(OutcomeKind.GUEST_DEAD, 181))
        assertNull(decide(OutcomeKind.BLACK_SCREEN, 590))
        assertNull(decide(OutcomeKind.GUEST_DEAD, null))
    }

    @Test fun hardResetByTheBootTime() {
        assertEquals(
            HotfixRevert.Decision(5, "HARD_RESET 90s after the launch (session s1)"),
            decide(OutcomeKind.HARD_RESET, boot = launch + 90_000),
        )
        assertNull(decide(OutcomeKind.HARD_RESET, boot = launch + 181_000))
        // Booted before the launch: the phone did not restart in this session.
        assertNull(decide(OutcomeKind.HARD_RESET, boot = launch - 1_000))
        assertNull(decide(OutcomeKind.HARD_RESET, boot = null))
    }

    @Test fun endsTheUserChoseNeverCount() {
        for (k in OutcomeKind.entries - HotfixRevert.FAILED_START) {
            assertFalse(k.name, HotfixRevert.failedStart(k, 10, launch, launch + 10_000))
            assertNull(k.name, decide(k, 10, boot = launch + 10_000))
        }
        assertTrue(OutcomeKind.REFUSED !in HotfixRevert.FAILED_START)
    }

    @Test fun noFixOrSameSessionDoesNothing() {
        assertNull(decide(OutcomeKind.PREPARE_FAILED, serial = null))
        assertNull(decide(OutcomeKind.PREPARE_FAILED, handled = "s1"))
        assertNull(decide(OutcomeKind.PREPARE_FAILED, sid = null))
        assertNull(decide(OutcomeKind.PREPARE_FAILED, sid = ""))
        assertEquals(5L, decide(OutcomeKind.PREPARE_FAILED, handled = "s0")?.serial)
    }
}
