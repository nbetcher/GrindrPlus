package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.remote.Remote
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.CanonicalJson
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipFile

/**
 * Puts bundles on the server. `stage` parks a checked bundle in `staging/` (never listed, never served);
 * `publish` adds an approved name table to it, moves it to `published/` and lists it in `published/index.json`.
 *
 * Every server file is replaced by uploading `<name>.tmp` and renaming it into place, so a run that dies partway
 * leaves either the old file or the new one, never half of one. The zip is moved into place before the index
 * names it, so the index never lists a zip that isn't fully there.
 */
object Publish {
    const val TABLE_NAME = "name-table.json"
    const val INDEX_PATH = "published/index.json"

    fun zipName(versionCode: Long) = "grindr-$versionCode.zip"
    fun stagedPath(versionCode: Long) = "staging/${zipName(versionCode)}"
    fun publishedPath(versionCode: Long) = "published/${zipName(versionCode)}"

    /** Uploads a bundle zip made by `fetch`/`phone`/`file` to `staging/grindr-<versionCode>.zip`. */
    fun stage(remote: Remote, zip: File, versionCode: Long) {
        val unpacked = Files.createTempDirectory("grindr-stage").toFile()
        try {
            unpack(zip, unpacked, versionCode, zip.name)
        } finally {
            unpacked.deleteRecursively()
        }
        replace(remote, zip, stagedPath(versionCode))
    }

    /**
     * Adds the approved [table] to the bundle for [versionCode] and publishes it. Takes the published zip if there
     * is one (a corrected table), else the staged one. Refuses a table for another version, a table missing names
     * the mod needs to start (its `core` names), and a table whose revision is lower than the published one, or
     * equal to it with different content. Publishing the same table twice changes nothing.
     */
    fun publish(remote: Remote, versionCode: Long, table: File, work: File) {
        val tableBytes = table.readBytes()
        val revision = tableRevision(tableBytes, versionCode, table.name)

        val dir = File(work, "publish-$versionCode").apply { deleteRecursively(); mkdirs() }
        val indexJson = if (remote.exists(INDEX_PATH)) {
            val f = File(dir, "index-now.json")
            remote.download(INDEX_PATH, f)
            f.readText(Charsets.UTF_8)
        } else {
            null
        }
        Index.read(indexJson) // stop here, before changing anything, if the index can't be read

        val zipName = zipName(versionCode)
        val source = when {
            remote.exists(publishedPath(versionCode)) -> publishedPath(versionCode)
            remote.exists(stagedPath(versionCode)) -> stagedPath(versionCode)
            else -> throw BundleRejected("Nothing staged for $versionCode; fetch it first")
        }
        val current = File(dir, zipName)
        remote.download(source, current)
        val bundle = unpack(current, File(dir, "unpacked"), versionCode, zipName)

        val publishedRevision = maxOf(bundle.tableRevision, Index.revisionOf(indexJson, versionCode) ?: 0)
        if (revision < publishedRevision) {
            throw BundleRejected("This table's revision is lower than the published one ($publishedRevision); raise \"revision\"")
        }
        val final = if (revision == publishedRevision) {
            val same = source == publishedPath(versionCode) &&
                bundle.tableRevision == revision &&
                bundle.table?.readBytes()?.contentEquals(tableBytes) == true
            if (!same) throw BundleRejected("This table changed but its revision didn't; raise \"revision\"")
            current // already published as is; at most the index needs catching up
        } else {
            val tableFile = File(dir, TABLE_NAME).apply { writeBytes(tableBytes) }
            val out = File(File(dir, "out"), zipName)
            writeBundle(bundle, tableFile, revision, out)
            replace(remote, out, publishedPath(versionCode))
            out
        }

        val entry = IndexEntry(
            versionName = bundle.versionName,
            versionCode = versionCode,
            file = zipName,
            size = final.length(),
            sha256 = ApkFacts.sha256Hex(final),
            tableRevision = revision,
        )
        if (Index.entryOf(indexJson, versionCode) != entry) {
            val newIndex = File(dir, "index.json").apply { writeText(Index.upsert(indexJson, entry), Charsets.UTF_8) }
            replace(remote, newIndex, INDEX_PATH)
        }
        if (remote.exists(stagedPath(versionCode))) remote.delete(stagedPath(versionCode))
    }

