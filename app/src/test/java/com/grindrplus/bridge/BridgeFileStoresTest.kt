package com.grindrplus.bridge

import com.grindrplus.core.ConfigPatch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BridgeFileStoresTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun settingsFile() = File(temp.root, "grindrplus.json")

    private fun assertNotLoaded(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // Expected: "not loaded", not empty settings.
        }
    }

    @Test
    fun settings_missingFileIsEmptySettings() {
        assertEquals("{}", SettingsFileStore(settingsFile()).read())
    }

    @Test
    fun settings_blankOrDamagedFileIsNotLoaded() {
        val file = settingsFile()
        file.writeText("   ")
        assertNotLoaded { SettingsFileStore(file).read() }

        file.writeText("{\"half\": ")
        assertNotLoaded { SettingsFileStore(file).read() }
        // A patch can't build on a damaged file either.
        assertNotLoaded {
            SettingsFileStore(file).applyPatch(JSONArray().put(ConfigPatch.set(listOf("x"), 1)).toString())
        }
    }

    @Test
    fun settings_fullReplaceRepairsADamagedFile() {
        val file = settingsFile()
        file.writeText("{oops")
        val store = SettingsFileStore(file)
        store.replace("{}")
        assertEquals(0, JSONObject(store.read()).length())
    }

    @Test
    fun settings_patchesApplyToTheCurrentFile() {
        val file = settingsFile()
        val store = SettingsFileStore(file)
        store.replace(JSONObject().put("a", 1).put("b", 1).toString())

        // Two sides, each changing only its own key, never undo each other.
        store.applyPatch(JSONArray().put(ConfigPatch.set(listOf("a"), 2)).toString())
        store.applyPatch(JSONArray().put(ConfigPatch.set(listOf("b"), 3)).toString())

        val json = JSONObject(store.read())
        assertEquals(2, json.getInt("a"))
        assertEquals(3, json.getInt("b"))
        assertTrue(File(temp.root, "grindrplus.json.tmp").exists().not())
    }

    @Test
    fun records_capKeepsNewest() {
        val store = JsonRecordFile(File(temp.root, "task_runs.json"), maxEntries = 3)
        (1..5).forEach { store.append(JSONObject().put("n", it)) }

        val records = JSONArray(store.read())
        assertEquals(3, records.length())
        assertEquals(3, records.getJSONObject(0).getInt("n"))
        assertEquals(5, records.getJSONObject(2).getInt("n"))
    }

    @Test
    fun records_damagedFileIsMovedAsideAndRestarted() {
        val file = File(temp.root, "block_events.json")
        file.writeText("[{\"n\": 1},")
        val store = JsonRecordFile(file)

        store.append(JSONObject().put("n", 2))

        val records = JSONArray(store.read())
        assertEquals(1, records.length())
        assertEquals(2, records.getJSONObject(0).getInt("n"))
        assertTrue(temp.root.listFiles()!!.any { it.name.startsWith("block_events.json.bad-") })
    }

    @Test
    fun records_clearEmptiesTheList() {
        val store = JsonRecordFile(File(temp.root, "task_runs.json"))
        store.append(JSONObject().put("n", 1))
        store.clear()
        assertEquals(0, JSONArray(store.read()).length())
    }
}
