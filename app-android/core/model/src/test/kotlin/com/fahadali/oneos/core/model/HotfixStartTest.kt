package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A OneOS fix is added by the start itself (12-20): which starts stage it first, and when they go on without it. */
class HotfixStartTest {
    private val phone = Bundles.F8U
    private val profile = Profiles.resolve(phone.facts).profile!!
    private val image = Images.byId(profile.choices.first().imageId)!!

    /** The Fold with its usual system set up, every other gate fine (nothing to tick). */
    private fun input(verified: Boolean = true, ready: Boolean = false, optional: Boolean = false) = GateInput(
        facts = phone.facts,
        screenLockSet = false,
        oldSwitcherInstalled = false,
        installd = phone.installd,
        stage = StageState(emptyList(), emptyList(), false, StageMarker(4, profile.id, image.id, profile.choice(image.id)?.packageSetId, 1_792_000_000), verified),
        appVersionCode = 4,
        hotfixReady = ready,
        hotfixOptional = ready && optional,
    )

    private fun report(i: GateInput) = SwitchGates.evaluate(GatePhase.SWITCH, i)

    private val warn = input(verified = false, ready = true, optional = true)
    private val block = input(verified = false, ready = true, optional = false)
    private fun lowBattery(i: GateInput) = i.copy(facts = i.facts.copy(battery = BatteryInfo(20, false, 30f)))

    @Test
    fun theStartStagesOnlyWhenTheFixIsAllThatIsLeft() {
        val ok = report(input())
        assertFalse(ok.blocked)
        assertEquals(HotfixStart.Path.LAUNCH, HotfixStart.path(ok))
        assertNull(HotfixStart.otherBlock(ok))

        // A newer fix over a stage that still starts: a WARN, staged first, the stage that worked before kept on failure.
        val w = report(warn)
        assertEquals(Level.WARN, w.find(SwitchGates.ID_IMAGE)!!.level)
        assertFalse(w.blocked)
        assertEquals(HotfixStart.Path.STAGE_THEN_LAUNCH, HotfixStart.path(w))
        assertTrue(HotfixStart.isFixGate(w.find(SwitchGates.ID_IMAGE)!!))
        assertTrue(HotfixStart.stages(HotfixStart.path(w)))

        // The staged fix was turned off or withdrawn: the block is the start's own step, nothing else blocks.
        val b = report(block)
        assertTrue(b.blocked)
        assertNull(HotfixStart.otherBlock(b))
        assertEquals(HotfixStart.Path.STAGE_REQUIRED, HotfixStart.path(b))
        assertTrue(HotfixStart.stages(HotfixStart.path(b)))
        assertFalse(HotfixStart.stages(HotfixStart.Path.LAUNCH))
        assertFalse(HotfixStart.stages(HotfixStart.Path.BLOCKED))
    }

    @Test
    fun anotherBlockStopsTheStartWhateverTheFix() {
        for (i in listOf(warn, block)) {
            val r = report(lowBattery(i))
            assertEquals(HotfixStart.Path.BLOCKED, HotfixStart.path(r))
            assertEquals(SwitchGates.ID_BATTERY, HotfixStart.otherBlock(r)!!.id)
            val locked = report(i.copy(screenLockSet = true))
            assertEquals(HotfixStart.Path.BLOCKED, HotfixStart.path(locked))
            assertEquals(SwitchGates.ID_SCREEN_LOCK, HotfixStart.otherBlock(locked)!!.id)
        }
        // A stage that changed for any other reason is never "just a fix": Update, as before.
        val changed = report(input(verified = false))
        assertEquals(SwitchGates.R_IMAGE_FILES_CHANGED, changed.find(SwitchGates.ID_IMAGE)!!.finding.reason)
        assertEquals(HotfixStart.Path.BLOCKED, HotfixStart.path(changed))
        assertFalse(HotfixStart.isFixGate(changed.find(SwitchGates.ID_IMAGE)!!))
    }

    @Test
    fun afterTheStepOnlyAnUntouchedOptionalFixStartsWithoutIt() {
        val opt = HotfixStart.Path.STAGE_THEN_LAUNCH
        val req = HotfixStart.Path.STAGE_REQUIRED
        // Finished: start with what it staged.
        assertTrue(HotfixStart.launchAfterStage(opt, done = true, stopped = false, stageTouched = true))
        assertTrue(HotfixStart.launchAfterStage(req, done = true, stopped = false, stageTouched = true))
        // Cancelled by the user: no start.
        assertFalse(HotfixStart.launchAfterStage(opt, done = false, stopped = true, stageTouched = false))
        assertFalse(HotfixStart.launchAfterStage(req, done = false, stopped = true, stageTouched = false))
        // Optional, failed before anything was written (offline, a host down, guards): the stage that worked before.
        assertTrue(HotfixStart.launchAfterStage(opt, done = false, stopped = false, stageTouched = false))
        // Optional, failed after `begin`: the stage is half written, Retry update.
        assertFalse(HotfixStart.launchAfterStage(opt, done = false, stopped = false, stageTouched = true))
        // Required and failed: never the files that were turned off.
        assertFalse(HotfixStart.launchAfterStage(req, done = false, stopped = false, stageTouched = false))
        assertFalse(HotfixStart.launchAfterStage(req, done = false, stopped = false, stageTouched = true))
    }

    @Test
    fun thePlainMessageSaysTheStartAddsIt() {
        val w = Plain.of(report(warn).find(SwitchGates.ID_IMAGE)!!.finding, image, profile)
        assertEquals("A OneOS fix is ready", w.title)
        assertTrue(w.line, w.line.startsWith("It's added when you start"))
        assertFalse(w.line, w.line.contains("Update"))
        val b = Plain.of(report(block).find(SwitchGates.ID_IMAGE)!!.finding, image, profile)
        assertTrue(b.line, b.line.contains("worked before"))
        assertEquals(Level.BLOCK, b.level)
        // A fix taken away is never called "ready" (the gate's own title, shown in Details and in a refusal).
        assertEquals("The OneOS fix changed", report(block).find(SwitchGates.ID_IMAGE)!!.finding.title)
        assertEquals("The OneOS fix changed", b.title)
    }

    @Test
    fun aFixWhoseFilesCouldNotBeDownloadedIsNotTriedAgainAtOnce() {
        val opt = HotfixStart.Path.STAGE_THEN_LAUNCH
        val req = HotfixStart.Path.STAGE_REQUIRED
        val now = 50 * 60_000L
        // Never failed: the step runs.
        assertFalse(HotfixStart.skipFixStep(opt, null, now))
        // Failed a minute ago: this start keeps the stage without waiting for the download again.
        assertTrue(HotfixStart.skipFixStep(opt, now - 60_000L, now))
        // The window is over: tried again.
        assertFalse(HotfixStart.skipFixStep(opt, now - HotfixStart.FIX_DOWNLOAD_RETRY_MS, now))
        // A clock from another boot (elapsed realtime went back): tried again.
        assertFalse(HotfixStart.skipFixStep(opt, now + 1, now))
        // Files to put back are never skipped, nor a start without a fix step.
        assertFalse(HotfixStart.skipFixStep(req, now - 60_000L, now))
        assertFalse(HotfixStart.skipFixStep(HotfixStart.Path.LAUNCH, now - 60_000L, now))
    }
}
