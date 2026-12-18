package com.grindrplus.core.db

/**
 * Decides how the mod may open Grindr's database. Opening it with a second SQLite copy (such as the phone's own)
 * next to Grindr's can damage the file, so the only choices are Grindr's own SQLite or no database access at all.
 */
object DatabaseEngine {
    enum class Choice {
        /** Grindr uses requery's SQLite (older versions): open the file through it, as before. */
        REQUERY,

        /** Grindr uses its own bundled SQLite build and every name needed to reach it is known. */
        BUNDLED,

        /** Grindr uses its own bundled SQLite build, but the mod doesn't know the names to reach it: off. */
        OFF_UNKNOWN_BUNDLED,

        /** Neither SQLite was found: off. Never falls back to the phone's own SQLite. */
        OFF_UNKNOWN,
    }

    /** Refusal for [Choice.OFF_UNKNOWN_BUNDLED]. */
    const val UNKNOWN_BUNDLED_MESSAGE = "The mod doesn't know this Grindr version's database yet; database access is off"

    /** Refusal for [Choice.OFF_UNKNOWN]. */
    const val UNKNOWN_ENGINE_MESSAGE = "Couldn't tell which SQLite Grindr uses; database access is off"

    /** Requery first (unchanged from before); the bundled build only when all its names are known; otherwise off. */
    fun choose(requeryPresent: Boolean, bundledNamesKnown: Boolean, bundledPresent: Boolean): Choice = when {
        requeryPresent -> Choice.REQUERY
        bundledPresent && bundledNamesKnown -> Choice.BUNDLED
        bundledPresent -> Choice.OFF_UNKNOWN_BUNDLED
        else -> Choice.OFF_UNKNOWN
    }

    /** The plain message for a choice that turns database access off; null for a choice that opens the file. */
    fun refusal(choice: Choice): String? = when (choice) {
        Choice.REQUERY, Choice.BUNDLED -> null
        Choice.OFF_UNKNOWN_BUNDLED -> UNKNOWN_BUNDLED_MESSAGE
        Choice.OFF_UNKNOWN -> UNKNOWN_ENGINE_MESSAGE
    }
}
