package com.grindrplus.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ResetRequestTest {
    @Test
    fun reset_onlyLiveSettingsCount() {
        assertEquals(ResetStep.NOTHING, resetStep(SettingsSource.SAVED_COPY, true, 5L, null))
        assertEquals(ResetStep.NOTHING, resetStep(SettingsSource.DEFAULTS, true, 5L, null))
        assertEquals(ResetStep.RUN, resetStep(SettingsSource.LIVE, true, 5L, null))
    }

    @Test
    fun reset_switchedOffDoesNothing() {
        assertEquals(ResetStep.NOTHING, resetStep(SettingsSource.LIVE, false, 5L, null))
        assertEquals(ResetStep.NOTHING, resetStep(SettingsSource.LIVE, false, 5L, "5"))
    }

    @Test
    fun reset_runsOncePerRequest() {
        assertEquals(ResetStep.ONLY_SWITCH_OFF, resetStep(SettingsSource.LIVE, true, 5L, "5"))
        assertEquals(ResetStep.ONLY_SWITCH_OFF, resetStep(SettingsSource.LIVE, true, 5L, "5\n"))
        assertEquals(ResetStep.RUN, resetStep(SettingsSource.LIVE, true, 6L, "5"))
    }
}
