package com.fahadali.oneos.core.model

/** No stored choice is different from an explicit refusal, but both keep automatic sharing off. */
object OneiosTelemetryConsent {
    enum class AutomaticScope { LATEST, PENDING_HISTORY }

    fun sharingEnabled(choice: Boolean?): Boolean = choice == true

    fun shouldOffer(choice: Boolean?, trackerAvailable: Boolean, sessionBusy: Boolean): Boolean =
        choice == null && trackerAvailable && !sessionBusy

    /** A manual send has one-time consent. A change that switches sharing off revokes active sends. */
    fun mayContinue(automatic: Boolean, choice: Boolean?, startedAt: Long, currentRevision: Long): Boolean =
        startedAt == currentRevision && (!automatic || sharingEnabled(choice))

    fun automaticScope(choice: Boolean?, historyPending: Boolean, retryAtMs: Long, nowMs: Long): AutomaticScope? {
        if (!sharingEnabled(choice)) return null
        if (!historyPending) return AutomaticScope.LATEST
        return AutomaticScope.PENDING_HISTORY.takeIf { nowMs >= retryAtMs }
    }
}
