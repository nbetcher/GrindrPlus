package com.grindrplus.manager.ui

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.grindrplus.core.Logger
import com.grindrplus.manager.server.ServerClient
import com.grindrplus.manager.server.ServerException
import com.grindrplus.manager.server.ServerSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class InstallScreenViewModel : ViewModel() {

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage = _errorMessage.asStateFlow()

    /** False when no Grindr server is set in Settings: only the custom install is offered then. */
    private val _serverConfigured = MutableStateFlow(true)
    val serverConfigured = _serverConfigured.asStateFlow()

    val versionData = mutableStateListOf<Data>()

    /** Goes up each time a new list arrives, so the screen can match its selection to it. */
    private val _listGeneration = MutableStateFlow(0)
    val listGeneration = _listGeneration.asStateFlow()

    /** Lists the Grindr versions on the server set in Settings, newest first. */
    fun loadVersionData(context: Context) {
        val appContext = context.applicationContext
        _isLoading.value = true
        _errorMessage.value = null
        viewModelScope.launch {
            val settings = ServerSettings(appContext)
            if (!settings.isConfigured) {
                _serverConfigured.value = false
                versionData.clear()
                _isLoading.value = false
                return@launch
            }
            _serverConfigured.value = true

            try {
                val entries = ServerClient(settings, HttpClient.instance).listVersions()
                versionData.clear()
                versionData.addAll(entries.map { entry ->
                    Data(modVer = "Grindr ${entry.versionName}", grindrUrl = "", modUrl = "", entry = entry)
                })
                _listGeneration.value += 1
                Logger.d("Found ${versionData.size} Grindr versions on the server")
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerException) {
                versionData.clear()
                _errorMessage.value = e.message ?: "Could not reach the server"
            } catch (e: Exception) {
                versionData.clear()
                Logger.e("Error loading the server's version list: ${e.javaClass.simpleName}")
                _errorMessage.value = "Could not reach the server"
            }
            _isLoading.value = false
        }
    }
}

/**
 * Compares version names like "v5.0.10-26.0.1" by their numbers, part by part, so 5.0.10
 * is newer than 5.0.9. Names with the same numbers fall back to text order.
 */
internal fun compareVersionNames(a: String, b: String): Int {
    val partsA = versionNumbers(a)
    val partsB = versionNumbers(b)
    for (i in 0 until maxOf(partsA.size, partsB.size)) {
        val x = partsA.getOrNull(i) ?: return -1
        val y = partsB.getOrNull(i) ?: return 1
        val cmp = x.compareTo(y)
        if (cmp != 0) return cmp
    }
    return a.compareTo(b)
}

private fun versionNumbers(name: String): List<java.math.BigInteger> =
    Regex("\\d+").findAll(name).map { it.value.toBigInteger() }.toList()