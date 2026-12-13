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
    ) = OneiosIkernelPrompt.Input(
        offered = offered,
        currentEngine = currentEngine,
        hasStagedRuntime = hasStagedRuntime,
        hasStagedImage = hasStagedImage,
        ikernelAvailable = ikernelAvailable,
        savedChoice = savedChoice,
        sessionBusy = sessionBusy,
        statusLoaded = statusLoaded,
    )

    @Test
    fun offersPromptOnceForNewUsersAndExistingHostedXnuUsers() {
        // Brand-new user (no runtime or image staged yet) gets the NEW_USER variant.
        assertEquals(
            OneiosIkernelPrompt.Audience.NEW_USER,
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = false, hasStagedImage = false)),
        )

        // Existing user on Hosted XNU (runtime staged with bin/ikernel) gets EXISTING_USER variant.
        assertEquals(
            OneiosIkernelPrompt.Audience.EXISTING_USER,
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = true, hasStagedImage = true, ikernelAvailable = true)),
        )

        // Existing user on Hosted XNU with an older runtime (without bin/ikernel) still gets EXISTING_USER variant.
        assertEquals(
            OneiosIkernelPrompt.Audience.EXISTING_USER,
            OneiosIkernelPrompt.audienceToOffer(baseInput(hasStagedRuntime = true, hasStagedImage = false, ikernelAvailable = false)),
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
