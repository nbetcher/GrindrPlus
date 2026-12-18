package com.grindrplus.core.db

import com.grindrplus.core.DatabaseHelper.Place
import com.grindrplus.core.db.DatabaseEngine.Choice
import com.grindrplus.core.grindr.K
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabasePlaceTest {
    /** The four hand-set names as a 26.28.0-style table gives them. */
    private val pinned = mapOf(
        K.DB_USER_FILE to "grindr_user_1.db",
        K.DB_CHATS_FILE to "grindr_chat_v2_final.db",
        K.DB_NOTES_FILE to "grindr_profile.db",
        K.DB_NOTES_TABLE to "profile_note_v2",
    )

    @Test
    fun requeryIgnoresPlace() {
        for (place in Place.entries) {
            assertEquals("grindr_user_1.db", DatabasePlaces.fileName(Choice.REQUERY, place, "grindr_user_1.db", pinned::get))
            assertEquals("grindr_user_7.db", DatabasePlaces.fileName(Choice.REQUERY, place, "grindr_user_7.db") { null })
        }
        // today's notes table, whatever the table says
        assertEquals("profile_note", DatabasePlaces.notesTable(Choice.REQUERY, pinned::get))
        assertEquals("profile_note", DatabasePlaces.notesTable(Choice.REQUERY) { null })
        // one file to list, as today
        assertEquals(listOf("grindr_user_1.db"), DatabasePlaces.filesToList(Choice.REQUERY, "grindr_user_1.db", pinned::get))
    }

    @Test
    fun bundledPlaceMapsToKey() {
        assertEquals(K.DB_USER_FILE, DatabasePlaces.fileKey(Place.USER))
        assertEquals(K.DB_CHATS_FILE, DatabasePlaces.fileKey(Place.CHATS))
        assertEquals(K.DB_NOTES_FILE, DatabasePlaces.fileKey(Place.NOTES))

        assertEquals("grindr_user_1.db", DatabasePlaces.fileName(Choice.BUNDLED, Place.USER, "ignored.db", pinned::get))
        assertEquals("grindr_chat_v2_final.db", DatabasePlaces.fileName(Choice.BUNDLED, Place.CHATS, null, pinned::get))
        assertEquals("grindr_profile.db", DatabasePlaces.fileName(Choice.BUNDLED, Place.NOTES, null, pinned::get))
        assertEquals("profile_note_v2", DatabasePlaces.notesTable(Choice.BUNDLED, pinned::get))

        // a name that isn't set opens nothing (never a guess)
        assertNull(DatabasePlaces.fileName(Choice.BUNDLED, Place.CHATS, null) { null })
        assertNull(DatabasePlaces.notesTable(Choice.BUNDLED) { null })
        // a pinned name must be a bare file name
        for (bad in listOf("../grindr_user_1.db", "a/b.db", "a\\b.db", "", "..")) {
            assertNull(DatabasePlaces.fileName(Choice.BUNDLED, Place.USER, null) { bad })
            assertFalse(DatabasePlaces.isPlainFileName(bad))
        }
        assertTrue(DatabasePlaces.isPlainFileName("grindr_user_1.db"))

        // database access off: nothing is opened
        for (off in listOf(Choice.OFF_UNKNOWN_BUNDLED, Choice.OFF_UNKNOWN)) {
            for (place in Place.entries) assertNull(DatabasePlaces.fileName(off, place, "grindr_user_1.db", pinned::get))
            assertNull(DatabasePlaces.notesTable(off, pinned::get))
        }

        // the table checked before first use of each place
        assertEquals("blocks", DatabasePlaces.checkTable(Place.USER, "profile_note_v2"))
        assertEquals("chat_conversations", DatabasePlaces.checkTable(Place.CHATS, "profile_note_v2"))
        assertEquals("profile_note_v2", DatabasePlaces.checkTable(Place.NOTES, "profile_note_v2"))
    }

    @Test
    fun tablesByFileUsesOnlyPinnedFiles() {
        // other names in the lookup (or on the phone) are never listed
        val lookup = pinned + mapOf("db.somethingElse" to "grindr_cascade_cache.db")
        assertEquals(
            listOf("grindr_user_1.db", "grindr_chat_v2_final.db", "grindr_profile.db"),
            DatabasePlaces.filesToList(Choice.BUNDLED, "grindr_explore.db", lookup::get)
        )

        // two places in one file: listed once
        val shared = pinned + (K.DB_NOTES_FILE to "grindr_user_1.db")
        assertEquals(
            listOf("grindr_user_1.db", "grindr_chat_v2_final.db"),
            DatabasePlaces.filesToList(Choice.BUNDLED, null, shared::get)
        )

        // an unset or unsafe name is left out
        val partial = mapOf(K.DB_USER_FILE to "grindr_user_1.db", K.DB_CHATS_FILE to "../evil.db")
        assertEquals(listOf("grindr_user_1.db"), DatabasePlaces.filesToList(Choice.BUNDLED, null, partial::get))

        // access off: nothing to list
        assertEquals(emptyList<String>(), DatabasePlaces.filesToList(Choice.OFF_UNKNOWN_BUNDLED, "grindr_user_1.db", pinned::get))
        assertEquals(emptyList<String>(), DatabasePlaces.filesToList(Choice.OFF_UNKNOWN, null, pinned::get))
    }
}
