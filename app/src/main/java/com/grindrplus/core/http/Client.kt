package com.grindrplus.core.http

import android.content.ContentValues
import com.grindrplus.BuildConfig
import com.grindrplus.GrindrPlus
import com.grindrplus.core.DatabaseHelper
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.PeopleLists.isProfileId
import com.grindrplus.core.connections.CallOutcome
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.connections.ServerCallLine
import com.grindrplus.hooks.antiblock.OwnActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

import com.grindrplus.hooks.unsafeTrustManager
import com.grindrplus.hooks.unsafeSslContext

/** Result of looking up another user's profile. */
sealed class ProfileLookup {
    data class Visible(val displayName: String) : ProfileLookup()

    /** HTTP 200 with an empty `profiles` array, 404, or 403 in Grindr's own error form. */
    object NotVisible : ProfileLookup()

    /** Anything else, including a dropped call. */
    object Unknown : ProfileLookup()
}

/**
 * What the server's answer to a profile lookup means. A 403 counts only when it carries a JSON object, as Grindr's own
 * errors do: a web page from something in front of the server says nothing about this person.
 */
internal fun profileLookup(code: Int, body: String?): ProfileLookup = when (code) {
    404 -> ProfileLookup.NotVisible
    403 -> if (jsonObjectOrNull(body) != null) ProfileLookup.NotVisible else ProfileLookup.Unknown
    200 -> {
        val profiles = jsonObjectOrNull(body)?.optJSONArray("profiles")
        when {
            profiles == null -> ProfileLookup.Unknown
            profiles.length() == 0 -> ProfileLookup.NotVisible
            else -> profiles.optJSONObject(0)?.let { profile ->
                ProfileLookup.Visible(profile.optString("displayName", "").takeIf { it != "null" }.orEmpty())
            } ?: ProfileLookup.Unknown
        }
    }
    else -> ProfileLookup.Unknown
}

/** The ids in the server's block list, or null when the answer isn't one. An empty set means nobody is blocked. */
internal fun blockedIds(body: String?): Set<Long>? {
    val blocking = jsonObjectOrNull(body)?.optJSONArray("blocking") ?: return null
    val ids = LinkedHashSet<Long>()
    for (i in 0 until blocking.length()) {
        // An entry that can't be read makes the whole list unusable: someone would be missing from it.
        ids += blocking.optJSONObject(i)?.optLong("profileId")?.takeIf { it > 0 } ?: return null
    }
    return ids
}

/**
 * True when something decided while [before] was logged in must not be done any more, because [now] is somebody else.
 * An empty id means logged out or not known, which says nothing.
 */
internal fun isOtherAccount(before: String, now: String): Boolean =
    before.isNotEmpty() && now.isNotEmpty() && before != now

private fun jsonObjectOrNull(body: String?): JSONObject? = try {
    JSONObject(body.orEmpty())
} catch (_: JSONException) {
    null
}

/** The user's favorites as (id, note, phone number). [notesRead] is false when the notes couldn't be read. */
class FavoriteList(val people: List<Triple<String, String, String>>, val notesRead: Boolean)

/**
 * The mod's own calls to Grindr's servers. Every call goes through [line], so these
 * functions suspend until the line runs them. Nothing here shows toasts: callers do.
 */
class Client(interceptor: Interceptor, private val line: ServerCallLine) {
    // although we have SSLUnpinning which hooks the OkHttpClient.Builder(),
    // the hook is set up later than this constructor is called,
    // so we need to set the "unpinning" manually
    private val httpClient: OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .apply {
                if (BuildConfig.DEBUG)
                    this.sslSocketFactory(unsafeSslContext.socketFactory, unsafeTrustManager)
            }
            .build()

    companion object {
        /** The longest note Grindr accepts. */
        const val MAX_NOTE_LENGTH = 250
    }

    private class Reply(val code: Int, val isSuccessful: Boolean, val body: String?)

