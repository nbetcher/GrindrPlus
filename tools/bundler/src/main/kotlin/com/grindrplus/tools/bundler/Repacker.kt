package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.CanonicalJson
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a checked bundle as the flat zip the manager installs from: `base.apk`, `split_<split>.apk`,
 * `bundle-note.json` and, for a published download, `name-table.json`. Same input gives the same bytes on every machine and in every time zone.
 */
object Repacker {
    const val NOTE_NAME = "bundle-note.json"
    const val TABLE_NAME = "name-table.json"

    /**
     * 1980-01-01 12:00 local. Not midnight: the JDK treats exactly 1980-01-01 00:00:00 as its "before 1980" marker
     * and then also writes a time-zone-based timestamp field, which would make the bytes differ between machines.
     */
    val FIXED_TIME: LocalDateTime = LocalDateTime.of(1980, 1, 1, 12, 0)

    /**
     * Repacks [bundle]. With a [table], it goes in as `name-table.json`, is listed in the note with its checksum, and
     * the note's `tableRevision` is the table's revision; without one, `tableRevision` is 0.
     */
    fun repack(bundle: BundleFile, facts: BundleFacts, out: File, table: Table? = null) {
        val named = bundle.apks.map { apk -> entryName(apk) to apk }
        val apkEntries = named.map { (name, apk) -> Entry(name) { apk.inputStream() } }
        val contents = (apkEntries + listOfNotNull(table?.let { t -> Entry(TABLE_NAME) { t.bytes.inputStream() } }))
            .sortedBy { it.name }
        val names = contents.map { it.name }
        require(names.toSet().size == names.size) { "Two files would get the same name in the bundle" }

        val note = mapOf(
            "files" to contents.map { entry -> mapOf("name" to entry.name, "sha256" to entry.open().use { sha256Hex(it) }) },
            "schema" to 1,
            "tableRevision" to (table?.revision ?: 0),
            "versionCode" to facts.versionCode,
            "versionName" to facts.versionName,
        )
        val noteBytes = CanonicalJson.write(note).toByteArray(Charsets.UTF_8)

        writeZip(contents + Entry(NOTE_NAME) { noteBytes.inputStream() }, out)
    }

    /** A name table to put into a bundle: its exact bytes and its revision. */
    class Table(val bytes: ByteArray, val revision: Int)

    private fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Writes [entries] to [out] in the bundle layout: sorted by name, stored, fixed time, no extra field.
     * Written to `<out>.part` first and moved into place, so [out] is never left half-written.
     */
    fun writeZip(entries: List<Entry>, out: File) {
        val sorted = entries.sortedBy { it.name }
        require(sorted.map { it.name }.toSet().size == sorted.size) { "Two files would get the same name in the bundle" }
        out.absoluteFile.parentFile?.mkdirs()
        val partial = File(out.absoluteFile.parentFile, out.name + ".part")
        try {
            ZipOutputStream(partial.outputStream().buffered()).use { zip ->
                for (entry in sorted) writeStored(zip, entry)
            }
            Files.move(partial.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            partial.delete()
        }
    }

    /** `base.apk` for the main APK, `split_<split name>.apk` for each split. */
    fun entryName(apk: File): String {
        val split = ApkFacts.of(apk).split ?: return "base.apk"
        require(!split.contains('/') && !split.contains('\\')) { "Odd part name in ${apk.name}" }
        return "split_$split.apk"
    }

    /** One file in a bundle zip; [open] is called twice (checksum pass, then write pass). */
    class Entry(val name: String, val open: () -> InputStream)

    /** Stored (not compressed): APKs are already compressed, and stored entries are the same on every JDK. */
    private fun writeStored(zip: ZipOutputStream, entry: Entry) {
        val checksum = CRC32()
        var length = 0L
        val buffer = ByteArray(1 shl 16)
        entry.open().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                checksum.update(buffer, 0, n)
                length += n
            }
        }
        val zipEntry = ZipEntry(entry.name)
        zipEntry.method = ZipEntry.STORED
        zipEntry.size = length
        zipEntry.compressedSize = length
        zipEntry.crc = checksum.value
        zipEntry.timeLocal = FIXED_TIME
        zip.putNextEntry(zipEntry)
        entry.open().use { it.copyTo(zip, buffer.size) }
        zip.closeEntry()
    }
}
