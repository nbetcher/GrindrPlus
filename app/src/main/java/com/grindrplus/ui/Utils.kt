package com.grindrplus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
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

    /** Android refuses to take over about 1 MB from an app, and answers with an exception. */
    private const val MAX_COPIED = 200_000

    fun copyToClipboard(label: String, text: String) {
        val message = try {
            val clipboard = GrindrPlus.context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text.take(MAX_COPIED)))
            if (text.length > MAX_COPIED) {
                "Only the first part was copied: the text is too long"
            } else {
                "$label copied to clipboard."
            }
        } catch (t: Throwable) {
            Logger.e("Copying failed: ${t.message}")
            "Couldn't copy"
        }
        GrindrPlus.showToast(Toast.LENGTH_LONG, message)
    }

    /** The text of a result window. A window's own view doesn't scroll by itself. */
    fun scrollingText(context: Context, text: String): View {
        val textView = AppCompatTextView(context)
        textView.text = text
        textView.textSize = 14f
        textView.setTextColor(Color.WHITE)
        textView.setTextIsSelectable(true)
        return ScrollView(context).apply {
            setPadding(60, 40, 60, 40)
            addView(textView)
        }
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