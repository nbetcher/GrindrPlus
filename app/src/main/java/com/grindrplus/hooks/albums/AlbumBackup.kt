package com.grindrplus.hooks.albums

import android.net.Uri
import com.grindrplus.GrindrPlus
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.persistence.mappers.asAlbumToAlbumEntity
import com.grindrplus.persistence.mappers.toAlbumContentEntity
import com.grindrplus.persistence.mappers.toGrindrAlbumBrief
import com.grindrplus.persistence.mappers.toGrindrAlbumContent
import com.grindrplus.persistence.mappers.toGrindrAlbumWithoutContent
import com.grindrplus.persistence.model.AlbumContentEntity
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * A backup of albums shared with no time or view limit, used only while Grindr can't be
 * reached. Saved files and rows are deleted as soon as Grindr reports the share is gone.
 *
 * Files come straight from the picture servers on the backup's own queue (one download at a
 * time, spaced like a person browsing), never on the server line used for Grindr's API.
 */
object AlbumBackup {
    private const val FULL = "full"
    private const val THUMB = "thumb"
    private const val HOOK_NAME = "Unlimited albums"
    private const val DOWNLOAD_SPACING_MS = 1_500L
    private const val QUEUE_LIMIT = 500

    private val store by lazy {
        AlbumMediaStore(File(GrindrPlus.context.filesDir, "album_backup"))
    }

    // Plain client: CDN links need no Grindr session headers. The call timeout stops one slow
    // file from holding the queue for long.
    private val downloader by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Albums the backup may currently save files for, with the load that asked for them.
     * [purge] removes the entry, which stops downloads already queued or running.
     */
    private val wanted = ConcurrentHashMap<Long, Long>()
    private val loadCounter = AtomicLong()

    private class Download(
        val albumId: Long,
        val load: Long,
        val contentId: Long,
        val part: String,
        val url: String
    )

