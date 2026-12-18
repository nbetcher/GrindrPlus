package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Name-table format 2: tables that need this round's new code are stamped `"schema": 2`. This build reads formats
 * 1 and 2; builds made before format 2 existed read only format 1, so they refuse a format-2 table.
 */
class SchemaVersionTest {
    private fun withSchema(schema: Int) = NameTableTest.EXAMPLE.replace("\"schema\": 1", "\"schema\": $schema")

    @Test
    fun parseAcceptsSchema1And2() {
        val one = NameTable.parse(withSchema(1))
        val two = NameTable.parse(withSchema(2))
        assertEquals("tk.a", one.entries.getValue("albums.service").value)
        assertEquals("tk.a", two.entries.getValue("albums.service").value)
        assertEquals(one.features, two.features)
        assertEquals(setOf(1, 2), NameTable.SUPPORTED_SCHEMAS)
    }

    @Test
    fun unknownSchemaIsRefused() {
        for (schema in listOf(0, 3, 99)) {
            assertThrows("schema $schema", IllegalArgumentException::class.java) { NameTable.parse(withSchema(schema)) }
        }
        assertTrue(NameTable.isNewerThanSupported(withSchema(3)))
        assertFalse(NameTable.isNewerThanSupported(withSchema(2)))
        assertFalse(NameTable.isNewerThanSupported(withSchema(1)))
        assertFalse(NameTable.isNewerThanSupported("not json"))
    }

    /**
     * A build made before format 2 checked `schema == 1` and nothing else (NameTable.parse before this round).
     * `parse(json, setOf(1))` runs exactly that check, so this is the fail-closed behaviour old builds rely on.
     */
    @Test
    fun oldBuildRefusesSchema2() {
        val oldBuild = setOf(NameTable.SCHEMA)
        assertEquals(1, NameTable.SCHEMA)
        NameTable.parse(withSchema(1), oldBuild) // still reads format 1
        assertThrows(IllegalArgumentException::class.java) { NameTable.parse(withSchema(2), oldBuild) }
    }

    private fun entry(kind: String, value: String) =
        NameEntry(kind = kind, value = value, status = if (value.isEmpty()) "unresolved" else "resolved", via = "manual")

    @Test
    fun neededSchemaFollowsNewFeatures() {
        val group = listOf("a.getter", "a.field")

        // older name found: format 1
        val old = mapOf("a.getter" to entry("method", "w"), "a.field" to entry("field", "D"))
        assertEquals(1, NameTable.neededSchema(old, listOf(group)))
        // only the newer name found: format 2
        val new = mapOf("a.getter" to entry("method", ""), "a.field" to entry("field", "B"))
        assertEquals(2, NameTable.neededSchema(new, listOf(group)))
        // neither found: the owner stays off anyway, format 1
        val none = mapOf("a.getter" to entry("method", ""), "a.field" to entry("field", ""))
        assertEquals(1, NameTable.neededSchema(none, listOf(group)))
        // a resolved text name: format 2; an unresolved one changes nothing
        assertEquals(2, NameTable.neededSchema(old + ("db.userFile" to entry("text", "x.db")), listOf(group)))
        assertEquals(1, NameTable.neededSchema(old + ("db.userFile" to entry("text", "")), listOf(group)))
        // no groups at all
        assertEquals(1, NameTable.neededSchema(emptyMap(), emptyList()))
    }
}
