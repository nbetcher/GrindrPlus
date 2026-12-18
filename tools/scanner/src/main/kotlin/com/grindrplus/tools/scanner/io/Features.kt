package com.grindrplus.tools.scanner.io

import java.util.SortedMap
import java.util.TreeMap
import java.util.TreeSet

/**
 * Builds a table's `features`: for each owner, the names it needs. The only copy of the rule; the table writer and
 * the report both use it, so they can never disagree.
 */
object Features {
    /**
     * Each owner's needed keys, sorted. Optional keys never gate. For an "either" group, each of its owners lists only
     * the first member (in the group's order) that is found, meaning status `resolved` and a value that is not empty
     * (the mod's own rule); when none is found, all members are listed, so the owner stays switched off.
     */
    fun of(
        catalog: List<CatalogKey>,
        either: List<EitherGroup>,
        entries: Map<String, ResolvedEntry>,
    ): SortedMap<String, List<String>> {
        val features = TreeMap<String, TreeSet<String>>()
        for (k in catalog) if (!k.optional) for (owner in k.owners) features.getOrPut(owner) { TreeSet() } += k.key
        for (g in either) {
            val found = firstFound(g, entries)
            for (owner in g.owners) {
                val keys = features.getOrPut(owner) { TreeSet() }
                keys -= g.keys.toSet()
                if (found != null) keys += found else keys += g.keys
            }
        }
        return features.mapValuesTo(TreeMap()) { it.value.toList() }
    }

    /** The first member of [group] that is found (resolved, with a value), or null when none is. */
    fun firstFound(group: EitherGroup, entries: Map<String, ResolvedEntry>): String? =
        group.keys.firstOrNull { key -> entries[key]?.let { it.status == "resolved" && it.value.isNotEmpty() } == true }
}
