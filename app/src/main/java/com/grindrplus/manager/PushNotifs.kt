package com.grindrplus.manager

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import com.google.gson.JsonParser
import com.grindrplus.R
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.manager.utils.StatusBarIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class GPlusMessage(
    val id: String,
    val content: String,
    val timestamp: Long
)

const val CHANNEL_PING_URL = "${com.grindrplus.core.Constants.REPO_RAW}/news.json"
const val SPOOF_PING_URL = "${com.grindrplus.core.Constants.REPO_RAW}/version_spoof.json"
val tgMessages = MutableStateFlow<List<GPlusMessage>>(listOf())
private val fetchMutex = Mutex()
private val spoofFetchMutex = Mutex()

private val SPOOFED_VERSION_NAME = Regex("""^\d+(\.\d+)*$""")

/** A remote spoofed version name is used only when it is plain dotted numbers ("26.24.0"). */
internal fun isValidSpoofedVersionName(name: String?): Boolean =
    name != null && SPOOFED_VERSION_NAME.matches(name.trim())

/**
 * Orders news by date, then by message id as a number (text order puts "10" before "9").
 * Ids alone don't do: another news channel starts counting from 1 again.
 */
internal fun sortNews(messages: List<GPlusMessage>): List<GPlusMessage> =
    messages.sortedWith(
        compareBy<GPlusMessage> { it.timestamp }
            .thenBy { it.id.trim().toLongOrNull() ?: Long.MIN_VALUE }
            .thenBy { it.id }
    )

/**
 * True when the last entry of [sorted] is news compared with [storedId], the id of the newest
 * entry at the last check. When that entry was removed since, only a higher number counts as
 * newer, so the entry before it isn't announced again. Nothing is news on the very first check.
 */
internal fun hasNewerNews(sorted: List<GPlusMessage>, storedId: String): Boolean {
    val latest = sorted.lastOrNull()?.id ?: return false
    if (storedId.isBlank() || latest == storedId) return false
    if (sorted.any { it.id == storedId }) return true
    val latestNumber = latest.trim().toLongOrNull() ?: return true
    val storedNumber = storedId.trim().toLongOrNull() ?: return true
    return latestNumber > storedNumber
}

fun isNetworkAvailable(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = cm.activeNetwork ?: return false
    val capabilities = cm.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/**
 * Reads the news list. With [notify] a new entry also gives a notification; without it (the News
 * page is open) the entry just counts as seen. Returns false when the list couldn't be read.
 */
suspend fun fetchNotifs(context: Context, notify: Boolean = true): Boolean {
    // The page waits for a running check; a second background check isn't needed.
    if (notify && fetchMutex.isLocked) return false

    return fetchMutex.withLock {
        withContext(Dispatchers.IO) {
            // avoids spam
            if (!isNetworkAvailable(context)) return@withContext false

            val client = OkHttpClient.Builder()
                .callTimeout(30.seconds.toJavaDuration()).build()

            val request = okhttp3.Request.Builder()
                .url(CHANNEL_PING_URL)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Safari/537.36"
                )
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Unexpected code $response")

                    tgMessages.value =
                        JsonParser.parseString(response.body!!.string()).asJsonArray
                            .map { it.asJsonObject }
                            .map { obj ->
                                GPlusMessage(
                                    obj.get("message_id").asString,
                                    obj.get("text").asString,
                                    obj.get("date").asLong
                                )
                            }
                            .filterNot { it.content.isBlank() }
                            .let { sortNews(it) }
                    
                    val msg = tgMessages.value.lastOrNull() ?: return@use true

                    if (!Config.isConfigLoaded) {
                        Logger.w("fetchNotifs: config not loaded, skipping notification to avoid spam")
                        return@use true
                    }

                    Config.put("last_news_fetch_ms", System.currentTimeMillis())

                    val storedId = Config.get("last_push_id", "").toString()
                    val isNew = hasNewerNews(tgMessages.value, storedId)
                    if (isNew || storedId.isBlank()) Config.put("last_push_id", msg.id)
                    if (isNew && notify) {
                        if (msg.content.contains("#push"))
                            sendNotification(context, msg.content.replace("#push", "").trim())
                        else sendNotification(context)
                    }
                    true
                }
            } catch (e: Exception) {
                Logger.e("fetchNotifs: Failed to fetch notifications: ${e.message}")
                false
            }
        }
    }
}

