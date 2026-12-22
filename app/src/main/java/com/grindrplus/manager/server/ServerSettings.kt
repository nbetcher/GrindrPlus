package com.grindrplus.manager.server

import android.content.Context
import android.content.SharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where the manager downloads Grindr from: the address of the server's `grindr/` folder.
 * The server is public, so there is no user name or password.
 *
 * Kept only in the manager's own private storage. Never put this in `Config`: the patched
 * Grindr can read that file. Never log it.
 */
class ServerSettings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    init {
        forgetOldLogin()
    }

    /**
     * Must start with `https://`; an empty value goes back to [DEFAULT_ADDRESS].
     * Anything else is refused.
     */
    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, null)?.takeIf { it.isNotEmpty() } ?: DEFAULT_ADDRESS
        set(value) {
            val trimmed = value.trim()
            require(trimmed.isEmpty() || isHttpsAddress(trimmed)) { ADDRESS_RULE }
            val editor = prefs.edit()
            if (trimmed.isEmpty() || trimmed == DEFAULT_ADDRESS) editor.remove(KEY_BASE_URL)
            else editor.putString(KEY_BASE_URL, trimmed)
            editor.apply()
        }

    /** Back to [DEFAULT_ADDRESS]. Written to disk at once: the app is restarted right after. */
    fun resetAddress() {
        prefs.edit().remove(KEY_BASE_URL).commit()
    }

    val isConfigured: Boolean
        get() = isHttpsAddress(baseUrl)

    /**
     * The old private server needed a user name and password, and its address pointed at a
     * folder the new server doesn't have. Removes all three once, written to disk at once
     * (`commit`), so no password stays in the manager's files.
     */
    private fun forgetOldLogin() {
        val oldFormat = prefs.getInt(KEY_FORMAT, 1) < FORMAT
        if (!oldFormat && !prefs.contains(KEY_USER) && !prefs.contains(KEY_PASSWORD)) return
        val editor = prefs.edit().remove(KEY_USER).remove(KEY_PASSWORD)
        if (oldFormat) editor.remove(KEY_BASE_URL).putInt(KEY_FORMAT, FORMAT)
        editor.commit()
    }

    companion object {
        const val PREFS_NAME = "grindr_server"
        const val DEFAULT_ADDRESS = "https://grindrplus.v6.rocks/grindr/"

        private const val KEY_BASE_URL = "base_url"
        private const val KEY_FORMAT = "format"
        private const val FORMAT = 2

        // Only used to remove what older versions stored.
        internal const val KEY_USER = "user"
        internal const val KEY_PASSWORD = "password"

        const val ADDRESS_RULE = "The address must start with https://"

        /** True for a well-formed `https://` address (checked the way OkHttp will read it). */
        fun isHttpsAddress(value: String): Boolean =
            value.startsWith("https://", ignoreCase = true) && value.toHttpUrlOrNull()?.isHttps == true
    }
}
