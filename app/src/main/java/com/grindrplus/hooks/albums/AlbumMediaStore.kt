package com.grindrplus.hooks.albums

import java.io.File
import java.io.InputStream

/**
 * Photos and videos saved for the album backup, inside Grindr's private files folder:
 * `<root>/<albumId>/<contentId>.<part>`, where part is "full" or "thumb".
 * Oldest-used files are removed first once the folder passes [maxBytes].
 *
 * An item larger than [maxFileBytes] leaves a small empty marker
 * (`<contentId>.<part>.toolarge`) so it isn't downloaded again; markers never count as saved.
 */
class AlbumMediaStore(
    private val root: File,
    private val maxBytes: Long = 250L * 1024 * 1024,
    val maxFileBytes: Long = 60L * 1024 * 1024
) {
    private val lock = Any()

    fun file(albumId: Long, contentId: Long, part: String): File =
        File(File(root, albumId.toString()), "$contentId.$part")

    private fun tooLargeMarker(albumId: Long, contentId: Long, part: String): File =
        File(File(root, albumId.toString()), "$contentId.$part$TOO_LARGE")

    fun has(albumId: Long, contentId: Long, part: String): Boolean =
        file(albumId, contentId, part).let { it.isFile && it.length() > 0 }

    /** True when this item was found to be over [maxFileBytes] before. */
    fun isTooLarge(albumId: Long, contentId: Long, part: String): Boolean =
        tooLargeMarker(albumId, contentId, part).isFile

    /** Remembers that this item is over [maxFileBytes], so it isn't fetched again. */
    fun markTooLarge(albumId: Long, contentId: Long, part: String, stillWanted: () -> Boolean = { true }) {
        synchronized(lock) {
            if (!stillWanted()) return
            val marker = tooLargeMarker(albumId, contentId, part)
            try {
                marker.parentFile?.mkdirs()
                marker.createNewFile()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Saves [input] for this item. Returns false (and keeps nothing) when it's larger than
     * [maxFileBytes] (an oversize item is also marked, see [isTooLarge]), can't be written,
     * or [stillWanted] says no right before the file would be kept.
     */
    fun write(
        albumId: Long,
        contentId: Long,
        part: String,
        input: InputStream,
        stillWanted: () -> Boolean = { true }
    ): Boolean {
        if (!stillWanted()) return false
        val target = file(albumId, contentId, part)
        val temp = File(target.parentFile, "${target.name}$PARTIAL")
        var tooLarge = false
        return try {
            target.parentFile?.mkdirs()
            var total = 0L
            temp.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxFileBytes) {
                        tooLarge = true
                        throw IllegalStateException("too large")
                    }
                    out.write(buffer, 0, read)
                }
            }
            if (total == 0L) {
                temp.delete()
                return false
            }
            synchronized(lock) {
                // Checked under the lock [purge] takes, so a purge can't be undone by a
                // download that was already running.
                if (!stillWanted()) {
                    temp.delete()
                    return false
                }
                target.delete()
                temp.renameTo(target)
            }
        } catch (_: Exception) {
            temp.delete()
            if (tooLarge) markTooLarge(albumId, contentId, part, stillWanted)
            false
        }
    }

    /** Marks an album's files as just used, so trimming removes them last. */
    fun touch(albumId: Long) {
        val now = System.currentTimeMillis()
        File(root, albumId.toString()).listFiles()?.forEach { it.setLastModified(now) }
    }

    /** Albums with at least one saved photo or video (markers and partial files don't count). */
    fun savedAlbumIds(): Set<Long> =
        root.listFiles()
            ?.filter { dir -> dir.isDirectory && dir.listFiles()?.any { isSavedMedia(it) } == true }
            ?.mapNotNull { it.name.toLongOrNull() }
            ?.toSet()
            .orEmpty()

    /** Albums with at least one saved [part] ("full" or "thumb"). */
    fun albumIdsWith(part: String): Set<Long> =
        root.listFiles()
            ?.filter { dir -> dir.isDirectory && dir.listFiles()?.any { it.name.endsWith(".$part") && isSavedMedia(it) } == true }
            ?.mapNotNull { it.name.toLongOrNull() }
            ?.toSet()
            .orEmpty()

    /** True when there is a folder for this album. Cheap: no files are listed. */
    fun hasFolder(albumId: Long): Boolean = File(root, albumId.toString()).isDirectory

    fun purge(albumId: Long) {
        synchronized(lock) {
            File(root, albumId.toString()).deleteRecursively()
        }
    }

    /**
     * Deletes this album's saved files (and markers) for items not in [contentIds]: the
     * owner removed them from the album.
     */
    fun retainOnly(albumId: Long, contentIds: Set<Long>) {
        synchronized(lock) {
            File(root, albumId.toString()).listFiles()?.forEach { f ->
                val id = f.name.substringBefore('.').toLongOrNull()
                if (id == null || id !in contentIds) f.delete()
            }
        }
    }

    /** Removes the oldest-used files until the store fits in [maxBytes]. */
    fun trim() {
        synchronized(lock) {
            val files = root.walkTopDown().filter { isSavedMedia(it) }.toMutableList()
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= maxBytes) break
                total -= f.length()
                f.delete()
            }
            root.listFiles()?.filter { it.isDirectory && it.listFiles().isNullOrEmpty() }
                ?.forEach { it.delete() }
        }
    }

    private fun isSavedMedia(f: File): Boolean =
        f.isFile && f.length() > 0 && !f.name.endsWith(TOO_LARGE) && !f.name.endsWith(PARTIAL)

    private companion object {
        const val TOO_LARGE = ".toolarge"
        const val PARTIAL = ".part"
    }
}
