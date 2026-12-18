package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.Grindr
import com.grindrplus.tools.scanner.io.CatalogKey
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

        val text = TableWriter.write(facts, 1, "0.1.0", entries, catalog)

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
        assertEquals(text, TableWriter.write(facts, 1, "0.1.0", entries, catalog.reversed()))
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

        val json = JSONObject(TableWriter.write(facts, 1, "0.1.0", entries, catalog))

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
            assertThrows(IllegalArgumentException::class.java) { TableWriter.write(facts, 1, "0.1.0", entries, emptyList()) }
        }
    }
}
