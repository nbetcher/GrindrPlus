package com.grindrplus.hooks.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLoadGateTest {
    private var now = 5_000L
    private val gate = SettingsLoadGate(clock = { now }, retryMs = 60_000L, stuckMs = 300_000L)

    @Test
    fun loadsOncePerAccount() {
        assertTrue(gate.start("1"))
        assertFalse(gate.start("1"))
        gate.loaded("1")
        gate.finished("1")
        now += 3_600_000
        assertFalse(gate.start("1"))
        assertTrue(gate.start("2"))
    }

    @Test
    fun aFailedLoadIsTriedAgainAfterAMinute() {
        assertTrue(gate.start("1"))
        gate.finished("1")
        now += 59_999
        assertFalse(gate.start("1"))
        now += 1
        assertTrue(gate.start("1"))
    }

    @Test
    fun aRunningLoadIsNotDoubledUnlessItIsStuck() {
        assertTrue(gate.start("1"))
        now += 120_000
        assertFalse(gate.start("1"))
        now += 180_000
        assertTrue(gate.start("1"))
    }

    @Test
    fun nothingIsLoadedWhileLoggedOut() {
        assertFalse(gate.start(null))
    }

    @Test
    fun grindrLoadingItByItselfCounts() {
        gate.loaded("1")
        assertFalse(gate.start("1"))
    }
}
