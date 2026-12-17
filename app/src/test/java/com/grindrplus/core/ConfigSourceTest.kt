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
        var source: SettingsSource
    ) : SettingsBackend {
        val patches = mutableListOf<JSONArray>()
        val replacements = mutableListOf<JSONObject>()

        override fun load(): Pair<JSONObject?, SettingsSource> =
            json?.let { JSONObject(it.toString()) } to source

        override fun savePatch(patch: JSONArray) {
            patches += patch
        }

        override fun replaceAll(json: JSONObject) {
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
}
