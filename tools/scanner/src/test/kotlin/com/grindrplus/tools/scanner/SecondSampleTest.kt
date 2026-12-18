package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.BundleFile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The committed 26.28.0 name table must be exactly what a scan of the 26.28.0 bundle gives today, with its
 * pins and WITHOUT an earlier version to compare with: so nothing in the committed table was found by similarity
 * (a look-alike is never committed). Skipped when the 26.28.0 bundle isn't on this machine (it is never
 * committed, so CI skips this). Set GRINDR_SAMPLE_BUNDLE to use another copy.
 */
class SecondSampleTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sampleBundle = File(System.getenv("GRINDR_SAMPLE_BUNDLE") ?: "D:\\Nearby Sharing\\Grindr_26.28.0.aspk")

    @Test
    fun committed201109TableMatchesScan() {
        assumeTrue("26.28.0 sample bundle not found", sampleBundle.isFile)

        val committed = File("data/201109/table.json")
        assertTrue("No committed 26.28.0 table at ${committed.path}", committed.isFile)
        val revision = JSONObject(committed.readText(Charsets.UTF_8)).getInt("revision")

        val out = tmp.newFolder("out")
        val bundle = BundleFile.open(sampleBundle, tmp.newFolder("bundle"))
        Scan.run(
            bundle = bundle,
            catalog = File("catalog/keys.json").toPath(),
            recipesDir = File("recipes").toPath(),
            pins = File("data/201109/pins.json").toPath(),
            previous = null,
            revision = revision,
            out = out.toPath(),
        )

        val scanned = File(out, "table.json").readText(Charsets.UTF_8)
        val entries = JSONObject(scanned).getJSONObject("entries")
        val bySimilarity = entries.keySet().filter {
            val e = entries.getJSONObject(it)
            e.getString("status") == "resolved" && e.getString("via") == "fingerprint"
        }.sorted()
        assertEquals("Names found by similarity in a scan without an earlier version", emptyList<String>(), bySimilarity)
        assertEquals(
            "data/201109/table.json is not what a scan without an earlier version gives; rebuild it without --previous",
            committed.readText(Charsets.UTF_8),
            scanned,
        )
    }
}
