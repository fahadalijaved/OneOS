package com.fahadali.oneos.core.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixes applied while the system ran (docs/guest-live-spec.md 3.5): the journal, the live window that turns such a
 * fix off, and the staged fix no longer blamed for a death after a soft restart (section 8, note for the hfx work).
 */
class LiveRevertTest {
    private val header = "=== OneOS session 2026-12-20 14:00:00 epoch 1766235600 boot x app 1 profile a36 return max 600s black 150s keys 1 ==="

    @Test
    fun journalRuns() {
        val runs = HotfixRevert.liveRuns(
            """
            B 7 1766235700 abc
            S 7 bind 1234 /x sha
            R 7 1766235710 systemui
            W 7 1766235720
            C 7 ok
            B 8 1766235800 def
            R 8 soft
            W
            garbage line
            U undone: crash
            B 9 1766235900 0
            W 9 1766235910
            """.trimIndent(),
        )
        assertEquals(HotfixRevert.LiveRun(7, true, 1766235710, "systemui", false), runs[7])
        // No time on R: the B's; W and U without a serial belong to the last B.
        assertEquals(HotfixRevert.LiveRun(8, true, 1766235800, "soft", false), runs[8])
        assertEquals(HotfixRevert.LiveRun(9, false, null, null, true, open = true), runs[9])
        assertTrue(HotfixRevert.liveRuns(null).isEmpty())
    }

    @Test
    fun aFileBoundInSeveralPlacesJournalsOneStepPerPlace() {
        // guest_agent.sh writes one S bind line per mount point (SystemUI at /system_ext and /system/system_ext).
        val sha = "a".repeat(64)
        val journal = "B 9 1766235700 p\n" +
            "S 9 bind $sha /data/local/tmp/oneos/rootfs/system/system_ext/priv-app/SystemUI/SystemUI.apk\n" +
            "S 9 odex arm64 system@system_ext@priv-app@SystemUI@SystemUI.apk@classes.dex\n" +
            "S 9 bind $sha /data/local/tmp/oneos/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk\n" +
            "S 9 odex arm64 system_ext@priv-app@SystemUI@SystemUI.apk@classes.dex\n" +
            "R 9 1766235710 systemui\nW 9 1766235711\n"
        val run = HotfixRevert.liveRuns(journal).values.single()
        assertEquals(HotfixRevert.LiveRun(9, true, 1766235710, "systemui", watchOpen = true, open = true), run)
        assertEquals(listOf(9L), HotfixRevert.decideLive(journal, OutcomeKind.GUEST_DEAD, 1766235800, false, null).map { it.serial })
        assertTrue(HotfixRevert.decideLive(journal + "C 9 ok systemui\n", OutcomeKind.GUEST_DEAD, 1766236000, false, null).isEmpty())
    }

    @Test
    fun liveWindow() {
        val journal = "B 7 1766235700 a\nR 7 1766235710 systemui\nW 7\nC 7 ok\n"
        fun decide(kind: OutcomeKind, end: Long?, softFailed: Boolean = false, staged: Long? = null, j: String = journal) =
            HotfixRevert.decideLive(j, kind, end, softFailed, staged)
        assertEquals(listOf(7L), decide(OutcomeKind.GUEST_DEAD, 1766235710 + 180).map { it.serial })
        assertTrue(decide(OutcomeKind.GUEST_DEAD, 1766235710 + 181).isEmpty())
        assertTrue(decide(OutcomeKind.GUEST_DEAD, 1766235700).isEmpty())
        assertTrue(decide(OutcomeKind.GUEST_DEAD, null).isEmpty())
        assertEquals(1, decide(OutcomeKind.HARD_RESET, 1766235760).size)
        // The user's own return, or a failed setup (before anything ran), is never a live fix's fault.
        for (k in listOf(OutcomeKind.USER_RETURN, OutcomeKind.APP_RETURN, OutcomeKind.PREPARE_FAILED, OutcomeKind.LIVE)) {
            assertTrue("$k", decide(k, 1766235720).isEmpty())
        }
        // The session ended while the check ran: off, whenever and however it ended.
        assertEquals(listOf(7L), decide(OutcomeKind.USER_RETURN, null, j = "B 7 1 a\nR 7 2 app:a.b\nW 7\n").map { it.serial })
        // A soft restart that failed: the soft fix, not one that restarted only an app.
        assertEquals(listOf(8L), decide(OutcomeKind.GUEST_REBOOT, null, softFailed = true, j = "B 7 1 a\nR 7 2 systemui\nC 7 ok\nB 8 3 b\nR 8 4 soft\nC 8 ok\n").map { it.serial })
        // Never the staged fix (afterSession judges that one); nothing without a restart.
        assertTrue(decide(OutcomeKind.GUEST_DEAD, 1766235720, staged = 7).isEmpty())
        assertTrue(decide(OutcomeKind.GUEST_DEAD, 1766235720, j = "B 7 1766235700 a\nS 7 bind\nU 7 undone: bind failed\n").isEmpty())
        // The agent killed in the middle of the apply (no rollback, no restart): off after a failed end, whenever.
        val cut = "B 7 1766235700 a\nS 7 bind x /y\n"
        assertTrue(HotfixRevert.liveRuns(cut)[7]!!.open)
        assertEquals(listOf(7L), decide(OutcomeKind.GUEST_DEAD, 1766239999, j = cut).map { it.serial })
        assertTrue(decide(OutcomeKind.USER_RETURN, 1766239999, j = cut).isEmpty())
        // Rolled back (TERM, or the agent's next start): closed, never off.
        assertTrue(decide(OutcomeKind.GUEST_DEAD, 1766235720, j = cut + "U 7 undone: the agent was stopped during the apply\n").isEmpty())
    }

    @Test
    fun returnTimesFromTheWatchersLog() {
        val log = "$header\nSun Dec 20 14:02:30 CET 2026 guest requested a soft reboot (ksud:soft-reboot) after 150s\n" +
            "Sun Dec 20 14:03:10 CET 2026 guest zygote/system_server gone for 30s after 40s, returning to One UI\n"
        assertEquals(190, HotfixRevert.sessionSeconds(log))
        assertEquals(1766235600L + 190, HotfixRevert.returnEpoch(log))
        assertTrue(HotfixRevert.softRestarted(log))
        assertFalse(HotfixRevert.softRebootFailed(log))
        assertTrue(HotfixRevert.softRebootFailed("$header\nSun Dec 20 14:02:40 CET 2026 soft reboot failed, returning to One UI\n"))
        assertNull(HotfixRevert.sessionSeconds("$header\n"))
        assertNull(HotfixRevert.returnEpoch("no header\n"))
        // Only the last session counts.
        assertFalse(HotfixRevert.softRestarted("$header\nx guest requested a soft reboot (ksud:soft-reboot) after 9s\n$header\n"))
    }

    @Test
    fun stagedFixNotBlamedForADeathAfterASoftRestart() {
        fun decide(kind: OutcomeKind, after: Int?, soft: Boolean) = HotfixRevert.decide(5, "s1", null, kind, after, null, null, softRestarted = soft)
        assertEquals(5L, decide(OutcomeKind.GUEST_DEAD, 40, soft = false)?.serial)
        assertNull(decide(OutcomeKind.GUEST_DEAD, 40, soft = true))
        assertNull(decide(OutcomeKind.BLACK_SCREEN, 100, soft = true))
        // Never started at all is still a failed start.
        assertEquals(5L, decide(OutcomeKind.BOOT_TIMEOUT, 600, soft = true)?.serial)
    }
}
