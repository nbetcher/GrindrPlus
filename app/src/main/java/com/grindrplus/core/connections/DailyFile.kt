package com.grindrplus.core.connections

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * A file from an outside site (not Grindr) fetched at most once per [maxAgeMs], with a saved
 * copy used in between. [get] returns the fresh saved copy, else a new download (which is
 * saved), else the stale saved copy, else `null`.
 */
class DailyFile(
    private val url: String,
    private val cacheFile: File,
    private val maxAgeMs: Long = 86_400_000,
    private val fetch: (String) -> String? = ::okHttpGet
) {
    suspend fun get(): String? = withContext(Dispatchers.IO) {
        val cached = readCache()
        val age = System.currentTimeMillis() - cacheFile.lastModified()
        if (cached != null && age in 0 until maxAgeMs) {
            return@withContext cached
        }

        val fresh = try {
            fetch(url)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            log("Failed to download $url: ${e.message}")
            null
        }

        if (fresh != null) {
            save(fresh)
            fresh
        } else {
            cached
        }
    }

    private fun readCache(): String? = try {
        if (cacheFile.isFile) cacheFile.readText().takeIf { it.isNotBlank() } else null
    } catch (e: Exception) {
        null
    }

    private fun save(content: String) {
        try {
            cacheFile.parentFile?.mkdirs()
            val temp = File(cacheFile.path + ".tmp")
            temp.writeText(content)
            if (!temp.renameTo(cacheFile)) {
                cacheFile.delete()
                if (!temp.renameTo(cacheFile)) {
                    temp.delete()
                    log("Failed to save ${cacheFile.name}")
                }
            }
        } catch (e: Exception) {
            log("Failed to save ${cacheFile.name}: ${e.message}")
        }
    }

    private fun log(message: String) {
        try {
            Logger.w(message, LogSource.MODULE)
        } catch (_: Throwable) {
        }
    }
}

private val dailyFileHttp by lazy { OkHttpClient() }

internal fun okHttpGet(url: String): String? {
    val request = Request.Builder().url(url).build()
    return dailyFileHttp.newCall(request).execute().use { response ->
        if (response.isSuccessful) response.body?.string() else null
    }
}
