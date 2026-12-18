package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.Grindr
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.io.EitherGroup
import com.grindrplus.tools.scanner.io.ResolvedEntry
import com.grindrplus.tools.scanner.io.TableWriter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TableWriterTest {
    @Test
    fun writesCanonicalSchemaOne() {
        val facts = ApkFacts(Grindr.PACKAGE, "26.0.1", 149389L, null, setOf(Grindr.CERT_SHA1))
        val entries = linkedMapOf(
            "albums.service" to ResolvedEntry("class", "tk.a", "resolved", "recipe"),
            "albums.album.expiresAt" to ResolvedEntry("field", "", "unresolved", "recipe", "Recipe matched 2 fields"),
        )
        val catalog = listOf(
            CatalogKey("retrofit.result.success", "class", listOf("core"), ""),
            CatalogKey("albums.service", "class", listOf("Unlimited albums"), "search for 'v1/albums/red-dot'"),
            CatalogKey("albums.album.expiresAt", "field", listOf("Unlimited albums"), ""),
        )

        val text = TableWriter.write(facts, 1, "0.1.0", entries, catalog, emptyList())

        assertTrue(text.endsWith("}\n"))
        assertFalse(text.contains("\r"))
        assertTrue(text.indexOf("\"albums.album.expiresAt\"") < text.indexOf("\"albums.service\""))

        val json = JSONObject(text)
        assertEquals(1, json.getInt("schema"))
        assertEquals(1, json.getInt("revision"))
        assertEquals("0.1.0", json.getString("scanner"))
        val grindr = json.getJSONObject("grindr")
        assertEquals(Grindr.CERT_SHA1, grindr.getString("certSha1"))
        assertEquals(149389L, grindr.getLong("versionCode"))
        assertEquals("26.0.1", grindr.getString("versionName"))

        val unresolved = json.getJSONObject("entries").getJSONObject("albums.album.expiresAt")
        assertEquals("", unresolved.getString("value"))
        assertEquals("Recipe matched 2 fields", unresolved.getString("note"))
        assertFalse(json.getJSONObject("entries").getJSONObject("albums.service").has("note"))

        val features = json.getJSONObject("features")
        assertEquals(
            listOf("albums.album.expiresAt", "albums.service"),
            features.getJSONArray("Unlimited albums").toList(),
        )
        assertEquals(listOf("retrofit.result.success"), features.getJSONArray("core").toList())

        // same inputs, same bytes
        assertEquals(text, TableWriter.write(facts, 1, "0.1.0", entries, catalog.reversed(), emptyList()))
    }

    @Test
    fun optionalKeyIsLeftOutOfFeatures() {
        val facts = ApkFacts(Grindr.PACKAGE, "26.0.1", 149389L, null, setOf(Grindr.CERT_SHA1))
        val entries = mapOf(
            "albums.service" to ResolvedEntry("class", "tk.a", "resolved", "recipe"),
            "albums.album.isValid" to ResolvedEntry("method", "isValid", "resolved", "manual"),
            "thirdParty.lifecycle" to ResolvedEntry("class", "", "unresolved", "recipe", "No recipe"),
        )
        val catalog = listOf(
            CatalogKey("albums.service", "class", listOf("Unlimited albums"), ""),
            CatalogKey("albums.album.isValid", "method", listOf("Unlimited albums"), "", optional = true),
            CatalogKey("thirdParty.lifecycle", "class", listOf("Keep alive"), "", optional = true),
        )

        val json = JSONObject(TableWriter.write(facts, 1, "0.1.0", entries, catalog, emptyList()))

        // the optional keys still get their entries ...
        val written = json.getJSONObject("entries")
        assertEquals("isValid", written.getJSONObject("albums.album.isValid").getString("value"))
        assertTrue(written.has("thirdParty.lifecycle"))
        // ... but never gate a feature; an owner with only optional keys has no list at all
        val features = json.getJSONObject("features")
        assertEquals(listOf("albums.service"), features.getJSONArray("Unlimited albums").toList())
        assertFalse(features.has("Keep alive"))
    }

    @Test
    fun entryThatBreaksTheFormatIsRefused() {
        val facts = ApkFacts(Grindr.PACKAGE, "26.0.1", 149389L, null, setOf(Grindr.CERT_SHA1))
        val noNote = mapOf("a.b" to ResolvedEntry("class", "", "unresolved", "recipe"))
        val badKind = mapOf("a.b" to ResolvedEntry("thing", "x", "resolved", "recipe"))
        for (entries in listOf(noNote, badKind)) {
            assertThrows(IllegalArgumentException::class.java) { TableWriter.write(facts, 1, "0.1.0", entries, emptyList(), emptyList()) }
        }
    }

    // ---- the "either" rule ----

    private val facts26 = ApkFacts(Grindr.PACKAGE, "26.28.0", 201109L, null, setOf(Grindr.CERT_SHA1))

    /** Token getter and field (core), roles getter and field (core and Enable unlimited), plus one plain key each. */
    private val eitherCatalog = listOf(
        CatalogKey("s.token", "method", listOf("core"), ""),
        CatalogKey("s.tokenField", "field", listOf("core"), ""),
        CatalogKey("s.roles", "method", listOf("Enable unlimited", "core"), ""),
        CatalogKey("s.rolesField", "field", listOf("Enable unlimited", "core"), ""),
        CatalogKey("s.session", "class", listOf("core"), ""),
        CatalogKey("u.flag", "field", listOf("Enable unlimited"), ""),
    )
    private val tokenGroup = EitherGroup(listOf("core"), listOf("s.token", "s.tokenField"))

    private fun found(kind: String, value: String) = ResolvedEntry(kind, value, "resolved", "recipe")
    private fun missing(kind: String) = ResolvedEntry(kind, "", "unresolved", "recipe", "Recipe matched 0")

    private fun features(entries: Map<String, ResolvedEntry>, either: List<EitherGroup>): Map<String, List<String>> {
        val json = JSONObject(TableWriter.write(facts26, 1, "0.1.0", entries, eitherCatalog, either)).getJSONObject("features")
        return json.keySet().associateWith { json.getJSONArray(it).toList().map { v -> v as String } }
    }

    private val common = mapOf(
        "s.roles" to found("method", "D"),
        "s.rolesField" to found("field", "p"),
        "s.session" to found("class", "a.b"),
        "u.flag" to found("field", "f"),
    )

    @Test
    fun eitherListsFirstResolvedMember() {
        // both found: only the first (the older version's name) is needed
        val f = features(common + mapOf("s.token" to found("method", "w"), "s.tokenField" to found("field", "D")), listOf(tokenGroup))
        assertEquals(listOf("s.roles", "s.rolesField", "s.session", "s.token"), f["core"])
    }

    @Test
    fun eitherListsSecondWhenFirstMissing() {
        val f = features(common + mapOf("s.token" to missing("method"), "s.tokenField" to found("field", "B")), listOf(tokenGroup))
        assertEquals(listOf("s.roles", "s.rolesField", "s.session", "s.tokenField"), f["core"])
    }

    @Test
    fun eitherListsAllWhenNoneFound() {
        // a "resolved" entry with no value does not count as found either (the mod's own rule)
        val emptyValue = ResolvedEntry("field", "", "resolved", "manual")
        val f = features(common + mapOf("s.token" to missing("method"), "s.tokenField" to emptyValue), listOf(tokenGroup))
        assertEquals(listOf("s.roles", "s.rolesField", "s.session", "s.token", "s.tokenField"), f["core"])
    }

    @Test
    fun eitherLeavesOtherOwnersAlone() {
        // the roles group is only for core: Enable unlimited still needs both roles names
        val rolesGroup = EitherGroup(listOf("core"), listOf("s.roles", "s.rolesField"))
        val entries = common + mapOf(
            "s.roles" to missing("method"),
            "s.token" to found("method", "w"),
            "s.tokenField" to found("field", "D"),
        )
        val f = features(entries, listOf(tokenGroup, rolesGroup))
        assertEquals(listOf("s.rolesField", "s.session", "s.token"), f["core"])
        assertEquals(listOf("s.roles", "s.rolesField", "u.flag"), f["Enable unlimited"])

        // without groups, features are exactly as before this rule existed
        val plain = features(entries, emptyList())
        assertEquals(listOf("s.roles", "s.rolesField", "s.session", "s.token", "s.tokenField"), plain["core"])
        assertEquals(listOf("s.roles", "s.rolesField", "u.flag"), plain["Enable unlimited"])
    }

    // ---- schema 2: only for a table that needs this round's new mod code ----

    private fun schema(entries: Map<String, ResolvedEntry>, either: List<EitherGroup>, catalog: List<CatalogKey> = eitherCatalog): Int =
        JSONObject(TableWriter.write(facts26, 1, "0.1.0", entries, catalog, either)).getInt("schema")

    @Test
    fun schemaTwoWhenEitherAnsweredByLaterMember() {
        val entries = common + mapOf("s.token" to missing("method"), "s.tokenField" to found("field", "B"))
        assertEquals(2, schema(entries, listOf(tokenGroup)))
    }

    @Test
    fun schemaOneWhenEitherAnsweredByFirstMemberOrNone() {
        val first = common + mapOf("s.token" to found("method", "w"), "s.tokenField" to found("field", "D"))
        assertEquals(1, schema(first, listOf(tokenGroup)))
        val none = common + mapOf("s.token" to missing("method"), "s.tokenField" to missing("field"))
        assertEquals(1, schema(none, listOf(tokenGroup)))
    }

    @Test
    fun schemaTwoOnlyForResolvedTextEntry() {
        val catalog = eitherCatalog + CatalogKey("db.userFile", "text", listOf("Anti Block"), "pin-only: file name", optional = true)
        val base = common + mapOf("s.token" to found("method", "w"), "s.tokenField" to found("field", "D"))
        assertEquals(2, schema(base + ("db.userFile" to ResolvedEntry("text", "user.db", "resolved", "manual")), listOf(tokenGroup), catalog))
        assertEquals(1, schema(base + ("db.userFile" to missing("text")), listOf(tokenGroup), catalog))
    }
}
