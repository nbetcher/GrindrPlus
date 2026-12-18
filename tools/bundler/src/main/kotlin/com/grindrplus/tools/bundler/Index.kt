package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import com.grindrplus.tools.common.ApkFacts
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** One published version in `grindr/index.json`. The manager has its own copy of these fields. */
data class IndexEntry(
    val versionName: String,
    val versionCode: Long,
    val file: String,
    val size: Long,
    val sha256: String,
    val tableRevision: Int,
) {
    fun toJson(): String = CanonicalJson.write(Index.fields(this))
}

/**
 * `grindr/index.json` on the download server: `{ "schema": 2, "versions": [ ... ] }`, sorted by `versionCode`,
 * canonical JSON. Signed as a whole (see [IndexSigning]); the phone trusts nothing in it before checking that.
 */
object Index {
    const val SCHEMA = 2

    private val SHA256 = Regex("[0-9a-f]{64}")
    private val VERSION_NAME = Regex("""\d+(\.\d+)+""")

    /** The download's file name: unique per version and table revision, because a `.zip` is never replaced. */
    fun zipName(versionCode: Long, tableRevision: Int) = "grindr-$versionCode-r$tableRevision.zip"

    /**
     * The index with [entry] added, or replacing the entry with the same version code. [indexJson] null = empty.
     * Refuses a lower table revision than the one listed for that version (that would roll the phone back), and a
     * file name that is already listed with different contents (the server never replaces a `.zip`, and phones and
     * caches may already hold the listed one).
     */
    fun add(indexJson: String?, entry: IndexEntry): String {
        validate(entry)
        val versions = read(indexJson)
        val listed = versions.firstOrNull { it.versionCode == entry.versionCode }
        if (listed != null && entry.tableRevision < listed.tableRevision) {
            throw BundleRejected(
                "Grindr ${entry.versionCode} is already listed with table revision ${listed.tableRevision}, " +
                    "higher than ${entry.tableRevision}; raise the table's \"revision\"",
            )
        }
        if (versions.any { it.file == entry.file && it.sha256 != entry.sha256 }) {
            throw BundleRejected("${entry.file} is already listed with different contents; raise the table's \"revision\"")
        }
        return write(versions.filter { it.versionCode != entry.versionCode } + entry)
    }

    /** Reads an index; anything that isn't a well-formed schema-2 index is refused rather than overwritten. */
    fun read(indexJson: String?): List<IndexEntry> {
        if (indexJson == null) return emptyList()
        val versions = try {
            val json = JSONObject(indexJson)
            if (json.getInt("schema") != SCHEMA) throw IllegalStateException("The index has an unknown format")
            val list = json.getJSONArray("versions")
            (0 until list.length()).map { i -> entryOf(list.getJSONObject(i)) }
        } catch (e: JSONException) {
            // Never overwrite an index we can't read: that would drop every other version from the phone's list.
            throw IllegalStateException("The index can't be read")
        }
        try {
            versions.forEach { validate(it) }
        } catch (e: BundleRejected) {
            throw IllegalStateException("The index can't be read: ${e.message}")
        }
        val codes = versions.map { it.versionCode }
        check(codes.toSet().size == codes.size) { "The index lists a version twice" }
        return versions
    }

    /**
     * Checks that every file in [folder] is a download listed in [versions] with the same size and SHA-256.
     * Anything else in the folder (another name, a sub-folder, a changed file) is refused. Returns how many were checked.
     */
    fun checkFiles(versions: List<IndexEntry>, folder: File): Int {
        val byName = versions.associateBy { it.file }
        val files = folder.listFiles().orEmpty().sortedBy { it.name }
        for (f in files) {
            val listed = byName[f.name] ?: throw BundleRejected("${f.name} is not listed in the signed index")
            if (!f.isFile) throw BundleRejected("${f.name} is not a plain file")
            if (f.length() != listed.size) {
                throw BundleRejected("${f.name} is ${f.length()} bytes, but the signed index says ${listed.size}")
            }
            if (ApkFacts.sha256Hex(f) != listed.sha256) {
                throw BundleRejected("${f.name} doesn't match the SHA-256 in the signed index")
            }
        }
        return files.size
    }

    /** One entry as `bundler prepare` prints it. */
    fun readEntry(entryJson: String): IndexEntry {
        val entry = try {
            entryOf(JSONObject(entryJson))
        } catch (e: JSONException) {
            throw IllegalStateException("The entry can't be read")
        }
        validate(entry)
        return entry
    }

    fun write(versions: List<IndexEntry>): String {
        val codes = versions.map { it.versionCode }
        require(codes.toSet().size == codes.size) { "The index lists a version twice" }
        return CanonicalJson.write(mapOf(
            "schema" to SCHEMA,
            "versions" to versions.sortedBy { it.versionCode }.map { fields(it) },
        ))
    }

    internal fun fields(entry: IndexEntry): Map<String, Any> = mapOf(
        "file" to entry.file,
        "sha256" to entry.sha256,
        "size" to entry.size,
        "tableRevision" to entry.tableRevision,
        "versionCode" to entry.versionCode,
        "versionName" to entry.versionName,
    )

    private fun entryOf(v: JSONObject) = IndexEntry(
        versionName = v.getString("versionName"),
        versionCode = v.getLong("versionCode"),
        file = v.getString("file"),
        size = v.getLong("size"),
        sha256 = v.getString("sha256"),
        tableRevision = v.getInt("tableRevision"),
    )

    /** The rules every listed entry follows; the file name is the only one the phone will ask the server for. */
    private fun validate(e: IndexEntry) {
        if (e.versionCode <= 0) throw BundleRejected("An entry has no usable version code")
        if (e.tableRevision < 1) throw BundleRejected("Grindr ${e.versionCode} has no usable table revision")
        if (!VERSION_NAME.matches(e.versionName)) throw BundleRejected("Grindr ${e.versionCode} has no usable version name")
        if (e.file != zipName(e.versionCode, e.tableRevision)) {
            throw BundleRejected("Grindr ${e.versionCode}'s file should be named ${zipName(e.versionCode, e.tableRevision)}")
        }
        if (e.size <= 0) throw BundleRejected("${e.file} has no usable size")
        if (!SHA256.matches(e.sha256)) throw BundleRejected("${e.file} has no usable SHA-256")
    }
}
