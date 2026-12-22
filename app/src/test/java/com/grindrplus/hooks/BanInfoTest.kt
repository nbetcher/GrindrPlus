package com.grindrplus.hooks

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BanInfoTest {
    @Test
    fun merge_keepsTheServersValuesAndFillsTheRest() {
        val server = JSONObject("""{"code":27,"reason":"SPAM","profileId":"1","mail":null}""")
        val screen = JSONObject("""{"code":"BANNED","mail":"a@example.com","dialCode":null}""")

        val merged = mergeBanInfo(server, screen)

        assertEquals(27, merged.getInt("code"))
        assertEquals("SPAM", merged.getString("reason"))
        assertEquals("1", merged.getString("profileId"))
        assertEquals("a@example.com", merged.getString("mail"))
        assertFalse(merged.has("dialCode"))
    }

    @Test
    fun merge_withoutAServerAnswerIsWhatTheScreenHas() {
        assertEquals("x", mergeBanInfo(JSONObject(), JSONObject("""{"message":"x"}""")).getString("message"))
    }

    @Test
    fun deviceId_isOnlyCalledSpoofedWhenItWorks() {
        assertEquals("Not Spoofing (stock)", deviceIdStatus("", true))
        assertEquals("Spoofing (abc)", deviceIdStatus("abc", true))
        assertEquals("Set, but not working: needs \"Ban management\"", deviceIdStatus("abc", false))
    }
}
