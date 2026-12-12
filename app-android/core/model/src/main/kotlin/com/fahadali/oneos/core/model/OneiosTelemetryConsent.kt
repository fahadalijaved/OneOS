package com.fahadali.oneos.core.model

/** No stored choice is different from an explicit refusal, but both keep automatic sharing off. */
object OneiosTelemetryConsent {
    fun sharingEnabled(choice: Boolean?): Boolean = choice == true

    fun shouldOffer(choice: Boolean?, trackerAvailable: Boolean, sessionBusy: Boolean): Boolean =
        choice == null && trackerAvailable && !sessionBusy
}
