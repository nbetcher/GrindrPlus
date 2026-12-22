package com.grindrplus.core.grindr

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A name the scanner only found because it looks alike may be the wrong one, so no built-in table may hold one.
 * The publishing workflow runs this too. Unit tests run with the `app` module folder as working directory.
 */
class NoSimilarityNamesTest {
    @Test
    fun noBuiltInTableHasANameFoundBySimilarity() {
        val folder = File("src/main/resources/" + NameTableLoader.BUILT_IN_DIR)
        val tables = folder.listFiles().orEmpty().filter { it.name.endsWith(".json") }
        assertTrue("No tables in ${folder.absolutePath}", tables.isNotEmpty())
        for (table in tables) {
            val entries = JSONObject(table.readText(Charsets.UTF_8)).getJSONObject("entries")
            val alike = entries.keys().asSequence()
                .filter { entries.getJSONObject(it).optString("via") == "fingerprint" }.toList()
            assertEquals("Names found by similarity in ${table.name}", emptyList<String>(), alike)
        }
    }
}
