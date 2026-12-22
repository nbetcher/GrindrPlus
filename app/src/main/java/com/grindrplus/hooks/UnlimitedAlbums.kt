package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.hooks.albums.AlbumBackup
import com.grindrplus.hooks.albums.AlbumBackupRules
import com.grindrplus.hooks.albums.AlbumFailureKind
import com.grindrplus.hooks.albums.SharedListPlan
import com.grindrplus.persistence.mappers.ALBUM_BODY_ALBUM_ID_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BODY_HAS_PHOTO_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BODY_HAS_VIDEO_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BODY_INPUTS
import com.grindrplus.persistence.mappers.ALBUM_BODY_OWNER_ID_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BODY_VIEWABLE_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BODY_VIEWABLE_UNTIL_INPUT
import com.grindrplus.persistence.mappers.ALBUM_BRIEF_INPUTS
import com.grindrplus.persistence.mappers.ALBUM_BRIEF_VIEWABLE_INPUT
import com.grindrplus.persistence.mappers.ALBUM_INPUTS
import com.grindrplus.persistence.mappers.ALBUM_IS_SHAREABLE_INPUT
import com.grindrplus.persistence.mappers.ALBUM_PROFILE_ID_INPUT
import com.grindrplus.utils.GrindrValues
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.createSuccess
import com.grindrplus.utils.RetrofitUtils.createUnitSuccess
import com.grindrplus.utils.RetrofitUtils.getFailValue
import com.grindrplus.utils.RetrofitUtils.getSuccessValue
import com.grindrplus.utils.RetrofitUtils.isFail
import com.grindrplus.utils.RetrofitUtils.isGET
import com.grindrplus.utils.RetrofitUtils.isPOST
import com.grindrplus.utils.RetrofitUtils.isPUT
import com.grindrplus.utils.RetrofitUtils.isSuccess
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import com.grindrplus.utils.withSuspendResult
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import kotlinx.coroutines.runBlocking

