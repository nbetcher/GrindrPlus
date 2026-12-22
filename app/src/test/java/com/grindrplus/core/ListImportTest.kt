package com.grindrplus.core

import com.grindrplus.core.ListImport.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListImportTest {
    @Test
    fun summaryNamesWhatFailed() {
        assertEquals("3 of 3 done.", importSummary(3, emptyList(), 0))
        assertEquals("118 of 120 done. 2 didn't work: 123, 456.", importSummary(120, listOf("123", "456"), 0))
        assertTrue(importSummary(20, List(12) { "$it" }, 0).endsWith("9 and 2 more."))
        assertTrue(importSummary(3, emptyList(), 1).endsWith("1 note was too long and cut to 250 characters."))
    }

    @Test
    fun questionSaysHowManyAndHowLong() {
        val blocks = importQuestion(Kind.BLOCKS, List(290) { "$it" }, unreadable = 0)
        assertTrue(blocks, blocks.startsWith("Block 290 people? This removes their chats and takes about 12 minutes."))
        // A note is a second call.
        val favorites = importQuestion(Kind.FAVORITES, List(48) { "$it|||note|||" }, unreadable = 2)
        assertTrue(favorites, favorites.startsWith("Add 48 favorites? This takes about 4 minutes."))
        assertTrue(favorites, favorites.endsWith("2 lines couldn't be read and will be skipped."))
    }

    @Test
    fun leftoversAreCounted() {
        assertEquals(
            "1 favorite to add and 290 people to block",
            leftText(linkedMapOf(Kind.FAVORITES to 1, Kind.BLOCKS to 290))
        )
    }
}
