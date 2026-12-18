package com.grindrplus.tools.scanner.report

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.scanner.io.CatalogKey
import com.grindrplus.tools.scanner.io.EitherGroup
import com.grindrplus.tools.scanner.io.Features
import com.grindrplus.tools.scanner.io.ResolvedEntry
import com.grindrplus.tools.scanner.recipe.EngineResult
import java.util.TreeMap
import java.util.TreeSet

/** Writes `report.md`: a plain-words summary of one scan for the person who approves the table. */
object ReportWriter {

    /** [either] is the catalog's "either" groups; "Switched off" follows the same [Features.of] rule as the table. */
    fun write(
        facts: ApkFacts,
        revision: Int,
        scannerVersion: String,
        catalog: List<CatalogKey>,
        either: List<EitherGroup>,
        result: EngineResult,
    ): String {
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

        // "Switched off" is built from the table's own `features` (the same rule, either groups included): for each
        // owner, the names it needs that were not found. Optional names never switch a feature off (the table leaves
        // them out of `features`), so they get their own list instead.
        val byKey = catalog.associateBy { it.key }
        val missing = TreeMap<String, TreeSet<String>>()
        for ((owner, keys) in Features.of(catalog, either, result.entries)) {
            for (key in keys) {
                val entry = result.entries[key] ?: continue
                if (isFound(entry)) continue
                missing.getOrPut(owner) { TreeSet() } += key
            }
        }
        val optionalMissing = TreeMap<String, TreeSet<String>>()
        for ((key, entry) in result.entries) {
            if (entry.status == "resolved") continue
            val catalogKey = byKey[key] ?: continue
            if (!catalogKey.optional) continue
            for (owner in catalogKey.owners) optionalMissing.getOrPut(owner) { TreeSet() } += key
        }
        // An either-group member that was not found, where another member of its group was: owner -> key -> stand-in.
        val notNeeded = TreeMap<String, TreeMap<String, String>>()
        for (g in either) {
            val found = Features.firstFound(g, result.entries) ?: continue
            for (key in g.keys) {
                if (key == found) continue
                val entry = result.entries[key] ?: continue
                if (isFound(entry)) continue
                for (owner in g.owners) notNeeded.getOrPut(owner) { TreeMap() }[key] = found
            }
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

        if (notNeeded.isNotEmpty()) {
            line()
            line("## Not needed here (another name stands in)")
            line()
            for ((owner, keys) in notNeeded) {
                line("- $owner: ${keys.entries.joinToString(", ") { (key, standIn) -> "`$key` (`$standIn` stands in)" }}")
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

    /** The mod's rule for a usable name: resolved, with a value. */
    private fun isFound(entry: ResolvedEntry): Boolean = entry.status == "resolved" && entry.value.isNotEmpty()

    private fun source(via: String): String = when (via) {
        "recipe" -> "found by recipe"
        "fingerprint" -> "found by similarity"
        "manual" -> "set by a person"
        else -> via
    }

    /** Pins are free text; keep every report item on one line. */
    private fun oneLine(text: String): String = text.replace('\r', ' ').replace('\n', ' ')
}
