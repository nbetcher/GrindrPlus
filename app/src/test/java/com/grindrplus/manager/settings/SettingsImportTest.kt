package com.grindrplus.manager.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsImportTest {
    private fun accepted(text: String): JSONObject = (checkImportedSettings(text) as ImportCheck.Ok).settings
    private fun refused(text: String): String = (checkImportedSettings(text) as ImportCheck.Refused).message

    @Test
    fun acceptsARealExport() {
        val settings = accepted(
            """{"material_you":true,"clones":{"com.grindrapp.android":{"hooks":{"Quick Reply":{"enabled":true}}}}}"""
        )
        assertTrue(settings.getBoolean("material_you"))
        assertTrue(settings.getJSONObject("clones").getJSONObject("com.grindrapp.android").has("hooks"))
    }

    @Test
    fun acceptsTheLayoutFromBeforeClones() {
        assertTrue(accepted("""{"hooks":{},"command_prefix":"/"}""").has("command_prefix"))
    }

    @Test
    fun refusesOtherJsonFiles() {
        val message = "Not imported: this isn't a GrindrPlus settings file"
        assertEquals(message, refused("""{"a":1}"""))
        assertEquals(message, refused("{}"))
        assertEquals(message, refused("""{"clones":{"com.grindrapp.android":{"tasks":{}}}}"""))
        assertEquals(message, refused("""{"clones":"text","hooks":{}}"""))
    }

    @Test
    fun refusesDamagedFiles() {
        val message = "Not imported: this file is empty or damaged"
        assertEquals(message, refused(""))
        assertEquals(message, refused("[]"))
        assertEquals(message, refused("""{"clones":{"com.grindrapp.android":{"hooks":"""))
    }

    @Test
    fun anOldResetOrderIsNotImported() {
        val settings = accepted(
            """{"clones":{
                "a":{"hooks":{},"reset_database":true,"reset_database_request":5,"date_format":"yyyy"},
                "b":{"reset_database":true}
            }}"""
        )
        val clones = settings.getJSONObject("clones")
        assertFalse(clones.getJSONObject("a").has("reset_database"))
        assertFalse(clones.getJSONObject("a").has("reset_database_request"))
        assertFalse(clones.getJSONObject("b").has("reset_database"))
        assertEquals("yyyy", clones.getJSONObject("a").getString("date_format"))

        assertFalse(accepted("""{"hooks":{},"reset_database":true}""").has("reset_database"))
    }
}
