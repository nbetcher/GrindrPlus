package com.grindrplus.hooks

import android.os.SystemClock
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookAdapter
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.MediaUtils
import com.grindrplus.utils.MediaUtils.MediaType
import com.grindrplus.utils.grindrUnit
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.findFieldIfExists
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ExpiringMedia : Hook(
    "Expiring media",
    "Allow unlimited photo/video viewing and save media permanently"
) {
    private val expiringVideoBody get() = GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY)
    private val expiringImageBody get() = GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY)
    private val expiringImageBodyUiData get() = GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_UI_DATA)
    private val expiringStatusResponse get() = GrindrNames.name(K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE)

    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** A photo and a video may have the same id. */
    private data class MediaKey(val type: MediaType, val id: Long)

    private val filePathCache = ConcurrentHashMap<MediaKey, String>()
    private val downloadsInFlight: MutableSet<MediaKey> = ConcurrentHashMap.newKeySet()
    private val failedDownloads = FailedDownloads<MediaKey>(TimeUnit.MINUTES.toMillis(10))

    override fun init() {
        // Only a complete set of names: half of the hooks would show media that then can't be opened.
        when {
            OLD_CHAT_NAMES.all { GrindrNames.has(it) } -> initOld()
            NEW_CHAT_NAMES.all { GrindrNames.has(it) } -> initChatV2()
            else -> loge("Expiring media is off: this Grindr version's names weren't found")
        }
    }

    // 26.0.1.
    private fun initOld() {
        findClass(expiringImageBodyUiData)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_UI_DATA_HAS_VIEWS_REMAINING), HookStage.BEFORE) { param ->
                param.setResult(true)
            }

        findClass(expiringImageBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_GET_DURATION), HookStage.BEFORE) { param ->
                param.setResult(Long.MAX_VALUE)
            }

        findClass(expiringImageBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_GET_VIEWS_REMAINING), HookStage.BEFORE) { param ->
                param.setResult(Int.MAX_VALUE)
            }

        findClass(expiringVideoBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY_GET_MAX_VIEWS), HookStage.BEFORE) { param ->
                // No media id yet: the user's own video that wasn't sent. Grindr reads its view limit here
                // to send it again, so that limit must stay. The same when the id can't be read.
                runCatching {
                    getObjectField(param.thisObject(), GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY_MEDIA_ID))
                }.getOrNull() ?: return@hook
                param.setResult(Int.MAX_VALUE)
            }

        findClass(expiringVideoBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY_GET_VIEWS_REMAINING), HookStage.BEFORE) { param ->
                param.setResult(Int.MAX_VALUE)
            }

        findClass(expiringStatusResponse)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE_GET_AVAILABLE), HookStage.BEFORE) { param ->
                param.setResult(Int.MAX_VALUE)
            }

        findClass(expiringStatusResponse)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE_GET_TOTAL), HookStage.BEFORE) { param ->
                param.setResult(Int.MAX_VALUE)
            }

        findClass(expiringImageBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_GET_URL), HookStage.AFTER) { param ->
                handleGetUrl(param, MediaType.IMAGE)
            }

        findClass(expiringVideoBody)
            .hook(GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY_GET_URL), HookStage.AFTER) { param ->
                handleGetUrl(param, MediaType.VIDEO)
            }
    }

    // ---- Newer Grindr ("chat v2") ----

    /** Message id to media id, learned while drawing bubbles (the photo viewer only knows the message id). */
    private val mediaIdByMessage = ConcurrentHashMap<String, Long>()

    /** Message id to "its views were already used up before the mod changed anything". */
    private val usedUp = ConcurrentHashMap<String, Boolean>()

    /** The message the photo viewer or video player is opening right now (set by the refresh step). */
    @Volatile private var openingMessageId: String? = null

    private fun initChatV2() {
        tryPart("bubble unlock (photos)") {
            hookBubble(
                K.CHAT_EXPIRING_IMAGE_BUBBLE_MAPPER, K.CHAT_EXPIRING_IMAGE_BUBBLE_MAPPER_MAP,
                K.CHAT_EXPIRING_IMAGE_BUBBLE_MAPPER_MAP_MESSAGE, MediaType.IMAGE
            )
        }
        tryPart("bubble unlock (videos)") {
            hookBubble(
                K.CHAT_EXPIRING_VIDEO_BUBBLE_MAPPER, K.CHAT_EXPIRING_VIDEO_BUBBLE_MAPPER_MAP,
                K.CHAT_EXPIRING_VIDEO_BUBBLE_MAPPER_MAP_MESSAGE, MediaType.VIDEO
            )
        }
        tryPart("photo viewer") { hookPhotoViewer() }
        tryPart("video player") { hookVideoPlayer() }
        tryPart("refresh skip") { hookRefresher() }
        tryPart("sending allowance") { hookStatusResponse() }
    }

    private inline fun tryPart(part: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            loge("Expiring media: $part is off in this Grindr version (${t.message})")
        }
    }

    /**
     * Bubble: note whether the message was already used up, then set its views left to unlimited so the bubble
     * always says "tap to view", and note which media the message holds. Photos start saving here.
     */
    private fun hookBubble(classKey: String, methodKey: String, messageKey: String, type: MediaType) {
        val mapperClass = findClass(GrindrNames.name(classKey))
        val methodName = GrindrNames.name(methodKey)
        val bodyField = GrindrNames.name(K.CHAT_MESSAGE_WITH_BODY_BODY)
        val viewsField = GrindrNames.name(K.CHAT_MESSAGE_BODY_VIEWS_REMAINING)
        val knownIndex = if (GrindrNames.has(messageKey)) GrindrNames.arg(messageKey) else null

        // Each method with that name, and which of its inputs is the message (the found input when its type
        // holds the message body, else the first input that does; a method with no such input is left alone).
        val targets = mapperClass.declaredMethods.filter { it.name == methodName }.mapNotNull { method ->
            val types = method.parameterTypes
            val index = knownIndex?.takeIf { it < types.size && holdsMessageBody(types[it], bodyField, viewsField) }
                ?: types.indexOfFirst { holdsMessageBody(it, bodyField, viewsField) }.takeIf { it >= 0 }
            index?.let { method to it }
        }
        if (targets.isEmpty()) {
            loge("Expiring media: bubble unlock is off in this Grindr version")
            return
        }

        targets.forEach { (method, messageIndex) ->
            method.hook(HookStage.BEFORE) { param ->
                try {
                    val message = param.args().getOrNull(messageIndex) ?: return@hook
                    val body = getObjectField(message, bodyField) ?: return@hook
                    val original = getObjectField(body, viewsField) as? Int
                    val messageId = if (GrindrNames.has(K.CHAT_MESSAGE_BODY_MESSAGE_ID))
                        getObjectField(body, GrindrNames.name(K.CHAT_MESSAGE_BODY_MESSAGE_ID)) as? String
                    else null
                    // Int.MAX_VALUE is the mod's own value (the same object drawn twice): not Grindr's count.
                    if (messageId != null && original != Int.MAX_VALUE) {
                        usedUp[messageId] = (original ?: 0) <= 0
                    }
                    setObjectField(body, viewsField, Int.MAX_VALUE)

                    if (messageId == null || !GrindrNames.has(K.CHAT_MESSAGE_BODY_MEDIA_ID)) return@hook
                    val mediaId = getObjectField(body, GrindrNames.name(K.CHAT_MESSAGE_BODY_MEDIA_ID)) as? Long
                        ?: return@hook
                    mediaIdByMessage[messageId] = mediaId

                    // Photos: save as soon as the bubble has its link (26.0.1 did the same while drawing).
                    if (type == MediaType.IMAGE && GrindrNames.has(K.CHAT_MESSAGE_BODY_URL)) {
                        savedOrSave(mediaId, getObjectField(body, GrindrNames.name(K.CHAT_MESSAGE_BODY_URL)) as? String, type)
                    }
                } catch (t: Throwable) {
                    loge("Expiring media bubble error: ${t.message}")
                }
            }
        }
    }

    /** True when [type] has a field [bodyField] whose own type has an Integer field [viewsField]. */
    private fun holdsMessageBody(type: Class<*>, bodyField: String, viewsField: String): Boolean = try {
        val body = findFieldIfExists(type, bodyField)
        body != null && findFieldIfExists(body.type, viewsField)?.type == Int::class.javaObjectType
    } catch (t: Throwable) {
        false
    }

    /** True when the hooked constructor has [count] inputs and the given type at each given position. */
    private fun ctorShape(param: HookAdapter<*>, count: Int, vararg at: Pair<Int, Class<*>>): Boolean {
        val types = (param.method() as? Constructor<*>)?.parameterTypes ?: return false
        return types.size == count && at.all { (index, cls) -> index in types.indices && types[index] == cls }
    }

    /** Photo viewer: no countdown, and the saved copy instead of the server link once there is one. */
    private fun hookPhotoViewer() {
        if (!GrindrNames.has(K.CHAT_EXPIRING_IMAGE_METADATA)) {
            logi("Expiring media: photo viewer part not found in this Grindr version")
            return
        }
        val durationIndex = GrindrNames.arg(K.CTOR_EXPIRING_IMAGE_METADATA_VIEWING_DURATION)
        val urlIndex = GrindrNames.arg(K.CTOR_EXPIRING_IMAGE_METADATA_SIGNED_URL)
        findClass(GrindrNames.name(K.CHAT_EXPIRING_IMAGE_METADATA)).hookConstructor(HookStage.BEFORE) { param ->
            try {
                // Today: (long viewing time, String link, boolean). Anything else is left alone.
                if (!ctorShape(param, 3, durationIndex to Long::class.javaPrimitiveType!!, urlIndex to String::class.java)) {
                    return@hookConstructor
                }
                // A year: no countdown in practice, and safe when Grindr adds it to a clock time.
                param.setArg(durationIndex, TimeUnit.DAYS.toMillis(365))
                val mediaId = openingMessageId?.let { mediaIdByMessage[it] } ?: return@hookConstructor
                savedOrSave(mediaId, param.args()[urlIndex] as? String, MediaType.IMAGE)?.let { param.setArg(urlIndex, it) }
            } catch (t: Throwable) {
                loge("Expiring photo viewer error: ${t.message}")
            }
        }
    }

    /** Video player: the saved copy if there is one, else Grindr's link (and a save while the switch is on). */
    private fun hookVideoPlayer() {
        val mediaIdIndex = GrindrNames.arg(K.CTOR_VIDEO_PLAYBACK_METADATA_MEDIA_ID)
        val urlIndex = GrindrNames.arg(K.CTOR_VIDEO_PLAYBACK_METADATA_SIGNED_URL)
        findClass(GrindrNames.name(K.CHAT_VIDEO_PLAYBACK_METADATA)).hookConstructor(HookStage.BEFORE) { param ->
            try {
                // Today: (boolean, Long media id, boolean, String link). Anything else is left alone.
                if (!ctorShape(param, 4, mediaIdIndex to Long::class.javaObjectType, urlIndex to String::class.java)) {
                    return@hookConstructor
                }
                val mediaId = param.args()[mediaIdIndex] as? Long ?: return@hookConstructor
                val saveVideos = Config.get("save_chat_videos", true) as? Boolean ?: true
                val url = param.args()[urlIndex] as? String
                val local = if (saveVideos) savedOrSave(mediaId, url, MediaType.VIDEO) else savedCopy(mediaId, MediaType.VIDEO)
                local?.let { param.setArg(urlIndex, it) }
            } catch (t: Throwable) {
                loge("Expiring video player error: ${t.message}")
            }
        }
    }

    /**
     * Grindr asks its server for the message again before opening it. That step is skipped only for an item
     * that was used up before the mod changed it and has a saved copy; every other open goes to the server as
     * on 26.0.1, so the sender sees "viewed" and the count goes down.
     */
    private fun hookRefresher() {
        if (!GrindrNames.has(K.CHAT_EXPIRING_MESSAGE_REFRESHER_REFRESH_MESSAGE_ID)) {
            logi("Expiring media: refresh step not found in this Grindr version; saved copies still show when online")
            return
        }
        val unit = grindrUnit(GrindrPlus.classLoader)
        val idIndex = GrindrNames.arg(K.CHAT_EXPIRING_MESSAGE_REFRESHER_REFRESH_MESSAGE_ID)
        findClass(GrindrNames.name(K.CHAT_EXPIRING_MESSAGE_REFRESHER))
            .hook(GrindrNames.name(K.CHAT_EXPIRING_MESSAGE_REFRESHER_REFRESH), HookStage.BEFORE) { param ->
                try {
                    // Only the refresh step itself is answered (another method may share its short name).
                    if (!param.returns(Any::class.java)) return@hook
                    if ((param.method() as? Method)?.parameterTypes?.getOrNull(idIndex) != String::class.java) return@hook
                    // Null when Grindr resumes its own paused call: not a new open.
                    val messageId = param.args().getOrNull(idIndex) as? String ?: return@hook
                    openingMessageId = messageId
                    if (unit == null || usedUp[messageId] != true) return@hook
                    val mediaId = mediaIdByMessage[messageId] ?: return@hook
                    val saved = MediaUtils.getMediaFileUrl(mediaId, MediaType.IMAGE)
                        ?: MediaUtils.getMediaFileUrl(mediaId, MediaType.VIDEO)
                    if (saved != null) param.setResult(unit)
                } catch (t: Throwable) {
                    loge("Expiring media refresh error: ${t.message}")
                }
            }
    }

    /** Sending allowance: unlimited (on newer Grindr most readers read the stored values, not the getters). */
    private fun hookStatusResponse() {
        if (!GrindrNames.has(K.CTOR_EXPIRING_PHOTO_STATUS_RESPONSE_AVAILABLE) ||
            !GrindrNames.has(K.CTOR_EXPIRING_PHOTO_STATUS_RESPONSE_TOTAL)) return
        val availableIndex = GrindrNames.arg(K.CTOR_EXPIRING_PHOTO_STATUS_RESPONSE_AVAILABLE)
        val totalIndex = GrindrNames.arg(K.CTOR_EXPIRING_PHOTO_STATUS_RESPONSE_TOTAL)
        val int = Int::class.javaPrimitiveType!!
        findClass(expiringStatusResponse).hookConstructor(HookStage.BEFORE) { param ->
            try {
                // Today: (int available, int total). Anything else is left alone.
                if (!ctorShape(param, 2, availableIndex to int, totalIndex to int)) return@hookConstructor
                param.setArg(availableIndex, Int.MAX_VALUE)
                param.setArg(totalIndex, Int.MAX_VALUE)
            } catch (t: Throwable) {
                loge("Expiring photo allowance error: ${t.message}")
            }
        }
    }

    /** The saved copy's file:// address, or null when there is none yet. */
    private fun savedCopy(mediaId: Long, mediaType: MediaType): String? {
        // Without a proper id all such items would share one file.
        if (mediaId <= 0) return null
        val key = MediaKey(mediaType, mediaId)
        filePathCache[key]?.let { return it }
        // Only complete files exist under the final name (downloads go through a temp file).
        return MediaUtils.getMediaFileUrl(mediaId, mediaType)?.also { filePathCache[key] = it }
    }

    /**
     * The saved copy's file:// address if there is one. Otherwise starts saving [url] and returns null, so
     * Grindr keeps its own link.
     */
    private fun savedOrSave(mediaId: Long, url: String?, mediaType: MediaType): String? {
        if (mediaId <= 0) return null
        savedCopy(mediaId, mediaType)?.let { path ->
            logd("Using saved ${if (mediaType == MediaType.IMAGE) "photo" else "video"}: $path")
            return path
        }

        if (!url.isNullOrEmpty() && !url.startsWith("file://")) startSaving(MediaKey(mediaType, mediaId), url)
        return null
    }

    /**
     * Saves [url] in the background. Grindr builds the same data many times: one download per media at a
     * time, and a link that failed isn't asked for again right away.
     */
    private fun startSaving(key: MediaKey, url: String) {
        if (!failedDownloads.mayTry(key, url, SystemClock.elapsedRealtime())) return
        if (!downloadsInFlight.add(key)) return

        val isImage = key.type == MediaType.IMAGE
        val mediaTypeStr = if (isImage) "photo" else "video"
        coroutineScope.launch {
            try {
                logd("Downloading $mediaTypeStr from URL: ${url.take(50)}...")
                MediaUtils.downloadMediaToFile(url, key.id, key.type, if (isImage) "jpg" else "mp4").fold(
                    onSuccess = { filePath ->
                        logi("Saved $mediaTypeStr permanently for mediaId: ${key.id}")
                        filePathCache[key] = filePath
                        failedDownloads.onSuccess(key)
                    },
                    onFailure = { error ->
                        loge("Failed to save $mediaTypeStr: ${error.message}")
                        failedDownloads.onFailure(key, url, SystemClock.elapsedRealtime())
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                loge("Error processing expiring $mediaTypeStr: ${t.message}")
                Logger.writeRaw(t.stackTraceToString())
            } finally {
                downloadsInFlight.remove(key)
            }
        }
    }

    private fun handleGetUrl(param: HookAdapter<*>, mediaType: MediaType) {
        val isImage = mediaType == MediaType.IMAGE
        val mediaIdField = GrindrNames.name(
            if (isImage) K.CHAT_EXPIRING_IMAGE_BODY_MEDIA_ID else K.CHAT_EXPIRING_VIDEO_BODY_MEDIA_ID
        )
        val urlField = GrindrNames.name(
            if (isImage) K.CHAT_EXPIRING_IMAGE_BODY_URL else K.CHAT_EXPIRING_VIDEO_BODY_URL
        )
        // Null while an own video is still being sent.
        val mediaId = getObjectField(param.thisObject(), mediaIdField) as? Long ?: return
        val originalUrl = getObjectField(param.thisObject(), urlField)?.toString()
        savedOrSave(mediaId, originalUrl, mediaType)?.let { param.setResult(it) }
    }

    private companion object {
        /** Every name the 26.0.1 hooks read. */
        private val OLD_CHAT_NAMES = listOf(
            K.CHAT_EXPIRING_IMAGE_BODY,
            K.CHAT_EXPIRING_IMAGE_BODY_GET_URL,
            K.CHAT_EXPIRING_IMAGE_BODY_GET_DURATION,
            K.CHAT_EXPIRING_IMAGE_BODY_GET_VIEWS_REMAINING,
            K.CHAT_EXPIRING_IMAGE_BODY_MEDIA_ID,
            K.CHAT_EXPIRING_IMAGE_BODY_URL,
            K.CHAT_EXPIRING_IMAGE_BODY_UI_DATA,
            K.CHAT_EXPIRING_IMAGE_BODY_UI_DATA_HAS_VIEWS_REMAINING,
            K.CHAT_EXPIRING_VIDEO_BODY,
            K.CHAT_EXPIRING_VIDEO_BODY_GET_MAX_VIEWS,
            K.CHAT_EXPIRING_VIDEO_BODY_GET_VIEWS_REMAINING,
            K.CHAT_EXPIRING_VIDEO_BODY_GET_URL,
            K.CHAT_EXPIRING_VIDEO_BODY_MEDIA_ID,
            K.CHAT_EXPIRING_VIDEO_BODY_URL,
            K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE,
            K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE_GET_AVAILABLE,
            K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE_GET_TOTAL,
        )

        /** Every name the newer chat's hooks can't do without. */
        private val NEW_CHAT_NAMES = listOf(
            K.CHAT_EXPIRING_IMAGE_BUBBLE_MAPPER,
            K.CHAT_EXPIRING_IMAGE_BUBBLE_MAPPER_MAP,
            K.CHAT_EXPIRING_VIDEO_BUBBLE_MAPPER,
            K.CHAT_EXPIRING_VIDEO_BUBBLE_MAPPER_MAP,
            K.CHAT_MESSAGE_WITH_BODY_BODY,
            K.CHAT_MESSAGE_BODY_VIEWS_REMAINING,
            K.CTOR_EXPIRING_IMAGE_METADATA_VIEWING_DURATION,
            K.CTOR_EXPIRING_IMAGE_METADATA_SIGNED_URL,
            K.CHAT_VIDEO_PLAYBACK_METADATA,
            K.CTOR_VIDEO_PLAYBACK_METADATA_MEDIA_ID,
            K.CTOR_VIDEO_PLAYBACK_METADATA_SIGNED_URL,
        )
    }
}
