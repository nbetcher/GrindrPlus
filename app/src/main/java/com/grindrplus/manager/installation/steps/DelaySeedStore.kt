package com.grindrplus.manager.installation.steps

import android.content.Context
import android.content.SharedPreferences
import com.grindrplus.core.connections.DelaySeed

/**
 * The manager's own delay seed, kept in manager-private storage. One seed per manager is baked
 * into the main Grindr and every clone it patches, so they share one timing rhythm (accepted:
 * clones with different Android IDs sharing a rhythm is fine). It never goes into [Config] (the
 * patched Grindr can read that). Stored as 16 hex digits; never logged.
 */
class DelaySeedStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    /** The stored seed, or null if none has been set yet. */
    var seed: Long?
        get() = prefs.getString(KEY_SEED, null)?.let { DelaySeed.parseSeed(it) }
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove(KEY_SEED) else editor.putString(KEY_SEED, DelaySeed.formatSeed(value))
            editor.apply()
        }

    companion object {
        const val PREFS_NAME = "grindrplus_manager"
        private const val KEY_SEED = "delay_seed"
    }
}
