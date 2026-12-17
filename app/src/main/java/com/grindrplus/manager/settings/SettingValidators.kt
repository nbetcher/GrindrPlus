package com.grindrplus.manager.settings

import java.time.format.DateTimeFormatter

/** Defaults shared with the module (see `hooks/OnlineIndicator.kt` and `ui/Utils.kt`). */
const val DEFAULT_ONLINE_INDICATOR_MINS = 3
const val DEFAULT_DATE_FORMAT = "yyyy-MM-dd"

private val VERSION_NAME_PATTERN = Regex("^\\d+(\\.\\d+)*$")

/**
 * Error text for a date format, or null when it is fine. The module builds the format with
 * [DateTimeFormatter.ofPattern], so anything that call rejects is refused here too.
 */
fun validateDateFormat(input: String): String? {
    if (input.isBlank()) return "Date format cannot be empty"
    try {
        DateTimeFormatter.ofPattern(input)
    } catch (_: IllegalArgumentException) {
        return "Not a valid date format"
    }
    return when {
        !input.contains("M") -> "Format must include month (M or MM)"
        !input.contains("d") -> "Format must include day (d or dd)"
        !input.contains("y") -> "Format must include year (yy or yyyy)"
        else -> null
    }
}

/**
 * Error text for a spoofed version name, or null when it is fine. Blank is allowed (turns
 * spoofing off); otherwise only numbers with dots, like 26.9.1. Spaces around it are ignored.
 */
fun validateSpoofedVersionName(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    return if (VERSION_NAME_PATTERN.matches(trimmed)) null else "Use numbers and dots only, like 26.9.1"
}
