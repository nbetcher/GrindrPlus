package com.grindrplus.bridge

import com.grindrplus.core.ConfigPatch
import com.grindrplus.core.Constants
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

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
    fun settings_lookingCreatesNoFile() {
        val file = settingsFile()
        val store = SettingsFileStore(file)
        assertNull(store.readIfPresent())
        assertFalse(file.exists())

        file.writeText("{\"a\":1}")
        assertEquals("{\"a\":1}", store.readIfPresent())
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
        // A damaged copy holds the same names and ids: it goes too.
        val aside = File(temp.root, "task_runs.json.bad-1").apply { writeText("[{") }
        store.clear()
        assertEquals(0, JSONArray(store.read()).length())
        assertTrue(!aside.exists())
    }

    @Test
    fun records_onlyOneDamagedCopyIsKept() {
        val file = File(temp.root, "task_runs.json")
        File(temp.root, "task_runs.json.bad-1").writeText("[{")
        file.writeText("[{\"n\": 1},")
        JsonRecordFile(file).append(JSONObject().put("n", 2))
        assertEquals(1, temp.root.listFiles()!!.count { it.name.startsWith("task_runs.json.bad-") })
    }

    @Test
    fun records_unreadableFileIsLeftAlone() {
        // A folder in its place: reading fails, and it isn't damaged JSON.
        val file = File(temp.root, "task_runs.json").apply { mkdirs() }
        val store = JsonRecordFile(file)
        try {
            store.append(JSONObject().put("n", 1))
            fail("Expected IOException")
        } catch (_: IOException) {
            // Expected: the caller keeps its message.
        }
        assertTrue(file.isDirectory)
        assertEquals(1, temp.root.listFiles()!!.size)
    }

    @Test
    fun records_repeatIsSkipped() {
        val store = JsonRecordFile(File(temp.root, "task_runs.json"))
        val isFirst: (JSONObject) -> Boolean = { it.optInt("n") == 1 }
        store.append(JSONObject().put("n", 1), isFirst)
        store.append(JSONObject().put("n", 2)) { it.optInt("n") == 2 }
        store.append(JSONObject().put("n", 1), isFirst)
        assertEquals(2, JSONArray(store.read()).length())
    }

    @Test
    fun settings_changeOnOldFormatKeepsTheOldChoices() {
        val file = settingsFile()
        val hook = JSONObject().put("description", "d").put("enabled", true)
        file.writeText(JSONObject().put("hooks", JSONObject().put("A", hook)).toString())
        val pkg = Constants.GRINDR_PACKAGE_NAME

        val store = SettingsFileStore(file)
        store.applyPatch(JSONArray().put(ConfigPatch.set(listOf("clones", pkg, "x"), 1)).toString())

        val entry = JSONObject(store.read()).getJSONObject("clones").getJSONObject(pkg)
        assertEquals(1, entry.getInt("x"))
        assertTrue(entry.getJSONObject("hooks").getJSONObject("A").getBoolean("enabled"))
    }

    @Test
    fun settings_olderModulesCopyDoesNotUndoChanges() {
        fun hook(enabled: Boolean) = JSONObject().put("description", "d").put("enabled", enabled)
        fun settings(hooks: JSONObject) = JSONObject().put("material_you", true)
            .put("clones", JSONObject().put("pkg", JSONObject().put("hooks", hooks)))

        val store = SettingsFileStore(settingsFile())
        store.replace(settings(JSONObject().put("A", hook(false)).put("New", hook(true))).toString())

        // The old module's copy: from before A was switched off, without "New", then a teleport.
        val copy = settings(JSONObject().put("A", hook(true)).put("Old", hook(true)))
            .put("material_you", false)
        copy.getJSONObject("clones").getJSONObject("pkg").put("current_location", "1.0,2.0").put("other", 1)
        copy.getJSONObject("clones").put("someone.else", JSONObject().put("current_location", "3.0,4.0"))
        store.mergeFromOlderModule(copy.toString(), listOf("pkg"))

        val json = JSONObject(store.read())
        val entry = json.getJSONObject("clones").getJSONObject("pkg")
        val hooks = entry.getJSONObject("hooks")
        assertEquals("1.0,2.0", entry.getString("current_location"))
        assertEquals(false, hooks.getJSONObject("A").getBoolean("enabled"))
        assertTrue(hooks.has("New"))
        assertTrue(hooks.has("Old"))
        assertTrue(json.getBoolean("material_you"))
        assertTrue(!entry.has("other"))
        assertTrue(!json.getJSONObject("clones").has("someone.else"))
    }

    @Test
    fun due_timeInTheFutureCountsAsDue() {
        assertTrue(isDue(now = 1_000, last = 9_000, intervalMs = 100))
        assertTrue(isDue(now = 1_000, last = 900, intervalMs = 100))
        assertTrue(!isDue(now = 1_000, last = 901, intervalMs = 100))
    }
}
