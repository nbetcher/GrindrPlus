package com.grindrplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepAliveWindowTest {
    @Test
    fun openThenOpenUntilDeadline() {
        val w = KeepAliveWindow()
        w.openFor(1_000, 500)
        assertTrue(w.isOpen(1_000))
        assertTrue(w.isOpen(1_499))
        assertFalse(w.isOpen(1_500))
        assertFalse(w.isOpen(2_000))
    }

    @Test
    fun closeEndsWindow() {
        val w = KeepAliveWindow()
        w.openFor(0, 1_000)
        w.close()
        assertFalse(w.isOpen(10))
    }

    @Test
    fun openAgainAfterDeadlineStartsANewWindow() {
        val w = KeepAliveWindow()
        w.openFor(0, 100)          // old deadline = 100
        w.openFor(1_000, 100)      // the old one is over: new deadline = 1_100
        assertTrue(w.isOpen(1_050))
        assertFalse(w.isOpen(1_100))
    }

    @Test
    fun openingTwiceKeepsTheFirstDeadline() {
        val w = KeepAliveWindow()
        w.openFor(0, 100)
        w.openFor(50, 100)
        assertEquals(50L, w.remaining(50))
        assertFalse(w.isOpen(100))
    }

    @Test
    fun remainingBeforeAtAndAfterTheDeadline() {
        val w = KeepAliveWindow()
        assertEquals(0L, w.remaining(0))
        w.openFor(1_000, 500)
        assertEquals(500L, w.remaining(1_000))
        assertEquals(1L, w.remaining(1_499))
        assertEquals(0L, w.remaining(1_500))
        assertEquals(0L, w.remaining(9_000))
        w.close()
        assertEquals(0L, w.remaining(1_100))
    }

    @Test
    fun closedByDefault() {
        assertFalse(KeepAliveWindow().isOpen(0))
    }
}
