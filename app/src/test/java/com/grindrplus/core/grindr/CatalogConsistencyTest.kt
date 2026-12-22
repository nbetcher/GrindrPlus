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
    private val pins201109File = File("../tools/scanner/data/201109/pins.json")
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

    /** The catalog's "either" groups, each a list of keys in preference order (none when the list is absent). */
    private fun eitherGroups(): List<Pair<List<String>, List<String>>> {
        val root = JSONObject(catalogFile.readText(Charsets.UTF_8))
        val groups = root.optJSONArray("either") ?: return emptyList()
        return (0 until groups.length()).map { i ->
            val g = groups.getJSONObject(i)
            strings(g.getJSONArray("keys")) to strings(g.getJSONArray("owners"))
        }
    }

    /** Keys pinned for 26.0.1, with their values. */
    private fun baselinePins(): Map<String, String> = readPins(pinsFile)

    private fun readPins(file: File): Map<String, String> {
        assertTrue("Pins not found at ${file.absolutePath}", file.isFile)
        val root = JSONObject(file.readText(Charsets.UTF_8))
        assertEquals(1, root.getInt("schema"))
        val pins = root.getJSONArray("pins")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until pins.length()) {
            val pin = pins.getJSONObject(i)
            val key = pin.getString("key")
            assertTrue("Key pinned twice in ${file.name}: $key", out.put(key, pin.getString("value")) == null)
        }
        return out
    }

    /** Keys that are a later (not first) member of some either group. */
    private fun laterEitherMembers(): Set<String> = eitherGroups().flatMapTo(HashSet()) { it.first.drop(1) }

    /**
     * Names that don't exist on 26.0.1: catalog keys with no 26.0.1 pin that are optional or a later (not first)
     * member of an either group. The 26.0.1 table lists them as unresolved; everything else in it is resolved and
     * pinned.
     */
    private fun notIn2601(catalog: Map<String, JSONObject>, pinned: Set<String>): Set<String> {
        val later = laterEitherMembers()
        return catalog.filter { (key, entry) ->
            key !in pinned && (entry.optBoolean("optional", false) || key in later)
        }.keys
    }

    /** The mod's rule: marked `resolved` and carrying a name. */
    private fun resolved(entries: JSONObject, key: String): Boolean {
        val e = entries.optJSONObject(key) ?: return false
        return e.optString("status") == NameTable.STATUS_RESOLVED && e.optString("value").isNotEmpty()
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
        val either = eitherGroups()

        // features = each owner's keys, copied from the catalog; optional keys never gate a feature
        val base = HashMap<String, MutableSet<String>>()
        for ((key, entry) in catalog) {
            if (entry.optBoolean("optional", false)) continue
            for (owner in strings(entry.getJSONArray("owners"))) {
                base.getOrPut(owner) { HashSet() }.add(key)
            }
        }

        for ((name, table) in builtInTables()) {
            val entries = table.getJSONObject("entries")
            val tableKeys = entries.keys().asSequence().toSet()
            assertEquals("Keys of $name", catalog.keys, tableKeys)

            for ((key, entry) in catalog) {
                assertEquals("Kind of $key in $name", entry.getString("kind"), entries.getJSONObject(key).getString("kind"))
            }

            // The either rule, from this table's own entries: each group's owners list only the first member that is
            // resolved; when none is, all members (the scanner's Features.of does the same).
            val expected = base.mapValuesTo(HashMap()) { HashSet(it.value) }
            for ((keys, owners) in either) {
                val found = keys.firstOrNull { resolved(entries, it) }
                for (owner in owners) {
                    val listed = expected.getOrPut(owner) { HashSet() }
                    listed.removeAll(keys.toSet())
                    if (found != null) listed.add(found) else listed.addAll(keys)
                }
            }

            val features = table.getJSONObject("features")
            val actual = features.keys().asSequence().associateWith { strings(features.getJSONArray(it)).toSet() }
            assertEquals("Features of $name", expected, actual)

            // The mod looks a table up by its version code, so the file name must match it.
            val code = table.getJSONObject("grindr").getLong("versionCode")
            assertEquals("File name of the table for $code", "$code.json", name)

            // Format 2 exactly when the table needs this round's new code (so older builds refuse it).
            val parsed = NameTable.parse(table.toString())
            val needed = NameTable.neededSchema(parsed.entries, either.map { it.first })
            assertEquals("Schema of $name", needed, table.getInt("schema"))
        }
    }

    @Test
    fun everyBuiltInTableIsCoreReady() {
        for ((name, table) in builtInTables()) {
            val parsed = NameTable.parse(table.toString())
            assertTrue("$name lists no core names", parsed.features[HookGate.CORE].orEmpty().isNotEmpty())
            assertEquals("Core names missing from $name", emptyList<String>(), parsed.missingFor(HookGate.CORE))
            assertTrue(HookGate.coreReady(parsed))
        }
    }

    @Test
    fun baselineTableIsFor2601() {
        val table = tableJson()
        val grindr = table.getJSONObject("grindr")
        assertEquals(149389L, grindr.getLong("versionCode"))
        assertEquals("26.0.1", grindr.getString("versionName"))
        assertEquals("823f5a17c33b16b4775480b31607e7df35d67af8", grindr.getString("certSha1"))
        // Format 2: it has hand-set texts (the Location provider names), which older builds can't read.
        assertEquals(2, table.getInt("schema"))
    }

    @Test
    fun everyBaselineEntryResolved() {
        val absent = notIn2601(catalog(), baselinePins().keys)
        val entries = tableJson().getJSONObject("entries")
        for (key in entries.keys()) {
            val entry = entries.getJSONObject(key)
            assertEquals("Source of $key", "manual", entry.getString("via"))
            val value = entry.getString("value")
            if (key in absent) {
                // a name that doesn't exist on 26.0.1
                assertEquals("Status of $key (not in 26.0.1)", "unresolved", entry.getString("status"))
                assertEquals("Value of $key (not in 26.0.1)", "", value)
                continue
            }
            assertEquals("Status of $key", "resolved", entry.getString("status"))
            assertTrue("Empty value for $key", value.isNotEmpty())
            if (entry.getString("kind") == "arg") {
                assertNotNull("Parameter position of $key is not a number: $value", value.toIntOrNull())
            }
        }
    }

    @Test
    fun newerEitherMemberIsNotIn2601() {
        // A later either member with no 26.0.1 pin is a newer name: 26.0.1's table must leave it unresolved.
        val pins = baselinePins()
        val entries = tableJson().getJSONObject("entries")
        for (key in laterEitherMembers().filter { it !in pins }.sorted()) {
            assertTrue("Newer either key missing from 149389.json: $key", entries.has(key))
            val entry = entries.getJSONObject(key)
            assertEquals("Status of $key (newer either key)", "unresolved", entry.getString("status"))
            assertEquals("Value of $key (newer either key)", "", entry.getString("value"))
            assertEquals("Source of $key (newer either key)", "manual", entry.getString("via"))
        }
    }

    @Test
    fun eitherFirstMemberIsPinnedOn2601() {
        // Each group's first member is the 26.0.1 name, so 26.0.1's features keep today's keys.
        val pins = baselinePins()
        val entries = tableJson().getJSONObject("entries")
        for ((keys, _) in eitherGroups()) {
            val first = keys.first()
            assertTrue("First member of either group $keys has no 26.0.1 pin: $first", first in pins)
            assertTrue("First member of either group $keys is not resolved in 149389.json: $first", resolved(entries, first))
        }
    }

    @Test
    fun pinsMatchTable() {
        // 26.0.1: every entry is either pinned (and equal to its pin) or a name that doesn't exist on 26.0.1.
        val pins = baselinePins()
        val absent = notIn2601(catalog(), pins.keys)
        val entries = tableJson().getJSONObject("entries")
        for ((key, value) in pins) {
            assertTrue("Pinned key not in the table: $key", entries.has(key))
            assertEquals("Value of $key", entries.getJSONObject(key).getString("value"), value)
        }
        assertEquals(entries.keys().asSequence().toSet(), pins.keys + absent)

        // 26.28.0, when its table is built in: every pin's value is the table's value. Not every entry is pinned.
        val table201109 = builtInTables()["201109.json"] ?: return
        val entries201109 = table201109.getJSONObject("entries")
        for ((key, value) in readPins(pins201109File)) {
            assertTrue("Pinned key not in 201109.json: $key", entries201109.has(key))
            assertEquals("Value of $key in 201109.json", value, entries201109.getJSONObject(key).getString("value"))
        }
    }
}
