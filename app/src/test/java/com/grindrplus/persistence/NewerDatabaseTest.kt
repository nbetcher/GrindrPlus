package com.grindrplus.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NewerDatabaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, text: String) = File(tmp.root, name).apply { writeText(text) }

    @Test
    fun movesTheDatabaseWithItsSideFiles() {
        val db = file("grindrplus.db", "main")
        file("grindrplus.db-wal", "wal")
        file("grindrplus.db-shm", "shm")

        val kept = setAsideDatabase(db, 7)!!

        assertEquals("grindrplus-v7.db", kept.name)
        assertEquals("main", kept.readText())
        assertEquals("wal", File(tmp.root, "grindrplus-v7.db-wal").readText())
        assertEquals("shm", File(tmp.root, "grindrplus-v7.db-shm").readText())
        assertFalse(db.exists())
        assertFalse(File(tmp.root, "grindrplus.db-wal").exists())
    }

    @Test
    fun neverOverwritesAnEarlierOne() {
        file("grindrplus-v7.db", "earlier")
        val kept = setAsideDatabase(file("grindrplus.db", "later"), 7)!!

        assertEquals("grindrplus-v7-2.db", kept.name)
        assertEquals("later", kept.readText())
        assertEquals("earlier", File(tmp.root, "grindrplus-v7.db").readText())
        assertTrue(kept.exists())
    }
}
