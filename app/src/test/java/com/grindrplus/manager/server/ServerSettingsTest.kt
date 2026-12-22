package com.grindrplus.manager.server

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSettingsTest {
    /** In-memory stand-in for the manager's private prefs; counts commits to disk. */
    private class FakePrefs(initial: Map<String, Any> = emptyMap()) : SharedPreferences {
        val values = HashMap<String, Any>(initial)
        var commits = 0

        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (values[key] as MutableSet<String>?) ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as Int? ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as Long? ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as Float? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
        override fun contains(key: String): Boolean = key in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val puts = HashMap<String, Any>()
            private val removes = HashSet<String>()
            private var clear = false

            override fun putString(key: String, value: String?) = apply { if (value == null) removes += key else puts[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { if (values == null) removes += key else puts[key] = values }
            override fun putInt(key: String, value: Int) = apply { puts[key] = value }
            override fun putLong(key: String, value: Long) = apply { puts[key] = value }
            override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
            override fun remove(key: String) = apply { removes += key }
            override fun clear() = apply { clear = true }

            override fun commit(): Boolean {
                write()
                commits++
                return true
            }

            override fun apply() = write()

            private fun write() {
                if (clear) values.clear()
                removes.forEach { values.remove(it) }
                values.putAll(puts)
            }
        }
    }

    @Test
    fun defaultAddressIsTheGrindrPlusServer() {
        val settings = ServerSettings(FakePrefs())
        assertEquals("https://grindrplus.v6.rocks/grindr/", settings.baseUrl)
        assertEquals(ServerSettings.DEFAULT_ADDRESS, settings.baseUrl)
        assertTrue(settings.isConfigured)
    }

    @Test
    fun emptyAddressGoesBackToDefault() {
        val prefs = FakePrefs()
        val settings = ServerSettings(prefs)
        settings.baseUrl = "https://example.org/grindr/"
        assertEquals("https://example.org/grindr/", settings.baseUrl)
        settings.baseUrl = "   "
        assertEquals(ServerSettings.DEFAULT_ADDRESS, settings.baseUrl)
    }

    @Test
    fun refusesPlainHttp() {
        val settings = ServerSettings(FakePrefs())
        assertThrows(IllegalArgumentException::class.java) { settings.baseUrl = "http://grindrplus.v6.rocks/grindr/" }
        assertThrows(IllegalArgumentException::class.java) { settings.baseUrl = "ftp://x/" }
        assertEquals(ServerSettings.DEFAULT_ADDRESS, settings.baseUrl)
    }

    @Test
    fun removesOldUserNameAndPasswordOnFirstRun() {
        val prefs = FakePrefs(
            mapOf(
                "base_url" to "https://old.example.org/published/",
                ServerSettings.KEY_USER to "nick",
                ServerSettings.KEY_PASSWORD to "secret",
            )
        )

        val settings = ServerSettings(prefs)

        assertFalse(prefs.contains(ServerSettings.KEY_USER))
        assertFalse(prefs.contains(ServerSettings.KEY_PASSWORD))
        assertFalse(prefs.values.values.any { it == "secret" })
        // The old private server's address is gone too: the new public one is used.
        assertEquals(ServerSettings.DEFAULT_ADDRESS, settings.baseUrl)
        // Written to disk straight away, not later.
        assertEquals(1, prefs.commits)
    }

    @Test
    fun keepsChosenAddressAfterFirstRun() {
        val prefs = FakePrefs()
        ServerSettings(prefs).baseUrl = "https://example.org/grindr/"
        val commitsBefore = prefs.commits

        val again = ServerSettings(prefs)

        assertEquals("https://example.org/grindr/", again.baseUrl)
        assertEquals(commitsBefore, prefs.commits)
    }

    @Test
    fun removesPasswordWrittenLaterToo() {
        val prefs = FakePrefs()
        ServerSettings(prefs)
        prefs.values[ServerSettings.KEY_PASSWORD] = "secret"

        ServerSettings(prefs)

        assertFalse(prefs.contains(ServerSettings.KEY_PASSWORD))
    }

    @Test
    fun resetAddressGoesBackToDefaultAtOnce() {
        val prefs = FakePrefs()
        val settings = ServerSettings(prefs)
        settings.baseUrl = "https://example.org/grindr/"
        val commitsBefore = prefs.commits

        settings.resetAddress()

        assertEquals(ServerSettings.DEFAULT_ADDRESS, settings.baseUrl)
        assertEquals(commitsBefore + 1, prefs.commits)
    }
}
