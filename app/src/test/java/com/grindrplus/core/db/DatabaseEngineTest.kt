package com.grindrplus.core.db

import com.grindrplus.core.db.DatabaseEngine.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DatabaseEngineTest {
    private fun choose(requery: Boolean, namesKnown: Boolean, bundled: Boolean) =
        DatabaseEngine.choose(requeryPresent = requery, bundledNamesKnown = namesKnown, bundledPresent = bundled)

    @Test
    fun requeryComesFirst() {
        assertEquals(Choice.REQUERY, choose(requery = true, namesKnown = true, bundled = true))
        assertEquals(Choice.REQUERY, choose(requery = true, namesKnown = false, bundled = true))
    }

    @Test
    fun bundledNeedsAllNativeNames() {
        assertEquals(Choice.OFF_UNKNOWN_BUNDLED, choose(requery = false, namesKnown = false, bundled = true))
        assertEquals(Choice.BUNDLED, choose(requery = false, namesKnown = true, bundled = true))
    }

    @Test
    fun unknownEngineRefusesInsteadOfPhoneSqlite() {
        assertEquals(Choice.OFF_UNKNOWN, choose(requery = false, namesKnown = false, bundled = false))
        // known names alone don't help when the bundled build isn't there
        assertEquals(Choice.OFF_UNKNOWN, choose(requery = false, namesKnown = true, bundled = false))
    }

    /** All 8 input combinations, each with its one expected choice. None is a phone-SQLite choice (there is none). */
    @Test
    fun everyCombination() {
        val expected = mapOf(
            Triple(false, false, false) to Choice.OFF_UNKNOWN,
            Triple(false, false, true) to Choice.OFF_UNKNOWN_BUNDLED,
            Triple(false, true, false) to Choice.OFF_UNKNOWN,
            Triple(false, true, true) to Choice.BUNDLED,
            Triple(true, false, false) to Choice.REQUERY,
            Triple(true, false, true) to Choice.REQUERY,
            Triple(true, true, false) to Choice.REQUERY,
            Triple(true, true, true) to Choice.REQUERY,
        )
        assertEquals(8, expected.size)
        for ((input, choice) in expected) {
            val (requery, namesKnown, bundled) = input
            assertEquals("requery=$requery namesKnown=$namesKnown bundled=$bundled", choice, choose(requery, namesKnown, bundled))
        }
        // the only choices there are: two that open Grindr's own SQLite, two that turn access off
        assertEquals(setOf(Choice.REQUERY, Choice.BUNDLED, Choice.OFF_UNKNOWN_BUNDLED, Choice.OFF_UNKNOWN), Choice.values().toSet())
    }

    @Test
    fun offChoicesHaveAPlainRefusal() {
        assertNull(DatabaseEngine.refusal(Choice.REQUERY))
        assertNull(DatabaseEngine.refusal(Choice.BUNDLED))
        assertEquals(
            "The mod doesn't know this Grindr version's database yet; database access is off",
            DatabaseEngine.refusal(Choice.OFF_UNKNOWN_BUNDLED)
        )
        assertEquals(
            "Couldn't tell which SQLite Grindr uses; database access is off",
            DatabaseEngine.refusal(Choice.OFF_UNKNOWN)
        )
        for (choice in Choice.values()) {
            if (choice != Choice.REQUERY && choice != Choice.BUNDLED) assertNotNull(DatabaseEngine.refusal(choice))
        }
    }
}
