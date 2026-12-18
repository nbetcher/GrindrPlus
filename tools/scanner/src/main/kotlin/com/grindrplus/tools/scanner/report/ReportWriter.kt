package com.grindrplus.tools.scanner.report

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.recipe.EngineResult
import java.util.TreeMap
import java.util.TreeSet

/** Writes `report.md`: a plain-words summary of one scan for the person who approves the table. */
object ReportWriter {

    fun write(facts: ApkFacts, revision: Int, scannerVersion: String, catalog: List<CatalogKey>, result: EngineResult): String {
        val out = StringBuilder()
        fun line(text: String = "") {
            out.append(text).append('\n')
        }

        line("# Scan report for Grindr ${facts.versionName}")
        line()
        line("Version code ${facts.versionCode}, table revision $revision, scanner $scannerVersion.")

        val entries = result.entries.values
        line()
        line("## Counts")
        line()
        line("- Found by recipe: ${entries.count { it.status == "resolved" && it.via == "recipe" }}")
        line("- Found by similarity: ${entries.count { it.status == "resolved" && it.via == "fingerprint" }}")
        val partly = result.partlyChecked.count { it in result.entries }
        line(
            "- Set by a person: ${entries.count { it.status == "resolved" && it.via == "manual" }}" +
                if (partly > 0) " ($partly of them only partly checked, see Events)" else "",
        )
        line("- Not found: ${entries.count { it.status == "unresolved" }}")
        line("- Changed: ${entries.count { it.status == "changed" }}")

        // Optional names never switch a feature off (the table leaves them out of `features`), so they get their
        // own list instead of the "Switched off" one.
        val byKey = catalog.associateBy { it.key }
        val missing = TreeMap<String, TreeSet<String>>()
        val optionalMissing = TreeMap<String, TreeSet<String>>()
        for ((key, entry) in result.entries) {
            if (entry.status == "resolved") continue
            val catalogKey = byKey[key] ?: continue
            val into = if (catalogKey.optional) optionalMissing else missing
            for (owner in catalogKey.owners) into.getOrPut(owner) { TreeSet() } += key
        }

        line()
        line("## Switched off on this version")
        line()
        if (missing.isEmpty()) {
            line("Nothing is switched off.")
        } else {
            if (CORE in missing) {
                line("A core name is missing, so the mod will not run on this version.")
                line()
            }
            for ((owner, keys) in missing) {
                val label = if (owner == CORE) "$CORE (the whole mod)" else owner
                line("- $label: ${keys.joinToString(", ") { "`$it`" }}")
            }
        }

        if (optionalMissing.isNotEmpty()) {
            line()
            line("## Optional names not found (these never switch a feature off)")
            line()
            for ((owner, keys) in optionalMissing) line("- $owner: ${keys.joinToString(", ") { "`$it`" }}")
        }

        line()
        line("## Not found by a recipe")
        line()
        val misses = result.recipeMisses.filterKeys { it in result.entries }
        if (misses.isEmpty()) {
            line("Every name was found by a recipe.")
        } else {
            for ((key, why) in misses) line("- `$key`: ${oneLine(why)}")
        }

        if (result.anchors.isNotEmpty()) {
            line()
            line("## Helper names (used by recipes, not in the table)")
            line()
            for ((key, a) in result.anchors) {
                val what = if (a.status == "resolved") "`${oneLine(a.value)}` (${source(a.via)})" else oneLine(a.note)
                line("- `$key`: $what")
            }
        }

        line()
        line("## Events")
        line()
        if (result.events.isEmpty()) {
            line("None.")
        } else {
            for (event in result.events) line("- ${oneLine(event)}")
        }
        return out.toString()
    }

    private const val CORE = "core"

    private fun source(via: String): String = when (via) {
        "recipe" -> "found by recipe"
        "fingerprint" -> "found by similarity"
        "manual" -> "set by a person"
        else -> via
    }

    /** Pins are free text; keep every report item on one line. */
    private fun oneLine(text: String): String = text.replace('\r', ' ').replace('\n', ' ')
}
