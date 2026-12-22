package com.grindrplus.core

import com.grindrplus.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ConfigSourceTest {
    private class FakeBackend(
        var json: JSONObject?,
        var source: SettingsSource,
        override val keepsChanges: Boolean = false
    ) : SettingsBackend {
        var failWrites = false

        val patches = mutableListOf<JSONArray>()
        val replacements = mutableListOf<JSONObject>()

        override fun load(): Pair<JSONObject?, SettingsSource> =
            json?.let { JSONObject(it.toString()) } to source

        override fun savePatch(patch: JSONArray) {
            if (failWrites) throw IllegalStateException("storage full")
            patches += patch
        }

        /** Nothing is ever delivered here, so every change stays pending. */
        override fun pendingChanges(): JSONArray =
            if (keepsChanges) patches.fold(JSONArray(), ConfigPatch::merge) else JSONArray()

        override fun replaceAll(json: JSONObject) {
            if (failWrites) throw IllegalStateException("storage full")
            replacements += json
        }

        /** Every operation sent so far, in order. */
        fun ops(): List<JSONObject> = patches.flatMap { p -> (0 until p.length()).map { p.getJSONObject(it) } }
    }

    private fun completeSettings(): JSONObject = JSONObject()
        .put("gplus_version_code", BuildConfig.VERSION_CODE)
        .put("clones", JSONObject().put("pkg", JSONObject().put("hooks", JSONObject())))

    private fun JSONObject.pathList(): List<String> {
        val path = getJSONArray("path")
        return (0 until path.length()).map { path.getString(it) }
    }

    @Before
    fun reset() {
        Config.discardUnsentChanges()
    }

    @Test
    fun config_defaultsSourceNeverSendsToManager() {
        val backend = FakeBackend(null, SettingsSource.DEFAULTS)
        Config.initialize("pkg", backend)
        assertEquals(SettingsSource.DEFAULTS, Config.source)

        Config.put("x", 1)

        assertTrue(backend.patches.isEmpty())
        assertTrue(backend.replacements.isEmpty())
    }

    @Test
    fun config_savedCopyServesReadsButDoesNotSend() {
        val saved = JSONObject()
            .put("clones", JSONObject().put("pkg", JSONObject().put("x", 5)))
        val backend = FakeBackend(saved, SettingsSource.SAVED_COPY)
        Config.initialize("pkg", backend)
        assertEquals(SettingsSource.SAVED_COPY, Config.source)

        assertEquals(5, Config.get("x", 0))
        Config.put("x", 6)

        assertTrue(backend.patches.isEmpty())
    }

    @Test
    fun config_liveSourceSendsOnlyTheChangedKey() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        assertEquals(SettingsSource.LIVE, Config.source)
        backend.patches.clear()

        Config.put("x", 1)

        assertEquals(1, backend.patches.size)
        val op = backend.ops().single()
        assertEquals(listOf("clones", "pkg", "x"), op.pathList())
        assertEquals(1, op.getInt("value"))
        assertTrue(backend.replacements.isEmpty())
    }

    @Test
    fun keepServiceRunningIsOneSettingForAllApps() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        backend.patches.clear()

        Config.put("keep_service_running", false)

        val op = backend.ops().single()
        assertEquals(listOf("keep_service_running"), op.pathList())
        assertEquals(false, op.get("value"))
    }

    @Test
    fun config_changesMadeBeforeLiveAreReappliedAndSent() {
        val saved = JSONObject()
            .put("clones", JSONObject().put("pkg", JSONObject().put("x", 5)))
        val backend = FakeBackend(saved, SettingsSource.SAVED_COPY)
        Config.initialize("pkg", backend)
        Config.put("x", 6)

        // Live settings arrive: the manager still has 5, and another key the module never saw.
        backend.json = completeSettings().apply {
            getJSONObject("clones").getJSONObject("pkg").put("x", 5).put("y", "manager")
        }
        backend.source = SettingsSource.LIVE

        assertTrue(Config.reloadFromManager())
        assertEquals(SettingsSource.LIVE, Config.source)
        assertEquals(6, Config.get("x", 0))
        assertEquals("manager", Config.get("y", ""))

        val sent = backend.ops().single { it.pathList() == listOf("clones", "pkg", "x") }
        assertEquals(6, sent.getInt("value"))
        // Nothing the module didn't change is sent.
        assertTrue(backend.ops().none { it.pathList() == listOf("clones", "pkg", "y") })
    }

    @Test
    fun config_reloadDoesNothingWhenAlreadyLive() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        assertFalse(Config.reloadFromManager())
    }

    @Test
    fun config_autoPutNeverOverwritesAStoredValue() {
        val backend = FakeBackend(null, SettingsSource.DEFAULTS)
        Config.initialize("pkg", backend)
        assertEquals(false, Config.get("flag", false, autoPut = true))

        backend.json = completeSettings().apply {
            getJSONObject("clones").getJSONObject("pkg").put("flag", true)
        }
        backend.source = SettingsSource.LIVE
        Config.reloadFromManager()

        // The default filled in before going live doesn't beat the user's stored value.
        assertEquals(true, Config.get("flag", false))
    }

    @Test
    fun config_fullReplaceIsAllowedWhenNotLive() {
        val backend = FakeBackend(null, SettingsSource.DEFAULTS)
        Config.initialize("pkg", backend)

        Config.writeRemoteConfig(JSONObject())

        assertEquals(1, backend.replacements.size)
    }

    @Test
    fun config_hookToggleSendsJustThatSwitch() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        Config.initHookSettings("Hook A", "desc", true)
        backend.patches.clear()

        Config.setHookEnabled("Hook A", false)

        val op = backend.ops().single()
        assertEquals(listOf("clones", "pkg", "hooks", "Hook A", "enabled"), op.pathList())
        assertEquals(false, op.getBoolean("value"))
    }

    @Test
    fun config_inOneSaveSendsAllChangesTogether() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        backend.patches.clear()

        Config.inOneSave {
            Config.initHookSettings("A", "a", true)
            Config.initHookSettings("B", "b", true)
            Config.setHookEnabled("B", false)
        }

        val stored = completeSettings()
        ConfigPatch.apply(stored, backend.patches.single())
        val hooks = stored.getJSONObject("clones").getJSONObject("pkg").getJSONObject("hooks")
        assertTrue(hooks.getJSONObject("A").getBoolean("enabled"))
        assertFalse(hooks.getJSONObject("B").getBoolean("enabled"))

        // Nothing changed: nothing to save. Afterwards each change goes out by itself again.
        Config.inOneSave { Config.initHookSettings("A", "a", true) }
        assertEquals(1, backend.patches.size)
        Config.put("x", 1)
        assertEquals(2, backend.patches.size)
    }

    @Test
    fun config_backendThatKeepsChangesGetsThemAtOnce() {
        val saved = JSONObject()
            .put("clones", JSONObject().put("pkg", JSONObject().put("x", 5)))
        val backend = FakeBackend(saved, SettingsSource.SAVED_COPY, keepsChanges = true)
        Config.initialize("pkg", backend)
        Config.put("x", 6)
        assertEquals(1, backend.patches.size)

        // Grindr closes and starts again without the manager: the saved copy still says 5.
        Config.initialize("pkg", backend)
        assertEquals(6, Config.get("x", 0))

        // The manager is back and still has 5 too.
        backend.json = completeSettings().apply {
            getJSONObject("clones").getJSONObject("pkg").put("x", 5)
        }
        backend.source = SettingsSource.LIVE
        assertTrue(Config.reloadFromManager())
        assertEquals(6, Config.get("x", 0))
    }

    @Test
    fun config_defaultLayoutIsNotRecordedAsAChange() {
        val backend = FakeBackend(null, SettingsSource.DEFAULTS, keepsChanges = true)
        Config.initialize("pkg", backend)
        assertTrue(backend.patches.isEmpty())
    }

    @Test
    fun config_oldFormatIsMovedBeforeChangesGoOnTop() {
        val pkg = Constants.GRINDR_PACKAGE_NAME
        val backend = FakeBackend(null, SettingsSource.DEFAULTS)
        Config.initialize(pkg, backend)
        Config.put("x", 1)

        backend.json = JSONObject()
            .put("gplus_version_code", BuildConfig.VERSION_CODE)
            .put("command_prefix", "!")
            .put("hooks", JSONObject().put("A", JSONObject().put("description", "d").put("enabled", true)))
        backend.source = SettingsSource.LIVE
        assertTrue(Config.reloadFromManager())

        assertTrue(Config.isHookEnabled("A"))
        assertEquals("!", Config.get("command_prefix", "/"))
        assertEquals(1, Config.get("x", 0))
    }

    @Test
    fun config_failedReplaceKeepsTheOldSettings() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        Config.put("x", 1)

        backend.failWrites = true
        assertFalse(Config.writeRemoteConfig(JSONObject()))
        assertEquals(1, Config.get("x", 0))

        backend.failWrites = false
        assertTrue(Config.writeRemoteConfig(JSONObject()))
        assertEquals(0, Config.get("x", 0))
    }

    @Test
    fun config_saysWhetherTheLastChangeWasSaved() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        backend.failWrites = true
        Config.put("x", 1)
        assertFalse(Config.lastChangeSaved)
        backend.failWrites = false
        Config.put("x", 2)
        assertTrue(Config.lastChangeSaved)
    }

    @Test
    fun config_getGivesTheKindAskedFor() {
        val json = completeSettings()
        json.getJSONObject("clones").getJSONObject("pkg")
            .put("nothing", JSONObject.NULL)
            .put("textTrue", "true")
            .put("object", JSONObject())
            .put("number", 7)
            .put("flag", true)
        Config.initialize("pkg", FakeBackend(json, SettingsSource.LIVE))

        assertEquals(true, Config.get("nothing", true))
        assertEquals("d", Config.get("nothing", "d"))
        assertEquals(true, Config.get("textTrue", false))
        assertEquals(false, Config.get("object", false))
        assertEquals("d", Config.get("object", "d"))
        assertEquals("7", Config.get("number", ""))
        assertEquals("true", Config.get("flag", "off"))
    }

    @Test
    fun config_getForPackageOnlyReads() {
        val json = completeSettings()
        json.getJSONObject("clones").put("other", JSONObject().put("x", 9))
        Config.initialize("pkg", FakeBackend(json, SettingsSource.LIVE))

        assertEquals(9, Config.getForPackage("other", "x", 1))
        assertEquals(1, Config.getForPackage("missing", "x", 1))
        assertFalse(Config.isTaskEnabled("t", "missing"))
        assertEquals("pkg", Config.getCurrentPackage())
    }

    @Test
    fun config_incompleteEntriesAreReadAndRepaired() {
        val json = completeSettings()
        json.getJSONObject("clones").getJSONObject("pkg").getJSONObject("hooks")
            .put("No text", JSONObject().put("enabled", true))
            .put("No switch", JSONObject().put("description", "d"))
            .put("Not an entry", "text")
        Config.initialize("pkg", FakeBackend(json, SettingsSource.LIVE))

        assertEquals(mapOf("No text" to ("" to true), "No switch" to ("d" to false)), Config.getHooksSettings())
        assertFalse(Config.isHookEnabled("No switch"))

        Config.initHookSettings("No text", "new", false)
        Config.initHookSettings("No switch", "d", true)
        assertEquals("new" to true, Config.getHooksSettings()["No text"])
        assertEquals("d" to true, Config.getHooksSettings()["No switch"])
    }

    @Test
    fun config_changedTextIsStoredWithoutTouchingTheSwitch() {
        val json = completeSettings()
        json.getJSONObject("clones").getJSONObject("pkg").getJSONObject("hooks")
            .put("A", JSONObject().put("description", "old").put("enabled", false))
        val backend = FakeBackend(json, SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        backend.patches.clear()

        Config.initHookSettings("A", "new", true)

        assertEquals(listOf("clones", "pkg", "hooks", "A", "description"), backend.ops().single().pathList())
        assertEquals("new" to false, Config.getHooksSettings()["A"])
    }

    @Test
    fun config_keepAliveStoredAsOnByOldDefaultIsSwitchedOffOnce() {
        val name = "Keep Alive WebSocket"
        val oldText = "Prevents WebSocket disconnections when app goes to background. Causes battery drain, use with caution."
        val json = completeSettings()
        json.getJSONObject("clones").getJSONObject("pkg").getJSONObject("hooks")
            .put(name, JSONObject().put("description", oldText).put("enabled", true))
        Config.initialize("pkg", FakeBackend(json, SettingsSource.LIVE))

        Config.initHookSettings(name, "new text", false)
        assertEquals("new text" to false, Config.getHooksSettings()[name])

        // Switched on by the user from here on: stays on.
        Config.setHookEnabled(name, true)
        Config.initHookSettings(name, "new text", false)
        assertTrue(Config.isHookEnabled(name))
    }
}
