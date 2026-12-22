package com.grindrplus.manager.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionChoiceTest {
    private fun entry(code: Long) = IndexEntry("v$code", code, "$code.zip", 1L, "0".repeat(64), 1)

    @Test
    fun only26280AndNewerCannotStart() {
        assertTrue(entry(149389).startsWhenPatched)
        assertTrue(entry(201108).startsWhenPatched)
        assertFalse(entry(201109).startsWhenPatched)
        assertFalse(entry(201200).startsWhenPatched)
    }

    @Test
    fun offersTheNewestVersionThatStarts() {
        val list = listOf(entry(201109), entry(149389), entry(140000))
        assertEquals(149389L, IndexEntry.preselect(list)?.versionCode)
    }

    @Test
    fun offersTheNewestWhenNoneStarts() {
        assertEquals(201200L, IndexEntry.preselect(listOf(entry(201109), entry(201200)))?.versionCode)
        assertNull(IndexEntry.preselect(emptyList()))
    }
}
