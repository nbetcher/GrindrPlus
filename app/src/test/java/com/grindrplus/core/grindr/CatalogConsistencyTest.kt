package com.grindrplus.core.grindr

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The key catalog, the [K] constants, every built-in name table and the 26.0.1 baseline pins must
 * all describe the same keys. Unit tests run with the `app` module folder as working directory.
 */
class CatalogConsistencyTest {
    private val catalogFile = File("../tools/scanner/catalog/keys.json")
    private val pinsFile = File("../tools/scanner/data/149389/pins.json")
    private val tablesDir = File("src/main/resources/" + NameTableLoader.BUILT_IN_DIR)
    private val tableResource = NameTableLoader.BUILT_IN_DIR + "149389.json"

    /** Catalog entries by key. */
    private fun catalog(): Map<String, JSONObject> {
        assertTrue("Catalog not found at ${catalogFile.absolutePath}", catalogFile.isFile)
        val root = JSONObject(catalogFile.readText(Charsets.UTF_8))
        assertEquals(1, root.getInt("schema"))
        val keys = root.getJSONArray("keys")
        val result = LinkedHashMap<String, JSONObject>()
        for (i in 0 until keys.length()) {
            val entry = keys.getJSONObject(i)
            val key = entry.getString("key")
            assertTrue("Key listed twice in the catalog: $key", result.put(key, entry) == null)
        }
        return result
    }

    private fun tableJson(): JSONObject {
        val stream = javaClass.classLoader!!.getResourceAsStream(tableResource)
        assertNotNull("Resource $tableResource not found", stream)
        return JSONObject(stream!!.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    private fun strings(array: JSONArray): List<String> = (0 until array.length()).map { array.getString(it) }

    @Test
    fun everyConstantIsInCatalog() {
        val constants = K::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        val catalogKeys = catalog().keys

        val missing = constants.filterNot { it in catalogKeys }
        assertTrue("Constants not in the catalog: $missing", missing.isEmpty())
        assertEquals("Two constants share a key", constants.size, constants.toSet().size)
        val withoutConstant = catalogKeys - constants.toSet()
        assertTrue("Catalog keys without a constant: $withoutConstant", withoutConstant.isEmpty())
    }

    /** Every built-in table file, by file name. */
    private fun builtInTables(): Map<String, JSONObject> {
        assertTrue("Tables folder not found at ${tablesDir.absolutePath}", tablesDir.isDirectory)
        val files = tablesDir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.name }
        assertTrue("No tables in ${tablesDir.absolutePath}", files.isNotEmpty())
        return files.associate { it.name to JSONObject(it.readText(Charsets.UTF_8)) }
    }

    @Test
    fun everyTableCoversEveryCatalogKey() {
        val catalog = catalog()

        // features = each owner's keys, copied from the catalog; optional keys never gate a feature
        val expected = HashMap<String, MutableSet<String>>()
        for ((key, entry) in catalog) {
            if (entry.optBoolean("optional", false)) continue
            for (owner in strings(entry.getJSONArray("owners"))) {
                expected.getOrPut(owner) { HashSet() }.add(key)
            }
        }

        for ((name, table) in builtInTables()) {
            val entries = table.getJSONObject("entries")
            val tableKeys = entries.keys().asSequence().toSet()
            assertEquals("Keys of $name", catalog.keys, tableKeys)

            for ((key, entry) in catalog) {
                assertEquals("Kind of $key in $name", entry.getString("kind"), entries.getJSONObject(key).getString("kind"))
            }

            val features = table.getJSONObject("features")
            val actual = features.keys().asSequence().associateWith { strings(features.getJSONArray(it)).toSet() }
            assertEquals("Features of $name", expected, actual)

            // The mod looks a table up by its version code, so the file name must match it.
            val code = table.getJSONObject("grindr").getLong("versionCode")
            assertEquals("File name of the table for $code", "$code.json", name)
            assertEquals("Schema of $name", 1, table.getInt("schema"))
        }
    }

    @Test
    fun baselineTableIsFor2601() {
        val table = tableJson()
        val grindr = table.getJSONObject("grindr")
        assertEquals(149389L, grindr.getLong("versionCode"))
        assertEquals("26.0.1", grindr.getString("versionName"))
        assertEquals("823f5a17c33b16b4775480b31607e7df35d67af8", grindr.getString("certSha1"))
        assertEquals(1, table.getInt("schema"))
    }

    @Test
    fun everyBaselineEntryResolved() {
        val entries = tableJson().getJSONObject("entries")
        for (key in entries.keys()) {
            val entry = entries.getJSONObject(key)
            assertEquals("Status of $key", "resolved", entry.getString("status"))
            assertEquals("Source of $key", "manual", entry.getString("via"))
            val value = entry.getString("value")
            assertTrue("Empty value for $key", value.isNotEmpty())
            if (entry.getString("kind") == "arg") {
                assertNotNull("Parameter position of $key is not a number: $value", value.toIntOrNull())
            }
        }
    }

    @Test
    fun pinsMatchTable() {
        assertTrue("Pins not found at ${pinsFile.absolutePath}", pinsFile.isFile)
        val root = JSONObject(pinsFile.readText(Charsets.UTF_8))
        assertEquals(1, root.getInt("schema"))
        val pins = root.getJSONArray("pins")
        val entries = tableJson().getJSONObject("entries")

        val pinned = HashSet<String>()
        for (i in 0 until pins.length()) {
            val pin = pins.getJSONObject(i)
            val key = pin.getString("key")
            assertTrue("Key pinned twice: $key", pinned.add(key))
            assertTrue("Pinned key not in the table: $key", entries.has(key))
            assertEquals("Value of $key", entries.getJSONObject(key).getString("value"), pin.getString("value"))
        }
        assertEquals(entries.keys().asSequence().toSet(), pinned)
    }
}
