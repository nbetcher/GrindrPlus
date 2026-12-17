package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.CanonicalJson
import org.json.JSONException
import org.json.JSONObject

/** One published version in `published/index.json`. The manager has its own copy of these fields. */
data class IndexEntry(
    val versionName: String,
    val versionCode: Long,
    val file: String,
    val size: Long,
    val sha256: String,
    val tableRevision: Int,
)

/** `published/index.json`: `{ "schema": 1, "versions": [ ... ] }`, sorted by `versionCode`, canonical JSON. */
object Index {
    const val SCHEMA = 1

    /** The index with [entry] added, or replacing the entry with the same version code. [indexJson] null = empty. */
    fun upsert(indexJson: String?, entry: IndexEntry): String {
        val versions = read(indexJson).filter { it.versionCode != entry.versionCode } + entry
        return write(versions)
    }

    /** The table revision listed for [versionCode], or null if that version isn't listed. */
    fun revisionOf(indexJson: String?, versionCode: Long): Int? =
        entryOf(indexJson, versionCode)?.tableRevision

    fun entryOf(indexJson: String?, versionCode: Long): IndexEntry? =
        read(indexJson).firstOrNull { it.versionCode == versionCode }

    fun read(indexJson: String?): List<IndexEntry> {
        if (indexJson == null) return emptyList()
        try {
            val json = JSONObject(indexJson)
            check(json.getInt("schema") == SCHEMA) { "The server's index.json has an unknown format" }
            val versions = json.getJSONArray("versions")
            return (0 until versions.length()).map { i ->
                val v = versions.getJSONObject(i)
                IndexEntry(
                    versionName = v.getString("versionName"),
                    versionCode = v.getLong("versionCode"),
                    file = v.getString("file"),
                    size = v.getLong("size"),
                    sha256 = v.getString("sha256"),
                    tableRevision = v.getInt("tableRevision"),
                )
            }
        } catch (e: JSONException) {
            // Never overwrite an index we can't read: that would drop every other version from the phone's list.
            error("The server's index.json can't be read; fix or remove it by hand")
        }
    }

    fun write(versions: List<IndexEntry>): String {
        val codes = versions.map { it.versionCode }
        require(codes.toSet().size == codes.size) { "The index lists a version twice" }
        return CanonicalJson.write(mapOf(
            "schema" to SCHEMA,
            "versions" to versions.sortedBy { it.versionCode }.map {
                mapOf(
                    "file" to it.file,
                    "sha256" to it.sha256,
                    "size" to it.size,
                    "tableRevision" to it.tableRevision,
                    "versionCode" to it.versionCode,
                    "versionName" to it.versionName,
                )
            },
        ))
    }
}
