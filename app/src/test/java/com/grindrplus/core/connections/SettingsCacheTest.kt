package com.grindrplus.core.connections

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun cache_roundTrip() {
        val cache = SettingsCache(File(temp.root, "grindrplus_settings.json"))
        cache.write(JSONObject().put("a", 1))
        assertEquals(1, cache.read()!!.getInt("a"))

        // A second write replaces the first.
        cache.write(JSONObject().put("a", 2))
        assertEquals(2, cache.read()!!.getInt("a"))
    }

    @Test
    fun cache_corruptFileReadsNull() {
        val file = File(temp.root, "grindrplus_settings.json")
        file.writeText("{oops")
        assertNull(SettingsCache(file).read())
    }
}
