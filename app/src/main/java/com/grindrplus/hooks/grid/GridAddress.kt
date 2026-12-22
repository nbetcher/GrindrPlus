package com.grindrplus.hooks.grid

import java.net.URLDecoder

/**
 * Grid request addresses and settings, as plain text (no Android or Xposed types, no java.net.URI, whose errors
 * repeat the whole address). Nothing here is ever logged: the settings hold the user's location.
 */
object GridAddress {
    const val PAGE_SETTING = "pageNumber"

    /** The setting that asks for the grid in random order. */
    private const val SHUFFLE_SETTING = "shuffle"

    /** The addresses that return grid pages: the new grid's and, on 26.0.1, the old grid's (same page shape). */
    private val GRID_PATHS = listOf("/v4/cascade", "/v3/cascade")

    /** True when [path] (a request's encoded path) returns grid pages. */
    fun isGridPath(path: String): Boolean = GRID_PATHS.any { path.endsWith(it) }

    /** True when the request asks for a shuffled grid; the old grid's pages don't say so themselves. */
    fun asksForShuffle(setting: (String) -> Any?): Boolean =
        setting(SHUFFLE_SETTING)?.toString()?.trim().equals("true", ignoreCase = true)

    /** The raw query of [address] (between '?' and '#'), or "" when it has none. */
    fun rawQuery(address: String): String {
        val hashAt = address.indexOf('#').let { if (it < 0) address.length else it }
        val queryAt = address.indexOf('?')
        if (queryAt < 0 || queryAt > hashAt) return ""
        return address.substring(queryAt + 1, hashAt)
    }

    /** The decoded settings of [address]; the first value wins when a name repeats. Null when it can't be read. */
    fun settings(address: String): Map<String, String>? = try {
        val out = LinkedHashMap<String, String>()
        for (part in rawQuery(address).split('&')) {
            if (part.isEmpty()) continue
            val at = part.indexOf('=')
            val name = URLDecoder.decode(if (at < 0) part else part.substring(0, at), "UTF-8")
            val value = if (at < 0) "" else URLDecoder.decode(part.substring(at + 1), "UTF-8")
            out.putIfAbsent(name, value)
        }
        out
    } catch (_: Exception) {
        null
    }

    /**
     * Which grid a request belongs to: its path and every setting except the page number, in Grindr's order.
     * Two requests of the same grid differ only in the page number.
     */
    fun identityOfAddress(path: String, address: String): String {
        val kept = rawQuery(address).split('&').filter { part ->
            val at = part.indexOf('=')
            val name = try {
                URLDecoder.decode(if (at < 0) part else part.substring(0, at), "UTF-8")
            } catch (_: Exception) {
                part
            }
            name != PAGE_SETTING
        }
        return path + "?" + kept.joinToString("&")
    }

    /** Which grid a service call belongs to: every setting except the page number, in Grindr's order. */
    fun identityOfSettings(settings: Map<*, *>): String =
        settings.entries.filter { it.key != PAGE_SETTING }.joinToString("&") { "${it.key}=${it.value}" }

    /**
     * [address] with its page number set to [page]. Everything else stays exactly as Grindr wrote it (empty parts
     * included); a missing page number is added at the end.
     */
    fun withPage(address: String, page: Int): String {
        val hashAt = address.indexOf('#')
        val base = if (hashAt < 0) address else address.substring(0, hashAt)
        val fragment = if (hashAt < 0) "" else address.substring(hashAt)
        val queryAt = base.indexOf('?')
        if (queryAt < 0) return "$base?$PAGE_SETTING=$page$fragment"
        val query = base.substring(queryAt + 1)
        if (query.isEmpty()) return "$base$PAGE_SETTING=$page$fragment"
        val parts = query.split('&').toMutableList()
        var found = false
        for (i in parts.indices) {
            val at = parts[i].indexOf('=')
            val raw = if (at < 0) parts[i] else parts[i].substring(0, at)
            val name = try {
                URLDecoder.decode(raw, "UTF-8")
            } catch (_: Exception) {
                raw
            }
            if (name == PAGE_SETTING) {
                parts[i] = "$PAGE_SETTING=$page"
                found = true
            }
        }
        if (!found) parts += "$PAGE_SETTING=$page"
        return base.substring(0, queryAt + 1) + parts.joinToString("&") + fragment
    }
}
