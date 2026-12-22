package com.grindrplus.core.connections

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The module's saved copy of the manager's settings, used while the manager can't be reached.
 */
class SettingsCache(private val file: File) {
    private val lock = Any()

    /** The saved settings, or `null` when there is no copy or it can't be read. */
    fun read(): JSONObject? = synchronized(lock) {
        try {
            if (!file.exists()) return null
            JSONObject(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    /** Whether a saved copy exists at all (cheap: no read, safe on the main thread). */
    fun hasCopy(): Boolean = synchronized(lock) {
        try {
            file.isFile && file.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    /** Replaces the saved copy (temp file + rename, so a crash never leaves half a file). */
    fun write(json: JSONObject) = synchronized(lock) {
        writeFileAtomically(file, json.toString())
    }
}

/**
 * Writes [text] to a temp file and renames it over [file], so a killed process never leaves half a
 * file. With [sync] the text is also on the storage before the rename, so a sudden power loss can't
 * leave an empty file; that costs some milliseconds, so it isn't for Grindr's main thread.
 */
internal fun writeFileAtomically(file: File, text: String, sync: Boolean = false) {
    file.parentFile?.mkdirs()
    val temp = File(file.parentFile, "${file.name}.tmp")
    try {
        FileOutputStream(temp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            if (sync) out.fd.sync()
        }
        try {
            Files.move(
                temp.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } catch (e: Exception) {
        temp.delete()
        throw e
    }
}
