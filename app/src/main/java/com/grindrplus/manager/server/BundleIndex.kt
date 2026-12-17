package com.grindrplus.manager.server

import org.json.JSONObject

/** One published Grindr version, as listed in the server's `index.json`. */
data class IndexEntry(
    val versionName: String,
    val versionCode: Long,
    val file: String,
    val size: Long,
    val sha256: String,
    val tableRevision: Int,
)

/** Reads the server's `published/index.json`. */
object BundleIndex {
    private const val SCHEMA = 1

    /**
     * The listed versions, newest first.
     * Throws [IllegalArgumentException] when the schema is not 1 or an entry is unusable.
     */
    fun parse(json: String): List<IndexEntry> {
        val root = JSONObject(json)
        val schema = root.optInt("schema", -1)
        require(schema == SCHEMA) {
            "The server's version list is in a format this GrindrPlus does not understand"
        }
        val versions = root.getJSONArray("versions")
        val out = ArrayList<IndexEntry>(versions.length())
        for (i in 0 until versions.length()) {
            val v = versions.getJSONObject(i)
            val file = v.getString("file")
            require(isPlainFileName(file)) { "The server's version list has a bad file name" }
            out += IndexEntry(
                versionName = v.getString("versionName"),
                versionCode = v.getLong("versionCode"),
                file = file,
                size = v.getLong("size"),
                sha256 = v.getString("sha256").lowercase(),
                tableRevision = v.getInt("tableRevision"),
            )
        }
        return out.sortedByDescending { it.versionCode }
    }

    private val PLAIN_NAME = Regex("^[A-Za-z0-9._-]+$")

    /**
     * A bare file name made only of letters, digits, `.`, `_` and `-`, with no `..`:
     * nothing (not even `%`-escapes) that could point outside `published/`.
     */
    private fun isPlainFileName(name: String): Boolean =
        PLAIN_NAME.matches(name) && !name.contains("..") && name != "."
}
