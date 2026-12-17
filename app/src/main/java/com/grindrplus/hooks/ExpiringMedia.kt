package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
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
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.getObjectField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class ExpiringMedia : Hook(
    "Expiring media",
    "Allow unlimited photo/video viewing and save media permanently"
) {
    private val expiringVideoBody get() = GrindrNames.name(K.CHAT_EXPIRING_VIDEO_BODY)
    private val expiringImageBody get() = GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY)
    private val expiringImageBodyUiData get() = GrindrNames.name(K.CHAT_EXPIRING_IMAGE_BODY_UI_DATA)
    private val expiringStatusResponse get() = GrindrNames.name(K.CHAT_EXPIRING_PHOTO_STATUS_RESPONSE)

    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val filePathCache = ConcurrentHashMap<Long, String>()
    private val downloadsInFlight: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun init() {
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

    private fun handleGetUrl(param: HookAdapter<*>, mediaType: MediaType) {
        val isImage = mediaType == MediaType.IMAGE
        val mediaIdField = GrindrNames.name(
            if (isImage) K.CHAT_EXPIRING_IMAGE_BODY_MEDIA_ID else K.CHAT_EXPIRING_VIDEO_BODY_MEDIA_ID
        )
        val urlField = GrindrNames.name(
            if (isImage) K.CHAT_EXPIRING_IMAGE_BODY_URL else K.CHAT_EXPIRING_VIDEO_BODY_URL
        )
        val mediaId = getObjectField(param.thisObject(), mediaIdField) as Long
        val originalUrl = getObjectField(param.thisObject(), urlField)?.toString()
        val mediaTypeStr = if (mediaType == MediaType.IMAGE) "photo" else "video"

        filePathCache[mediaId]?.let { cachedPath ->
            logd("Using cached $mediaTypeStr path: $cachedPath")
            param.setResult(cachedPath)
            return
        }

        // Only complete files exist under the final name (downloads go through a temp file).
        MediaUtils.getMediaFileUrl(mediaId, mediaType)?.let { existingFilePath ->
            logd("Using existing saved $mediaTypeStr: $existingFilePath")
            filePathCache[mediaId] = existingFilePath
            param.setResult(existingFilePath)
            return
        }

        if (originalUrl.isNullOrEmpty() || originalUrl.startsWith("file://")) return
        // Grindr reads the URL many times while binding: one download per media at a time.
        if (!downloadsInFlight.add(mediaId)) return

        coroutineScope.launch {
            try {
                logd("Downloading $mediaTypeStr from URL: ${originalUrl.take(50)}...")
                val fileExtension = if (mediaType == MediaType.IMAGE) "jpg" else "mp4"
                MediaUtils.downloadMediaToFile(originalUrl, mediaId, mediaType, fileExtension).fold(
                    onSuccess = { filePath ->
                        logi("Saved $mediaTypeStr permanently for mediaId: $mediaId")
                        filePathCache[mediaId] = filePath
                    },
                    onFailure = { error ->
                        loge("Failed to save $mediaTypeStr: ${error.message}")
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                loge("Error processing expiring $mediaTypeStr: ${t.message}")
                Logger.writeRaw(t.stackTraceToString())
            } finally {
                downloadsInFlight.remove(mediaId)
            }
        }
    }
}
