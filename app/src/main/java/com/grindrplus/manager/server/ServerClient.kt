package com.grindrplus.manager.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import java.io.File
import java.io.IOException

/** Talking to the server went wrong. The message is plain language and is shown as is. */
class ServerException(message: String) : IOException(message)

/**
 * Lists and downloads published Grindr bundles from Nick's server over HTTPS with basic auth.
 * Uses OkHttp's normal certificate checks. Never logs the address, user name or password.
 */
class ServerClient(
    private val settings: ServerSettings,
    http: OkHttpClient = OkHttpClient(),
) {
    // Never follow a redirect from https to plain http: such an answer fails as a server error instead.
    private val http: OkHttpClient = http.newBuilder().followSslRedirects(false).build()

    /** The versions in `index.json`, newest first. */
    suspend fun listVersions(): List<IndexEntry> = withContext(Dispatchers.IO) {
        val text = execute("index.json").use { response ->
            response.body?.string() ?: throw ServerException(UNREADABLE_LIST)
        }
        try {
            BundleIndex.parse(text)
        } catch (e: IllegalArgumentException) {
            throw ServerException(e.message ?: UNREADABLE_LIST)
        } catch (e: JSONException) {
            throw ServerException(UNREADABLE_LIST)
        }
    }

    /**
     * Downloads [entry] to [dest]. Writes a temporary file next to [dest] and renames it only
     * once the whole file has arrived. [onProgress] gets (bytes so far, total bytes).
     */
    suspend fun download(entry: IndexEntry, dest: File, onProgress: (Long, Long) -> Unit) {
        withContext(Dispatchers.IO) {
            val folder = dest.absoluteFile.parentFile ?: throw ServerException(CANNOT_SAVE)
            folder.mkdirs()
            val temp = File(folder, dest.name + ".part")
            try {
                execute(entry.file).use { response ->
                    val body = response.body ?: throw ServerException(DOWNLOAD_FAILED)
                    val total = body.contentLength().takeIf { it >= 0 } ?: entry.size
                    var done = 0L
                    onProgress(0L, total)
                    body.byteStream().use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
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
                throw ServerException(DOWNLOAD_FAILED)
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
                .header("Authorization", Credentials.basic(settings.user, settings.password, Charsets.UTF_8))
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
                    401, 403 -> WRONG_LOGIN
                    404 -> NOT_FOUND
                    in 300..399 -> NOT_SECURE
                    else -> "The server had a problem (error $code). Try again later."
                }
            )
        }
        return response
    }

    companion object {
        private const val BUFFER_SIZE = 1 shl 16

        const val WRONG_LOGIN = "The server refused the user name or password"
        private const val NOT_SET_UP = "Set the Grindr server address, user name and password in Settings first"
        private const val UNREACHABLE = "Could not reach the server. Check the address and your connection."
        private const val BAD_ADDRESS = "The server address is not valid. Check it in Settings."
        private const val NOT_SECURE = "The server tried to switch to an unsafe connection"
        private const val NOT_FOUND = "The server does not have that file"
        private const val UNREADABLE_LIST = "The server's version list could not be read"
        private const val DOWNLOAD_FAILED = "The download stopped before it finished. Try again."
        private const val CANNOT_SAVE = "Could not save the download on this phone"

        /** Joins the address and a path with exactly one "/". */
        fun join(baseUrl: String, path: String): String = baseUrl.trimEnd('/') + "/" + path.trimStart('/')
    }
}