/** What [fetchRemoteSpoof] did. */
enum class SpoofFetchOutcome {
    /** Fetched, and the stored spoofed name/code changed. */
    UPDATED,
    /** Fetched and already the same, or nothing fetched because automatic updates are off
     *  (and not forced) or another fetch was already running. */
    UNCHANGED,
    /** No network, a network error, or the remote answer was unreadable or invalid. */
    FAILED,
    /** The settings aren't loaded, so nothing could be stored. */
    NOT_LOADED
}

suspend fun fetchRemoteSpoof(context: Context, force: Boolean = false): SpoofFetchOutcome {
    if (spoofFetchMutex.isLocked) return SpoofFetchOutcome.UNCHANGED

    return spoofFetchMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!Config.isConfigLoaded) return@withContext SpoofFetchOutcome.NOT_LOADED
            if (!force && !(Config.get("auto_update_spoof", true) as Boolean)) {
                return@withContext SpoofFetchOutcome.UNCHANGED
            }
            if (!isNetworkAvailable(context)) return@withContext SpoofFetchOutcome.FAILED

            val client = OkHttpClient.Builder()
                .callTimeout(30.seconds.toJavaDuration()).build()

            val request = okhttp3.Request.Builder()
                .url(SPOOF_PING_URL)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Safari/537.36"
                )
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Unexpected code $response")

                    val obj = JsonParser.parseString(response.body!!.string()).asJsonObject
                    val name = obj.get("spoofed_version_name")?.asString?.trim()
                    val code = obj.get("spoofed_version_code")?.asString?.trim()

                    Config.put("last_spoof_fetch_ms", System.currentTimeMillis())

                    // A name that isn't plain dotted numbers breaks Grindr's version checks.
                    if (name != null && isValidSpoofedVersionName(name) &&
                        !code.isNullOrEmpty() && code.toIntOrNull() != null) {
                        val oldName = Config.get("spoofed_version_name", "").toString()
                        val oldCode = Config.get("spoofed_version_code", "").toString()
                        if (oldName == name && oldCode == code) {
                            SpoofFetchOutcome.UNCHANGED
                        } else {
                            Config.put("spoofed_version_name", name)
                            Config.put("spoofed_version_code", code)
                            Logger.i("Applied remote spoofed version: $name ($code)")
                            SpoofFetchOutcome.UPDATED
                        }
                    } else {
                        Logger.w("fetchRemoteSpoof: remote payload missing/invalid name or code")
                        SpoofFetchOutcome.FAILED
                    }
                }
            } catch (e: Exception) {
                Logger.e("fetchRemoteSpoof: Failed to fetch spoofed version: ${e.message}")
                SpoofFetchOutcome.FAILED
            }
        }
    }
}

fun sendNotification(
    context: Context,
    msg: String = "New message from GrindrPlus! Open News tab to read."
) {
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val channel = android.app.NotificationChannel(
        "update_gplus",
        "GPlus Updates",
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = "Notifications for GPlus communications"
    }

    nm.createNotificationChannel(channel)

    NotificationCompat.Builder(context, "update_gplus").apply {
        setSmallIcon(StatusBarIcon.of(context))
        setContentTitle("GrindrPlus News")
        setContentText(msg)
        // The launch intent follows whichever launcher entry is enabled (the camouflage alias
        // disables MainActivity's own one).
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        setContentIntent(
            PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        setAutoCancel(true)
        setPriority(NotificationCompat.PRIORITY_MAX)
    }.also { nm.notify(1, it.build()) }
}
