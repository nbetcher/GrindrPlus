package com.grindrplus.manager.server

import com.grindrplus.core.grindr.NameTable
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.Grindr
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * A downloaded bundle that passed every check. [folder] is the folder `verify` made for it
 * inside the work folder; it holds `base.apk`, the `split_*.apk` files, the note and the table.
 */
data class VerifiedBundle(
    val versionName: String,
    val versionCode: Long,
    val tableJson: String,
    val folder: File,
)

/**
 * Checks a bundle zip downloaded from the server before anything is patched: the zip matches
 * the signed index entry (size and SHA-256), every file matches the note, every APK is
 * Grindr's and signed only by Grindr, and the name table is for the same Grindr version. Any failure throws [BundleRejected].
 */
object BundleVerifier {
    const val NOTE = "bundle-note.json"
    const val TABLE = "name-table.json"
    const val BASE = "base.apk"

    private const val DAMAGED = "The download is damaged; try again"
    private const val NO_TABLE = "This download has no name table"
    private const val WRONG_VERSION = "The name table is for a different Grindr version"
    private const val NEEDS_NEWER_APP = "This download's name table needs a newer GrindrPlus; update GrindrPlus first"

    /** The only split names the bundle format allows: `split_<name>.apk`. */
    private val SPLIT_NAME = Regex("^split_[A-Za-z0-9._-]+\\.apk$")

    /** The folder `verify` unpacks an entry into: a child of [workDir] that `verify` owns. */
    fun folderFor(workDir: File, versionCode: Long): File = File(workDir, "verify-$versionCode")

    /**
     * Verifies [zip] against its index [entry] and unpacks it into [folderFor] (`workDir/verify-<versionCode>`).
     * Only that child folder is emptied and written; nothing else in [workDir] is touched.
     * The zip itself must not be inside that child folder. Every failure is a [BundleRejected], except a full
     * phone ([NotEnoughSpace]): that says nothing about the download.
     */
    fun verify(zip: File, entry: IndexEntry, workDir: File, officialSha1: String = Grindr.CERT_SHA1): VerifiedBundle =
        try {
            verifyInto(zip, entry, folderFor(workDir, entry.versionCode), officialSha1)
        } catch (e: BundleRejected) {
            throw e
        } catch (e: NotEnoughSpace) {
            throw e
        } catch (e: Exception) {
            throw if (isStorageFull(e)) NotEnoughSpace() else BundleRejected(DAMAGED)
        }

    private fun verifyInto(zip: File, entry: IndexEntry, folder: File, officialSha1: String): VerifiedBundle {
        // Size first (cheap), then SHA-256: both come from the signed version list.
        if (!zip.isFile || zip.length() != entry.size ||
            !ApkFacts.sha256Hex(zip).equals(entry.sha256, ignoreCase = true)
        ) {
            throw BundleRejected(DAMAGED)
        }

        val files = unpack(zip, folder)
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
        val facts = apks.mapValues { (name, apk) ->
            try {
                ApkFacts.of(apk)
            } catch (e: Exception) {
                throw BundleRejected("A file in the download is damaged: $name")
            }
        }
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
        // Table formats 1 and 2 are known; anything else is refused before it can be installed.
        val schema = table.optInt("schema", -1)
        if (schema !in NameTable.SUPPORTED_SCHEMAS) {
            if (NameTable.isNewerThanSupported(tableJson)) throw BundleRejected(NEEDS_NEWER_APP)
            throw BundleRejected("The name table in this download could not be read")
        }
        val tableCode = table.optJSONObject("grindr")?.optLong("versionCode", -1L) ?: -1L
        val noteCode = note.optLong("versionCode", -1L)
        if (tableCode != base.versionCode || noteCode != base.versionCode || entry.versionCode != base.versionCode) {
            throw BundleRejected(WRONG_VERSION)
        }

        return VerifiedBundle(
            versionName = base.versionName,
            versionCode = base.versionCode,
            tableJson = tableJson,
            folder = folder,
        )
    }

    /** True for the names the bundle format allows: base, splits, note, table. */
    private fun isBundleFile(name: String): Boolean =
        name == BASE || name == NOTE || name == TABLE || SPLIT_NAME.matches(name)

    /**
     * Extracts every entry into [folder], which is emptied first (it is verify's own child folder).
     * Refuses any name outside the bundle format (so no folders, paths or `..`) and repeated names.
     */
    private fun unpack(zip: File, folder: File): Map<String, File> {
        val folderPath = folder.canonicalPath + File.separator
        if (zip.canonicalPath.startsWith(folderPath)) {
            throw BundleRejected("Could not unpack the download on this phone")
        }
        folder.deleteRecursively()
        if (!folder.mkdirs() && !folder.isDirectory) throw BundleRejected("Could not unpack the download on this phone")
        val out = sortedMapOf<String, File>()
        try {
            ZipFile(zip).use { archive ->
                for (item in archive.entries()) {
                    val name = item.name
                    if (item.isDirectory || !isBundleFile(name) || name in out) {
                        throw BundleRejected("The download holds a file it should not: $name")
                    }
                    val target = File(folder, name)
                    archive.getInputStream(item).use { input -> target.outputStream().use { input.copyTo(it) } }
                    out[name] = target
                }
            }
        } catch (e: IOException) {
            throw if (isStorageFull(e)) NotEnoughSpace() else BundleRejected(DAMAGED)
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
