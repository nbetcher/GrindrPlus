package com.grindrplus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Constants
import com.grindrplus.core.Logger
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

object Utils {
    fun getId(name: String, defType: String, context: Context): Int {
        return context.resources.getIdentifier(name, defType, Constants.GRINDR_PACKAGE_NAME)
    }

    fun createButtonDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = 12f
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val clipboard = GrindrPlus.context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        GrindrPlus.showToast(Toast.LENGTH_LONG, "$label copied to clipboard.")
    }

    private const val DEFAULT_DATE_FORMAT = "yyyy-MM-dd"

    /**
     * Formats a UTC time with the "date_format" setting. A pattern Java can't use (bad letters,
     * or fields a plain date-time doesn't have, like a time zone) falls back to yyyy-MM-dd
     * instead of throwing into the hook that asked.
     */
    fun formatEpochSeconds(epochSec: Long): String {
        val pattern = Config.get("date_format", DEFAULT_DATE_FORMAT) as? String ?: DEFAULT_DATE_FORMAT
        return try {
            val dt = LocalDateTime.ofInstant(Instant.ofEpochSecond(epochSec), ZoneOffset.UTC)
            try {
                dt.format(DateTimeFormatter.ofPattern(pattern))
            } catch (e: Exception) {
                Logger.w("Date format \"$pattern\" can't be used, using $DEFAULT_DATE_FORMAT: ${e.message}")
                dt.format(DateTimeFormatter.ofPattern(DEFAULT_DATE_FORMAT))
            }
        } catch (e: Exception) {
            Logger.e("Error formatting date: $epochSec with format: $pattern")
            Logger.writeRaw(e.stackTraceToString())
            "Unknown"
        }
    }
}