    private val jsonHeaders = mapOf("Content-Type" to "application/json; charset=UTF-8")

    /** Raw OkHttp call. Only use it inside a [ServerCallLine] request. */
    fun sendRequest(
        url: String,
        method: String = "GET",
        headers: Map<String, String>? = null,
        body: RequestBody? = null
    ): Response {
        val requestBuilder = Request.Builder().url(url)
        headers?.forEach { (key, value) ->
            requestBuilder.addHeader(key, value)
        }

        when (method.uppercase()) {
            "POST" -> requestBuilder.post(body ?: RequestBody.createEmpty())
            "PUT" -> requestBuilder.put(body ?: throw IllegalArgumentException("PUT requires a body"))
            "DELETE" -> {
                if (body != null) requestBuilder.delete(body) else requestBuilder.delete()
            }
            "PATCH" -> requestBuilder.patch(body ?: throw IllegalArgumentException("PATCH requires a body"))
            "GET" -> requestBuilder.get()
            else -> throw IllegalArgumentException("Unsupported HTTP method: $method")
        }

        return httpClient.newCall(requestBuilder.build()).execute()
    }

    private suspend fun exchange(
        url: String,
        method: String = "GET",
        headers: Map<String, String>? = null,
        body: RequestBody? = null
    ): Reply = withContext(Dispatchers.IO) {
        sendRequest(url, method, headers, body).use { response ->
            Reply(response.code, response.isSuccessful, response.body?.string())
        }
    }

    /**
     * Runs one request on the line and reports whether it succeeded. A dropped call or a
     * thrown request counts as failure. [beforeSend] runs right before the request goes out.
     * A call can wait for minutes, and a new login lets it go: it is never sent for another account than the one it
     * was made for.
     */
    private suspend fun simpleCall(
        what: String,
        url: String,
        method: String,
        body: RequestBody? = null,
        headers: Map<String, String>? = null,
        beforeSend: () -> Unit = {}
    ): Boolean {
        val account = GrindrPlus.myProfileId
        val reply = line.call(CallPriority.USER) {
            if (isOtherAccount(account, GrindrPlus.myProfileId)) throw IOException("another account is logged in now")
            beforeSend()
            val reply = exchange(url, method, headers, body)
            CallOutcome(reply.code, reply)
        }

        return when {
            reply == null -> {
                Logger.w("Failed to $what: no answer (network error, or the call was dropped)", LogSource.HTTP)
                false
            }
            !reply.isSuccessful -> {
                Logger.w("Failed to $what: HTTP ${reply.code}", LogSource.HTTP)
                Logger.d("Answer: ${reply.body?.take(200).orEmpty()}", LogSource.HTTP)
                false
            }
            else -> true
        }
    }

    /** An id goes into the address, where anything but digits could turn it into another call. */
    private fun refuses(profileId: String): Boolean {
        if (isProfileId(profileId)) return false
        Logger.w("Not a profile ID, nothing was sent", LogSource.HTTP)
        return true
    }

    suspend fun blockUser(profileId: String, reflectInDb: Boolean = true): Boolean {
        if (refuses(profileId)) return false
        val ok = simpleCall(
            "block a user",
            "https://grindr.mobi/v3/me/blocks/$profileId",
            "POST",
            beforeSend = { OwnActions.noteBlockChange(profileId) }
        )
        if (ok && reflectInDb) {
            withContext(Dispatchers.IO) {
                try {
                    val order = (DatabaseHelper.query(
                        "SELECT MAX(order_) AS order_ FROM blocks"
                    ).firstOrNull()?.get("order_") as? Number)?.toLong() ?: 0L
                    DatabaseHelper.insert(
                        "blocks",
                        ContentValues().apply {
                            put("profileId", profileId)
                            put("order_", order + 1)
                        }
                    )
                } catch (e: Exception) {
                    Logger.apply {
                        e("Error adding user to blocks list: ${e.message}")
                        writeRaw(e.stackTraceToString())
                    }
                }
            }
        }
        return ok
    }

