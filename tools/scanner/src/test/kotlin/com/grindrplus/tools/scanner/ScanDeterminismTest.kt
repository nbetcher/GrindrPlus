package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.TestApks
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class ScanDeterminismTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val outputs = listOf("table.json", "fingerprints.json", "report.md")

    private val catalogJson = """
        {
          "keys": [
            { "hint": "", "key": "albums.album.viewableUntil", "kind": "field", "owners": ["Unlimited albums"] },
            { "hint": "", "key": "albums.service", "kind": "class", "owners": ["Unlimited albums"] },
            { "hint": "", "key": "ctor.album.viewableUntil", "kind": "arg", "owners": ["Unlimited albums"] },
            { "hint": "", "key": "k.pinned", "kind": "readable", "owners": ["core"] },
            { "hint": "", "key": "k.shared", "kind": "class", "owners": ["Profile views"] }
          ],
          "schema": 1
        }
    """.trimIndent()

    private val pinsJson = """
        { "pins": [ { "by": "test", "key": "k.pinned", "reason": "test", "value": "a.d" } ], "schema": 1 }
    """.trimIndent()

    private val recipeList = listOf(
        EngineFixtures.ALBUM_SERVICE,
        """{"key": "albums.album.viewableUntil", "kind": "field", "owner": "albums.service", "where": [{"toStringLabel": "viewableUntil="}]}""",
        """{"key": "ctor.album.viewableUntil", "kind": "arg", "owner": "albums.service", "method": "<init>", "where": [{"storedToField": "albums.album.viewableUntil"}]}""",
        """{"key": "k.shared", "kind": "class", "where": [{"string": "shared/path"}]}""",
    )

    private class Inputs(val catalog: Path, val pins: Path)

    private fun inputs(): Inputs {
        val dir = tmp.newFolder().toPath()
        val catalog = dir.resolve("keys.json")
        val pins = dir.resolve("pins.json")
        Files.write(catalog, catalogJson.toByteArray(Charsets.UTF_8))
        Files.write(pins, pinsJson.toByteArray(Charsets.UTF_8))
        return Inputs(catalog, pins)
    }

    private fun recipeDir(vararg files: Pair<String, List<String>>): Path {
        val dir = tmp.newFolder().toPath()
        for ((name, recipes) in files) {
            val text = "{\"schema\": 1, \"recipes\": [\n" + recipes.joinToString(",\n") + "\n]}\n"
            Files.write(dir.resolve(name), text.toByteArray(Charsets.UTF_8))
        }
        return dir
    }

    private fun bundle(): BundleFile {
        val dex = TestDex.assemble(TestDex.CLASS_B, TestDex.CLASS_D, EngineFixtures.SHARED_X, EngineFixtures.SHARED_Y)
        return BundleFile(listOf(TestApks.build(tmp.newFolder(), "base.apk", dexFiles = listOf(dex))))
    }

    private fun out(name: String): Path = tmp.root.toPath().resolve(name)

    private fun assertSameFiles(a: Path, b: Path) {
        for (name in outputs) {
            assertArrayEquals(name, Files.readAllBytes(a.resolve(name)), Files.readAllBytes(b.resolve(name)))
        }
    }

    @Test
    fun sameInputSameBytes() {
        val bundle = bundle()
        val inputs = inputs()
        val recipes = recipeDir("recipes.json" to recipeList)
        Scan.run(bundle, inputs.catalog, recipes, inputs.pins, null, 1, out("one"))
        Scan.run(bundle, inputs.catalog, recipes, inputs.pins, null, 1, out("two"))
        assertSameFiles(out("one"), out("two"))

        // again with the first scan as the earlier version
        Scan.run(bundle, inputs.catalog, recipes, inputs.pins, out("one"), 1, out("three"))
        Scan.run(bundle, inputs.catalog, recipes, inputs.pins, out("one"), 1, out("four"))
        assertSameFiles(out("three"), out("four"))

        val table = JSONObject(String(Files.readAllBytes(out("one").resolve("table.json")), Charsets.UTF_8))
        val entries = table.getJSONObject("entries")
        assertEquals("a.b", entries.getJSONObject("albums.service").getString("value"))
        assertEquals("c", entries.getJSONObject("albums.album.viewableUntil").getString("value"))
        assertEquals("2", entries.getJSONObject("ctor.album.viewableUntil").getString("value"))
        assertEquals("manual", entries.getJSONObject("k.pinned").getString("via"))
        assertEquals("unresolved", entries.getJSONObject("k.shared").getString("status"))
        val report = String(Files.readAllBytes(out("one").resolve("report.md")), Charsets.UTF_8)
        assertTrue(report, report.contains("- Profile views: `k.shared`"))
        assertFalse(report.contains("\r"))
    }

    @Test
    fun recipeFileOrderDoesNotMatter() {
        val bundle = bundle()
        val inputs = inputs()
        val oneFile = recipeDir("all.json" to recipeList)
        val twoFiles = recipeDir(
            "z-first.json" to listOf(recipeList[3], recipeList[0]),
            "a-second.json" to listOf(recipeList[2], recipeList[1]),
        )
        Scan.run(bundle, inputs.catalog, oneFile, inputs.pins, null, 1, out("one"))
        Scan.run(bundle, inputs.catalog, twoFiles, inputs.pins, null, 1, out("two"))
        assertSameFiles(out("one"), out("two"))
    }

    @Test
    fun brokenBundleIsAPlainRefusal() {
        val inputs = inputs()
        val recipes = recipeDir("recipes.json" to recipeList)
        val junk = tmp.newFile("base.apk").also { it.writeBytes("not an app".toByteArray()) }
        val brokenCode = TestApks.build(tmp.newFolder(), "base.apk", dexFiles = listOf("not app code".toByteArray()))
        for (apk in listOf(junk, brokenCode)) {
            val e = assertThrows(BundleRejected::class.java) {
                Scan.run(BundleFile(listOf(apk)), inputs.catalog, recipes, inputs.pins, null, 1, out("refused"))
            }
            val message = e.message ?: ""
            assertEquals(message, 1, message.lines().size)
            assertFalse(message, message.contains("Exception"))
        }
        assertFalse(Files.exists(out("refused")))
    }

    @Test
    fun previousWithoutFingerprintsIsRefused() {
        val inputs = inputs()
        val recipes = recipeDir("recipes.json" to recipeList)
        val empty = tmp.newFolder("earlier").toPath()
        val e = assertThrows(IllegalArgumentException::class.java) {
            Scan.run(bundle(), inputs.catalog, recipes, inputs.pins, empty, 1, out("refused"))
        }
        assertTrue(e.message, e.message!!.contains("fingerprints.json"))
    }
}
