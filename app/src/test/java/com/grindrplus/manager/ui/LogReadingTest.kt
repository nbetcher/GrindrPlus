package com.grindrplus.manager.ui

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogReadingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(text: String): File = folder.newFile().apply { writeText(text) }

    @Test
    fun aShortLogIsReadWhole() {
        assertEquals(listOf("one", "two"), readLogTail(file("one\ntwo\n"), 100))
        assertEquals(emptyList<String>(), readLogTail(file(""), 100))
    }

    @Test
    fun aLongLogStartsAtAWholeLine() {
        // The last 10 bytes start in the middle of "second".
        assertEquals(listOf("third"), readLogTail(file("first\nsecond\nthird\n"), 10))
    }

    @Test
    fun aMissingLogIsEmpty() {
        assertEquals(emptyList<String>(), readLogTail(File(folder.root, "none.log"), 100))
    }

    @Test
    fun linesGetTheirKindFromTheirMark() {
        val lines = listOf(
            "Device info at the start",
            "S/2026-12-21 10:00:00/manager: done",
            "E/2026-12-21 10:00:01/manager: broken",
            "Device not found",
            "    at com.example.Thing",
            "V/2026-12-21 10:00:02/hook: detail"
        )
        assertEquals(
            listOf(
                LogType.INFO, LogType.SUCCESS, LogType.ERROR,
                LogType.ERROR, LogType.ERROR, LogType.VERBOSE
            ),
            parseLogLines(lines).map { it.type }
        )
    }
}
