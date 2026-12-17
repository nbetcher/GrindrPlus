package com.grindrplus.manager.server

import android.content.Context
import android.content.SharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where the manager downloads Grindr from: the address of the server's `published/` folder,
 * plus the user name and password for it.
 *
 * Kept only in the manager's own private storage. Never put these in `Config`: the patched
 * Grindr can read that file. Never log them.
 */
class ServerSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Must start with `https://`; an empty value clears it. Anything else is refused. */
    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, "").orEmpty()
        set(value) {
            val trimmed = value.trim()
            require(trimmed.isEmpty() || isHttpsAddress(trimmed)) { ADDRESS_RULE }
            prefs.edit().putString(KEY_BASE_URL, trimmed).apply()
        }

    var user: String
        get() = prefs.getString(KEY_USER, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_USER, value.trim()).apply() }

    var password: String
        get() = prefs.getString(KEY_PASSWORD, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_PASSWORD, value).apply() }

    val isConfigured: Boolean
        get() = isHttpsAddress(baseUrl) && user.isNotEmpty() && password.isNotEmpty()

    companion object {
        const val PREFS_NAME = "grindr_server"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_USER = "user"
        private const val KEY_PASSWORD = "password"

        const val ADDRESS_RULE = "The address must start with https://"

        /** True for a well-formed `https://` address (checked the way OkHttp will read it). */
        fun isHttpsAddress(value: String): Boolean =
            value.startsWith("https://", ignoreCase = true) && value.toHttpUrlOrNull()?.isHttps == true
    }
}
