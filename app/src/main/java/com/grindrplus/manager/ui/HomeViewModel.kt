package com.grindrplus.manager.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.grindrplus.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant

data class Release(
    val name: String,
    val description: String,
    val author: String,
    val avatarUrl: String,
    val publishedAt: Instant,
)

/** The server answered, but with an error. */
internal class HttpError(val code: Int) : IOException("Server error: $code")

/** What the Home page says when loading failed. */
internal fun homeErrorText(error: Throwable): String = when {
    error is UnknownHostException -> "No internet connection. Please check your network and try again."
    error is HttpError && error.isRateLimit() -> "GitHub is limiting requests. Try again in an hour."
    error is HttpError -> "GitHub has a problem (${error.code}). Try again later."
    error is IOException -> "Couldn't reach GitHub. Check your connection, VPN or ad blocker."
    else -> "Couldn't read GitHub's answer. Try again later."
}

private fun HttpError.isRateLimit() = code == 403 || code == 429

class HomeViewModel : ViewModel() {
    /** Name and picture address, in GitHub's order: most commits first. */
    val contributors = mutableStateListOf<Pair<String, String>>()
    val releases = mutableStateMapOf<String, Release>()
    val isLoading = mutableStateOf(true)
    val loadingText = mutableStateOf("Fetching latest updates...")
    val errorMessage = mutableStateOf<String?>(null)

    // Flag to avoid multiple fetches
    private var hasFetched = false
    private var loadJob: Job? = null

    companion object {
        private val TAG = HomeViewModel::class.simpleName

        private const val CONTRIBUTORS_URL = "https://api.github.com/repos/${com.grindrplus.core.Constants.REPO}/contributors"
        private const val RELEASES_URL = "https://api.github.com/repos/${com.grindrplus.core.Constants.REPO}/releases"
        // Reuse the HTTP client across requests
        private val client = OkHttpClient()
    }
    
    private suspend fun fetchUrlContent(url: String): Result<String> {
        val maxRetries = 3
        var lastException: Exception = IOException("Not tried")

        for (attempt in 1..maxRetries) {
            try {
                Logger.d("$TAG: Fetching content from $url (Attempt $attempt/$maxRetries)")
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github.v3+json")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw HttpError(response.code)
                    val body = response.body?.string() ?: throw IOException("Empty response body")
                    return Result.success(body)
                }
            } catch (e: Exception) {
                lastException = e
                Logger.e("$TAG: Attempt $attempt at fetching data failed: ${e.message}")
                // Asking again only makes a request limit last longer.
                if (e is HttpError && e.isRateLimit()) break
                if (attempt < maxRetries) {
                    delay(2000)
                }
            }
        }
        return Result.failure(lastException)
    }

    private suspend fun parseContributors(jsonContent: String) = withContext(Dispatchers.Default) {
        val jsonArray = JSONArray(jsonContent)
        // Accumulate new data in a temporary list
        val newContributors = mutableListOf<Pair<String, String>>()
        for (i in 0 until jsonArray.length()) {
            val contributor = jsonArray.getJSONObject(i)
            val login = contributor.getString("login")
            if (contributor.optString("type") == "Bot" || login.endsWith("[bot]")) continue
            newContributors += login to contributor.getString("avatar_url")
        }
        // Update the state in bulk
        contributors.clear()
        contributors.addAll(newContributors)
    }

    private suspend fun parseReleases(jsonContent: String) = withContext(Dispatchers.Default) {
        val jsonArray = JSONArray(jsonContent)
        val newReleases = mutableMapOf<String, Release>()
        for (i in 0 until jsonArray.length()) {
            val release = jsonArray.getJSONObject(i)
            val id = release.getString("id")
            val name = if (!release.isNull("name"))
                release.getString("name") else release.getString("tag_name")
            val description = if (!release.isNull("body"))
                release.getString("body") else "No description provided"
            val author = release.getJSONObject("author").getString("login")
            val avatarUrl = release.getJSONObject("author").getString("avatar_url")
            val publishedAt = Instant.parse(release.getString("published_at"))

            newReleases[id] = Release(name, description, author, avatarUrl, publishedAt)
        }
        releases.clear()
        releases.putAll(newReleases)
    }

    fun fetchData(forceRefresh: Boolean = false) {
        if (hasFetched && !forceRefresh) return
        if (loadJob?.isActive == true) return
        errorMessage.value = null
        isLoading.value = true
        loadingText.value = "Fetching latest updates..."

        loadJob = viewModelScope.launch {
            val textUpdateJob = launch {
                delay(10000)
                loadingText.value = "Still fetching... Check your internet connectivity."
            }
            try {
                coroutineScope {
                    val contributorsDeferred = async(Dispatchers.IO) { fetchUrlContent(CONTRIBUTORS_URL) }
                    val releasesDeferred = async(Dispatchers.IO) { fetchUrlContent(RELEASES_URL) }
                    
                    val contributorsResult = contributorsDeferred.await()
                    val releasesResult = releasesDeferred.await()
                    
                    // this blocks the "still fetching..." in case it finishes early
                    textUpdateJob.cancel() 

                    val contributorsError = contributorsResult.exceptionOrNull()
                    val releasesError = releasesResult.exceptionOrNull()

                    if (contributorsResult.isSuccess && releasesResult.isSuccess) {
                        parseContributors(contributorsResult.getOrThrow())
                        parseReleases(releasesResult.getOrThrow())
                        
                        hasFetched = true
                    } else {
                        throw contributorsError ?: releasesError ?: Exception("Unknown fetch error")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("$TAG: Error fetching data: ${e.message}")
                errorMessage.value = homeErrorText(e)
            } finally {
                textUpdateJob.cancel()
                isLoading.value = false
            }
        }
    }
}