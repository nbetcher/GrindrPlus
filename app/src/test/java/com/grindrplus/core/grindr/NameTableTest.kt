package com.grindrplus.core.grindr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NameTableTest {
    @Test
    fun parsesSchemaOne() {
        val table = NameTable.parse(EXAMPLE)
        assertEquals("tk.a", table.entries["albums.service"]!!.value)
        assertEquals(1, table.revision)
        assertEquals(149389L, table.versionCode)
        assertEquals("26.0.1", table.versionName)
        assertEquals("823f5a17c33b16b4775480b31607e7df35d67af8", table.certSha1)
        assertEquals(listOf("albums.service"), table.features["Unlimited albums"])
        assertEquals("Recipe matched 2 fields", table.entries["albums.album.expiresAt"]!!.note)
    }

    @Test
    fun rejectsOtherSchema() {
        val json = EXAMPLE.replace("\"schema\": 1", "\"schema\": 2")
        assertThrows(IllegalArgumentException::class.java) { NameTable.parse(json) }
    }

    @Test
    fun rejectsMissingField() {
        val json = EXAMPLE.replace("\"revision\": 1,", "")
        assertThrows(IllegalArgumentException::class.java) { NameTable.parse(json) }
    }

    @Test
    fun unresolvedKeyIsNotResolved() {
        val table = NameTable.parse(EXAMPLE)
        assertTrue(table.isResolved("albums.service"))
        assertFalse(table.isResolved("albums.album.expiresAt"))
        assertFalse(table.isResolved("not.in.table"))
    }

    @Test
    fun resolvedWithEmptyValueIsNotResolved() {
        val json = EXAMPLE.replace("\"status\": \"resolved\", \"value\": \"tk.a\"", "\"status\": \"resolved\", \"value\": \"\"")
        val table = NameTable.parse(json)
        assertFalse(table.isResolved("albums.service"))
        assertEquals(listOf("albums.service"), table.missingFor("Unlimited albums"))
    }

    @Test
    fun parseErrorDoesNotCarryTableText() {
        val secret = "tk.secretName"
        val error = assertThrows(IllegalArgumentException::class.java) { NameTable.parse("{ \"entries\": \"$secret\" ") }
        assertFalse(error.message.orEmpty().contains(secret))
        assertNull(error.cause)
    }

    companion object {
        val EXAMPLE = """
            {
              "entries": {
                "albums.service": { "kind": "class", "status": "resolved", "value": "tk.a", "via": "manual" },
                "ctor.distanceUiState.hidePreciseDistance": { "kind": "arg", "status": "resolved", "value": "4", "via": "recipe" },
                "albums.album.expiresAt": { "kind": "field", "note": "Recipe matched 2 fields", "status": "unresolved", "value": "", "via": "recipe" }
              },
              "features": { "Unlimited albums": ["albums.service"], "core": ["retrofit.result.success"] },
              "grindr": { "certSha1": "823f5a17c33b16b4775480b31607e7df35d67af8", "versionCode": 149389, "versionName": "26.0.1" },
              "revision": 1,
              "scanner": "0.1.0",
              "schema": 1
            }
        """.trimIndent()
    }
}
