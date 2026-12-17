package com.grindrplus.hooks.antiblock

import com.grindrplus.core.http.ProfileLookup
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockDecisionTest {
    @Test
    fun decide_notVisibleAlertsBlocked() {
        assertEquals(
            BlockDecision.ALERT_BLOCKED,
            decide(ProfileLookup.NotVisible, fromLiveEvent = false, alreadyAlerted = false)
        )
    }

    @Test
    fun decide_alreadyAlertedIsNothing() {
        assertEquals(
            BlockDecision.NOTHING,
            decide(ProfileLookup.NotVisible, fromLiveEvent = true, alreadyAlerted = true)
        )
    }

    @Test
    fun decide_visibleFromBackgroundIsNothing() {
        assertEquals(
            BlockDecision.NOTHING,
            decide(ProfileLookup.Visible("x"), fromLiveEvent = false, alreadyAlerted = false)
        )
    }

    @Test
    fun decide_visibleFromLiveEventUnblocked() {
        assertEquals(
            BlockDecision.ALERT_UNBLOCKED,
            decide(ProfileLookup.Visible("x"), fromLiveEvent = true, alreadyAlerted = false)
        )
    }

    @Test
    fun decide_unknownLookupNeverAlerts() {
        assertEquals(
            BlockDecision.NOTHING,
            decide(ProfileLookup.Unknown, fromLiveEvent = true, alreadyAlerted = false)
        )
    }
}
