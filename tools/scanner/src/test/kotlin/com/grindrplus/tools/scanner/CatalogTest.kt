package com.grindrplus.tools.scanner

import com.grindrplus.tools.scanner.io.Catalog
import com.grindrplus.tools.scanner.io.EitherGroup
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

    /**
     * Writes a catalog with `s.method`/`s.field` (owners core and Enable unlimited), `t.method`/`t.field` (owner
     * core), `o.optional` (optional, owner core) and the given `either` list text (none when null).
     */
    private fun eitherCatalog(either: String?): java.nio.file.Path {
        val file = tmp.newFile().toPath()
        val list = if (either == null) "" else "\"either\": $either,"
        file.toFile().writeText(
            """
            { "schema": 1, $list "keys": [
              { "key": "s.method", "kind": "method", "owners": ["Enable unlimited", "core"], "hint": "" },
              { "key": "s.field", "kind": "field", "owners": ["Enable unlimited", "core"], "hint": "" },
              { "key": "t.method", "kind": "method", "owners": ["core"], "hint": "" },
              { "key": "t.field", "kind": "field", "owners": ["core"], "hint": "" },
              { "key": "o.optional", "kind": "field", "optional": true, "owners": ["core"], "hint": "" }
            ] }
            """.trimIndent(),
        )
        return file
    }

    private fun eitherError(either: String): String {
        val file = eitherCatalog(either)
        val keys = Catalog.load(file)
        return assertThrows(IllegalArgumentException::class.java) { Catalog.loadEither(file, keys) }.message!!
    }

    @Test
    fun eitherGroupsAreRead() {
        val none = eitherCatalog(null)
        assertEquals(emptyList<EitherGroup>(), Catalog.loadEither(none, Catalog.load(none)))

        val file = eitherCatalog(
            """[
              {"keys": ["s.method", "s.field"], "owners": ["Enable unlimited", "core"]},
              {"keys": ["t.method", "t.field"], "owners": ["core"]}
            ]""",
        )
        assertEquals(
            listOf(
                // the order of the keys is kept: it is the order of preference
                EitherGroup(listOf("Enable unlimited", "core"), listOf("s.method", "s.field")),
                EitherGroup(listOf("core"), listOf("t.method", "t.field")),
            ),
            Catalog.loadEither(file, Catalog.load(file)),
        )
    }

    @Test
    fun eitherOwnerMustOwnEveryMember() {
        // t.field is owned by core only
        val message = eitherError("""[{"keys": ["s.method", "t.field"], "owners": ["Enable unlimited"]}]""")
        assertTrue(message, message.contains("group 1"))
        assertTrue(message, message.contains("t.field is not owned by Enable unlimited"))
    }

    @Test
    fun eitherKeyInTwoGroupsForOneOwnerIsRefused() {
        val message = eitherError(
            """[
              {"keys": ["s.method", "s.field"], "owners": ["core"]},
              {"keys": ["t.method", "s.field"], "owners": ["core"]}
            ]""",
        )
        assertTrue(message, message.contains("group 2"))
        assertTrue(message, message.contains("s.field is already in group 1"))
    }

    @Test
    fun eitherKeyInGroupsForDifferentOwnersIsAccepted() {
        val file = eitherCatalog(
            """[
              {"keys": ["s.method", "s.field"], "owners": ["core"]},
              {"keys": ["s.field", "s.method"], "owners": ["Enable unlimited"]}
            ]""",
        )
        assertEquals(2, Catalog.loadEither(file, Catalog.load(file)).size)
    }

    @Test
    fun eitherOptionalMemberIsRefused() {
        val message = eitherError("""[{"keys": ["t.field", "o.optional"], "owners": ["core"]}]""")
        assertTrue(message, message.contains("o.optional, which is optional"))
    }

    @Test
    fun eitherGroupWithFewerThanTwoKeysIsRefused() {
        val message = eitherError("""[{"keys": ["s.method"], "owners": ["core"]}]""")
        assertTrue(message, message.contains("needs 2 or more keys"))
    }

    @Test
    fun eitherGroupWithADuplicateKeyIsRefused() {
        val message = eitherError("""[{"keys": ["s.method", "s.method"], "owners": ["core"]}]""")
        assertTrue(message, message.contains("lists a key twice"))
    }

    @Test
    fun eitherGroupWithAnUnknownKeyIsRefused() {
        val message = eitherError("""[{"keys": ["s.method", "s.nothing"], "owners": ["core"]}]""")
        assertTrue(message, message.contains("s.nothing, which is not in the catalog"))
    }

    @Test
    fun eitherGroupNeedsAnOwnerAndNoOtherFields() {
        assertTrue(eitherError("""[{"keys": ["s.method", "s.field"], "owners": []}]""").contains("needs 1 or more owners"))
        assertTrue(
            eitherError("""[{"keys": ["s.method", "s.field"], "owners": ["core"], "note": "x"}]""")
                .contains("unknown field \"note\""),
        )
    }

    @Test
    fun textKeyNeedsPinOnlyHint() {
        val good = tmp.newFile("good.json").toPath()
        good.toFile().writeText(
            """
            { "schema": 1, "keys": [
              { "key": "db.userFile", "kind": "text", "optional": true, "owners": ["core"], "hint": "pin-only: a file name" }
            ] }
            """.trimIndent(),
        )
        assertEquals("text", Catalog.load(good).single().kind)

        val bad = tmp.newFile("bad.json").toPath()
        bad.toFile().writeText(
            """
            { "schema": 1, "keys": [
              { "key": "db.userFile", "kind": "text", "optional": true, "owners": ["core"], "hint": "a file name" }
            ] }
            """.trimIndent(),
        )
        val e = assertThrows(IllegalArgumentException::class.java) { Catalog.load(bad) }
        assertTrue(e.message, e.message!!.contains("db.userFile"))
        assertTrue(e.message, e.message!!.contains("pin-only: "))
    }

    @Test
    fun noPinsFileMeansNoPins() {
        assertEquals(emptyList<Any>(), Pins.load(null))
    }
}
