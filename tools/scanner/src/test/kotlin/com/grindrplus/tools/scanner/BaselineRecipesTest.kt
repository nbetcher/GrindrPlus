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
 * the name the mod uses on 26.0.1 (its baseline pin). An optional key, or a later (not
 * first) member of an either group, with no baseline pin is a name 26.0.1 doesn't have: it
 * must stay unresolved (a recipe that finds something there is wrong). Pin-only keys (every `text` key among them), and optional keys that have
 * a baseline pin but no recipe, are skipped. Skipped when the reference bundle isn't on this
 * machine (it is never committed, so CI skips this).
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
        val root = JSONObject(catalog.readText())
        val keys = root.getJSONArray("keys")
        // later (not first) members of the either groups: the first member is the 26.0.1 name
        val groups = root.optJSONArray("either")
        val laterEither = (0 until (groups?.length() ?: 0)).flatMap { i ->
            val members = groups!!.getJSONObject(i).getJSONArray("keys")
            (1 until members.length()).map { members.getString(it) }
        }.toSet()
        // pin-only keys (text keys included) are set by a person
        val candidates = (0 until keys.length())
            .map { keys.getJSONObject(it) }
            .filterNot { it.getString("hint").startsWith("pin-only: ") }
        val optional = candidates.filter { it.optBoolean("optional", false) }.map { it.getString("key") }.toSet()
        // optional keys and later either members with no baseline pin: names that don't exist on 26.0.1
        val notIn26 = candidates.map { it.getString("key") }
            .filter { (it in optional || it in laterEither) && it !in expected }.toSet()
        // optional keys with a baseline pin but no recipe can't be found by a recipe: nothing to check
        val checked = candidates.map { it.getString("key") }
            .filterNot { it in optional && it in expected && it !in recipeKeys }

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
            if (!entries.has(key)) return@mapNotNull "$key: missing from the table"
            val got = entries.getJSONObject(key)
            val status = got.getString("status")
            val via = got.getString("via")
            val value = got.getString("value")
            if (key in notIn26) {
                return@mapNotNull if (status == "resolved") "$key: not in 26.0.1, so it must stay unresolved, but got '$value' ($via)" else null
            }
            val want = expected[key] ?: return@mapNotNull "$key: no baseline pin"
            if (status == "resolved" && via == "recipe" && value == want) null
            else "$key: expected '$want' by recipe, got '$value' ($status, ${via}${got.optString("note").let { if (it.isEmpty()) "" else ": $it" }})"
        }
        if (wrong.isNotEmpty()) {
            fail("${wrong.size} of ${checked.size} names don't match 26.0.1:\n" + wrong.joinToString("\n"))
        }
    }
}
