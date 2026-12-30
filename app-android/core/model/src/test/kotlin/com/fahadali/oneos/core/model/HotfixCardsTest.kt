package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The OneOS fix card on a system's page (12-20, owner: fixes belong with the system they fix). */
class HotfixCardsTest {
    private val base = "b".repeat(64)

    private fun sha(n: Int) = n.toString(16).padStart(64, '0')

    private fun block(vararg names: String, n: Int) = HotfixBlock(base, names.associateWith { HotfixFile(sha(n), 10) })

    private fun fix(
        serial: Long,
        scripts: HotfixBlock? = block("oneos_switch.sh", n = serial.toInt()),
        sets: Map<String, HotfixBlock> = emptyMap(),
        notes: String = "Camera opens again.",
        rollout: Int = 100,
        profiles: List<String> = emptyList(),
        channel: String = "stable",
    ) = Hotfix(1, channel, serial, "2026-12-20T00:00:00Z", notes, rollout, profiles, scripts, sets, listOf("gh:hotfix"))

    private fun revert(serial: Long) = fix(serial, scripts = null)

    private fun snap(bad: Map<Long, String> = emptyMap(), badKeys: Map<String, Long> = emptyMap(), bucket: Int = 1) =
        HotfixSnapshot(bad, badKeys, bucket) { true }

    /**
     * What a fix changes, per list: its scripts and EVERY set's block (broader than AppAssets.hotfixChangesByList, which
     * gives only the page's own set), so forSystem itself must keep other sets' blocks off this system's page.
     */
    private val changes: (Hotfix) -> Map<String, Set<String>> = { h ->
        mapOf(Hotfixes.SCRIPTS to h.scripts?.files?.keys.orEmpty()) + h.sets.mapValues { (_, b) -> b.files.keys }
    }

    private fun cards(cached: List<Hotfix>, set: String = "set-a", s: HotfixSnapshot = snap(), profile: String? = "f8u", off: Boolean = false, pending: Boolean = false) =
        HotfixCards.forSystem(cached, s, profile, set, off, pending, changes)

    /** The first entry of the list (attention first), or null for no section. */
    private fun card(cached: List<Hotfix>, set: String = "set-a", s: HotfixSnapshot = snap(), profile: String? = "f8u", off: Boolean = false, pending: Boolean = false) =
        cards(cached, set, s, profile, off, pending).firstOrNull()

    @Test
    fun aScriptsFixShowsOnEverySystemAndASetFixOnlyOnItsOwn() {
        val scripts = listOf(fix(3))
        for (set in listOf("set-a", "set-b")) {
            val c = card(scripts, set)!!
            assertEquals(3L, c.serial)
            assertEquals(HotfixCard.State.INCLUDED, c.state)
            assertEquals("Camera opens again.", c.notes)
        }
        val setOnly = listOf(fix(4, scripts = null, sets = mapOf("set-a" to block("framework.jar", n = 4))))
        assertEquals(4L, card(setOnly, "set-a")!!.serial)
        assertNull(card(setOnly, "set-b"))
        // A fix is whole (the newest that applies is the one every setup uses): a newer set-only fix leaves the other
        // systems with the built-in files, so their pages show no fix.
        assertEquals(4L, card(setOnly + scripts, "set-a")!!.serial)
        assertNull(card(setOnly + scripts, "set-b"))
    }

    @Test
    fun aSetUpSystemSaysItsNextStartAddsTheFix() {
        assertEquals(HotfixCard.State.AT_NEXT_START, card(listOf(fix(3)), pending = true)!!.state)
        assertEquals(HotfixCard.State.INCLUDED, card(listOf(fix(3)), pending = false)!!.state)
    }

