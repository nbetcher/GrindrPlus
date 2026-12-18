package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.io.Catalog
import com.grindrplus.tools.scanner.io.Pins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun duplicateKeyIsRejected() {
        val file = tmp.newFile("keys.json").toPath()
        file.toFile().writeText(
            """
            { "schema": 1, "keys": [
              { "key": "albums.service", "kind": "class", "owners": ["Unlimited albums"], "hint": "" },
              { "key": "albums.service", "kind": "class", "owners": ["Unlimited albums"], "hint": "" }
            ] }
            """.trimIndent(),
        )
        val e = assertThrows(IllegalArgumentException::class.java) { Catalog.load(file) }
        assertTrue(e.message!!.contains("albums.service"))
    }

    @Test
    fun loadsKeysSortedByName() {
        val file = tmp.newFile("keys.json").toPath()
        file.toFile().writeText(
            """
            { "schema": 1, "keys": [
              { "key": "b.key", "kind": "method", "owners": ["core"], "hint": "x" },
              { "key": "a.key", "kind": "readable", "owners": [], "hint": "" }
            ] }
            """.trimIndent(),
        )
        assertEquals(listOf("a.key", "b.key"), Catalog.load(file).map { it.key })
    }

    @Test
    fun optionalIsReadAndDefaultsToFalse() {
        val file = tmp.newFile("keys.json").toPath()
        file.toFile().writeText(
            """
            { "schema": 1, "keys": [
              { "key": "a.key", "kind": "method", "optional": true, "owners": ["Test feature"], "hint": "" },
              { "key": "b.key", "kind": "method", "owners": ["Test feature"], "hint": "" }
            ] }
            """.trimIndent(),
        )
        val keys = Catalog.load(file).associateBy { it.key }
        assertTrue(keys.getValue("a.key").optional)
        assertFalse(keys.getValue("b.key").optional)
    }

    @Test
    fun noPinsFileMeansNoPins() {
        assertEquals(emptyList<Any>(), Pins.load(null))
    }
}
