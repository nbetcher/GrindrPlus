package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookGateTest {
    private fun entry(status: String, value: String = "") =
        NameEntry(kind = "class", value = value, status = status, via = "recipe")

    private fun table(entries: Map<String, NameEntry>, features: Map<String, List<String>>) = NameTable(
        versionName = "26.0.1",
        versionCode = 149389,
        certSha1 = "",
        revision = 1,
        entries = entries,
        features = features
    )

    @Test
    fun unresolvedKeySwitchesOffOnlyThatOwner() {
        val table = table(
            entries = mapOf(
                "k1" to entry("unresolved"),
                "k2" to entry("resolved", "a.b")
            ),
            features = mapOf("A" to listOf("k1"), "B" to listOf("k2"))
        )
        assertFalse(HookGate.canRun(table, "A"))
        assertTrue(HookGate.canRun(table, "B"))
        assertEquals(listOf("k1"), table.missingFor("A"))
        assertTrue(table.missingFor("B").isEmpty())
    }

    @Test
    fun ownerWithoutKeysCanRun() {
        val table = table(entries = emptyMap(), features = emptyMap())
        assertTrue(HookGate.canRun(table, "Not listed"))
        assertTrue(HookGate.coreReady(table))
    }

    @Test
    fun missingCoreKeyMeansUnsupported() {
        val table = table(
            entries = mapOf("k3" to entry("changed")),
            features = mapOf("core" to listOf("k3"))
        )
        assertFalse(HookGate.coreReady(table))
    }

    @Test
    fun keyAbsentFromEntriesIsMissing() {
        val table = table(entries = emptyMap(), features = mapOf("A" to listOf("z", "k")))
        assertEquals(listOf("k", "z"), table.missingFor("A"))
    }
}
