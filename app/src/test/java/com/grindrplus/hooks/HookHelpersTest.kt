package com.grindrplus.hooks

import com.grindrplus.persistence.model.TeleportLocationEntity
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
    fun coordinates_parse() {
        assertEquals(Place(40.7, -74.0), SpoofedCoordinates.parse("40.7,-74.0"))
        assertEquals(Place(40.7, -74.0), SpoofedCoordinates.parse(" 40.7, -74.0 "))
        assertNull(SpoofedCoordinates.parse(null))
        assertNull(SpoofedCoordinates.parse(""))
        assertNull(SpoofedCoordinates.parse("200.0,10.0"))
        assertNull(SpoofedCoordinates.parse("NaN,10.0"))
        assertNull(SpoofedCoordinates.parse("1,2,3"))
    }

    // ---- LocationSpoofer: whose position it is ----

    @Test
    fun provider_onlyGrindrsOwnPlacesAreLeftAlone() {
        assertTrue(isGrindrMadeProvider("city", "city", "map"))
        assertTrue(isGrindrMadeProvider("map", "city", "map"))
        for (provider in listOf("gps", "fused", "network", "something new", "", null)) {
            assertFalse(isGrindrMadeProvider(provider, "city", "map"))
        }
    }

    @Test
    fun provider_withoutTheNamesEverythingStaysSpoofed() {
        assertFalse(isGrindrMadeProvider("city", null, null))
        assertFalse(isGrindrMadeProvider(null, null, null))
    }

    // ---- LocationSpoofer: TeleportRow ----

    private val paris = TeleportLocationEntity("Paris", 48.85, 2.35)
    private val home = TeleportLocationEntity("Home", 1.0, 2.0)

    @Test
    fun row_placeWithoutNameIsFoundByItsCoordinates() {
        assertEquals(TeleportRow.Saved(paris), TeleportRow.pick(listOf(home, paris), Place(48.85, 2.35), ""))
    }

    @Test
    fun row_sameCoordinatesPreferTheStoredName() {
        val twin = TeleportLocationEntity("Hotel", 48.85, 2.35)
        assertEquals(TeleportRow.Saved(twin), TeleportRow.pick(listOf(paris, twin), Place(48.85, 2.35), "Hotel"))
    }

    @Test
    fun row_unsavedPlaceIsShownAsCurrent() {
        assertEquals(
            TeleportRow.Unsaved(Place(48.86, 2.36), "Paris"),
            TeleportRow.pick(listOf(home, paris), Place(48.86, 2.36), "Paris")
        )
        // The place in use was deleted from the list.
        assertEquals(
            TeleportRow.Unsaved(Place(48.85, 2.35), ""),
            TeleportRow.pick(emptyList(), Place(48.85, 2.35), "")
        )
    }

    @Test
    fun row_leftoverNameWithoutAPlaceIsOff() {
        assertEquals(TeleportRow.Off, TeleportRow.pick(listOf(paris), null, "Paris"))
    }

    @Test
    fun row_justAddedPlaceWins() {
        assertEquals(
            TeleportRow.Saved(home),
            TeleportRow.pick(listOf(paris, home), Place(48.85, 2.35), "Paris", "Home")
        )
    }

    // ---- LocationSpoofer: ForcedLocation ----

    @Test
    fun forcedOff_saysWhatIsUsedNow() {
        assertEquals(
            "Forced location is off. Grindr uses your real location.",
            ForcedLocation.offMessage(null, "Paris")
        )
        assertEquals(
            "Forced location is off. Teleport is on: Paris.",
            ForcedLocation.offMessage(Place(1.0, 2.0), "Paris")
        )
        assertEquals(
            "Forced location is off. Teleport is on: 1.0, 2.0.",
            ForcedLocation.offMessage(Place(1.0, 2.0), "")
        )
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
