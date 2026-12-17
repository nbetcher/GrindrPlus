package com.grindrplus.hooks.albums

import java.io.File
import java.io.InputStream

/**
 * Photos and videos saved for the album backup, inside Grindr's private files folder:
 * `<root>/<albumId>/<contentId>.<part>`, where part is "full" or "thumb".
 * Oldest-used files are removed first once the folder passes [maxBytes].
 */
class AlbumMediaStore(
    private val root: File,
    private val maxBytes: Long = 250L * 1024 * 1024,
    private val maxFileBytes: Long = 60L * 1024 * 1024
) {
    private val lock = Any()

    fun file(albumId: Long, contentId: Long, part: String): File =
        File(File(root, albumId.toString()), "$contentId.$part")

    fun has(albumId: Long, contentId: Long, part: String): Boolean =
        file(albumId, contentId, part).let { it.isFile && it.length() > 0 }

    /**
     * Saves [input] for this item. Returns false (and keeps nothing) when it's larger than
     * [maxFileBytes] or can't be written.
     */
    fun write(albumId: Long, contentId: Long, part: String, input: InputStream): Boolean {
        val target = file(albumId, contentId, part)
        val temp = File(target.parentFile, "${target.name}.part")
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
                target.delete()
                temp.renameTo(target)
            }
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    /** Marks an album's files as just used, so trimming removes them last. */
    fun touch(albumId: Long) {
        val now = System.currentTimeMillis()
        File(root, albumId.toString()).listFiles()?.forEach { it.setLastModified(now) }
    }

    fun savedAlbumIds(): Set<Long> =
        root.listFiles()
            ?.filter { it.isDirectory && (it.listFiles()?.isNotEmpty() == true) }
            ?.mapNotNull { it.name.toLongOrNull() }
            ?.toSet()
            .orEmpty()

    fun purge(albumId: Long) {
        synchronized(lock) {
            File(root, albumId.toString()).deleteRecursively()
        }
    }

    /** Removes the oldest-used files until the store fits in [maxBytes]. */
    fun trim() {
        synchronized(lock) {
            val files = root.walkTopDown().filter { it.isFile }.toMutableList()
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
}