    private val queue = Channel<Download>(QUEUE_LIMIT)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runQueue() }
    }

    private val cleanUpStarted = AtomicBoolean()

    /** Keeps the start-up clean-up from deleting rows of an album that is being saved. */
    private val rowsLock = Mutex()

    /**
     * Once per start: drops saved rows without any saved file (older versions saved a row for every
     * listed album, also timed ones and the user's own) and saved files without a row.
     */
    fun cleanUpOnce() {
        if (!cleanUpStarted.compareAndSet(false, true)) return
        GrindrPlus.executeAsync {
            rowsLock.withLock {
                val dao = GrindrPlus.database.albumDao()
                val rowIds = dao.getAlbums().map { it.id }.toSet()
                val fileIds = store.savedAlbumIds()
                (rowIds - fileIds).filter { !wanted.containsKey(it) }.forEach { dao.deleteAlbumWithContent(it) }
                (fileIds - rowIds).filter { !wanted.containsKey(it) }.forEach { store.purge(it) }
            }
        }
    }

    private fun isWanted(albumId: Long, load: Long): Boolean = wanted[albumId] == load

    /** What a failed album answer from Grindr means for the backup. */
    fun inspectFailure(failValue: Any?): AlbumFailureKind {
        if (failValue == null) return AlbumFailureKind.OTHER
        val found = FailureScan().also { it.scan(failValue, depth = 0) }
        val kind = AlbumBackupRules.classify(found.httpCode(), found.connectionError)
        if (kind == AlbumFailureKind.OTHER) {
            logw("Album failure not understood (${failValue.javaClass.name}): backup neither used nor deleted")
        }
        return kind
    }

    /**
     * Grindr loaded [album] fine. Untimed shares are saved (details now, files in the
     * background); timed or view-limited ones have any old save removed. Items no longer in
     * Grindr's answer are deleted from the save.
     */
    fun onAlbumLoaded(album: Any) {
        val albumId = (readField(album, GrindrNames.name(K.ALBUMS_ALBUM_ALBUM_ID)) as? Long) ?: return
        val contents = (readField(album, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT)) as? List<*>).orEmpty().filterNotNull()
        val viewableUntil = readField(album, GrindrNames.name(K.ALBUMS_ALBUM_VIEWABLE_UNTIL)) as? Long
        val remaining = contents.map { (readField(it, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_REMAINING_VIEWS)) as? Number)?.toInt() }

        if (!AlbumBackupRules.isUntimedShare(viewableUntil, remaining)) {
            purge(albumId, "share has a time or view limit")
            return
        }
        // Grindr keeps its own copy of the user's own albums.
        val ownId = GrindrPlus.myProfileId.toLongOrNull()
        if (ownId != null && readField(album, GrindrNames.name(K.ALBUMS_ALBUM_PROFILE_ID)) == ownId) {
            purge(albumId, "the user's own album")
            return
        }

        val load = loadCounter.incrementAndGet()
        wanted[albumId] = load

        GrindrPlus.executeAsync {
            val dao = GrindrPlus.database.albumDao()
            val entity = album.asAlbumToAlbumEntity() ?: return@executeAsync
            val contentEntities = contents.mapIndexedNotNull { index, item -> item.toAlbumContentEntity(albumId, index) }
            if (!isWanted(albumId, load)) return@executeAsync
            rowsLock.withLock { dao.saveAlbumWithContent(entity, contentEntities) }

            // Items the owner removed from the album go from the save too. Not when an item couldn't
            // be read: it would look removed.
            if (contentEntities.size == contents.size) {
                val keepIds = contentEntities.map { it.id }
                dao.deleteAlbumContentExcept(albumId, keepIds)
                store.retainOnly(albumId, keepIds.toSet())
            }

            if (!isWanted(albumId, load)) {
                // Purged while saving: undo what was just written.
                dao.deleteAlbumWithContent(albumId)
                store.purge(albumId)
                return@executeAsync
            }

            contentEntities.forEach { item ->
                item.url?.takeIf { it.isNotBlank() }?.let { enqueue(Download(albumId, load, item.id, FULL, it)) }
                (item.thumbUrl ?: item.coverUrl)?.takeIf { it.isNotBlank() }
                    ?.let { enqueue(Download(albumId, load, item.id, THUMB, it)) }
            }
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
                .map { withFileAddresses(it).toGrindrAlbumContent() }
            if (items.isEmpty()) return@runBlocking null

            store.touch(albumId)
            entity.toGrindrAlbumWithoutContent(viewableUntil = null).also {
                setObjectField(it, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT), items)
            }
        }
    } catch (e: Throwable) {
        Logger.e("Album backup unusable for $albumId: ${e.message}", LogSource.HOOK, HOOK_NAME)
        null
    }

    /**
     * What stands in for Grindr's list of albums shared by [profileId] during connection trouble: the
     * saved albums that can really be opened, each with its first saved photo as the cover. Null when
     * there are none.
     */
    fun buildBriefs(profileId: Long, plan: SharedListPlan.ShowSaved): Any? = try {
        runBlocking {
            val dao = GrindrPlus.database.albumDao()
            val briefs = dao.getAlbums(profileId).filter { it.id in plan.albumIds }.mapNotNull { entity ->
                val cover = dao.getAlbumContent(entity.id).firstOrNull { store.has(entity.id, it.id, FULL) }
                cover?.let { entity.toGrindrAlbumBrief(withFileAddresses(it)) }
            }
            if (briefs.isEmpty()) return@runBlocking null
            GrindrPlus.loadClass(GrindrNames.name(K.ALBUMS_SHARED_ALBUMS_BRIEF))
                .getConstructor(List::class.java)
                .newInstance(briefs)
        }
    } catch (e: Throwable) {
        Logger.e("Saved album list unusable for $profileId: ${e.message}", LogSource.HOOK, HOOK_NAME)
        null
    }

    /** What to do after Grindr failed to list the albums shared by [profileId]. */
    suspend fun planAfterListFailure(failValue: Any?, profileId: Long): SharedListPlan {
        val savedIds = GrindrPlus.database.albumDao().getAlbums(profileId).map { it.id }
        return AlbumBackupRules.afterListFailure(inspectFailure(failValue), savedIds, store.albumIdsWith(FULL))
    }

    /** [item] with the addresses of its saved files. */
    private fun withFileAddresses(item: AlbumContentEntity): AlbumContentEntity {
        val full = fileUri(item.albumId, item.id, FULL)
        val thumb = if (store.has(item.albumId, item.id, THUMB)) fileUri(item.albumId, item.id, THUMB) else full
        return item.copy(url = full, thumbUrl = thumb, coverUrl = thumb)
    }

    /** True when at least one full-size photo or video is saved: thumbnails alone can't be opened. */
    fun hasBackup(albumId: Long): Boolean = albumId in store.albumIdsWith(FULL)

    /**
     * The share is gone (or now has a limit): stop any download for it, delete its saved
     * files now and its saved rows in the background.
     */
    fun purge(albumId: Long, reason: String) {
        val hadFiles = forgetFiles(albumId)
        GrindrPlus.executeAsync {
            GrindrPlus.database.albumDao().deleteAlbumWithContent(albumId)
        }
        if (hadFiles) logi("Deleted saved album $albumId ($reason)")
    }

    /** [purge] for a caller that runs often: does nothing when nothing is saved or being saved. */
    fun purgeIfSaved(albumId: Long, reason: String) {
        if (wanted.containsKey(albumId) || store.hasFolder(albumId)) purge(albumId, reason)
    }

    /** Like [purge], but the rows are gone when this returns. */
    private suspend fun purgeNow(albumId: Long, reason: String) {
        val hadFiles = forgetFiles(albumId)
        GrindrPlus.database.albumDao().deleteAlbumWithContent(albumId)
        logi("Deleted saved album $albumId ($reason${if (hadFiles) ", with its files" else ""})")
    }

    private fun forgetFiles(albumId: Long): Boolean {
        wanted.remove(albumId)
        val hadFiles = albumId in store.savedAlbumIds()
        store.purge(albumId)
        return hadFiles
    }

    /**
     * Grindr said which albums [profileId] shares with this user now. That person's saved albums
     * missing from it were unshared: their rows and files are deleted before this returns.
     */
    suspend fun onSharedListLoaded(currentlySharedIds: Set<Long>, profileId: Long) {
        val savedIds = GrindrPlus.database.albumDao().getAlbums(profileId).map { it.id }.toSet()
        AlbumBackupRules.endedShares(savedIds, currentlySharedIds)
            .forEach { purgeNow(it, "no longer shared") }
    }

    private fun enqueue(download: Download) {
        if (queue.trySend(download).isFailure) {
            logw("Album backup queue full: skipped ${download.albumId}/${download.contentId}")
        }
    }

    private suspend fun runQueue() {
        for (download in queue) {
            try {
                if (!isWanted(download.albumId, download.load)) continue
                val fetched = download(download)
                if (fetched) {
                    store.trim()
                    // Space downloads like a person scrolling through photos.
                    HumanDelay.pause("albumBackup.download", DOWNLOAD_SPACING_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logw("Album backup download failed: ${t.message}")
            }
        }
    }

    /** Downloads one file. Returns true when a request went out to the picture server. */
    private fun download(d: Download): Boolean {
        if (store.has(d.albumId, d.contentId, d.part)) return false
        if (store.isTooLarge(d.albumId, d.contentId, d.part)) return false
        val stillWanted = { isWanted(d.albumId, d.load) }

        downloader.newCall(Request.Builder().url(d.url).build()).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body == null) {
                logw("Album backup: couldn't fetch ${d.albumId}/${d.contentId} (${d.part}): HTTP ${response.code}")
                return true
            }
            val length = body.contentLength()
            if (length > store.maxFileBytes) {
                store.markTooLarge(d.albumId, d.contentId, d.part, stillWanted)
                logw("Album backup: ${d.albumId}/${d.contentId} (${d.part}) is too large ($length bytes), skipped")
                return true
            }
            val saved = store.write(d.albumId, d.contentId, d.part, body.byteStream(), stillWanted)
            if (saved) {
                logd("Album backup: saved ${d.albumId}/${d.contentId} (${d.part})")
            } else {
                logw("Album backup: couldn't save ${d.albumId}/${d.contentId} (${d.part})")
            }
        }
        return true
    }

    private fun fileUri(albumId: Long, contentId: Long, part: String): String =
        Uri.fromFile(store.file(albumId, contentId, part)).toString()

    /**
     * Looks through Grindr's failure object (whose fields are mostly obfuscated) for the HTTP
     * status and for a network error. Readable names are tried first, then every field:
     * an OkHttp/Retrofit response (`code()`), a nested Throwable, or a plain number in 100..599.
     */
    private class FailureScan {
        private var namedCode: Int? = null
        private var responseCode: Int? = null
        private val bareCodes = mutableSetOf<Int>()
        var connectionError = false
            private set
        private val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())

        /** The status found, or null when none (or several different bare numbers) was found. */
        fun httpCode(): Int? = namedCode ?: responseCode ?: bareCodes.singleOrNull()

        fun scan(obj: Any, depth: Int) {
            if (depth > 3 || !seen.add(obj)) return

            if (obj is Throwable) {
                if (obj.javaClass.name in connectionFailureNames || AlbumBackupRules.isConnectionError(obj)) {
                    connectionError = true
                }
            }
            if (isHttpResponse(obj)) {
                val code = codeOf(obj)
                if (code != null) {
                    responseCode = responseCode ?: code
                    return
                }
                // The response-code member isn't known on this version: treat the code as unknown
                // and keep scanning, rather than returning and losing a nested connection error.
            }

            // Plain numbers only count on the failure object itself or on an exception:
            // deeper objects (error bodies, models) carry unrelated numbers.
            val mayHoldStatus = depth == 0 || obj is Throwable

            if (mayHoldStatus && namedCode == null) {
                for (name in NAMED_CODES) {
                    val value = readField(obj, name) ?: continue
                    (value as? Number)?.toInt()?.takeIf { it in 100..599 }?.let { namedCode = it }
                    if (namedCode != null) break
                }
            }

            var type: Class<*>? = obj.javaClass
            while (type != null && type != Any::class.java && !type.name.startsWith("java.")) {
                for (field in type.declaredFields) {
                    if (Modifier.isStatic(field.modifiers)) continue
                    val value = try {
                        field.isAccessible = true
                        field.get(obj)
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                    when {
                        value is Int || value is Short -> {
                            val code = (value as Number).toInt()
                            if (mayHoldStatus && code in 100..599) bareCodes.add(code)
                        }
                        value is Throwable || isHttpResponse(value) -> scan(value, depth + 1)
                        value.javaClass.name.startsWith("com.grindrapp.") -> scan(value, depth + 1)
                    }
                }
                type = type.superclass
            }

            // Throwables keep their cause in java.lang.Throwable, which the loop skips.
            if (obj is Throwable) obj.cause?.takeIf { it !== obj }?.let { scan(it, depth + 1) }
        }

        private fun isHttpResponse(obj: Any): Boolean {
            // The okhttp/Retrofit response class names come from the name table (they are renamed on
            // newer Grindr builds). With neither name known, nothing here can be an HTTP response.
            val names = responseClassNames
            if (names.isEmpty()) return false
            var type: Class<*>? = obj.javaClass
            while (type != null) {
                if (type.name in names) return true
                type = type.superclass
            }
            return false
        }

        /** Reads the status through the response's code member from the name table, or null when that member
         *  isn't known on this version (then the code is treated as unknown). */
        private fun codeOf(response: Any): Int? {
            if (!GrindrNames.has(K.LIB_OKHTTP_RESPONSE_CODE)) return null
            return try {
                (callMethod(response, GrindrNames.name(K.LIB_OKHTTP_RESPONSE_CODE)) as? Number)?.toInt()?.takeIf { it in 100..599 }
            } catch (_: Throwable) {
                null
            }
        }

        companion object {
            private val NAMED_CODES = listOf("code", "statusCode", "httpCode", "responseCode")

            /** Grindr's own exceptions for "no network" and "server not reachable" (they drop the real cause). */
            private val connectionFailureNames: List<String>
                get() = listOf(K.NETWORK_UNAVAILABLE_FAILURE, K.NETWORK_SERVER_UNREACHABLE_FAILURE)
                    .filter { GrindrNames.has(it) }
                    .map { GrindrNames.name(it) }

            /** The okhttp and Retrofit response class names known on this version (from the name table). */
            private val responseClassNames: List<String>
                get() = listOfNotNull(
                    K.LIB_OKHTTP_RESPONSE.takeIf { GrindrNames.has(it) }?.let { GrindrNames.name(it) },
                    K.LIB_RETROFIT_RESPONSE.takeIf { GrindrNames.has(it) }?.let { GrindrNames.name(it) },
                )
        }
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
