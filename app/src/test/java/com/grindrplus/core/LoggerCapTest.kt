package com.grindrplus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggerCapTest {
    @Test
    fun cap_shortTextIsUnchanged() {
        assertEquals("hello", Logger.capRawLog("hello"))
    }

    @Test
    fun cap_longTextIsCutAndMarked() {
        val text = "x".repeat(Logger.MAX_RAW_LOG_CHARS + 10)
        val capped = Logger.capRawLog(text)
        assertTrue(capped.startsWith("x".repeat(Logger.MAX_RAW_LOG_CHARS)))
        assertTrue(capped.contains("truncated: 10 more characters"))
        assertTrue(capped.length < Logger.MAX_RAW_LOG_CHARS + 100)
    }

    // Literal Android texts: the JVM's own JSON library words them differently.
    @Test
    fun json_inputAfterPositionIsLeftOut() {
        assertEquals(
            "Can't load: Unterminated object at character 5120 of (text left out)",
            Logger.hideJsonText("Can't load: Unterminated object at character 5120 of {\"maps_api_key\":\n\"secret\"")
        )
    }

    @Test
    fun json_valueOfWrongTypeIsLeftOut() {
        assertEquals(
            "org.json.JSONException: Value (left out) of type org.json.JSONArray cannot be converted to JSONObject",
            Logger.hideJsonText("org.json.JSONException: Value [{\"name\":\"secret\"}] of type org.json.JSONArray cannot be converted to JSONObject")
        )
        assertEquals(
            "Value (left out) at hooks of type java.lang.String cannot be converted to JSONObject",
            Logger.hideJsonText("Value secret at hooks of type java.lang.String cannot be converted to JSONObject")
        )
    }

    @Test
    fun json_stackTraceKeepsItsLines() {
        val trace = "java.lang.RuntimeException: failed\n\tat a.B.c(B.kt:1)\n" +
                "Caused by: org.json.JSONException: Expected ':' at character 9 of {\"secret\"\n}\n" +
                "\tat org.json.JSONTokener.syntaxError(JSONTokener.java:460)\n\t... 3 more\n"
        val hidden = Logger.hideJsonText(trace)
        assertTrue("secret" !in hidden)
        assertTrue("\tat a.B.c(B.kt:1)" in hidden)
        assertTrue("\tat org.json.JSONTokener.syntaxError(JSONTokener.java:460)\n\t... 3 more" in hidden)
    }

    @Test
    fun json_otherTextIsUnchanged() {
        assertEquals("Value 5 is fine", Logger.hideJsonText("Value 5 is fine"))
    }
}
