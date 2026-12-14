package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test fun aManualHistorySendNeedsNoAutomaticOptInAndRevocationStopsActiveSends() {
        assertTrue(OneiosTelemetryConsent.mayContinue(automatic = false, choice = false, startedAt = 0, currentRevision = 0))
        assertFalse(OneiosTelemetryConsent.mayContinue(automatic = true, choice = false, startedAt = 0, currentRevision = 0))
        assertFalse(OneiosTelemetryConsent.mayContinue(automatic = false, choice = false, startedAt = 0, currentRevision = 1))
        assertFalse(OneiosTelemetryConsent.mayContinue(automatic = true, choice = true, startedAt = 0, currentRevision = 1))
    }

    @Test fun onlyAPendingApprovedBackfillResumesAndItRespectsTheTrackerRetryTime() {
        assertNull(OneiosTelemetryConsent.automaticScope(false, historyPending = true, retryAtMs = 10, nowMs = 10))
        assertNull(OneiosTelemetryConsent.automaticScope(null, historyPending = true, retryAtMs = 10, nowMs = 10))
        assertNull(OneiosTelemetryConsent.automaticScope(true, historyPending = true, retryAtMs = 10, nowMs = 9))
        assertEquals(
            OneiosTelemetryConsent.AutomaticScope.PENDING_HISTORY,
            OneiosTelemetryConsent.automaticScope(true, historyPending = true, retryAtMs = 10, nowMs = 10),
        )
        assertEquals(
            OneiosTelemetryConsent.AutomaticScope.LATEST,
            OneiosTelemetryConsent.automaticScope(true, historyPending = false, retryAtMs = 0, nowMs = 10),
        )
    }
}
