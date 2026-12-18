package com.grindrplus.hooks

import android.widget.Toast
import androidx.room.withTransaction
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.persistence.mappers.asAlbumBriefToAlbumEntity
import com.grindrplus.persistence.mappers.asAlbumToAlbumEntity
import com.grindrplus.persistence.mappers.toAlbumContentEntity
import com.grindrplus.persistence.mappers.toGrindrAlbum
import com.grindrplus.persistence.mappers.toGrindrAlbumBrief
import com.grindrplus.persistence.mappers.toGrindrAlbumContent
import com.grindrplus.persistence.mappers.toGrindrAlbumWithoutContent
import com.grindrplus.persistence.model.AlbumContentEntity
import com.grindrplus.persistence.model.AlbumEntity
import com.grindrplus.hooks.albums.AlbumBackup
import com.grindrplus.hooks.albums.AlbumFailureKind
import com.grindrplus.utils.GrindrValues
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.createSuccess
import com.grindrplus.utils.RetrofitUtils.getFailValue
import com.grindrplus.utils.RetrofitUtils.getSuccessValue
import com.grindrplus.utils.RetrofitUtils.isFail
import com.grindrplus.utils.RetrofitUtils.isGET
import com.grindrplus.utils.RetrofitUtils.isPUT
import com.grindrplus.utils.RetrofitUtils.isSuccess
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import com.grindrplus.utils.withSuspendResult
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

