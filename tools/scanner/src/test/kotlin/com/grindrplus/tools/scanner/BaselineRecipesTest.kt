package com.grindrplus.tools.scanner

import com.grindrplus.tools.common.BundleFile
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Every recipe, run against the 26.0.1 reference bundle with no pins, must find exactly
 * the name the mod uses on 26.0.1 (its baseline pin). Pin-only keys, and optional keys that
 * have no recipe, are skipped. Skipped when the reference bundle isn't on this machine
 * (it is never committed, so CI skips this).
 */
class BaselineRecipesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val referenceBundle = File(
        System.getenv("GRINDR_REF_BUNDLE")
            ?: "F:/Dev/GrindrPlus/com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm"
    )

    @Test
    fun everyKeyMatchesTheBaseline() {
        assumeTrue("26.0.1 reference bundle not found", referenceBundle.isFile)

        val catalog = File("catalog/keys.json")
        val pins = JSONObject(File("data/149389/pins.json").readText()).getJSONArray("pins")
        val expected = (0 until pins.length()).associate {
            val pin = pins.getJSONObject(it)
            pin.getString("key") to pin.getString("value")
        }
        val recipeKeys = File("recipes").listFiles { f -> f.name.endsWith(".json") }.orEmpty().flatMap { file ->
            val recipes = JSONObject(file.readText()).getJSONArray("recipes")
            (0 until recipes.length()).map { recipes.getJSONObject(it).getString("key") }
        }.toSet()
        val keys = JSONObject(catalog.readText()).getJSONArray("keys")
        // pin-only keys are set by a person; optional keys without a recipe are names 26.0.1 no longer has
        val checked = (0 until keys.length())
            .map { keys.getJSONObject(it) }
            .filterNot { it.getString("hint").startsWith("pin-only: ") }
            .filterNot { it.optBoolean("optional", false) && it.getString("key") !in recipeKeys }
            .map { it.getString("key") }

        val out = tmp.newFolder("out")
        val bundle = BundleFile.open(referenceBundle, tmp.newFolder("bundle"))
        Scan.run(
            bundle = bundle,
            catalog = catalog.toPath(),
            recipesDir = File("recipes").toPath(),
            pins = null,
            previous = null,
            revision = 1,
            out = out.toPath(),
        )

        val entries = JSONObject(File(out, "table.json").readText()).getJSONObject("entries")
        val wrong = checked.sorted().mapNotNull { key ->
            val want = expected[key] ?: return@mapNotNull "$key: no baseline pin"
            if (!entries.has(key)) return@mapNotNull "$key: missing from the table"
            val got = entries.getJSONObject(key)
            val status = got.getString("status")
            val via = got.getString("via")
            val value = got.getString("value")
            if (status == "resolved" && via == "recipe" && value == want) null
            else "$key: expected '$want' by recipe, got '$value' ($status, ${via}${got.optString("note").let { if (it.isEmpty()) "" else ": $it" }})"
        }
        if (wrong.isNotEmpty()) {
            fail("${wrong.size} of ${checked.size} names don't match 26.0.1:\n" + wrong.joinToString("\n"))
        }
    }
}
