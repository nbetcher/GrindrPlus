package com.grindrplus.tools.scanner.io

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.Grindr
import java.util.TreeMap

data class ResolvedEntry(
    val kind: String,
    val value: String,
    val status: String,
    val via: String,
    val note: String = "",
)

/**
 * Writes a name table as canonical JSON. Schema 1, or schema 2 when the table needs the mod code added for
 * 26.28.0 (see [schemaFor]), so builds made before that code refuse it.
 */
object TableWriter {
    val STATUSES = setOf("resolved", "unresolved", "changed")
    val VIAS = setOf("recipe", "fingerprint", "manual")

    /**
     * 2 when the table has a resolved `text` entry, or an "either" group whose found member ([Features.firstFound])
     * is not the group's first (26.0.1) member; otherwise 1. The same rule as the app's `NameTable.neededSchema`.
     */
    fun schemaFor(entries: Map<String, ResolvedEntry>, either: List<EitherGroup>): Int {
        val textName = entries.values.any { it.kind == "text" && it.status == "resolved" && it.value.isNotEmpty() }
        val laterMember = either.any { g -> Features.firstFound(g, entries).let { it != null && it != g.keys.first() } }
        return if (textName || laterMember) 2 else 1
    }

    /**
     * Throws [IllegalArgumentException] when an entry breaks the table format. `features` comes from [Features.of]
     * with the catalog's [either] groups; there is deliberately no default, so no caller can skip that rule.
     */
    fun write(
        facts: ApkFacts,
        revision: Int,
        scannerVersion: String,
        entries: Map<String, ResolvedEntry>,
        catalog: List<CatalogKey>,
        either: List<EitherGroup>,
    ): String {
        val outEntries = TreeMap<String, Any?>()
        for ((key, e) in entries) {
            require(e.kind in Catalog.KINDS) { "Key $key has an unknown kind \"${e.kind}\"" }
            require(e.status in STATUSES) { "Key $key has an unknown status \"${e.status}\"" }
            require(e.via in VIAS) { "Key $key has an unknown source \"${e.via}\"" }
            val resolved = e.status == "resolved"
            require(resolved || e.note.isNotBlank()) { "Key $key is not resolved but has no note saying why" }
            val m = TreeMap<String, Any?>()
            m["kind"] = e.kind
            m["status"] = e.status
            m["value"] = if (resolved) e.value else ""
            m["via"] = e.via
            if (e.note.isNotEmpty()) m["note"] = e.note
            outEntries[key] = m
        }

        // optional keys still get an entry, but never gate a feature
        val outFeatures = Features.of(catalog, either, entries)

        val cert = if (Grindr.CERT_SHA1 in facts.certSha1s) Grindr.CERT_SHA1 else facts.certSha1s.sorted().firstOrNull() ?: ""

        return CanonicalJson.write(
            mapOf(
                "entries" to outEntries,
                "features" to outFeatures,
                "grindr" to mapOf(
                    "certSha1" to cert,
                    "versionCode" to facts.versionCode,
                    "versionName" to facts.versionName,
                ),
                "revision" to revision,
                "scanner" to scannerVersion,
                "schema" to schemaFor(entries, either),
            ),
        )
    }
}
