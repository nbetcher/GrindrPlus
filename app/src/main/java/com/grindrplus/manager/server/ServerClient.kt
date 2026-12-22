package com.grindrplus.manager.server

import com.grindrplus.tools.common.BundleRejected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import java.io.File
import java.io.IOException

/**
 * Talking to the server went wrong. The message is plain language and is shown as is.
 * [notFound]: the server answered that it doesn't have the file.
 */
class ServerException(message: String, val notFound: Boolean = false) : IOException(message)

/**
 * Lists and downloads published Grindr bundles from the public Grindr server over HTTPS.
 * Uses OkHttp's normal certificate checks. The version list is trusted only after its
 * signature checks out with [indexKey]. Never logs the address.
 */
class ServerClient(
    private val settings: ServerSettings,
    http: OkHttpClient = OkHttpClient(),
    private val indexKey: IndexSignature = IndexSignature.builtIn,
) {
    // Never follow a redirect from https to plain http: such an answer fails as a server error instead.
    private val http: OkHttpClient = http.newBuilder().followSslRedirects(false).build()

    /**
     * The versions in `index.json`, newest first. Downloads `index.json` and `index.sig.json`
     * and checks the signature over the exact bytes first: nothing is read from a list
     * that fails the check.
     */
    suspend fun listVersions(): List<IndexEntry> = withContext(Dispatchers.IO) {
        val index = try {
            fetchSmall(INDEX)
        } catch (e: ServerException) {
            throw if (e.notFound) ServerException(NO_LIST) else e
        }
        val signature = try {
            fetchSmall(INDEX_SIGNATURE)
        } catch (e: ServerException) {
            throw if (e.notFound) ServerException(IndexSignature.NOT_VERIFIED) else e
        }
        try {
            indexKey.verify(index, signature)
        } catch (e: IndexNotVerified) {
            throw ServerException(e.message ?: IndexSignature.NOT_VERIFIED)
        }
        try {
            BundleIndex.parse(String(index, Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw ServerException(e.message ?: UNREADABLE_LIST)
        } catch (e: JSONException) {
            throw ServerException(UNREADABLE_LIST)
        }
    }

    /** Downloads a small file (the list or its signature) whole; refuses one over [MAX_LIST_BYTES]. */
    private fun fetchSmall(path: String): ByteArray = execute(path).use { response ->
        val body = response.body ?: throw ServerException(UNREADABLE_LIST)
        if (body.contentLength() > MAX_LIST_BYTES) throw ServerException(UNREADABLE_LIST)
        try {
            body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_LIST_BYTES) throw ServerException(UNREADABLE_LIST)
                }
                out.toByteArray()
            }
        } catch (e: ServerException) {
            throw e
        } catch (e: IOException) {
            throw ServerException(UNREACHABLE)
        }
    }

    /**
     * Downloads [entry] to [dest]. Writes a temporary file next to [dest] and renames it only
     * once the whole file has arrived. [onProgress] gets (bytes so far, total bytes). Throws
     * [BundleRejected] as soon as the size doesn't fit the version list, so a wrong answer
     * can't fill the phone, and [NotEnoughSpace] when the phone is full.
     */
    suspend fun download(entry: IndexEntry, dest: File, onProgress: (Long, Long) -> Unit) {
        withContext(Dispatchers.IO) {
            val folder = dest.absoluteFile.parentFile ?: throw ServerException(CANNOT_SAVE)
            folder.mkdirs()
            val temp = File(folder, dest.name + ".part")
            try {
                execute(entry.file).use { response ->
                    val body = response.body ?: throw ServerException(DOWNLOAD_FAILED)
                    val total = entry.size
                    // Below 0: the size isn't known beforehand.
                    if (body.contentLength() >= 0 && body.contentLength() != total) throw BundleRejected(WRONG_SIZE)
                    var done = 0L
                    onProgress(0L, total)
                    body.byteStream().use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (done + n > total) throw BundleRejected(WRONG_SIZE)
                                output.write(buffer, 0, n)
                                done += n
                                onProgress(done, total)
                            }
                        }
                    }
                }
                if (dest.exists() && !dest.delete()) throw ServerException(CANNOT_SAVE)
                if (!temp.renameTo(dest)) throw ServerException(CANNOT_SAVE)
            } catch (e: ServerException) {
                temp.delete()
                throw e
            } catch (e: IOException) {
                temp.delete()
                throw if (isStorageFull(e)) NotEnoughSpace() else ServerException(DOWNLOAD_FAILED)
            } catch (e: Throwable) {
                temp.delete()
                throw e
            }
        }
    }

    /** Runs a GET for [path] under the server address; returns only successful HTTPS answers. */
    private fun execute(path: String): Response {
        if (!settings.isConfigured) throw ServerException(NOT_SET_UP)
        val request = try {
            Request.Builder()
                .url(join(settings.baseUrl, path))
                .get()
                .build()
        } catch (e: IllegalArgumentException) {
            throw ServerException(BAD_ADDRESS)
        }
        if (!request.url.isHttps) throw ServerException(NOT_SECURE)
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw ServerException(UNREACHABLE)
        }
        if (!response.request.url.isHttps) {
            response.close()
            throw ServerException(NOT_SECURE)
        }
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw ServerException(
                when (code) {
                    401, 403 -> REFUSED
                    404 -> NOT_FOUND
                    in 300..399 -> NOT_SECURE
                    else -> "The server had a problem (error $code). Try again later."
                },
                notFound = code == 404,
            )
        }
        return response
    }

    companion object {
        private const val BUFFER_SIZE = 1 shl 16

        private const val INDEX = "index.json"
        private const val INDEX_SIGNATURE = "index.sig.json"
        private const val MAX_LIST_BYTES = 1L shl 20

        private const val REFUSED = "The server refused to send the file"
        private const val NOT_SET_UP = "Set the Grindr server address in Settings first"
        private const val NO_LIST = "The server has no Grindr versions yet"
        private const val UNREACHABLE = "Could not reach the server. Check the address and your connection."
        private const val BAD_ADDRESS = "The server address is not valid. Check it in Settings."
        private const val NOT_SECURE = "The server tried to switch to an unsafe connection"
        private const val NOT_FOUND = "The server does not have that file"
        private const val UNREADABLE_LIST = "The server's version list could not be read"
        private const val DOWNLOAD_FAILED = "The download stopped before it finished. Try again."
        private const val WRONG_SIZE = "The download is damaged; try again"
        private const val CANNOT_SAVE = "Could not save the download on this phone"

        /** Joins the address and a path with exactly one "/". */
        fun join(baseUrl: String, path: String): String = baseUrl.trimEnd('/') + "/" + path.trimStart('/')
    }
}
