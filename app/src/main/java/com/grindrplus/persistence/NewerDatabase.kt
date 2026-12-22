package com.grindrplus.persistence

import java.io.File

/**
 * Renames a database made by a newer build ([version] of it) together with its side files, so this
 * build can start with an empty one and nothing is deleted. Returns the new file, or null when the
 * rename failed. An earlier set-aside database is never overwritten.
 */
internal fun setAsideDatabase(database: File, version: Int): File? {
    val base = database.name.removeSuffix(".db")
    val target = generateSequence(1) { it + 1 }
        .map { File(database.parentFile, if (it == 1) "$base-v$version.db" else "$base-v$version-$it.db") }
        .first { candidate -> DATABASE_PARTS.none { File(candidate.path + it).exists() } }

    if (!database.renameTo(target)) return null
    // The side files hold changes not yet in the main file; they must keep its name.
    DATABASE_PARTS.drop(1).forEach { part ->
        val side = File(database.path + part)
        if (side.exists()) side.renameTo(File(target.path + part))
    }
    return target
}

private val DATABASE_PARTS = listOf("", "-wal", "-shm")
