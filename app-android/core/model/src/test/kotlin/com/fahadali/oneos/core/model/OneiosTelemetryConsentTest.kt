package com.fahadali.oneos.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosTelemetryConsentTest {
    @Test fun anUnsetChoiceCanBeOfferedButCannotShare() {
        assertTrue(OneiosTelemetryConsent.shouldOffer(null, trackerAvailable = true, sessionBusy = false))
        assertFalse(OneiosTelemetryConsent.sharingEnabled(null))
    }

    @Test fun aStoredChoiceDoesNotPromptAgain() {
        assertFalse(OneiosTelemetryConsent.shouldOffer(false, trackerAvailable = true, sessionBusy = false))
        assertFalse(OneiosTelemetryConsent.shouldOffer(true, trackerAvailable = true, sessionBusy = false))
        assertFalse(OneiosTelemetryConsent.sharingEnabled(false))
        assertTrue(OneiosTelemetryConsent.sharingEnabled(true))
    }

    @Test fun anUnavailableTrackerOrBusySessionDefersTheOffer() {
        assertFalse(OneiosTelemetryConsent.shouldOffer(null, trackerAvailable = false, sessionBusy = false))
        assertFalse(OneiosTelemetryConsent.shouldOffer(null, trackerAvailable = true, sessionBusy = true))
    }
}
