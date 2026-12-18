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

/** Writes a name table (schema 1) as canonical JSON. */
object TableWriter {
    val STATUSES = setOf("resolved", "unresolved", "changed")
    val VIAS = setOf("recipe", "fingerprint", "manual")

    /** Throws [IllegalArgumentException] when an entry breaks the table format. */
    fun write(
        facts: ApkFacts,
        revision: Int,
        scannerVersion: String,
        entries: Map<String, ResolvedEntry>,
        catalog: List<CatalogKey>,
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

        val features = TreeMap<String, MutableList<String>>()
        // optional keys still get an entry, but never gate a feature
        for (k in catalog) if (!k.optional) for (owner in k.owners) features.getOrPut(owner) { mutableListOf() } += k.key
        val outFeatures = features.mapValues { (_, keys) -> keys.distinct().sorted() }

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
                "schema" to 1,
            ),
        )
    }
}
