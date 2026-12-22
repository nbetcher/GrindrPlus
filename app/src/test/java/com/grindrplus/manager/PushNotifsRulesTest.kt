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
        val sorted = sortNews(messages)
        assertEquals(listOf("2", "9", "10", "100"), sorted.map { it.id })
        assertEquals("100", sorted.last().id)
    }

    @Test
    fun news_newerDateWinsOverHigherNumber() {
        val sorted = sortNews(listOf(GPlusMessage("3", "new channel", 200L), GPlusMessage("500", "old", 100L)))
        assertEquals(listOf("500", "3"), sorted.map { it.id })
    }

    private fun news(vararg ids: String) = ids.map { GPlusMessage(it, "text $it", 0L) }

    @Test
    fun news_alertsOnlyForSomethingNewer() {
        assertTrue(hasNewerNews(news("9", "10"), "9"))
        // A new channel counts from 1 again, but the stored entry is still in the list.
        assertTrue(hasNewerNews(news("500", "3"), "500"))
        assertFalse(hasNewerNews(news("9", "10"), "10"))
        // First check ever: nothing to compare with.
        assertFalse(hasNewerNews(news("9", "10"), ""))
        assertFalse(hasNewerNews(emptyList(), "10"))
    }

    @Test
    fun news_removedNewestEntryDoesNotBringBackTheOneBefore() {
        assertFalse(hasNewerNews(news("8", "9"), "10"))
        assertTrue(hasNewerNews(news("9", "11"), "10"))
    }
}