class UnlimitedAlbums : Hook("Unlimited albums", "Allow to be able to view unlimited albums") {
    // Names are read when used: the name table may not be installed when the hook is created.
    private val albumsService get() = GrindrNames.name(K.ALBUMS_SERVICE) // search for 'v1/albums/red-dot'
    private val albumModel get() = GrindrNames.name(K.ALBUMS_ALBUM)
    private val spankBankAlbumModel get() = GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM)
    private val spankBankAlbumContentModel get() = GrindrNames.name(K.ALBUMS_SPANK_BANK_ALBUM_CONTENT)
    private val albumBriefModel get() = GrindrNames.name(K.ALBUMS_ALBUM_BRIEF)

    override fun init() {
        AlbumBackup.cleanUpOnce()

        val albumsServiceClass = findClass(albumsService)

        RetrofitUtils.hookService(
            albumsServiceClass,
        ) { originalHandler, proxy, method, args ->
            val result = originalHandler.invoke(proxy, method, args)

            try {
                when {
                    method.isGET("v2/albums/{albumId}") -> handleGetAlbum(args, result)
                    method.isGET("v2/albums/shares/{profileId}") ->
                        handleGetAlbumsSharesProfileId(args, result)
                    // The leading slash is Grindr's own.
                    method.isPOST("/v2/albums/shares") -> handleProfileAlbumStatus(args, result)
                    method.isGET("v3/albums/{albumId}/view") ->
                        handleGetAlbumsViewAlbumId(args, result)
                    method.isPUT("v1/albums/{albumId}/shares/remove") ->
                        handleRemoveAlbumShares(args, result)
                    else -> result
                }
            } catch (e: Throwable) {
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

        // Own albums over Grindr's limit can still be shared.
        findClass(albumModel).hookConstructor(HookStage.BEFORE) { param ->
            val inputs = param.args()
            val ownId = GrindrPlus.myProfileId.toLongOrNull() ?: return@hookConstructor
            if (inputs.size == ALBUM_INPUTS && inputs[ALBUM_PROFILE_ID_INPUT] == ownId) {
                param.setArg(ALBUM_IS_SHAREABLE_INPUT, true)
            }
        }

        // Locked albums in a person's shared list can be opened.
        findClass(albumBriefModel).hookConstructor(HookStage.BEFORE) { param ->
            if (param.args().size == ALBUM_BRIEF_INPUTS) param.setArg(ALBUM_BRIEF_VIEWABLE_INPUT, true)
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
                forgetIfMessageEndsShare(param.args())
            }

            if (GrindrNames.has(K.ALBUMS_ALBUM_BODY_IS_VIEWABLE)) {
                findClass(albumBodyModel).hook(GrindrNames.name(K.ALBUMS_ALBUM_BODY_IS_VIEWABLE), HookStage.BEFORE) { param ->
                    param.setResult(true)
                }
            } else {
                logi("Skipping AlbumBody isViewable: not in this Grindr version")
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
                    // Negative made-up IDs can't clash with each other or with real ones.
                    var fakeId = 0L

                    paywalledAlbums.values.forEach { paywallContent ->
                        if (paywallContent == null) return@forEach
                        val albumId = GrindrValues.read(paywallContent, K.ALBUMS_PAYWALLED_ALBUM_GET_ALBUM_ID, K.ALBUMS_PAYWALLED_ALBUM_ALBUM_ID) as Long
                        val urls = GrindrValues.read(paywallContent, K.ALBUMS_PAYWALLED_ALBUM_GET_PAYWALL_URLS, K.ALBUMS_PAYWALLED_ALBUM_PAYWALL_URLS) as List<*>

                        urls.forEach { urlObj ->
                            val url = urlObj?.toString() ?: return@forEach
                            val type = if (url.contains(".mp4") || url.contains(".mov")) videoType else imageType
                            
                            // constructor: (long albumId, long contentId, ContentType, String url, boolean viewable, boolean seen, Long prev, Long next)
                            val contentInst = albumContentClass.constructors.first().newInstance(
                                albumId,
                                --fakeId, // Fake unique content ID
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

    /** Album IDs in a successful "shared with me" answer from Grindr, or null if unreadable. */
    @Suppress("UNCHECKED_CAST")
    private fun sharedAlbumIds(result: Any): Set<Long>? = try {
        (getObjectField(result.getSuccessValue(), GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF_ALBUMS)) as? List<Any>)
            ?.map { getObjectField(it, GrindrNames.name(K.ALBUMS_ALBUM_BRIEF_ALBUM_ID)) as Long }
            ?.toSet()
    } catch (e: Throwable) {
        // One unreadable entry makes the whole list unusable: its album would look unshared.
        loge("Couldn't read shared album list: ${e.message}")
        null
    }

    /** The user removes an album shared with them: the saved copy goes too, but only once Grindr did it. */
    private fun handleRemoveAlbumShares(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            val albumId = args[GrindrNames.arg(K.ALBUMS_SERVICE_REMOVE_ALBUM_SHARES_ALBUM_ID)] as? Long ?: return@withSuspendResult result

            when {
                result.isSuccess() -> {
                    AlbumBackup.purge(albumId, "removed by the user")
                    result
                }
                // Already gone on Grindr's side, which is what the user wanted.
                result.isFail() &&
                    AlbumBackup.inspectFailure(result.getFailValue()) == AlbumFailureKind.SHARE_ENDED -> {
                    AlbumBackup.purge(albumId, "removed by the user")
                    createUnitSuccess() ?: result
                }
                else -> result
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
                        // Grindr expects its own Unit here; anything else crashes it.
                        createUnitSuccess() ?: result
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

    /**
     * Albums one person shares with the user. Grindr's own answer is always kept when it succeeds;
     * saved albums missing from it are deleted. Without a connection, only albums with a usable
     * backup are listed.
     */
    private fun handleGetAlbumsSharesProfileId(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { args, result ->
            val profileId = args[GrindrNames.arg(K.ALBUMS_SERVICE_GET_ALBUMS_SHARES_PROFILE_ID)] as? Long ?: return@withSuspendResult result

            if (result.isSuccess()) {
                sharedAlbumIds(result)?.let { forgetEndedShares(it, profileId) }
                return@withSuspendResult result
            }
            if (!result.isFail()) return@withSuspendResult result

            when (val plan = runBlocking { AlbumBackup.planAfterListFailure(result.getFailValue(), profileId) }) {
                SharedListPlan.ForgetSaved -> {
                    forgetEndedShares(emptySet(), profileId)
                    result
                }
                is SharedListPlan.ShowSaved -> {
                    val briefs = AlbumBackup.buildBriefs(profileId, plan)
                    if (briefs != null) {
                        logi("Shared albums: Grindr unreachable, listing saved backups")
                        createSuccess(briefs)
                    } else {
                        result
                    }
                }
                SharedListPlan.KeepAnswer -> result
            }
        }

    /**
     * Grindr asks this when a profile is opened, and when somebody is reported from a chat. There it loads
     * the person's list only when something is shared, so this answer can be the only sign of an ended share.
     */
    private fun handleProfileAlbumStatus(args: Array<Any?>, result: Any) =
        withSuspendResult(args, result) { _, result ->
            if (!result.isSuccess() ||
                !GrindrNames.has(K.ALBUMS_PROFILE_ALBUM_STATUS_HAS_SHARED_WITH_ME) ||
                !GrindrNames.has(K.ALBUMS_PROFILE_ALBUM_STATUS_PROFILE_ID)
            ) return@withSuspendResult result

            try {
                val status = result.getSuccessValue()
                val hasShared = getObjectField(status, GrindrNames.name(K.ALBUMS_PROFILE_ALBUM_STATUS_HAS_SHARED_WITH_ME)) as? Boolean
                val profileId = getObjectField(status, GrindrNames.name(K.ALBUMS_PROFILE_ALBUM_STATUS_PROFILE_ID))
                    ?.toString()?.toLongOrNull()
                if (hasShared == false && profileId != null) forgetEndedShares(emptySet(), profileId)
            } catch (e: Throwable) {
                loge("Couldn't read album share status: ${e.message}")
            }
            result
        }

    /**
     * An album message in a chat, with the values Grindr read ([inputs] of its constructor, before the mod
     * marks it viewable). When a chat is opened this is the only sign that the share ended or got an end time:
     * Grindr asks for neither the person's list nor [handleProfileAlbumStatus] there.
     */
    private fun forgetIfMessageEndsShare(inputs: Array<Any?>) {
        try {
            // Kotlin's extra constructor for left-out values has two more inputs; those left out are null or false.
            if (inputs.size != ALBUM_BODY_INPUTS && inputs.size != ALBUM_BODY_INPUTS + 2) return
            val albumId = inputs[ALBUM_BODY_ALBUM_ID_INPUT] as? Long ?: return
            val ended = AlbumBackupRules.messageEndsBackup(
                isViewable = inputs[ALBUM_BODY_VIEWABLE_INPUT] as? Boolean ?: return,
                hasOwner = inputs[ALBUM_BODY_OWNER_ID_INPUT] != null,
                hasMedia = inputs[ALBUM_BODY_HAS_PHOTO_INPUT] == true || inputs[ALBUM_BODY_HAS_VIDEO_INPUT] == true,
                viewableUntil = inputs[ALBUM_BODY_VIEWABLE_UNTIL_INPUT] as? Long
            )
            if (ended) AlbumBackup.purgeIfSaved(albumId, "the chat says the share ended or has a time limit")
        } catch (e: Throwable) {
            loge("Couldn't check an album message: ${e.message}")
        }
    }

    /** Deletes saved albums of [profileId] that are not in [sharedIds], before returning. */
    private fun forgetEndedShares(sharedIds: Set<Long>, profileId: Long) {
        try {
            runBlocking { AlbumBackup.onSharedListLoaded(sharedIds, profileId) }
        } catch (e: Throwable) {
            loge("Error removing unshared albums: ${e.message}")
        }
    }
}
