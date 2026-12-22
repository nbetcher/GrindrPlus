package com.grindrplus.core

import com.grindrplus.manager.settings.FeatureState
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureDefinitionsTest {
    /** ON would switch Grindr's protection against sending a message twice off. */
    @Test
    fun messagesStayProtectedAgainstDoubleSending() {
        val def = FeatureDefinitions.ALL.single { it.assignmentKey == "android-chat-double-send-fix-killswitch" }
        assertEquals(FeatureState.OFF, def.defaultState)
    }
}
