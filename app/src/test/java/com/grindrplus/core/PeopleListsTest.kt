package com.grindrplus.core

import com.grindrplus.core.PeopleLists.Favorite
import com.grindrplus.core.PeopleLists.formatFavorite
import com.grindrplus.core.PeopleLists.parseBlock
import com.grindrplus.core.PeopleLists.parseFavorite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleListsTest {
    private fun assertSurvives(note: String, phone: String) =
        assertEquals(Favorite("123", note, phone), parseFavorite(formatFavorite("123", note, phone)))

    @Test
    fun favoritesSurviveExportAndImport() {
        assertSurvives("nice", "555")
        assertSurvives("nice ||| call later", "555")
        assertSurvives("ends with |", "555")
        assertSurvives("ends with |", "")
        assertSurvives("", "")
        assertSurvives("two\nlines", "555")
    }

    @Test
    fun aFavoriteIsOneLine() = assertEquals(1, formatFavorite("1", "a\r\nb\rc\nd", "5").lines().size)

    @Test
    fun shortFavoriteLines() {
        assertEquals(Favorite("123", "", ""), parseFavorite("123"))
        assertEquals(Favorite("123", "note", ""), parseFavorite("123|||note"))
        assertNull(parseFavorite("abc|||note|||555"))
        assertNull(parseFavorite(""))
    }

    @Test
    fun blockLines() {
        assertEquals("123", parseBlock(" 123 "))
        assertEquals("123", parseBlock("• 123"))
        assertEquals("123", parseBlock("\uFEFF123"))
        for (bad in listOf("", "?", "#222", "12 34", "12a")) assertNull(parseBlock(bad))
    }

    @Test
    fun onlyPlainDigitsAreAProfileId() {
        assertTrue(PeopleLists.isProfileId("1234567890123456789"))
        for (bad in listOf("", "?", "#222", "-5", "1/2", "\u0661\u0662", "12345678901234567890")) {
            assertFalse(bad, PeopleLists.isProfileId(bad))
        }
    }
}
