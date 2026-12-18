package com.grindrplus.core.http

import android.content.ContentValues
import com.grindrplus.BuildConfig
import com.grindrplus.core.DatabaseHelper
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.CallOutcome
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.connections.ServerCallLine
import com.grindrplus.hooks.antiblock.OwnActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

import com.grindrplus.hooks.unsafeTrustManager
import com.grindrplus.hooks.unsafeSslContext

/** Result of looking up another user's profile. */
sealed class ProfileLookup {
    data class Visible(val displayName: String) : ProfileLookup()

    /** HTTP 200 with an empty `profiles` array, or 403/404. */
    object NotVisible : ProfileLookup()

    /** Anything else, including a dropped call. */
    object Unknown : ProfileLookup()
}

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
     */
    private suspend fun simpleCall(
        what: String,
        url: String,
        method: String,
        body: RequestBody? = null,
        headers: Map<String, String>? = null,
        beforeSend: () -> Unit = {}
    ): Boolean {
        val reply = line.call(CallPriority.USER) {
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
                Logger.w("Failed to $what: HTTP ${reply.code} ${reply.body?.take(200).orEmpty()}", LogSource.HTTP)
                false
            }
            else -> true
        }
    }

    suspend fun blockUser(profileId: String, reflectInDb: Boolean = true): Boolean {
        val ok = simpleCall(
            "block user $profileId",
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
        val ok = simpleCall(
            "unblock user $profileId",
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
        val ok = simpleCall(
            "favorite user $profileId",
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
        val ok = simpleCall(
            "unfavorite user $profileId",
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
        val body = JSONObject()
            .put("reason", reason)
            .put("comment", "")
            .put("locations", JSONArray().put("CHAT_MESSAGE"))
            .toString()
        return simpleCall(
            "report user $profileId",
            "https://grindr.mobi/v3.1/flags/$profileId",
            "POST",
            body = body.toRequestBody(),
            headers = jsonHeaders
        )
    }

    /** Fails (returns false) without sending when [notes] is over 250 characters. */
    suspend fun addProfileNote(profileId: String, notes: String, phoneNumber: String): Boolean {
        if (notes.length > 250) {
            Logger.w("Note for $profileId is too long (${notes.length} > 250)", LogSource.HTTP)
            return false
        }

        val body = JSONObject()
            .put("notes", notes)
            .put("phoneNumber", phoneNumber)
            .toString()

        val ok = simpleCall(
            "add note for $profileId",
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
     * the dedupe key `"cascade"`.
     */
    suspend fun fetchCascade(
        nearbyGeoHash: String,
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
        val url = buildString {
            append("https://grindr.mobi/v4/cascade?nearbyGeoHash=$nearbyGeoHash")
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
            val reply = exchange(url, "GET")
            CallOutcome(reply.code, reply)
        } ?: throw IOException("Cascade call got no answer (network error, or the server line dropped it)")

        if (!reply.isSuccessful) {
            val errorBody = reply.body?.take(200).orEmpty()
            throw IOException("HTTP ${reply.code}${if (errorBody.isNotEmpty()) " — $errorBody" else ""}")
        }
        val responseBody = reply.body
        return if (responseBody.isNullOrEmpty()) JSONObject() else JSONObject(responseBody)
    }

    suspend fun getBlocks(): List<String> {
        val body = fetchBody("https://grindr.mobi/v3.1/me/blocks", "get blocks") ?: return emptyList()
        return try {
            val blockingArray = JSONObject(body).optJSONArray("blocking") ?: return emptyList()
            val blockedProfileIds = mutableListOf<String>()
            for (i in 0 until blockingArray.length()) {
                val blockingJson = blockingArray.getJSONObject(i)
                val profileId = blockingJson.optLong("profileId")
                blockedProfileIds.add(profileId.toString())
            }
            blockedProfileIds
        } catch (e: Exception) {
            Logger.e("Failed to get blocks: ${e.message}")
            Logger.writeRaw(e.stackTraceToString())
            emptyList()
        }
    }

    suspend fun getFavorites(): List<Triple<String, String, String>> {
        val body = fetchBody("https://grindr.mobi/v6/favorites", "get favorites") ?: return emptyList()
        return try {
            val favoritesArray = JSONObject(body).optJSONArray("favorites") ?: return emptyList()
            withContext(Dispatchers.IO) {
                val favoriteProfileIds = mutableListOf<Triple<String, String, String>>()
                for (i in 0 until favoritesArray.length()) {
                    val favoriteJson = favoritesArray.getJSONObject(i)
                    val profileId = favoriteJson.optString("profileId")

                    val note = try {
                        DatabaseHelper.query(
                            "SELECT note FROM ${DatabaseHelper.notesTable()} WHERE profile_id = ?",
                            arrayOf(profileId),
                            DatabaseHelper.Place.NOTES
                        ).firstOrNull()?.get("note") as? String ?: ""
                    } catch (e: Exception) {
                        Logger.apply {
                            log("Failed to fetch note for profileId $profileId: ${e.message}")
                            writeRaw(e.stackTraceToString())
                        }
                        ""
                    }

                    val phoneNumber = try {
                        DatabaseHelper.query(
                            "SELECT phone_number FROM ${DatabaseHelper.notesTable()} WHERE profile_id = ?",
                            arrayOf(profileId),
                            DatabaseHelper.Place.NOTES
                        ).firstOrNull()?.get("phone_number") as? String ?: ""
                    } catch (e: Exception) {
                        Logger.apply {
                            log("Failed to fetch phone number for profileId $profileId: ${e.message}")
                            writeRaw(e.stackTraceToString())
                        }
                        ""
                    }

                    favoriteProfileIds.add(Triple(profileId, note, phoneNumber))
                }
                favoriteProfileIds
            }
        } catch (e: Exception) {
            Logger.e("Failed to get favorites: ${e.message}")
            Logger.writeRaw(e.stackTraceToString())
            emptyList()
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
     * Looks up another user's profile. [ProfileLookup.NotVisible] means HTTP 200 with an empty
     * `profiles` array, or 403/404; everything else that isn't a profile is [ProfileLookup.Unknown].
     */
    suspend fun getProfile(profileId: String, priority: CallPriority): ProfileLookup {
        val reply = line.call(priority, "profile:$profileId") {
            val reply = exchange("https://grindr.mobi/v4/profiles/$profileId", "GET")
            CallOutcome(reply.code, reply)
        } ?: return ProfileLookup.Unknown

        return when {
            reply.code == 403 || reply.code == 404 -> ProfileLookup.NotVisible
            reply.code != 200 -> ProfileLookup.Unknown
            else -> try {
                val profilesArray = JSONObject(reply.body.orEmpty()).optJSONArray("profiles")
                when {
                    profilesArray == null -> ProfileLookup.Unknown
                    profilesArray.length() == 0 -> ProfileLookup.NotVisible
                    else -> {
                        val displayName = profilesArray.getJSONObject(0).optString("displayName", "")
                            .takeIf { it != "null" }.orEmpty()
                        ProfileLookup.Visible(displayName)
                    }
                }
            } catch (e: Exception) {
                Logger.w("Failed to parse profile $profileId: ${e.message}", LogSource.HTTP)
                ProfileLookup.Unknown
            }
        }
    }

    /** USER-priority GET that returns the body on success, or `null`. */
    private suspend fun fetchBody(url: String, what: String): String? {
        val reply = line.call(CallPriority.USER) {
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
