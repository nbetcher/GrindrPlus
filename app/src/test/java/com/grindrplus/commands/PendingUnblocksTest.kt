package com.grindrplus.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingUnblocksTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "pending.txt") }

    @Test
    fun isKeptUntilRemoved() {
        PendingUnblocks(file).apply {
            add("1", "20")
            add("1", "20")
            add("1", "30")
        }
        val later = PendingUnblocks(file)
        assertEquals(listOf("20", "30"), later.forOwn("1"))
        later.remove("1", "20")
        assertEquals(listOf("30"), PendingUnblocks(file).forOwn("1"))
        later.remove("1", "30")
        assertTrue(later.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun accountsDoNotMix() {
        val pending = PendingUnblocks(file)
        pending.add("1", "20")
        pending.add("12", "20")
        pending.remove("1", "20")
        assertEquals(emptyList<String>(), pending.forOwn("1"))
        assertEquals(listOf("20"), pending.forOwn("12"))
    }

    @Test
    fun damagedLinesAreIgnored() {
        file.writeText("1:?\n1:\nrubbish\n1:20")
        assertEquals(listOf("20"), PendingUnblocks(file).forOwn("1"))
    }
}
