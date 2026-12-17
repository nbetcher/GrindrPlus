package com.grindrplus.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HookHelpersTest {
    // ---- DisableUpdates: VersionNames ----

    @Test
    fun version_parsesDottedNumbersAndTrims() {
        assertEquals(listOf(26, 24, 0), VersionNames.parse("26.24.0 "))
        assertEquals(listOf(26, 24, 0), VersionNames.parse(" 26.24.0"))
    }

    @Test
    fun version_malformedIsNull() {
        assertNull(VersionNames.parse("v26.24.0"))
        assertNull(VersionNames.parse("26.25.0-beta"))
        assertNull(VersionNames.parse(""))
        assertNull(VersionNames.parse("26..1"))
    }

    @Test
    fun version_compare() {
        assertTrue(VersionNames.compare("26.9.1", "26.0.1")!! > 0)
        assertTrue(VersionNames.compare("26.0.1", "26.9.1")!! < 0)
        assertEquals(0, VersionNames.compare("26.0", "26.0.0"))
        assertTrue(VersionNames.compare("26.10.0", "26.9.9")!! > 0)
    }

    @Test
    fun version_compareWithMalformedIsNull() {
        assertNull(VersionNames.compare("26.24.0-rc1", "26.0.1"))
        assertNull(VersionNames.compare("26.9.1", "26.0.1 (beta)"))
    }

    // ---- LocationSpoofer: SpoofedCoordinates ----

    @Test
    fun coordinates_emptyForcedFallsBackToTeleport() {
        assertEquals("40.7,-74.0", SpoofedCoordinates.pick("", "40.7,-74.0"))
        assertEquals("40.7,-74.0", SpoofedCoordinates.pick("  ", "40.7,-74.0"))
        assertEquals("40.7,-74.0", SpoofedCoordinates.pick(null, "40.7,-74.0"))
    }

    @Test
    fun coordinates_forcedWinsWhenSet() {
        assertEquals("1.0,2.0", SpoofedCoordinates.pick("1.0,2.0", "40.7,-74.0"))
    }

    @Test
    fun coordinates_noneSetIsEmpty() {
        assertEquals("", SpoofedCoordinates.pick("", ""))
        assertEquals("", SpoofedCoordinates.pick(null, null))
    }

    @Test
    fun coordinates_rangeCheck() {
        assertTrue(SpoofedCoordinates.isValid(-33.8688, 151.2093))
        assertTrue(SpoofedCoordinates.isValid(90.0, 180.0))
        assertTrue(SpoofedCoordinates.isValid(-90.0, -180.0))
        assertFalse(SpoofedCoordinates.isValid(151.2093, -33.8688))
        assertFalse(SpoofedCoordinates.isValid(0.0, 180.5))
        assertFalse(SpoofedCoordinates.isValid(Double.NaN, 0.0))
        assertFalse(SpoofedCoordinates.isValid(0.0, Double.POSITIVE_INFINITY))
    }

    // ---- StatusDialog: RestartCleanup ----

    @Test
    fun restart_keepsLSPatchFolder() {
        assertTrue(RestartCleanup.isKept("lspatch"))
        assertTrue(RestartCleanup.isKept("LSPatch"))
    }

    @Test
    fun restart_clearsOtherCacheEntries() {
        assertFalse(RestartCleanup.isKept("image_manager_disk_cache"))
        assertFalse(RestartCleanup.isKept("WebView"))
        assertFalse(RestartCleanup.isKept("lspatch_old"))
    }
}
