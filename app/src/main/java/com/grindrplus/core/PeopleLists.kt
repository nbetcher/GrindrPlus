package com.grindrplus.core

import com.grindrplus.core.Constants.NEWLINE

/** The lines of exported and imported lists of people. */
object PeopleLists {
    private const val SEPARATOR = "|||"

    data class Favorite(val id: String, val note: String, val phone: String)

    /** True for 1 to 19 plain digits. Everything else must never get into a server address. */
    fun isProfileId(id: String): Boolean = id.length in 1..19 && id.all { it in '0'..'9' }

    /** One line: id, note and phone number, with line breaks replaced. */
    fun formatFavorite(id: String, note: String, phone: String): String =
        id + SEPARATOR + oneLine(note) + SEPARATOR + oneLine(phone)

    /**
     * Reads a line made by [formatFavorite], or null when it doesn't start with an id. A note can contain the
     * separator itself, a phone number can't: so the note is everything between the first and the last one.
     */
    fun parseFavorite(line: String): Favorite? {
        val first = line.indexOf(SEPARATOR)
        val id = cleanId(if (first < 0) line else line.substring(0, first)) ?: return null
        if (first < 0) return Favorite(id, "", "")
        val start = first + SEPARATOR.length
        val last = line.lastIndexOf(SEPARATOR)
        return if (last < start) {
            Favorite(id, lineBreaks(line.substring(start)), "")
        } else {
            Favorite(id, lineBreaks(line.substring(start, last)), lineBreaks(line.substring(last + SEPARATOR.length)))
        }
    }

    /** The id on one line of a block list, or null when there is none. */
    fun parseBlock(line: String): String? = cleanId(line)

    /** Also takes a line copied from the list window, which has a bullet, and the invisible mark some editors add. */
    private fun cleanId(text: String): String? =
        text.trim().removePrefix("\uFEFF").removePrefix("•").trim().takeIf { isProfileId(it) }

    private fun oneLine(text: String): String =
        text.replace("\r\n", NEWLINE).replace("\r", NEWLINE).replace("\n", NEWLINE)

    private fun lineBreaks(text: String): String = text.replace(NEWLINE, "\n")
}
