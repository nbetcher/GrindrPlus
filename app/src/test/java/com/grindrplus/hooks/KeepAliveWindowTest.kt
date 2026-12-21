package com.grindrplus.hooks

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
    fun reopenResetsDeadline() {
        val w = KeepAliveWindow()
        w.openFor(0, 100)
        w.openFor(1_000, 100)
        assertTrue(w.isOpen(1_050))
        assertFalse(w.isOpen(150))
    }

    @Test
    fun closedByDefault() {
        assertFalse(KeepAliveWindow().isOpen(0))
    }
}
