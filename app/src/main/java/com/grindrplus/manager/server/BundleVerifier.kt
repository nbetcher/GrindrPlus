package com.grindrplus.manager.server

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.Grindr
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** A downloaded bundle that passed every check; its APKs are in the work folder. */
data class VerifiedBundle(val versionName: String, val versionCode: Long, val tableJson: String)

/**
 * Checks a bundle zip downloaded from the server before anything is patched: the zip matches
 * the index, every file matches the note, every APK is Grindr's and signed only by Grindr,
 * and the name table is for the same Grindr version. Any failure throws [BundleRejected].
 */
object BundleVerifier {
    const val NOTE = "bundle-note.json"
    const val TABLE = "name-table.json"
    const val BASE = "base.apk"

    private const val DAMAGED = "The download is damaged; try again"
    private const val NO_TABLE = "This download has no name table"
    private const val WRONG_VERSION = "The name table is for a different Grindr version"

    /**
     * Verifies [zip] against its index [entry] and unpacks it into [workDir].
     * [workDir] is emptied first; afterwards it holds the bundle's APKs and table.
     */
    fun verify(zip: File, entry: IndexEntry, workDir: File, officialSha1: String = Grindr.CERT_SHA1): VerifiedBundle {
        if (!zip.isFile || !ApkFacts.sha256Hex(zip).equals(entry.sha256, ignoreCase = true)) {
            throw BundleRejected(DAMAGED)
        }

        val files = unpack(zip, workDir)
        val noteFile = files[NOTE] ?: throw BundleRejected(DAMAGED)
        val note = readJson(noteFile) ?: throw BundleRejected(DAMAGED)
        val listed = readNoteFiles(note)

        // Every file in the zip (other than the note) must be listed, and every listed file present and intact.
        for ((name, file) in files) {
            if (name == NOTE) continue
            val expected = listed[name] ?: throw BundleRejected("The download holds a file it should not: $name")
            if (!ApkFacts.sha256Hex(file).equals(expected, ignoreCase = true)) {
                throw BundleRejected("A file in the download is damaged: $name")
            }
        }
        for (name in listed.keys) {
            if (name !in files) throw BundleRejected("A file is missing from the download: $name")
        }

        val apks = files.filterKeys { it.endsWith(".apk", ignoreCase = true) }.toSortedMap()
        if (BASE !in apks) throw BundleRejected("This download has no main Grindr file")
        val facts = apks.mapValues { (_, apk) -> ApkFacts.of(apk) }
        for ((name, fact) in facts) {
            if (fact.certSha1s != setOf(officialSha1.lowercase())) throw BundleRejected("Not signed by Grindr: $name")
            if (fact.packageName != Grindr.PACKAGE) throw BundleRejected("Not a Grindr file: $name")
        }
        val base = facts.getValue(BASE)
        if (base.split != null) throw BundleRejected("This download has no main Grindr file")
        if (facts.values.any { it.versionCode != base.versionCode }) {
            throw BundleRejected("The download mixes different Grindr versions")
        }

        val tableFile = files[TABLE] ?: throw BundleRejected(NO_TABLE)
        val tableJson = tableFile.readText(Charsets.UTF_8)
        val table = try {
            JSONObject(tableJson)
        } catch (e: JSONException) {
            throw BundleRejected("The name table in this download could not be read")
        }
        val tableCode = table.optJSONObject("grindr")?.optLong("versionCode", -1L) ?: -1L
        val noteCode = note.optLong("versionCode", -1L)
        if (tableCode != base.versionCode || noteCode != base.versionCode || entry.versionCode != base.versionCode) {
            throw BundleRejected(WRONG_VERSION)
        }

        return VerifiedBundle(versionName = base.versionName, versionCode = base.versionCode, tableJson = tableJson)
    }

    /** Extracts every top-level entry into a fresh [workDir]; refuses folders, paths and repeats. */
    private fun unpack(zip: File, workDir: File): Map<String, File> {
        workDir.deleteRecursively()
        if (!workDir.mkdirs() && !workDir.isDirectory) throw BundleRejected("Could not unpack the download on this phone")
        val out = sortedMapOf<String, File>()
        try {
            ZipFile(zip).use { archive ->
                for (item in archive.entries()) {
                    val name = item.name
                    if (item.isDirectory || name.isEmpty() || name.contains('/') || name.contains('\\') ||
                        name == "." || name == ".." || name in out
                    ) {
                        throw BundleRejected("The download holds a file it should not: $name")
                    }
                    val target = File(workDir, name)
                    archive.getInputStream(item).use { input -> target.outputStream().use { input.copyTo(it) } }
                    out[name] = target
                }
            }
        } catch (e: IOException) {
            throw BundleRejected(DAMAGED)
        }
        return out
    }

    private fun readJson(file: File): JSONObject? = try {
        JSONObject(file.readText(Charsets.UTF_8))
    } catch (e: JSONException) {
        null
    }

    /** The note's `files` list as name -> SHA-256. */
    private fun readNoteFiles(note: JSONObject): Map<String, String> {
        val array = note.optJSONArray("files") ?: throw BundleRejected(DAMAGED)
        val out = HashMap<String, String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: throw BundleRejected(DAMAGED)
            val name = item.optString("name", "")
            val sha = item.optString("sha256", "")
            if (name.isEmpty() || sha.isEmpty() || out.put(name, sha) != null) throw BundleRejected(DAMAGED)
        }
        return out
    }
}