    suspend fun unblockUser(profileId: String, reflectInDb: Boolean = true): Boolean {
        if (refuses(profileId)) return false
        val ok = simpleCall(
            "unblock a user",
            "https://grindr.mobi/v3/me/blocks/$profileId",
            "DELETE",
            beforeSend = { OwnActions.noteBlockChange(profileId) }
        )
        if (ok && reflectInDb) {
            withContext(Dispatchers.IO) {
                try {
                    DatabaseHelper.delete(
                        "blocks",
                        "profileId = ?",
                        arrayOf(profileId)
                    )
                } catch (e: Exception) {
                    Logger.apply {
                        e("Error removing user from blocks list: ${e.message}")
                        writeRaw(e.stackTraceToString())
                    }
                }
            }
        }
        return ok
    }

    suspend fun favorite(profileId: String, reflectInDb: Boolean = true): Boolean {
        if (refuses(profileId)) return false
        val ok = simpleCall(
            "favorite a user",
            "https://grindr.mobi/v3/me/favorites/$profileId",
            "POST"
        )
        if (ok && reflectInDb) {
            withContext(Dispatchers.IO) {
                try {
                    DatabaseHelper.insert(
                        "favorite_profile",
                        ContentValues().apply {
                            put("id", profileId)
                        }
                    )
                } catch (e: Exception) {
                    Logger.apply {
                        e("Error adding user to favorites list: ${e.message}")
                        writeRaw(e.stackTraceToString())
                    }
                }
            }
        }
        return ok
    }

    suspend fun unfavorite(profileId: String, reflectInDb: Boolean = true): Boolean {
        if (refuses(profileId)) return false
        val ok = simpleCall(
            "unfavorite a user",
            "https://grindr.mobi/v3/me/favorites/$profileId",
            "DELETE"
        )
        if (ok && reflectInDb) {
            withContext(Dispatchers.IO) {
                try {
                    DatabaseHelper.delete(
                        "favorite_profile",
                        "id = ?",
                        arrayOf(profileId)
                    )
                } catch (e: Exception) {
                    Logger.apply {
                        e("Error removing user from favorites list: ${e.message}")
                        writeRaw(e.stackTraceToString())
                    }
                }
            }
        }
        return ok
    }

    suspend fun updateLocation(geohash: String): Boolean {
        val body = JSONObject().put("geohash", geohash).toString()
        return simpleCall(
            "update location",
            "https://grindr.mobi/v4/location",
            "PUT",
            body = body.toRequestBody(),
            headers = jsonHeaders
        )
    }

    suspend fun reportUser(profileId: String, reason: String): Boolean {
        if (refuses(profileId)) return false
        val body = JSONObject()
            .put("reason", reason)
            .put("comment", "")
            .put("locations", JSONArray().put("CHAT_MESSAGE"))
            .toString()
        return simpleCall(
            "report a user",
            "https://grindr.mobi/v3.1/flags/$profileId",
            "POST",
            body = body.toRequestBody(),
            headers = jsonHeaders
        )
    }

