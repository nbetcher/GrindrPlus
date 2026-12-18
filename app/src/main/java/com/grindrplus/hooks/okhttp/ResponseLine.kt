package com.grindrplus.hooks.okhttp

/**
 * Reads the status code and address from okhttp's own printed response line,
 * `Response{protocol=..., code=..., message=..., url=...}`. Used where okhttp's accessor methods were renamed
 * or removed, so the line is the one stable place that holds both.
 *
 * Plain string cuts only, so it never throws: okhttp leaves characters like `{ } | ^` unencoded in an address,
 * which a strict address parser would refuse.
 */
object ResponseLine {
    data class Parsed(val code: Int, val address: String, val path: String, val host: String)

    private const val START = "Response{protocol="
    private const val CODE = ", code="
    private const val MESSAGE = ", message="
    private const val URL = ", url="

    /** The code, address, raw path and host of [text], or null when it isn't okhttp's response line. */
    fun parse(text: String?): Parsed? = try {
        parseOrNull(text)
    } catch (t: Throwable) {
        null
    }

    private fun parseOrNull(text: String?): Parsed? {
        if (text == null || !text.startsWith(START) || !text.endsWith("}")) return null
        val codeAt = text.indexOf(CODE)
        if (codeAt < 0) return null
        val messageAt = text.indexOf(MESSAGE, codeAt + CODE.length)
        if (messageAt < 0) return null
        val code = text.substring(codeAt + CODE.length, messageAt).toIntOrNull() ?: return null
        // The address is printed last; the message may hold anything, so cut at the LAST url label.
        val urlAt = text.lastIndexOf(URL)
        if (urlAt < messageAt) return null
        val address = text.substring(urlAt + URL.length, text.length - 1)

        val schemeEnd = address.indexOf("://")
        if (schemeEnd <= 0) return null
        val rest = address.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd).substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            authority.substring(1, close)
        } else {
            authority.substringBefore(':')
        }
        if (host.isEmpty()) return null

        val path = if (authorityEnd < rest.length && rest[authorityEnd] == '/') {
            val tail = rest.substring(authorityEnd)
            val pathEnd = tail.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) tail.length else it }
            tail.substring(0, pathEnd)
        } else {
            "/"
        }
        return Parsed(code, address, path, host)
    }
}