    /** Upload to `<path>.tmp`, then rename over [path]. On failure the `.tmp` is removed if possible. */
    private fun replace(remote: Remote, file: File, path: String) {
        val tmp = "$path.tmp"
        try {
            remote.upload(file, tmp)
            remote.rename(tmp, path)
        } catch (e: Exception) {
            runCatching { if (remote.exists(tmp)) remote.delete(tmp) }
            throw e
        }
    }

    fun notReady(versionName: String, versionCode: Long) =
        "This Grindr version ($versionName, $versionCode) isn't ready yet: some names the mod needs to start are missing."

    /**
     * Reads the table's `revision`, after checking it is for [versionCode] and that every `core` name is resolved.
     * The core check matches the mod's own (`HookGate.coreReady`): a name counts only when its entry is marked
     * `resolved` and has a value. Without them the mod stays off on that version, so it must never reach the phone.
     *
     * Also checks the table format: 1 or 2 only (the mod's `NameTable.SUPPORTED_SCHEMAS`), and a table with a
     * hand-set text name must be format 2, so GrindrPlus builds made before format 2 refuse it instead of using it.
     */
    private fun tableRevision(bytes: ByteArray, versionCode: Long, name: String): Int {
        val (facts, revision) = try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val schema = json.getInt("schema")
            if (schema !in SCHEMAS) throw BundleRejected("$name has table format $schema; only formats 1 and 2 are known")
            val tableEntries = json.getJSONObject("entries")
            val textName = tableEntries.keySet().any { key ->
                val entry = tableEntries.optJSONObject(key)
                entry != null && entry.optString("kind") == TEXT && entry.optString("status") == RESOLVED &&
                    entry.optString("value").isNotEmpty()
            }
            if (textName && schema < 2) {
                throw BundleRejected("$name has a hand-set text name, so its \"schema\" must be 2 (older GrindrPlus builds can't use it safely)")
            }
            val grindr = json.getJSONObject("grindr")
            val entries = json.getJSONObject("entries")
            val features = json.getJSONObject("features")
            val coreKeys = if (features.has(CORE)) {
                features.getJSONArray(CORE).let { keys -> (0 until keys.length()).map { keys.getString(it) } }
            } else {
                emptyList()
            }
            val coreReady = coreKeys.all { key ->
                val entry = entries.optJSONObject(key)
                entry != null && entry.optString("status") == RESOLVED && entry.optString("value").isNotEmpty()
            }
            TableFacts(grindr.getLong("versionCode"), grindr.getString("versionName"), coreReady) to json.getInt("revision")
        } catch (e: JSONException) {
            throw BundleRejected("$name is not a name table")
        }
        if (facts.versionCode != versionCode) throw BundleRejected("This table is for Grindr ${facts.versionCode}, not $versionCode")
        if (revision < 1) throw BundleRejected("The table's revision must be 1 or more")
        if (!facts.coreReady) throw BundleRejected(notReady(facts.versionName, facts.versionCode))
        return revision
    }

    private const val CORE = "core"
    private const val RESOLVED = "resolved"
    private const val TEXT = "text"

    /** Table formats this tool publishes; the same as the mod's `NameTable.SUPPORTED_SCHEMAS`. */
    private val SCHEMAS = setOf(1, 2)

    private data class TableFacts(val versionCode: Long, val versionName: String, val coreReady: Boolean)

    /** A bundle zip taken apart: its APKs (by entry name), its table if any, and its note's facts. */
    private class Bundle(
        val versionCode: Long,
        val versionName: String,
        val tableRevision: Int,
        val apks: Map<String, File>,
        val table: File?,
    )

    /**
     * Unpacks [zip] into [into] and checks it against its own note: right version, exactly the files the note lists,
     * every checksum right, a table if and only if the note gives a table revision.
     */
    private fun unpack(zip: File, into: File, versionCode: Long, label: String): Bundle {
        into.deleteRecursively()
        into.mkdirs()
        val damaged = BundleRejected("$label is damaged")
        val files = mutableMapOf<String, File>()
        var noteText: String? = null
        try {
            ZipFile(zip).use { z ->
                for (entry in z.entries()) {
                    val name = entry.name
                    val allowed = name == Repacker.NOTE_NAME || name == TABLE_NAME ||
                        name == "base.apk" || (name.startsWith("split_") && name.endsWith(".apk"))
                    if (!allowed || name.contains('/') || name.contains('\\') || entry.isDirectory) {
                        throw BundleRejected("$label has an unexpected file: $name")
                    }
                    if (name in files || (name == Repacker.NOTE_NAME && noteText != null)) throw damaged
                    if (name == Repacker.NOTE_NAME) {
                        noteText = z.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
                    } else {
                        val f = File(into, name)
                        z.getInputStream(entry).use { input -> f.outputStream().use { input.copyTo(it) } }
                        files[name] = f
                    }
                }
            }
        } catch (e: BundleRejected) {
            throw e
        } catch (e: IOException) {
            throw damaged
        }

        val text = noteText ?: throw BundleRejected("$label is not a bundle zip (it has no ${Repacker.NOTE_NAME})")
        val note = try { JSONObject(text) } catch (e: JSONException) { throw damaged }
        val (code, versionName, revision, listed) = try {
            val list = note.getJSONArray("files")
            val checksums = (0 until list.length()).associate {
                val f = list.getJSONObject(it)
                f.getString("name") to f.getString("sha256")
            }
            if (checksums.size != list.length() || note.getInt("schema") != 1) throw damaged
            NoteFacts(note.getLong("versionCode"), note.getString("versionName"), note.getInt("tableRevision"), checksums)
        } catch (e: JSONException) {
            throw damaged
        }
        if (code != versionCode) throw BundleRejected("This bundle is for Grindr $code, not $versionCode")

        if (listed.keys != files.keys || "base.apk" !in files) throw damaged
        for ((fileName, sha256) in listed) {
            if (!ApkFacts.sha256Hex(files.getValue(fileName)).equals(sha256, ignoreCase = true)) throw damaged
        }
        val table = files[TABLE_NAME]
        if ((revision > 0) != (table != null) || revision < 0) throw damaged

        return Bundle(code, versionName, revision, files.filterKeys { it != TABLE_NAME }, table)
    }

    private data class NoteFacts(val versionCode: Long, val versionName: String, val tableRevision: Int, val files: Map<String, String>)

    /** The bundle again, with [tableFile] as `name-table.json` and the note updated to match. */
    private fun writeBundle(bundle: Bundle, tableFile: File, revision: Int, out: File) {
        val contents = (bundle.apks + (TABLE_NAME to tableFile)).toSortedMap()
        val note = mapOf(
            "files" to contents.map { (name, file) -> mapOf("name" to name, "sha256" to ApkFacts.sha256Hex(file)) },
            "schema" to 1,
            "tableRevision" to revision,
            "versionCode" to bundle.versionCode,
            "versionName" to bundle.versionName,
        )
        val noteBytes = CanonicalJson.write(note).toByteArray(Charsets.UTF_8)
        Repacker.writeZip(
            contents.map { (name, file) -> Repacker.Entry(name) { file.inputStream() } } +
                Repacker.Entry(Repacker.NOTE_NAME) { noteBytes.inputStream() },
            out,
        )
    }
}
