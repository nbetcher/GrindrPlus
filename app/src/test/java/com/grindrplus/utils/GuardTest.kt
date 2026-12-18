package com.grindrplus.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    @Test
    fun failingStepIsLoggedAndTheRestRun() {
        val lines = mutableListOf<String>()
        val ran = mutableListOf<String>()
        val log: (String) -> Unit = { lines += it }

        val first = Guard.step("first", log) { ran += "first" }
        val second = Guard.step("second", log) {
            ran += "second"
            throw NoClassDefFoundError("some.missing.Class")
        }
        val third = Guard.step("third", log) { ran += "third" }

        assertEquals(listOf("first", "second", "third"), ran)
        assertTrue(first)
        assertFalse(second)
        assertTrue(third)
        assertEquals(1, lines.size)
        assertTrue(lines.single(), lines.single().startsWith("Skipped second: "))
        assertTrue(lines.single(), lines.single().contains("some.missing.Class"))
    }

    @Test
    fun aThrowingLoggerDoesNotEscape() {
        var afterwards = false
        val result = Guard.step("broken log", { throw IllegalStateException("logger is down") }) {
            throw RuntimeException("step failed")
        }
        afterwards = true

        assertFalse(result)
        assertTrue(afterwards)
    }

    @Test
    fun errorWithoutMessageNamesItsType() {
        val lines = mutableListOf<String>()
        assertFalse(Guard.step("quiet", { lines += it }) { throw IllegalStateException() })
        assertEquals(listOf("Skipped quiet: IllegalStateException"), lines)
    }
}