    @Test
    fun noCardWithoutAFixThatAppliesHere() {
        assertNull(card(emptyList()))
        // Built-in files only, or no keys in this app.
        assertNull(card(listOf(fix(3)), off = true))
        // A revert is the newest: nothing to show, the older fix is withdrawn.
        assertNull(card(listOf(revert(4), fix(3))))
        // A fix changing nothing for this system (another system's set only): none.
        assertNull(card(listOf(fix(5, scripts = null, sets = mapOf("set-z" to block("framework.jar", n = 5))))))
        // Outside its rollout, or for other phones: the fix before it.
        assertEquals(3L, card(listOf(fix(4, rollout = 10), fix(3)), s = snap(bucket = 50))!!.serial)
        assertEquals(3L, card(listOf(fix(4, profiles = listOf("a36")), fix(3)))!!.serial)
        assertNull(card(listOf(fix(4, profiles = listOf("a36")))))
    }

    @Test
    fun aFixTurnedOffAfterAFailedStartOffersTryAgain() {
        val c = card(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to "boot timeout")))!!
        assertEquals(HotfixCard.State.TURNED_OFF, c.state)
        assertEquals(4L, c.serial)
        assertEquals(listOf(4L), c.retrySerials)
        // Turned off but meant for other phones anyway: no Try again, the fix in use shows.
        val other = card(listOf(fix(4, rollout = 10), fix(3)), s = snap(bad = mapOf(4L to "x"), bucket = 50))!!
        assertEquals(HotfixCard.State.INCLUDED, other.state)
        assertEquals(3L, other.serial)
        // A newer fix since then: the turned-off one is history.
        val newer = card(listOf(fix(5), fix(4)), s = snap(bad = mapOf(4L to "x")))!!
        assertEquals(HotfixCard.State.INCLUDED, newer.state)
        assertEquals(5L, newer.serial)
        // Turned off, nothing else: Try again only.
        assertEquals(HotfixCard.State.TURNED_OFF, card(listOf(fix(4)), s = snap(bad = mapOf(4L to "x")))!!.state)
        assertFalse(c.checkFailed)
        assertTrue(c.canRetry)
    }

    @Test
    fun aFixThatFailedItsCheckSaysSoAndOffersNoTryAgain() {
        val c = card(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to HotfixCards.GUARDS_REASON + "framework.jar not pinned")))!!
        assertEquals(HotfixCard.State.TURNED_OFF, c.state)
        assertTrue(c.checkFailed)
        assertFalse(c.canRetry)
        // A promoted copy turned off after a failed start under its testing serial: a real start failure.
        val testing = fix(4, channel = "testing")
        val stable = fix(5).copy(scripts = testing.scripts)
        val key = Hotfixes.contentKey(testing)!!
        val s = snap(bad = mapOf(4L to "boot timeout"), badKeys = mapOf(key to 4L))
        assertFalse(card(listOf(stable), s = s)!!.checkFailed)
        // Shown cards that are not turned off never offer Try again.
        assertFalse(card(listOf(fix(3)))!!.canRetry)
        assertFalse(card(listOf(fix(3)), pending = true)!!.canRetry)
    }

    @Test
    fun aTestingFixIsShownAsOne() {
        assertTrue(card(listOf(fix(6, channel = "testing")))!!.testing)
        assertTrue(card(listOf(fix(6, channel = "testing")), pending = true)!!.testing)
        assertFalse(card(listOf(fix(6)))!!.testing)
        assertTrue(card(listOf(fix(6, channel = "testing")), s = snap(bad = mapOf(6L to "boot timeout")))!!.testing)
    }

    @Test
    fun aPromotedCopyIsTurnedBackOnUnderTheSerialItWasTurnedOffAs() {
        val testing = fix(4, channel = "testing")
        val stable = fix(5).copy(scripts = testing.scripts)
        val key = Hotfixes.contentKey(testing)!!
        assertEquals(key, Hotfixes.contentKey(stable))
        val s = snap(bad = mapOf(4L to "boot timeout"), badKeys = mapOf(key to 4L))
        assertTrue(Hotfixes.turnedOff(s, stable))
        assertFalse(Hotfixes.turnedOff(snap(), stable))
        val c = card(listOf(stable), s = s)!!
        assertEquals(HotfixCard.State.TURNED_OFF, c.state)
        assertEquals(5L, c.serial)
        assertEquals(listOf(4L), c.retrySerials)
        assertEquals(listOf(4L), Hotfixes.retrySerials(s, testing))
        assertEquals(emptyList<Long>(), Hotfixes.retrySerials(snap(), stable))
    }

    @Test
    fun notesReadLikeASentence() {
        assertEquals("Camera opens again.", Hotfixes.displayNotes("camera opens again"))
        assertEquals("Camera opens again.", Hotfixes.displayNotes("  serial 12:   camera\n opens   again "))
        assertEquals("Fixes Wi-Fi after a restart.", Hotfixes.displayNotes("fix 7 - Fixes Wi-Fi after a restart."))
        assertEquals(
            "Keeps the guest's apps on start.",
            Hotfixes.displayNotes("Keeps the guest's apps on start (${"0123456789abcdef".repeat(4)})."),
        )
        assertEquals("Vibration works.", Hotfixes.displayNotes("vibration works ${"ab12".repeat(5)}"))
        // Nothing readable left: the page's own line.
        assertNull(Hotfixes.displayNotes(""))
        assertNull(Hotfixes.displayNotes("   "))
        assertNull(Hotfixes.displayNotes("serial 3: ${"f".repeat(64)}"))
        // Questions and exclamations keep their mark.
        assertEquals("Does the camera work now?", Hotfixes.displayNotes("Does the camera work now?"))
        // Long notes stop at a word with an ellipsis, within the limit.
        val long = Hotfixes.displayNotes("word ".repeat(80))!!
        assertTrue(long, long.length <= Hotfixes.NOTES_SHOWN)
        assertTrue(long, long.endsWith("Word word".takeLast(4) + "…"))
        assertFalse(long, long.contains("  "))
        // At the limit it stays whole (letters that are no hex run, which would be taken out).
        val exact = "z".repeat(Hotfixes.NOTES_SHOWN - 1)
        assertEquals("Z" + "z".repeat(Hotfixes.NOTES_SHOWN - 2) + ".", Hotfixes.displayNotes(exact))
    }

    @Test
    fun aFixTurnedOffIsListedAboveTheFixInUse() {
        val list = cards(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to "boot timeout")))
        assertEquals(listOf(4L, 3L), list.map { it.serial })
        assertEquals(listOf(HotfixCard.State.TURNED_OFF, HotfixCard.State.INCLUDED), list.map { it.state })
        assertTrue(list[0].canRetry)
        assertFalse(list[1].canRetry)
        // The fix in use, when the next start adds it (its files put back over the turned-off one's).
        val pending = cards(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to "boot timeout")), pending = true)
        assertEquals(listOf(HotfixCard.State.TURNED_OFF, HotfixCard.State.AT_NEXT_START), pending.map { it.state })
        // The fix in use changes nothing for this system: only the turned-off one.
        val setOnlyInUse = fix(3, scripts = null, sets = mapOf("set-z" to block("framework.jar", n = 3)))
        assertEquals(listOf(4L), cards(listOf(fix(4), setOnlyInUse), s = snap(bad = mapOf(4L to "x"))).map { it.serial })
        // Nothing turned off: the fix in use alone; a revert in use with a turned-off fix: the turned-off one alone.
        assertEquals(listOf(3L), cards(listOf(fix(3))).map { it.serial })
        assertEquals(listOf(5L), cards(listOf(fix(5), revert(4)), s = snap(bad = mapOf(5L to "x"))).map { it.serial })
        assertEquals(emptyList<HotfixCard>(), cards(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to "x")), off = true))
    }

    @Test
    fun eachEntrySaysWhatItTouchesAndWhenItWasIssued() {
        val scripts = card(listOf(fix(3)))!!
        assertEquals(setOf(HotfixCard.Touch.SCRIPTS), scripts.touches)
        assertEquals(java.time.LocalDate.of(2026, 12, 20), scripts.issued)
        val setOnly = card(listOf(fix(4, scripts = null, sets = mapOf("set-a" to block("framework.jar", n = 4)))))!!
        assertEquals(setOf(HotfixCard.Touch.SYSTEM), setOnly.touches)
        val both = card(listOf(fix(5, sets = mapOf("set-a" to block("framework.jar", n = 5)))))!!
        assertEquals(setOf(HotfixCard.Touch.SCRIPTS, HotfixCard.Touch.SYSTEM), both.touches)
        // Another system's block does not count as this system's files, even when the lists hold it.
        val other = card(listOf(fix(6, sets = mapOf("set-z" to block("framework.jar", n = 6)))))!!
        assertEquals(setOf(HotfixCard.Touch.SCRIPTS), other.touches)
        assertNull(card(listOf(fix(8, scripts = null, sets = mapOf("set-z" to block("framework.jar", n = 8))))))
        assertEquals(setOf(HotfixCard.Touch.SYSTEM), card(listOf(fix(8, scripts = null, sets = mapOf("set-z" to block("framework.jar", n = 8)))), "set-z")!!.touches)
        // A turned-off fix says it too.
        val off = card(listOf(fix(7, sets = mapOf("set-a" to block("framework.jar", n = 7)))), s = snap(bad = mapOf(7L to "x")))!!
        assertEquals(HotfixCard.State.TURNED_OFF, off.state)
        assertEquals(setOf(HotfixCard.Touch.SCRIPTS, HotfixCard.Touch.SYSTEM), off.touches)
    }

    @Test
    fun issuedDaysAreReadLeniently() {
        assertEquals(java.time.LocalDate.of(2026, 12, 20), Hotfixes.issuedDay("2026-12-20T00:00:00Z"))
        assertEquals(java.time.LocalDate.of(2026, 1, 2), Hotfixes.issuedDay(" 2026-01-02 "))
        assertNull(Hotfixes.issuedDay(""))
        assertNull(Hotfixes.issuedDay("yesterday"))
        assertNull(Hotfixes.issuedDay("2026-13-40T00:00:00Z"))
        assertNull(card(listOf(fix(3).copy(issued = "soon")))!!.issued)
    }

    @Test
    fun theCollapsedHeaderSaysWhatNeedsAttentionFirst() {
        fun entry(state: HotfixCard.State, checkFailed: Boolean = false, serial: Long = 1) =
            HotfixCard(serial, null, state, checkFailed = checkFailed)
        assertNull(HotfixCards.summary(emptyList()))
        assertEquals(HotfixSummary(HotfixSummary.Kind.INCLUDED, 1), HotfixCards.summary(listOf(entry(HotfixCard.State.INCLUDED))))
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.INCLUDED, 2),
            HotfixCards.summary(listOf(entry(HotfixCard.State.INCLUDED), entry(HotfixCard.State.INCLUDED, serial = 2))),
        )
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.AT_NEXT_START, 1),
            HotfixCards.summary(listOf(entry(HotfixCard.State.INCLUDED), entry(HotfixCard.State.AT_NEXT_START, serial = 2))),
        )
        // A failed start beats a failed check, which beats the next start; the count is of that kind only.
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.TURNED_OFF, 1),
            HotfixCards.summary(listOf(
                entry(HotfixCard.State.AT_NEXT_START), entry(HotfixCard.State.TURNED_OFF, checkFailed = true, serial = 2),
                entry(HotfixCard.State.TURNED_OFF, serial = 3),
            )),
        )
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.CHECK_FAILED, 1),
            HotfixCards.summary(listOf(entry(HotfixCard.State.INCLUDED), entry(HotfixCard.State.TURNED_OFF, checkFailed = true, serial = 2))),
        )
        // From the page's own list.
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.TURNED_OFF, 1),
            HotfixCards.summary(cards(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to "boot timeout")))),
        )
        assertEquals(
            HotfixSummary(HotfixSummary.Kind.CHECK_FAILED, 1),
            HotfixCards.summary(cards(listOf(fix(4), fix(3)), s = snap(bad = mapOf(4L to HotfixCards.GUARDS_REASON + "x")))),
        )
    }
}
