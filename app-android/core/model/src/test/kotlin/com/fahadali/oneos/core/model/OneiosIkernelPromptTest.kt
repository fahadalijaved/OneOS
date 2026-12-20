package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosIkernelPromptTest {
    private fun baseInput(
        offered: Boolean = true,
        currentEngine: OneiosEngine = OneiosEngine.XNU,
        hasStagedRuntime: Boolean = false,
        hasStagedImage: Boolean = false,
        ikernelAvailable: Boolean = false,
        savedChoice: OneiosIkernelPrompt.Choice? = null,
        sessionBusy: Boolean = false,
        statusLoaded: Boolean = true,
        ikernelRecommended: Boolean = true,
    ) = OneiosIkernelPrompt.Input(
        offered = offered,
        currentEngine = currentEngine,
        hasStagedRuntime = hasStagedRuntime,
        hasStagedImage = hasStagedImage,
        ikernelAvailable = ikernelAvailable,
        savedChoice = savedChoice,
        sessionBusy = sessionBusy,
        statusLoaded = statusLoaded,
        ikernelRecommended = ikernelRecommended,
    )

    @Test
    fun offersPromptOnceWhenIkernelIsRecommendedAndNotYetReady() {
        // Brand-new user (no runtime or image staged yet) gets the NEW_USER variant.
        assertEquals(
            OneiosIkernelPrompt.Audience.NEW_USER,
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = false, hasStagedImage = false)),
        )

        // When runtime already carries bin/ikernel + GPU host, iKernel auto-selects by default (no modal prompt).
        assertNull(
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = true, hasStagedImage = true, ikernelAvailable = true)),
        )

        // Existing user on Hosted XNU with an older runtime (without bin/ikernel) still gets EXISTING_USER variant.
        assertEquals(
            OneiosIkernelPrompt.Audience.EXISTING_USER,
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = true, hasStagedImage = false, ikernelAvailable = false)),
        )

        // Hosted-only devices (e.g. A35/A55/A56/S22+) never get the iKernel prompt.
        assertNull(
            OneiosIkernelPrompt.audienceToOffer(baseInput(ikernelRecommended = false)),
        )
    }

    @Test
    fun autoSelectsDefaultIkernelOnSupportedPhonesWithoutOverridingExplicitChoice() {
        // Fresh user on an iOS 27 phone with compatible runtime staged -> auto-selects iKernel by default.
        assertTrue(
            OneiosIkernelPrompt.shouldAutoSelectDefaultIkernel(
                ikernelRecommended = true,
                savedChoice = null,
                gunyahSelected = false,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        // Explicit Hosted XNU choice or explicit Gunyah opt-in is never overridden.
        assertFalse(
            OneiosIkernelPrompt.shouldAutoSelectDefaultIkernel(
                ikernelRecommended = true,
                savedChoice = OneiosIkernelPrompt.Choice.KEEP_XNU,
                gunyahSelected = false,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldAutoSelectDefaultIkernel(
                ikernelRecommended = true,
                savedChoice = null,
                gunyahSelected = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        // Hosted-only phones (A35/A55/A56/S22+) never auto-switch to iKernel.
        assertFalse(
            OneiosIkernelPrompt.shouldAutoSelectDefaultIkernel(
                ikernelRecommended = false,
                savedChoice = null,
                gunyahSelected = false,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
    }

    @Test
    fun skipsPromptWhenAlreadyOnIkernelDismissedUnofferedOrBusy() {
        // Already on iKernel -> never prompt.
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(currentEngine = OneiosEngine.IKERNEL, hasStagedRuntime = true)))

        // Already dismissed (Keep/Use Hosted XNU) -> never prompt again.
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(savedChoice = OneiosIkernelPrompt.Choice.KEEP_XNU)))

        // Already accepted (Try iKernel) -> never prompt again.
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(savedChoice = OneiosIkernelPrompt.Choice.TRY_IKERNEL)))

        // Phone not offered OneiOS -> never prompt.
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(offered = false)))

        // Status not loaded yet or session/job busy -> defer.
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(statusLoaded = false)))
        assertNull(OneiosIkernelPrompt.audienceToOffer(baseInput(sessionBusy = true)))
    }

    @Test
    fun pendingIkernelAppliesOnlyWhenCompatibleRuntimeIsStagedAndWritable() {
        assertTrue(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = false,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.IKERNEL,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = false,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = false,
                canWrite = true,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = false,
                sessionOpen = false,
            ),
        )
        assertFalse(
            OneiosIkernelPrompt.shouldApplyPendingIkernel(
                pendingIkernel = true,
                currentEngine = OneiosEngine.XNU,
                hasStagedRuntime = true,
                ikernelAvailable = true,
                canWrite = true,
                sessionOpen = true,
            ),
        )
    }

    @Test
    fun choicePersistenceRoundTripsCleanly() {
        assertEquals(OneiosIkernelPrompt.Choice.TRY_IKERNEL, OneiosIkernelPrompt.Choice.parseOrNull("ikernel"))
        assertEquals(OneiosIkernelPrompt.Choice.TRY_IKERNEL, OneiosIkernelPrompt.Choice.parseOrNull(" IKERNEL "))
        assertEquals(OneiosIkernelPrompt.Choice.KEEP_XNU, OneiosIkernelPrompt.Choice.parseOrNull("xnu"))
        assertNull(OneiosIkernelPrompt.Choice.parseOrNull(null))
        assertNull(OneiosIkernelPrompt.Choice.parseOrNull("unknown"))
    }
}