    /** Fails (returns false) without sending when [notes] is over [MAX_NOTE_LENGTH] characters. */
    suspend fun addProfileNote(profileId: String, notes: String, phoneNumber: String): Boolean {
        if (refuses(profileId)) return false
        if (notes.length > MAX_NOTE_LENGTH) {
            Logger.w("A note is too long (${notes.length} > $MAX_NOTE_LENGTH)", LogSource.HTTP)
            return false
        }

        val body = JSONObject()
            .put("notes", notes)
            .put("phoneNumber", phoneNumber)
            .toString()

        val ok = simpleCall(
            "add a note",
            "https://grindr.mobi/v1/favorites/notes/$profileId",
            "PUT",
            body = body.toRequestBody(),
            headers = mapOf("Content-Type" to "application/json; charset=utf-8")
        )
        if (ok) {
            withContext(Dispatchers.IO) {
                try {
                    val notesTable = DatabaseHelper.notesTable()
                    val existingNote = DatabaseHelper.query(
                        "SELECT * FROM $notesTable WHERE profile_id = ?",
                        arrayOf(profileId),
                        DatabaseHelper.Place.NOTES
                    ).firstOrNull()
                    if (existingNote != null) {
                        DatabaseHelper.update(
                            notesTable,
                            ContentValues().apply {
                                put("note", notes)
                                put("phone_number", phoneNumber)
                            },
                            "profile_id = ?",
                            arrayOf(profileId),
                            DatabaseHelper.Place.NOTES
                        )
                    } else {
                        DatabaseHelper.insert(
                            notesTable,
                            ContentValues().apply {
                                put("profile_id", profileId)
                                put("note", notes)
                                put("phone_number", phoneNumber)
                            },
                            DatabaseHelper.Place.NOTES
                        )
                    }
                } catch (e: Exception) {
                    Logger.e("Failed to update profile note: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        }
        return ok
    }

    /**
     * Throws [IOException] when the call fails or the line drops it. Background calls share
     * the dedupe key `"cascade"`. [nearbyGeoHash] is asked when the call really goes out: it may wait
     * in line for minutes, and a teleport started meanwhile must count.
     */
    suspend fun fetchCascade(
        nearbyGeoHash: () -> String,
        onlineOnly: Boolean = false,
        photoOnly: Boolean = false,
        faceOnly: Boolean = false,
        notRecentlyChatted: Boolean = false,
        fresh: Boolean = false,
        pageNumber: Int = 1,
        favorites: Boolean = false,
        showSponsoredProfiles: Boolean = false,
        shuffle: Boolean = false,
        hot: Boolean = false,
        priority: CallPriority = CallPriority.BACKGROUND
    ): JSONObject {
        fun url() = buildString {
            append("https://grindr.mobi/v4/cascade?nearbyGeoHash=${nearbyGeoHash()}")
            append("&onlineOnly=$onlineOnly")
            append("&photoOnly=$photoOnly")
            append("&faceOnly=$faceOnly")
            append("&notRecentlyChatted=$notRecentlyChatted")
            append("&fresh=$fresh")
            append("&pageNumber=$pageNumber")
            append("&favorites=$favorites")
            append("&showSponsoredProfiles=$showSponsoredProfiles")
            append("&shuffle=$shuffle")
            append("&hot=$hot")
        }

        val dedupeKey = if (priority == CallPriority.BACKGROUND) "cascade" else null
        val reply = line.call(priority, dedupeKey) {
            val reply = exchange(url(), "GET")
            CallOutcome(reply.code, reply)
        } ?: throw IOException("Cascade call got no answer (network error, or the server line dropped it)")

        if (!reply.isSuccessful) {
            Logger.d("Cascade answer: ${reply.body?.take(200).orEmpty()}", LogSource.HTTP)
            throw IOException("HTTP ${reply.code}")
        }
        val responseBody = reply.body
        return if (responseBody.isNullOrEmpty()) JSONObject() else JSONObject(responseBody)
    }

    /** Everyone this account blocked, or null when the list couldn't be loaded. */
    suspend fun getBlocks(): List<String>? = blockedIdsOrNull(CallPriority.USER)?.map(Long::toString)

    /** The server's block list (blocks made anywhere), or null when it gave no usable answer. */
    suspend fun blockedIdsOrNull(priority: CallPriority): Set<Long>? {
        val body = fetchBody("https://grindr.mobi/v3.1/me/blocks", "get blocks", priority) ?: return null
        return blockedIds(body)
            ?: run {
                Logger.w("Failed to get blocks: the answer has no block list", LogSource.HTTP)
                null
            }
    }

    /** The user's favorites, or null when the list couldn't be loaded. */
    suspend fun getFavorites(): FavoriteList? {
        val body = fetchBody("https://grindr.mobi/v6/favorites", "get favorites") ?: return null
        return try {
            val favoritesArray = JSONObject(body).getJSONArray("favorites")
            val notes = readNotes()
            val people = (0 until favoritesArray.length()).map { i ->
                val profileId = favoritesArray.getJSONObject(i).getString("profileId")
                val (note, phoneNumber) = notes?.get(profileId) ?: ("" to "")
                Triple(profileId, note, phoneNumber)
            }
            FavoriteList(people, notesRead = notes != null)
        } catch (e: JSONException) {
            Logger.e("Failed to get favorites: the answer can't be read", LogSource.HTTP)
            Logger.writeRaw(e.stackTraceToString())
            null
        }
    }

    /** Note and phone number of everyone who has one, by profile id. Null when Grindr's database can't be read. */
    private suspend fun readNotes(): Map<String, Pair<String, String>>? = withContext(Dispatchers.IO) {
        try {
            DatabaseHelper.query(
                "SELECT profile_id, note, phone_number FROM ${DatabaseHelper.notesTable()}",
                place = DatabaseHelper.Place.NOTES
            ).associate { row ->
                row["profile_id"].toString() to
                    ((row["note"] as? String).orEmpty() to (row["phone_number"] as? String).orEmpty())
            }
        } catch (e: Exception) {
            Logger.e("Failed to read the notes: ${e.message}")
            Logger.writeRaw(e.stackTraceToString())
            null
        }
    }

    suspend fun getOwnProfileId(): String? {
        val body = fetchBody("https://grindr.mobi/v5/me/profile", "fetch own profile") ?: return null
        return try {
            val profilesArray = JSONObject(body).optJSONArray("profiles")
            if (profilesArray == null || profilesArray.length() == 0) {
                Logger.w("No profiles array found in own profile response", LogSource.HTTP)
                return null
            }
            profilesArray.getJSONObject(0).optString("profileId").takeIf { it.isNotEmpty() }
                ?: run {
                    Logger.w("Profile ID field is empty in own profile response", LogSource.HTTP)
                    null
                }
        } catch (e: Exception) {
            Logger.e("Failed to parse own profile: ${e.message}", LogSource.HTTP)
            null
        }
    }

    /**
     * Looks up another user's profile. See [profileLookup] for what each answer means.
     */
    suspend fun getProfile(profileId: String, priority: CallPriority): ProfileLookup {
        val reply = line.call(priority, "profile:$profileId") {
            val reply = exchange("https://grindr.mobi/v4/profiles/$profileId", "GET")
            CallOutcome(reply.code, reply)
        } ?: return ProfileLookup.Unknown

        if (reply.code != 200) {
            val form = if (jsonObjectOrNull(reply.body) != null) "JSON" else "not JSON"
            Logger.d("Profile lookup answered HTTP ${reply.code} ($form)", LogSource.HTTP)
        }
        return profileLookup(reply.code, reply.body)
    }

    /** GET that returns the body on success, or `null`. */
    private suspend fun fetchBody(
        url: String,
        what: String,
        priority: CallPriority = CallPriority.USER
    ): String? {
        val reply = line.call(priority) {
            val reply = exchange(url, "GET")
            CallOutcome(reply.code, reply)
        }
        return when {
            reply == null -> {
                Logger.w("Failed to $what: no answer (network error, or the call was dropped)", LogSource.HTTP)
                null
            }
            !reply.isSuccessful -> {
                Logger.w("Failed to $what: HTTP ${reply.code}", LogSource.HTTP)
                null
            }
            else -> reply.body?.takeIf { it.isNotEmpty() }
        }
    }
}

fun RequestBody.Companion.createEmpty(): RequestBody {
    return "".toRequestBody()
}
