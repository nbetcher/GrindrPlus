package com.grindrplus.manager.settings

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Defaults shared with the module (see `hooks/OnlineIndicator.kt` and `ui/Utils.kt`). */
const val DEFAULT_ONLINE_INDICATOR_MINS = 3
const val DEFAULT_DATE_FORMAT = "yyyy-MM-dd"

private val VERSION_NAME_PATTERN = Regex("^\\d+(\\.\\d+)*$")

/**
 * Error text for a date format, or null when it is fine. The module builds the format with
 * [DateTimeFormatter.ofPattern] and uses it on a date without a time zone, so anything that
 * fails there is refused here too.
 */
fun validateDateFormat(input: String): String? {
    if (input.isBlank()) return "Date format cannot be empty"
    val formatter = try {
        DateTimeFormatter.ofPattern(input)
    } catch (_: IllegalArgumentException) {
        return "Not a valid date format"
    }
    try {
        LocalDateTime.of(2026, 1, 2, 3, 4).format(formatter)
    } catch (_: DateTimeException) {
        return "Time zones can't be shown. Use day, month, year and time."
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

/**
 * Error text for a spoofed version code, or null when it is fine: a whole number above 0.
 * Empty is refused too, because clearing the name is what turns spoofing off.
 */
fun validateSpoofedVersionCode(input: String): String? {
    val code = input.trim().toIntOrNull()
    return if (code != null && code > 0) null else "Use a whole number, like 163471"
}
