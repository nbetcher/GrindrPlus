package com.grindrplus.hooks.presence

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineWindowTest {
    private val minute = 60_000L
    private val onlineUntil = 1_797_000_000_000L // a clock time in 2026

    @Test
    fun tenMinutesIsGrindrsOwnRule() {
        val setting = OnlineWindow.GRINDR_WINDOW_MS
        assertTrue(OnlineWindow.isOnline(onlineUntil - minute, onlineUntil, setting))
        assertTrue(OnlineWindow.isOnline(onlineUntil, onlineUntil, setting))
        assertFalse(OnlineWindow.isOnline(onlineUntil + 1, onlineUntil, setting))
    }

    @Test
    fun shorterSettingEndsSooner() {
        val setting = 3 * minute
        assertTrue(OnlineWindow.isOnline(onlineUntil - 8 * minute, onlineUntil, setting))
        assertFalse(OnlineWindow.isOnline(onlineUntil - 6 * minute, onlineUntil, setting))
    }

    @Test
    fun longerSettingLastsLonger() {
        val setting = 20 * minute
        assertTrue(OnlineWindow.isOnline(onlineUntil + 9 * minute, onlineUntil, setting))
        assertFalse(OnlineWindow.isOnline(onlineUntil + 11 * minute, onlineUntil, setting))
    }

    @Test
    fun smallNumberIsNotATime() {
        assertFalse(OnlineWindow.isBelievable(123_456_789L))
        assertTrue(OnlineWindow.isBelievable(onlineUntil))
    }
}
