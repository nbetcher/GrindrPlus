package com.grindrplus.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerGateTest {
    private val trusted = setOf("aa11")
    private val allowed = setOf("com.grindrapp.android", "com.grindrapp.android.clone1")

    @Test
    fun gate_allowsOwnUid() {
        assertTrue(CallerGate.isAllowed(true, emptyList(), emptySet(), allowed, trusted))
    }

    @Test
    fun gate_allowsCloneWithManagerCert() {
        assertTrue(
            CallerGate.isAllowed(
                false, listOf("com.grindrapp.android.clone1"), setOf("aa11"), allowed, trusted
            )
        )
    }

    @Test
    fun gate_rejectsKnownNameWithWrongCert() {
        assertFalse(
            CallerGate.isAllowed(
                false, listOf("com.grindrapp.android"), setOf("bb22"), allowed, trusted
            )
        )
    }

    @Test
    fun gate_allowsGrindrThisManagerInstalledEvenWithUnknownCert() {
        assertTrue(
            CallerGate.isAllowed(
                false, listOf("com.grindrapp.android"), setOf("cc33"), allowed, trusted,
                installedByManager = true
            )
        )
    }

    @Test
    fun gate_installerDoesNotOpenUpOtherPackages() {
        assertFalse(
            CallerGate.isAllowed(
                false, listOf("com.evil"), setOf("cc33"), allowed, trusted,
                installedByManager = true
            )
        )
    }

    @Test
    fun gate_rejectsUnknownPackage() {
        assertFalse(
            CallerGate.isAllowed(false, listOf("com.evil"), setOf("aa11"), allowed, trusted)
        )
    }
}
