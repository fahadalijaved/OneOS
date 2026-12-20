package com.fahadali.oneos.core.model

/**
 * Eligibility and persistence rules for the one-time `iKernel (Alpha — Recommended)` runtime discovery prompt
 * shown to both new users (first-time iOS setup) and existing Hosted XNU users upgrading to this build.
 */
object OneiosIkernelPrompt {
    enum class Audience { NEW_USER, EXISTING_USER }

    enum class Choice(val word: String) {
        TRY_IKERNEL("ikernel"),
        KEEP_XNU("xnu");

        companion object {
            fun parseOrNull(word: String?): Choice? = entries.firstOrNull { it.word == word?.trim()?.lowercase() }
        }
    }

    data class Input(
        /** Phone supports OneiOS ([OneiosSystem.offeredOn]). */
        val offered: Boolean,
        /** Currently active engine in `$STAGE/config/xnuhost.conf` (defaults to [OneiosEngine.XNU]). */
        val currentEngine: OneiosEngine,
        /** Whether a OneiOS runtime is already staged on this phone. */
        val hasStagedRuntime: Boolean,
        /** Whether an iOS image set is already staged on this phone. */
        val hasStagedImage: Boolean,
        /** Whether the staged runtime carries a verified `bin/ikernel` executable. */
        val ikernelAvailable: Boolean,
        /** Previously recorded user choice from this prompt (null = never answered). */
        val savedChoice: Choice?,
        /** True while an iOS session is open/returning or an iOS job is running. */
        val sessionBusy: Boolean,
        /** True once initial status has been read from root (so we know engine and staged state). */
        val statusLoaded: Boolean,
        /** True on iOS 27 phones where iKernel is the recommended default (false on iOS 16.5-only phones). */
        val ikernelRecommended: Boolean = true,
    )

    /**
     * Returns which audience variant to show ([Audience.NEW_USER] vs [Audience.EXISTING_USER]), or null if the
     * prompt must not be shown right now.
     *
     * Guarantees:
     * - Never shown if OneiOS is not offered on this phone or iKernel is not recommended here (iOS 16.5 devices).
     * - Never shown if the user is already using [OneiosEngine.IKERNEL].
     * - Never shown when iKernel is already ready in the staged runtime (auto-selected seamlessly via
     *   [shouldAutoSelectDefaultIkernel] without interrupting the user with a modal prompt).
     * - Never shown again once the user has chosen or dismissed ([savedChoice] != null).
     * - Deferred until status is loaded and no session/job is busy.
     */
    fun audienceToOffer(input: Input): Audience? {
        if (!input.offered || !input.ikernelRecommended) return null
        if (input.currentEngine == OneiosEngine.IKERNEL) return null
        if (input.hasStagedRuntime && input.ikernelAvailable) return null
        if (input.savedChoice != null) return null
        if (input.sessionBusy || !input.statusLoaded) return null
        return if (!input.hasStagedRuntime && !input.hasStagedImage) Audience.NEW_USER else Audience.EXISTING_USER
    }

    /**
     * Whether iKernel should be auto-selected by default on an iOS 27 phone: true when the user has never
     * explicitly picked Hosted XNU or Gunyah and a runtime with `bin/ikernel` + GPU host is staged and writable.
     */
    fun shouldAutoSelectDefaultIkernel(
        ikernelRecommended: Boolean,
        savedChoice: Choice?,
        gunyahSelected: Boolean,
        currentEngine: OneiosEngine,
        hasStagedRuntime: Boolean,
        ikernelAvailable: Boolean,
        canWrite: Boolean,
        sessionOpen: Boolean,
    ): Boolean = ikernelRecommended &&
        savedChoice == null &&
        !gunyahSelected &&
        currentEngine != OneiosEngine.IKERNEL &&
        hasStagedRuntime &&
        ikernelAvailable &&
        canWrite &&
        !sessionOpen

    /**
     * Whether a pending "Try iKernel" choice (saved before a runtime with `bin/ikernel` was staged) should now be
     * applied automatically via `OneiosConfJob.setEngine(IKERNEL)`.
     */
    fun shouldApplyPendingIkernel(
        pendingIkernel: Boolean,
        currentEngine: OneiosEngine,
        hasStagedRuntime: Boolean,
        ikernelAvailable: Boolean,
        canWrite: Boolean,
        sessionOpen: Boolean,
    ): Boolean = pendingIkernel &&
        currentEngine != OneiosEngine.IKERNEL &&
        hasStagedRuntime &&
        ikernelAvailable &&
        canWrite &&
        !sessionOpen
}
