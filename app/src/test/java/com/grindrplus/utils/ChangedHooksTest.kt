package com.grindrplus.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class ChangedHooksTest {
    @Test
    fun changedHooks_listsOnlyRealDifferences() {
        val atStart = mapOf("C" to true, "A" to true, "B" to false)
        val now = mapOf("A" to false, "B" to false, "C" to false, "New" to true)

        assertEquals(listOf("A", "C"), changedHooks(atStart) { now[it] == true })
        assertEquals(emptyList<String>(), changedHooks(atStart) { atStart[it] == true })
    }
}
