package com.grindrplus.hooks.albums

import android.net.Uri
import com.grindrplus.GrindrPlus
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.CallOutcome
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.persistence.mappers.asAlbumToAlbumEntity
import com.grindrplus.persistence.mappers.toAlbumContentEntity
import com.grindrplus.persistence.mappers.toGrindrAlbumContent
import com.grindrplus.persistence.mappers.toGrindrAlbumWithoutContent
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * A backup of albums shared with no time or view limit, used only while Grindr can't be
 * reached. Saved files are deleted as soon as Grindr reports the share is gone.
 */
object AlbumBackup {
    private const val FULL = "full"
    private const val THUMB = "thumb"
    private const val HOOK_NAME = "Unlimited albums"

    private val store by lazy {
        AlbumMediaStore(File(GrindrPlus.context.filesDir, "album_backup"))
    }

    // Plain client: CDN links need no Grindr session headers.
    private val downloader by lazy { OkHttpClient() }

    /** What a failed album answer from Grindr means for the backup. */
    fun inspectFailure(failValue: Any?): AlbumFailureKind {
        if (failValue == null) return AlbumFailureKind.OTHER
        if (failValue is Throwable) {
            return AlbumBackupRules.classify(
                httpCode = httpCodeOf(failValue),
                isConnectionError = AlbumBackupRules.isConnectionError(failValue)
            )
        }
        val nested = listOf("throwable", "exception", "cause", "error")
            .firstNotNullOfOrNull { readField(failValue, it) as? Throwable }
        return AlbumBackupRules.classify(
            httpCode = httpCodeOf(failValue) ?: nested?.let { httpCodeOf(it) },
            isConnectionError = AlbumBackupRules.isConnectionError(nested)
        )
    }

    /**
     * Grindr loaded [album] fine. Untimed shares are saved (details now, files in the
     * background); timed or view-limited ones have any old save removed.
     */
    fun onAlbumLoaded(album: Any) {
        val albumId = (readField(album, "albumId") as? Long) ?: return
        val contents = (readField(album, "content") as? List<*>).orEmpty().filterNotNull()
        val viewableUntil = readField(album, "viewableUntil") as? Long
        val remaining = contents.map { (readField(it, "remainingViews") as? Number)?.toInt() }

        if (!AlbumBackupRules.isUntimedShare(viewableUntil, remaining)) {
            purge(albumId, "share has a time or view limit")
            return
        }

        GrindrPlus.executeAsync {
            val dao = GrindrPlus.database.albumDao()
            val entity = album.asAlbumToAlbumEntity()
            val contentEntities = contents.map { it.toAlbumContentEntity(albumId) }
            dao.saveAlbumWithContent(entity, contentEntities)

            if (!GrindrPlus.isServerLineReady) return@executeAsync
            contentEntities.forEach { item ->
                item.url?.takeIf { it.isNotBlank() }?.let { download(albumId, item.id, FULL, it) }
                (item.thumbUrl ?: item.coverUrl)?.takeIf { it.isNotBlank() }
                    ?.let { download(albumId, item.id, THUMB, it) }
            }
            store.trim()
        }
    }

    /**
     * The album rebuilt from saved files, or null when nothing usable is saved. Items whose
     * file is missing are left out, so Grindr is never handed an empty link.
     */
    fun buildFromBackup(albumId: Long): Any? = try {
        runBlocking {
            val dao = GrindrPlus.database.albumDao()
            val entity = dao.getAlbum(albumId) ?: return@runBlocking null
            val items = dao.getAlbumContent(albumId)
                .filter { store.has(albumId, it.id, FULL) }
                .map { item ->
                    val full = fileUri(albumId, item.id, FULL)
                    val thumb = if (store.has(albumId, item.id, THUMB)) {
                        fileUri(albumId, item.id, THUMB)
                    } else {
                        full
                    }
                    item.copy(url = full, thumbUrl = thumb, coverUrl = thumb).toGrindrAlbumContent()
                }
            if (items.isEmpty()) return@runBlocking null

            store.touch(albumId)
            entity.toGrindrAlbumWithoutContent(viewableUntil = null).also {
                setObjectField(it, "content", items)
            }
        }
    } catch (e: Throwable) {
        Logger.e("Album backup unusable for $albumId: ${e.message}", LogSource.HOOK, HOOK_NAME)
        null
    }

    fun hasBackup(albumId: Long): Boolean = albumId in store.savedAlbumIds()

    fun purge(albumId: Long, reason: String) {
        if (hasBackup(albumId)) {
            store.purge(albumId)
            logi("Deleted saved album $albumId ($reason)")
        }
    }

    /**
     * Grindr's full list of albums shared with this user (or with this user by [profileId]).
     * Saved albums missing from it were unshared: their files are deleted.
     */
    fun onSharedListLoaded(currentlySharedIds: Set<Long>, profileId: Long? = null) {
        GrindrPlus.executeAsync {
            val saved = store.savedAlbumIds()
            val candidates = if (profileId == null) {
                saved
            } else {
                val dao = GrindrPlus.database.albumDao()
                saved.filter { dao.getAlbum(it)?.profileId == profileId }.toSet()
            }
            AlbumBackupRules.endedShares(candidates, currentlySharedIds)
                .forEach { purge(it, "no longer shared") }
        }
    }

    private suspend fun download(albumId: Long, contentId: Long, part: String, url: String) {
        if (store.has(albumId, contentId, part)) return
        GrindrPlus.serverLine.call(
            CallPriority.BACKGROUND,
            dedupeKey = "album-backup:$albumId:$contentId:$part"
        ) {
            downloader.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body
                val saved = response.isSuccessful && body != null &&
                        store.write(albumId, contentId, part, body.byteStream())
                if (!saved) logw("Album backup: couldn't save $albumId/$contentId ($part)")
                CallOutcome(response.code, saved)
            }
        }
        logd("Album backup: saved $albumId/$contentId ($part)")
    }

    private fun fileUri(albumId: Long, contentId: Long, part: String): String =
        Uri.fromFile(store.file(albumId, contentId, part)).toString()

    private fun httpCodeOf(obj: Any): Int? {
        for (name in listOf("code", "getCode", "statusCode", "getStatusCode", "httpCode", "getHttpCode")) {
            val value = try {
                callMethod(obj, name)
            } catch (_: Throwable) {
                readField(obj, name)
            }
            (value as? Number)?.toInt()?.let { return it }
        }
        // retrofit2.HttpException and friends keep the response inside.
        readField(obj, "response")?.let { response ->
            try {
                (callMethod(response, "code") as? Number)?.toInt()?.let { return it }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun logd(message: String) = Logger.d(message, LogSource.HOOK, HOOK_NAME)
    private fun logi(message: String) = Logger.i(message, LogSource.HOOK, HOOK_NAME)
    private fun logw(message: String) = Logger.w(message, LogSource.HOOK, HOOK_NAME)

    private fun readField(obj: Any, name: String): Any? = try {
        getObjectField(obj, name)
    } catch (_: Throwable) {
        null
    }
}
