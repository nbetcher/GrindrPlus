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
}
