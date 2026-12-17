package com.grindrplus.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushNotifsRulesTest {
    @Test
    fun spoofName_acceptsPlainDottedNumbers() {
        assertTrue(isValidSpoofedVersionName("26.24.0"))
        assertTrue(isValidSpoofedVersionName(" 26.24.0 "))
        assertTrue(isValidSpoofedVersionName("26"))
    }

    @Test
    fun spoofName_rejectsAnythingElse() {
        assertFalse(isValidSpoofedVersionName(null))
        assertFalse(isValidSpoofedVersionName(""))
        assertFalse(isValidSpoofedVersionName("v26.24.0"))
        assertFalse(isValidSpoofedVersionName("26.25.0-rc1"))
        assertFalse(isValidSpoofedVersionName("26..1"))
        assertFalse(isValidSpoofedVersionName("26.1 2"))
    }

    @Test
    fun news_newestIsHighestNumberNotTextOrder() {
        val messages = listOf("9", "10", "100", "2").map { GPlusMessage(it, "text $it", 0L) }
        val sorted = sortNewsById(messages)
        assertEquals(listOf("2", "9", "10", "100"), sorted.map { it.id })
        assertEquals("100", sorted.last().id)
    }
}
