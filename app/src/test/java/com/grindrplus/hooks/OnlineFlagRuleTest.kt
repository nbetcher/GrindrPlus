package com.grindrplus.hooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Feature granting must not answer the one flag the online indicator needs switched off. */
class OnlineFlagRuleTest {
    @Test
    fun onlyThatFlagAndOnlyWhileTheIndicatorIsOn() {
        assertTrue(leftToOnlineIndicator("online-until-updates", true))
        assertFalse(leftToOnlineIndicator("online-until-updates", false))
        assertFalse(leftToOnlineIndicator("gender-filter", true))
        assertFalse(leftToOnlineIndicator(null, true))
    }
}
