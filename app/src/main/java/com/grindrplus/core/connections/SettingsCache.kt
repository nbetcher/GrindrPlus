package com.grindrplus.core.connections

import org.json.JSONObject
import java.io.File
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

internal fun writeFileAtomically(file: File, text: String) {
    file.parentFile?.mkdirs()
    val temp = File(file.parentFile, "${file.name}.tmp")
    temp.writeText(text)
    try {
        Files.move(
            temp.toPath(), file.toPath(),
            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
