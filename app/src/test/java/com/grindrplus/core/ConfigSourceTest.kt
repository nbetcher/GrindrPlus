package com.grindrplus.core

import com.grindrplus.BuildConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigSourceTest {
    private class FakeBackend(
        private val json: JSONObject?,
        private val source: SettingsSource
    ) : SettingsBackend {
        val saves = mutableListOf<JSONObject>()

        override fun load(): Pair<JSONObject?, SettingsSource> =
            json?.let { JSONObject(it.toString()) } to source

        override fun save(json: JSONObject) {
            saves += json
        }
    }

    private fun completeSettings(): JSONObject = JSONObject()
        .put("gplus_version_code", BuildConfig.VERSION_CODE)
        .put("clones", JSONObject().put("pkg", JSONObject().put("hooks", JSONObject())))

    @Test
    fun config_defaultsSourceNeverSendsToManager() {
        val backend = FakeBackend(null, SettingsSource.DEFAULTS)
        Config.initialize("pkg", backend)
        assertEquals(SettingsSource.DEFAULTS, Config.source)

        Config.put("x", 1)

        assertTrue(backend.saves.isEmpty())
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

        assertTrue(backend.saves.isEmpty())
    }

    @Test
    fun config_liveSourceSends() {
        val backend = FakeBackend(completeSettings(), SettingsSource.LIVE)
        Config.initialize("pkg", backend)
        assertEquals(SettingsSource.LIVE, Config.source)
        backend.saves.clear()

        Config.put("x", 1)

        assertEquals(1, backend.saves.size)
    }
}
