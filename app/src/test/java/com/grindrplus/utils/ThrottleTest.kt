package com.grindrplus.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleTest {
    private var now = 1_000L
    private val throttle = Throttle(everyMs = 30_000L) { now }

    @Test
    fun saysYesOncePerInterval() {
        assertTrue(throttle.allow("a"))
        now += 29_999
        assertFalse(throttle.allow("a"))
        now += 1
        assertTrue(throttle.allow("a"))
    }

    @Test
    fun keysDoNotShareTheInterval() {
        assertTrue(throttle.allow("a"))
        assertTrue(throttle.allow("b"))
        assertFalse(throttle.allow("a"))
        assertTrue(throttle.allow())
    }

    @Test
    fun aNoDoesNotMakeTheWaitLonger() {
        assertTrue(throttle.allow("a"))
        now += 20_000
        assertFalse(throttle.allow("a"))
        now += 10_000
        assertTrue(throttle.allow("a"))
    }
}
