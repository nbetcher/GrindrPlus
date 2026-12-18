package com.grindrplus.core.db

import com.grindrplus.core.DatabaseHelper.Place
import com.grindrplus.core.grindr.K

/**
 * Which of Grindr's database files and tables a call is for. Pure Kotlin: the name lookup is passed in (in the mod
 * it is the name table), so it is unit-testable.
 *
 * On requery versions (26.0.1) Grindr keeps everything in one user file, so every [Place] is that file and nothing
 * here changes what the mod does there. On bundled-SQLite versions the files and the notes table are hand-set names
 * in the name table, and only those pinned files are ever opened: never a name taken from the phone's database list.
 */
object DatabasePlaces {
    /** The notes table on requery versions (unchanged from before). */
    const val REQUERY_NOTES_TABLE = "profile_note"

    /** The name-table key holding the file for [place] on bundled-SQLite versions. */
    fun fileKey(place: Place): String = when (place) {
        Place.USER -> K.DB_USER_FILE
        Place.CHATS -> K.DB_CHATS_FILE
        Place.NOTES -> K.DB_NOTES_FILE
    }

    /** The table that must exist in [place]'s file before the mod trusts it. */
    fun checkTable(place: Place, notesTable: String): String = when (place) {
        Place.USER -> "blocks"
        Place.CHATS -> "chat_conversations"
        Place.NOTES -> notesTable
    }

    /**
     * The file name to open for [place]: requery ignores [place] and uses [requeryFile]; bundled uses the pinned name
     * from [name] (null when not set); any other choice opens nothing.
     */
    fun fileName(choice: DatabaseEngine.Choice, place: Place, requeryFile: String?, name: (String) -> String?): String? =
        when (choice) {
            DatabaseEngine.Choice.REQUERY -> requeryFile
            DatabaseEngine.Choice.BUNDLED -> name(fileKey(place))?.takeIf { isPlainFileName(it) }
            DatabaseEngine.Choice.OFF_UNKNOWN_BUNDLED, DatabaseEngine.Choice.OFF_UNKNOWN -> null
        }

    /** The notes table: today's name on requery versions, the pinned name on bundled ones, null when unknown. */
    fun notesTable(choice: DatabaseEngine.Choice, name: (String) -> String?): String? = when (choice) {
        DatabaseEngine.Choice.REQUERY -> REQUERY_NOTES_TABLE
        DatabaseEngine.Choice.BUNDLED -> name(K.DB_NOTES_TABLE)?.takeIf { it.isNotBlank() }
        DatabaseEngine.Choice.OFF_UNKNOWN_BUNDLED, DatabaseEngine.Choice.OFF_UNKNOWN -> null
    }

    /**
     * The files the Database command may open to list tables: on requery the one user file; on bundled the pinned
     * files only (user, chats, notes order, each once, unset ones left out); otherwise none.
     */
    fun filesToList(choice: DatabaseEngine.Choice, requeryFile: String?, name: (String) -> String?): List<String> =
        when (choice) {
            DatabaseEngine.Choice.REQUERY -> listOfNotNull(requeryFile)
            DatabaseEngine.Choice.BUNDLED -> Place.entries.mapNotNull { fileName(choice, it, null, name) }.distinct()
            DatabaseEngine.Choice.OFF_UNKNOWN_BUNDLED, DatabaseEngine.Choice.OFF_UNKNOWN -> emptyList()
        }

    /** A pinned name must be a bare file name in Grindr's databases folder, never a path. */
    fun isPlainFileName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name
}
