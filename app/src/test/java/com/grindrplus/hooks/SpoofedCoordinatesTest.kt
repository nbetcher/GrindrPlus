package com.grindrplus.hooks

import com.grindrplus.core.Config
import com.grindrplus.core.SettingsBackend
import com.grindrplus.core.SettingsSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which place is used instead of the phone's position, for every mix of settings. */
class SpoofedCoordinatesTest {
    private val paris = Place(48.85, 2.35)
    private val newYork = Place(40.7, -74.0)

    private fun settings(spooferOn: Boolean, forced: String, teleport: String) {
        val hooks = JSONObject().put(LocationSpoofer.NAME, JSONObject().put("enabled", spooferOn))
        val grindr = JSONObject()
            .put("hooks", hooks)
            .put("forced_coordinates", forced)
            .put("current_location", teleport)
        useSettings(JSONObject().put("clones", JSONObject().put("pkg", grindr)))
    }

    private fun useSettings(json: JSONObject) {
        Config.discardUnsentChanges()
        Config.initialize("pkg", object : SettingsBackend {
            override fun load(): Pair<JSONObject?, SettingsSource> = json to SettingsSource.SAVED_COPY
            override fun savePatch(patch: JSONArray) {}
            override fun replaceAll(json: JSONObject) {}
        })
    }

    @After
    fun forget() = useSettings(JSONObject())

    @Test
    fun forcedWinsOverTeleport() {
        settings(spooferOn = true, forced = "40.7,-74.0", teleport = "48.85, 2.35")
        assertEquals(newYork, SpoofedCoordinates.active())
        assertEquals(newYork, SpoofedCoordinates.inUse())
    }

    @Test
    fun emptyOrInvalidForcedFallsBackToTeleport() {
        for (forced in listOf("", "  ", "200,10", "here")) {
            settings(spooferOn = true, forced = forced, teleport = "48.85,2.35")
            assertNull(SpoofedCoordinates.forced())
            assertEquals(paris, SpoofedCoordinates.active())
        }
    }

    @Test
    fun nothingSetMeansNothingUsed() {
        settings(spooferOn = true, forced = "", teleport = "")
        assertNull(SpoofedCoordinates.active())
        assertNull(SpoofedCoordinates.inUse())
    }

    @Test
    fun withTheHookOffNothingIsInUse() {
        settings(spooferOn = false, forced = "40.7,-74.0", teleport = "48.85,2.35")
        assertNull(SpoofedCoordinates.inUse())
    }
}
