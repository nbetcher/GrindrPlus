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

    @Test
    fun ownDoing_knownHereNeedsNoServer() {
        for (server in listOf<Set<Long>?>(null, emptySet(), setOf(5L))) {
            assertEquals(true, ownDoing(explained = true, local = null, server = server, partner = 5))
            assertEquals(true, ownDoing(explained = false, local = true, server = server, partner = 5))
        }
    }

    @Test
    fun ownDoing_serverDecidesTheRest() {
        for (local in listOf(null, false)) {
            assertEquals(true, ownDoing(false, local, server = setOf(5L), partner = 5))
            assertEquals(false, ownDoing(false, local, server = setOf(6L), partner = 5))
        }
    }

    @Test
    fun ownDoing_noAnswerIsUnknown() {
        for (local in listOf(null, false)) assertEquals(null, ownDoing(false, local, server = null, partner = 5))
    }
}
