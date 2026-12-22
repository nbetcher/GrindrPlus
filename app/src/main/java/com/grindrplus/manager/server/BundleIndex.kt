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
) {
    /** False for Grindr versions that close right after they open once they are patched. */
    val startsWhenPatched: Boolean get() = versionCode < FIRST_NOT_STARTING

    companion object {
        /** Grindr 26.28.0, the first version known not to start when patched (docs/grindr-26.28.0-pairip.md). */
        private const val FIRST_NOT_STARTING = 201109L

        /** The version to offer first: the newest one that starts when patched, else simply the newest. */
        fun preselect(entries: List<IndexEntry>): IndexEntry? =
            entries.filter { it.startsWhenPatched }.maxByOrNull { it.versionCode }
                ?: entries.maxByOrNull { it.versionCode }
    }
}

/**
 * Reads the server's `grindr/index.json` (schema 2; schema 1 had the same entries and is
 * still read). Only call this on bytes whose signature has been checked ([IndexSignature]).
 */
object BundleIndex {
    private val SCHEMAS = setOf(1, 2)

    /**
     * The listed versions, newest first.
     * Throws [IllegalArgumentException] for any other schema or an unusable entry.
     */
    fun parse(json: String): List<IndexEntry> {
        val root = JSONObject(json)
        val schema = root.optInt("schema", -1)
        require(schema in SCHEMAS) {
            "The server's version list is in a format this GrindrPlus does not understand"
        }
        val versions = root.getJSONArray("versions")
        val out = ArrayList<IndexEntry>(versions.length())
        for (i in 0 until versions.length()) {
            val v = versions.getJSONObject(i)
            val file = v.getString("file")
            require(isPlainFileName(file)) { "The server's version list has a bad file name" }
            val sha256 = v.getString("sha256").lowercase()
            val size = v.getLong("size")
            require(SHA256.matches(sha256) && size > 0) { "The server's version list could not be read" }
            out += IndexEntry(
                versionName = v.getString("versionName"),
                versionCode = v.getLong("versionCode"),
                file = file,
                size = size,
                sha256 = sha256,
                tableRevision = v.getInt("tableRevision"),
            )
        }
        return out.sortedByDescending { it.versionCode }
    }

    private val PLAIN_NAME = Regex("^[A-Za-z0-9._-]+$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    /**
     * A bare file name made only of letters, digits, `.`, `_` and `-`, with no `..`:
     * nothing (not even `%`-escapes) that could point outside `grindr/`.
     */
    private fun isPlainFileName(name: String): Boolean =
        PLAIN_NAME.matches(name) && !name.contains("..") && name != "."
}