class UnlimitedAlbums : Hook("Unlimited albums", "Allow to be able to view unlimited albums") {
    // Names are read when used: the name table may not be installed when the hook is created.
    private val albumsService get() = GrindrNames.name(K.ALBUMS_SERVICE) // search for 'v1/albums/red-dot'
    private val albumModel get() = GrindrNames.name(K.ALBUMS_ALBUM)
    private val spankBankAlbumModel get() = GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM)
    private val spankBankAlbumContentModel get() = GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_CONTENT)
    private val sharedAlbumsBrief get() = GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF)
    private val albumsList get() = GrindrNames.name(K.ALBUMS_ALBUMS_LIST)

    override fun init() {
        val albumsServiceClass = findClass(albumsService)

        RetrofitUtils.hookService(
            albumsServiceClass,
        ) { originalHandler, proxy, method, args ->
            val result = originalHandler.invoke(proxy, method, args)

            try {
                when {
                    method.isGET("v2/albums/{albumId}") -> handleGetAlbum(args, result)
                    method.isGET("v1/albums") -> handleGetAlbums(args, result)
                    method.isGET("v2/albums/shares") -> handleGetAlbumsShares(args, result)
                    method.isGET("v2/albums/shares/{profileId}") ->
                        handleGetAlbumsSharesProfileId(args, result)
                    method.isGET("v3/albums/{albumId}/view") ->
                        handleGetAlbumsViewAlbumId(args, result)
                    method.isPUT("v1/albums/{albumId}/shares/remove") ->
                        handleRemoveAlbumShares(args, result)
                    else -> result
                }
            } catch (e: Exception) {
                loge("Error handling album request: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
                result
            }
        }

        findClass(albumModel).hookConstructor(HookStage.AFTER) { param ->
            try {
                // The real expiry (viewableUntil) is left alone: the album backup needs it to
                // tell untimed shares from timed and view-once ones.
                setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_ALBUM_ALBUM_VIEWABLE), true)
            } catch (e: Exception) {
                loge("Error making album viewable: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }

        // The album viewable getter is gone on newer Grindr versions; there the field set by the
        // constructor hook above is enough, so the getter hook is simply skipped.
        if (GrindrNames.has(K.ALBUMS_ALBUM_GET_ALBUM_VIEWABLE)) {
            findClass(albumModel).hook(GrindrNames.name(K.ALBUMS_ALBUM_GET_ALBUM_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        } else {
            logi("Skipping Album getAlbumViewable: not in this Grindr version")
        }

        val albumBodyUiData = GrindrNames.name(K.ALBUMS_ALBUM_BODY_UI_DATA)
        if (GrindrNames.has(K.ALBUMS_ALBUM_BODY_UI_DATA_IS_VIEWABLE)) {
            findClass(albumBodyUiData).hook(GrindrNames.name(K.ALBUMS_ALBUM_BODY_UI_DATA_IS_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        } else {
            // No getter on this version: set the viewable field right after the object is built.
            findClass(albumBodyUiData).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_ALBUM_BODY_UI_DATA_IS_VIEWABLE_FIELD), true)
                } catch (e: Exception) {
                    loge("Error making album body UI viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        }

        val albumClickEvent = GrindrNames.name(K.ALBUMS_ALBUM_CLICK_EVENT)
        if (GrindrNames.has(K.ALBUMS_ALBUM_CLICK_EVENT_IS_VIEWABLE)) {
            findClass(albumClickEvent).hook(GrindrNames.name(K.ALBUMS_ALBUM_CLICK_EVENT_IS_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        } else {
            findClass(albumClickEvent).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_ALBUM_CLICK_EVENT_IS_VIEWABLE_FIELD), true)
                } catch (e: Exception) {
                    loge("Error making album click event viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        }

        // AlbumBody (a chat message body) is redesigned on newer versions: skip the whole block there.
        if (GrindrNames.has(K.ALBUMS_ALBUM_BODY)) {
            val albumBodyModel = GrindrNames.name(K.ALBUMS_ALBUM_BODY)
            findClass(albumBodyModel).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_ALBUM_BODY_IS_VIEWABLE_FIELD), true)
                } catch (e: Exception) {
                    loge("Error making AlbumBody viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }

            findClass(albumBodyModel).hook(GrindrNames.name(K.ALBUMS_ALBUM_BODY_IS_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }

            if (GrindrNames.has(K.ALBUMS_ALBUM_BODY_GET_IS_VIEWABLE)) {
                findClass(albumBodyModel).hook(GrindrNames.name(K.ALBUMS_ALBUM_BODY_GET_IS_VIEWABLE), HookStage.BEFORE) { param ->
                    param.setResult(true)
                }
            } else {
                logi("Skipping AlbumBody getIsViewable: not in this Grindr version")
            }
        } else {
            logi("Skipping AlbumBody: not in this Grindr version")
        }

        if (GrindrNames.has(K.ALBUMS_SPANK_BANK_ALBUM)) {
            findClass(spankBankAlbumModel).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_ALBUM_VIEWABLE), true)
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_EXPIRES_AT), Long.MAX_VALUE)
                } catch (e: Exception) {
                    loge("Error making album viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } else {
            logi("Skipping SpankBankAlbum: not in this Grindr version")
        }

        listOf(
            K.ALBUMS_SPANK_BANK_ALBUM_CONTENT to K.ALBUMS_SPANK_BANK_ALBUM_CONTENT_ALBUM_VIEWABLE,
            K.ALBUMS_FILTERED_SPANK_BANK_ALBUM_CONTENT to K.ALBUMS_FILTERED_SPANK_BANK_ALBUM_CONTENT_ALBUM_VIEWABLE
        ).forEach { (classKey, albumViewableKey) ->
            findClass(GrindrNames.name(classKey)).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(albumViewableKey), true)
                } catch (e: Exception) {
                    loge("Error making album viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        }

        findClass(GrindrNames.name(K.ALBUMS_DATA_ALBUM)).hookConstructor(HookStage.AFTER) { param ->
            try {
                setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_DATA_ALBUM_ALBUM_VIEWABLE), true)
            } catch (e: Exception) {
                loge("Error making fresh album viewable: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }
        
        // v3/pressie-albums/feed responds with server paywalls, but the client can be tricked
        // and avoid it by constructing a fake spankbank model from `paywalledAlbums` URLs
        val spankBankResponseModel = GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_FOR_PROFILE_RESPONSE)
        findClass(spankBankResponseModel).hookConstructor(HookStage.AFTER) { param ->
            try {
                val contentList = getObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_FOR_PROFILE_RESPONSE_CONTENT)) as? List<*> ?: return@hookConstructor
                val paywalledAlbums = getObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_FOR_PROFILE_RESPONSE_PAYWALLED_ALBUMS)) as? Map<*, *>

                if (contentList.isEmpty() && !paywalledAlbums.isNullOrEmpty()) {
                    val albumContentClass = findClass(spankBankAlbumContentModel)
                    val contentTypeClass = findClass(GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_CONTENT_TYPE))
                    val imageType = de.robv.android.xposed.XposedHelpers.getStaticObjectField(contentTypeClass, GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_CONTENT_TYPE_ALBUM_IMAGE))
                    val videoType = de.robv.android.xposed.XposedHelpers.getStaticObjectField(contentTypeClass, GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_CONTENT_TYPE_ALBUM_MP4_VIDEO))

                    val newContent = mutableListOf<Any>()

                    paywalledAlbums.values.forEach { paywallContent ->
                        if (paywallContent == null) return@forEach
                        val albumId = GrindrValues.read(paywallContent, K.ALBUMS_PAYWALLED_ALBUM_GET_ALBUM_ID, K.ALBUMS_PAYWALLED_ALBUM_ALBUM_ID) as Long
                        val urls = GrindrValues.read(paywallContent, K.ALBUMS_PAYWALLED_ALBUM_GET_PAYWALL_URLS, K.ALBUMS_PAYWALLED_ALBUM_PAYWALL_URLS) as List<*>

                        urls.forEachIndexed { index, urlObj ->
                            val url = urlObj?.toString() ?: return@forEachIndexed
                            val type = if (url.contains(".mp4") || url.contains(".mov")) videoType else imageType
                            
                            // constructor: (long albumId, long contentId, ContentType, String url, boolean viewable, boolean seen, Long prev, Long next)
                            val contentInst = albumContentClass.constructors.first().newInstance(
                                albumId,
                                (albumId + index + 1), // Fake unique content ID
                                type,
                                url,
                                true, // albumViewable
                                false, // seen
                                null, // prev
                                null  // next
                            )
                            newContent.add(contentInst)
                        }
                    }

                    if (newContent.isNotEmpty()) {
                        setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_FOR_PROFILE_RESPONSE_CONTENT), newContent)
                    }
                }
            } catch (e: Throwable) {
                loge("Error fixing SpankBankAlbumForProfileResponse: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }

        if (GrindrNames.has(K.ALBUMS_FRESH_CONTENT)) {
            findClass(GrindrNames.name(K.ALBUMS_FRESH_CONTENT)).hookConstructor(HookStage.AFTER) { param ->
                try {
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_FRESH_CONTENT_ALBUM_VIEWABLE), true)
                } catch (e: Exception) {
                    loge("Error making fresh album content viewable: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } else {
            logi("Skipping FreshContent: not in this Grindr version")
        }

        if (GrindrNames.has(K.ALBUMS_FRESH_PAYWALL_STATUS_DATA) && GrindrNames.has(K.ALBUMS_FRESH_PAYWALL_STATUS_DATA_ALLOW)) {
            findClass(GrindrNames.name(K.ALBUMS_FRESH_FEED_CONTENT)).hookConstructor(HookStage.AFTER) { param ->
                try {
                    val allowStatus = findClass(GrindrNames.name(K.ALBUMS_FRESH_PAYWALL_STATUS_DATA)).getField(GrindrNames.name(K.ALBUMS_FRESH_PAYWALL_STATUS_DATA_ALLOW)).get(null)
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_FRESH_FEED_CONTENT_PAYWALL_STATUS), allowStatus)
                } catch (e: Exception) {
                    loge("Error marking fresh feed content allowed: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } else {
            logi("Skipping fresh feed paywall bypass: names not in this Grindr version")
        }

        if (GrindrNames.has(K.ALBUMS_FRESH_PAYWALL_STATUS_DOMAIN) && GrindrNames.has(K.ALBUMS_FRESH_PAYWALL_STATUS_DOMAIN_UNLOCKED)) {
            findClass(GrindrNames.name(K.ALBUMS_FRESH_DATA)).hookConstructor(HookStage.AFTER) { param ->
                try {
                    val unlockedStatus = findClass(GrindrNames.name(K.ALBUMS_FRESH_PAYWALL_STATUS_DOMAIN)).getField(GrindrNames.name(K.ALBUMS_FRESH_PAYWALL_STATUS_DOMAIN_UNLOCKED)).get(null)
                    setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_FRESH_DATA_PAYWALL_STATUS), unlockedStatus)
                } catch (e: Exception) {
                    loge("Error marking fresh data unlocked: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } else {
            logi("Skipping fresh data paywall bypass: names not in this Grindr version")
        }
        
        // suppress client's paywall to allow navigation in the albums feed
        val onFreshItemClicked = GrindrNames.name(K.ALBUMS_ON_FRESH_ITEM_CLICKED)
        findClass(onFreshItemClicked).hookConstructor(HookStage.AFTER) { param ->
            try {
                setObjectField(param.thisObject(), GrindrNames.name(K.ALBUMS_ON_FRESH_ITEM_CLICKED_IS_LOCKED), false)
            } catch (e: Throwable) {
                loge("Error bypassing pressie lock: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }

        // suppress "Unlock this album" banner in the client with an empty map
        // needs checking; i believe it is stable and also makes the UI cleaner...
        // Cosmetic "Unlock this album" banner: the getter is gone on newer versions, so this is skipped there.
        if (GrindrNames.has(K.ALBUMS_FULL_SCREEN_UI_STATE_GET_CONTENT_TO_PAYWALL)) {
            val fullScreenUiState = GrindrNames.name(K.ALBUMS_FULL_SCREEN_UI_STATE)
            findClass(fullScreenUiState).hook(GrindrNames.name(K.ALBUMS_FULL_SCREEN_UI_STATE_GET_CONTENT_TO_PAYWALL), HookStage.BEFORE) { param ->
                try {
                    val extensionsClass = findClass("kotlinx.collections.immutable.ExtensionsKt")
                    val emptyMap = extensionsClass.getMethod("persistentMapOf").invoke(null)
                    param.setResult(emptyMap)
                } catch (e: Throwable) {
                    loge("Error suppressing album paywall button: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } else {
            logi("Skipping album paywall banner suppression: not in this Grindr version")
        }

        if (GrindrNames.has(K.ALBUMS_ALBUM_IS_VALID)) {
            findClass(albumModel).hook(GrindrNames.name(K.ALBUMS_ALBUM_IS_VALID), HookStage.BEFORE) { param -> param.setResult(true) }
        } else {
            logi("Skipping Album isValid: not in this Grindr version")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun saveAlbum(grindrAlbum: Any) {
        try {
            val dao = GrindrPlus.database.albumDao()

            val dbAlbum = grindrAlbum.asAlbumToAlbumEntity()
            dao.upsertAlbum(dbAlbum)

            val grindrAlbumContent = getObjectField(grindrAlbum, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT)) as? List<Any> ?: return
            grindrAlbumContent.forEach {
                try {
                    val dbAlbumContent = it.toAlbumContentEntity(dbAlbum.id)
                    dao.upsertAlbumContent(dbAlbumContent)
                } catch (e: Exception) {
                    loge("Failed to convert album content: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        } catch (e: Exception) {
            loge("Failed to save album: ${e.message}")
            Logger.writeRaw(e.stackTraceToString())
        }
    }

    /** Album IDs in a successful "shared with me" answer from Grindr, or null if unreadable. */
    @Suppress("UNCHECKED_CAST")
    private fun sharedAlbumIds(result: Any): Set<Long>? = try {
        (getObjectField(result.getSuccessValue(), GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF_ALBUMS)) as? List<Any>)
            ?.map { it.asAlbumBriefToAlbumEntity().id }
            ?.toSet()
    } catch (e: Exception) {
        loge("Couldn't read shared album list: ${e.message}")
        null
    }

    private fun handleRemoveAlbumShares(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            val albumId = args[GrindrNames.arg(K.ALBUMS_SERVICE_REMOVE_ALBUM_SHARES_ALBUM_ID)] as? Long ?: return@withSuspendResult result
            logi("Removing album shares for ID: $albumId")

            if (result.isFail()) {
                try {
                    runBlocking {
                        GrindrPlus.database.withTransaction {
                            val dao = GrindrPlus.database.albumDao()
                            val albumToDelete = dao.getAlbum(albumId)

                            if (albumToDelete != null) {
                                dao.deleteAlbum(albumId)
                                createSuccess(albumId)
                            } else {
                                logd("Album with ID $albumId not found in the database.")
                                result
                            }
                        }
                    }
                } catch (e: Exception) {
                    loge("Failed to delete album $albumId: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                    result
                }
            } else {
                result
            }
        }

    /**
     * Grindr's check that an album can be opened. During connection trouble an untimed album
     * with a saved backup is reported openable; when Grindr says the share is gone, the
     * backup is deleted and Grindr's answer stands.
     */
    private fun handleGetAlbumsViewAlbumId(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            val albumId = args[GrindrNames.arg(K.ALBUMS_SERVICE_VIEW_ALBUM_ALBUM_ID)] as? Long ?: return@withSuspendResult result
            if (!result.isFail()) return@withSuspendResult result

            when (AlbumBackup.inspectFailure(result.getFailValue())) {
                AlbumFailureKind.CONNECTION ->
                    if (AlbumBackup.hasBackup(albumId)) {
                        logi("Album $albumId: Grindr unreachable, using saved backup")
                        createSuccess(true)
                    } else {
                        result
                    }
                AlbumFailureKind.SHARE_ENDED -> {
                    AlbumBackup.purge(albumId, "Grindr says it is no longer viewable")
                    result
                }
                AlbumFailureKind.OTHER -> result
            }
        }

    /**
     * Loading one album. Grindr's own answer is always kept when it succeeds (and refreshes
     * the backup for untimed shares). The backup is only used when Grindr can't be reached.
     */
    private fun handleGetAlbum(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            val albumId = args[GrindrNames.arg(K.ALBUMS_SERVICE_GET_ALBUM_ALBUM_ID)] as? Long ?: return@withSuspendResult result

            if (result.isSuccess()) {
                try {
                    AlbumBackup.onAlbumLoaded(result.getSuccessValue())
                } catch (e: Exception) {
                    loge("Album backup update failed for $albumId: ${e.message}")
                }
                return@withSuspendResult result
            }
            if (!result.isFail()) return@withSuspendResult result

            when (AlbumBackup.inspectFailure(result.getFailValue())) {
                AlbumFailureKind.CONNECTION -> {
                    val backup = AlbumBackup.buildFromBackup(albumId)
                    if (backup != null) {
                        logi("Album $albumId: Grindr unreachable, showing saved backup")
                        createSuccess(backup)
                    } else {
                        result
                    }
                }
                AlbumFailureKind.SHARE_ENDED -> {
                    AlbumBackup.purge(albumId, "Grindr says it is no longer shared")
                    result
                }
                AlbumFailureKind.OTHER -> result
            }
        }

    @Suppress("UNCHECKED_CAST")
    private fun handleGetAlbums(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { _, result ->
            if (result.isSuccess()) {
                try {
                    val albums = getObjectField(result.getSuccessValue(), GrindrNames.name(K.ALBUMS_ALBUMS_LIST_ALBUMS)) as? List<Any>
                    if (albums != null) {
                        runBlocking {
                            GrindrPlus.database.withTransaction {
                                albums.forEach { album ->
                                    try {
                                        saveAlbum(album)
                                    } catch (e: Exception) {
                                        loge("Error saving album: ${e.message}")
                                        Logger.writeRaw(e.stackTraceToString())
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    loge("Error processing albums: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }

            try {
                val albums = runBlocking {
                    GrindrPlus.database.withTransaction {
                        val dao = GrindrPlus.database.albumDao()
                        val dbAlbums = dao.getAlbums()
                        dbAlbums.mapNotNull {
                            try {
                                val dbContent = dao.getAlbumContent(it.id)
                                it.toGrindrAlbum(dbContent)
                            } catch (e: Exception) {
                                loge("Error converting album ${it.id}: ${e.message}")
                                Logger.writeRaw(e.stackTraceToString())
                                null
                            }
                        }
                    }
                }

                val newValue =
                    findClass(albumsList)
                        .getConstructor(List::class.java)
                        .newInstance(albums)

                createSuccess(newValue)
            } catch (e: Exception) {
                loge("Error creating albums list: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
                result
            }
        }

    @Suppress("UNCHECKED_CAST")
    private fun handleGetAlbumsShares(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { _, result ->
            logd("Fetching shared albums")
            if (result.isSuccess()) {
                try {
                    runBlocking {
                        GrindrPlus.database.withTransaction {
                            val dao = GrindrPlus.database.albumDao()
                            val albumBriefs =
                                getObjectField(result.getSuccessValue(), GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF_ALBUMS)) as? List<Any>
                            albumBriefs?.forEach { albumBrief ->
                                try {
                                    val albumEntity = albumBrief.asAlbumBriefToAlbumEntity()
                                    // A brief has no album name or dates: add the album only when it isn't saved
                                    // yet, so a full album saved earlier keeps its name and dates.
                                    dao.insertAlbumFromAlbumBrief(albumEntity)

                                    val grindrAlbumContent = getObjectField(albumBrief, GrindrNames.name(K.ALBUMS_ALBUM_BRIEF_CONTENT))
                                    if (grindrAlbumContent != null) {
                                        val dbAlbumContent =
                                            grindrAlbumContent.toAlbumContentEntity(albumEntity.id)
                                        dao.upsertAlbumContent(dbAlbumContent)
                                    }
                                } catch (e: Exception) {
                                    loge("Error processing album brief: ${e.message}")
                                    Logger.writeRaw(e.stackTraceToString())
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    loge("Error saving album briefs: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }

            // Albums missing from Grindr's answer were unshared: delete their saved rows and
            // files before the list below is built from the saved rows.
            if (result.isSuccess()) {
                sharedAlbumIds(result)?.let { ids ->
                    try {
                        runBlocking { AlbumBackup.onSharedListLoaded(ids) }
                    } catch (e: Throwable) {
                        loge("Error removing unshared albums: ${e.message}")
                    }
                }
            }

            try {
                val albumBriefs = runBlocking {
                    GrindrPlus.database.withTransaction {
                        val dao = GrindrPlus.database.albumDao()
                        val dbAlbums = dao.getAlbums()
                        dbAlbums.mapNotNull {
                            try {
                                val dbContent = dao.getAlbumContent(it.id)
                                if (dbContent.isNotEmpty()) {
                                    it.toGrindrAlbumBrief(dbContent.first())
                                } else {
                                    logw("Album ${it.id} has no content")
                                    null
                                }
                            } catch (e: Exception) {
                                loge("Error converting album ${it.id} to brief: ${e.message}")
                                Logger.writeRaw(e.stackTraceToString())
                                null
                            }
                        }
                    }
                }

                val newValue =
                    findClass(sharedAlbumsBrief)
                        .getConstructor(List::class.java)
                        .newInstance(albumBriefs)

                createSuccess(newValue)
            } catch (e: Exception) {
                loge("Error creating shared albums brief: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
                result
            }
        }

    @Suppress("UNCHECKED_CAST")
    private fun handleGetAlbumsSharesProfileId(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            logd("Fetching shared albums for profile ID")

            val profileId = args[GrindrNames.arg(K.ALBUMS_SERVICE_GET_ALBUMS_SHARES_PROFILE_ID)] as? Long ?: return@withSuspendResult result

            if (result.isSuccess()) {
                try {
                    runBlocking {
                        GrindrPlus.database.withTransaction {
                            val dao = GrindrPlus.database.albumDao()
                            val albumBriefs =
                                getObjectField(result.getSuccessValue(), GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF_ALBUMS)) as? List<Any>
                            albumBriefs?.forEach { albumBrief ->
                                try {
                                    val albumEntity = albumBrief.asAlbumBriefToAlbumEntity()
                                    // A brief has no album name or dates: add the album only when it isn't saved
                                    // yet, so a full album saved earlier keeps its name and dates.
                                    dao.insertAlbumFromAlbumBrief(albumEntity)

                                    val grindrAlbumContent = getObjectField(albumBrief, GrindrNames.name(K.ALBUMS_ALBUM_BRIEF_CONTENT))
                                    if (grindrAlbumContent != null) {
                                        val dbAlbumContent =
                                            grindrAlbumContent.toAlbumContentEntity(albumEntity.id)
                                        dao.upsertAlbumContent(dbAlbumContent)
                                    }
                                } catch (e: Exception) {
                                    loge("Error processing album brief: ${e.message}")
                                    Logger.writeRaw(e.stackTraceToString())
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    loge("Error saving album briefs: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }

            // Albums missing from Grindr's answer were unshared: delete their saved rows and
            // files before the list below is built from the saved rows.
            if (result.isSuccess()) {
                sharedAlbumIds(result)?.let { ids ->
                    try {
                        runBlocking { AlbumBackup.onSharedListLoaded(ids, profileId) }
                    } catch (e: Throwable) {
                        loge("Error removing unshared albums: ${e.message}")
                    }
                }
            }

            try {
                val albumBriefs = runBlocking {
                    GrindrPlus.database.withTransaction {
                        val dao = GrindrPlus.database.albumDao()
                        val dbAlbums = dao.getAlbums(profileId)
                        dbAlbums.mapNotNull {
                            try {
                                val dbContent = dao.getAlbumContent(it.id)
                                if (dbContent.isNotEmpty()) {
                                    it.toGrindrAlbumBrief(dbContent.first())
                                } else {
                                    logw("Album ${it.id} has no content")
                                    null
                                }
                            } catch (e: Exception) {
                                loge("Error converting album ${it.id} to brief: ${e.message}")
                                Logger.writeRaw(e.stackTraceToString())
                                null
                            }
                        }
                    }
                }

                val newValue =
                    findClass(sharedAlbumsBrief)
                        .getConstructor(List::class.java)
                        .newInstance(albumBriefs)

                createSuccess(newValue)
            } catch (e: Exception) {
                loge("Error creating shared albums brief: ${e.message}")
                result
            }
        }
}
