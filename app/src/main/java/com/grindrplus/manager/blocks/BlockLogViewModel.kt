package com.grindrplus.manager.blocks

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.manager.ui.components.BlockLogFilters
import com.grindrplus.manager.ui.components.FilterTimeRange
import com.grindrplus.manager.ui.components.applyTimeFilter
import com.grindrplus.manager.utils.FileOperationHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BlockLogViewModel : ViewModel() {
    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** True when the history couldn't be read: an empty list then doesn't mean "nothing happened". */
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    private val _events = MutableStateFlow<List<BlockEvent>>(emptyList())
    val events: StateFlow<List<BlockEvent>> = _events.asStateFlow()

    private val _filters = MutableStateFlow(BlockLogFilters())
    val filters: StateFlow<BlockLogFilters> = _filters.asStateFlow()

    private val _filteredEvents = MutableStateFlow<List<BlockEvent>>(emptyList())
    val filteredEvents: StateFlow<List<BlockEvent>> = _filteredEvents.asStateFlow()

    private val _availablePackages = MutableStateFlow<List<String>>(emptyList())
    val availablePackages: StateFlow<List<String>> = _availablePackages.asStateFlow()

    init {
        viewModelScope.launch {
            events.collect { applyFilters() }
        }

        viewModelScope.launch {
            filters.collect { applyFilters() }
        }
    }

    private fun applyFilters() {
        val currentFilters = _filters.value
        val allEvents = _events.value

        _filteredEvents.value = allEvents
            .filter { event ->
                when (event.eventType) {
                    "block" -> currentFilters.showBlocks
                    "unblock" -> currentFilters.showUnblocks
                    else -> true
                }
            }
            .applyTimeFilter(currentFilters.timeRange)
            .let { events ->
                if (currentFilters.nameFilter.isNotEmpty()) {
                    events.filter {
                        it.displayName.contains(currentFilters.nameFilter, ignoreCase = true)
                    }
                } else {
                    events
                }
            }
            .let { events ->
                if (currentFilters.packageNameFilter.isNotEmpty()) {
                    events.filter { event ->
                        val eventPackage = event.packageName ?: GRINDR_PACKAGE_NAME
                        currentFilters.packageNameFilter.contains(eventPackage)
                    }
                } else {
                    events
                }
            }
    }

    fun updateFilters(newFilters: BlockLogFilters) {
        _filters.value = newFilters
    }

    fun loadEvents() {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = _events.value.isEmpty()
            try {
                val eventsArray = GrindrPlus.bridgeClient.getBlockEvents()
                _loadFailed.value = eventsArray == null
                if (eventsArray == null) return@launch

                val eventsList = mutableListOf<BlockEvent>()
                val packageSet = mutableSetOf<String>()

                var skipped = 0

                packageSet.add(GRINDR_PACKAGE_NAME)

                for (i in 0 until eventsArray.length()) {
                    // One damaged record must not hide all the others.
                    val event = eventsArray.optJSONObject(i)?.let(::readBlockEvent)
                    if (event == null) {
                        skipped++
                        continue
                    }
                    event.packageName?.let { packageSet.add(it) }
                    eventsList.add(event)
                }
                if (skipped > 0) Logger.w("Skipped $skipped unreadable block events", LogSource.MANAGER)

                eventsList.sortByDescending { it.timestamp }
                _events.value = eventsList

                _availablePackages.value = packageSet.toList()
                // Again even when nothing new came in: "24h" depends on the time too. On the main
                // thread, like the collectors above.
                withContext(Dispatchers.Main) { applyFilters() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _loadFailed.value = true
                Logger.e("Failed to load block events: ${e.message}", LogSource.MANAGER)
                Logger.writeRaw(e.stackTraceToString())
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun clearEvents() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                GrindrPlus.bridgeClient.clearBlockEvents()
                loadEvents()
            } catch (e: Exception) {
                Logger.e("Failed to clear block events: ${e.message}", LogSource.MANAGER)
                Logger.writeRaw(e.stackTraceToString())
            }
        }
    }

    fun exportEventsJson(): String {
        // With a filter set, export what it matches, even if that is nothing.
        val eventsToExport = if (_filters.value.isActive) _filteredEvents.value else _events.value
        val jsonArray = JSONArray()

        eventsToExport.forEach { event ->
            val jsonObject = JSONObject()
            jsonObject.put("profileId", event.profileId)
            jsonObject.put("displayName", event.displayName)
            jsonObject.put("eventType", event.eventType)
            jsonObject.put("timestamp", event.timestamp)
            event.packageName?.let {
                jsonObject.put("packageName", it)
            }
            jsonArray.put(jsonObject)
        }

        return jsonArray.toString(4)
    }

    fun exportEventsToFile(context: Context) {
        val jsonContent = exportEventsJson()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "block_events_$timestamp.json"
        val appContext = context.applicationContext
        FileOperationHandler.exportFile(filename, jsonContent) { saved ->
            Toast.makeText(appContext, if (saved) "Saved" else "Not saved", Toast.LENGTH_SHORT).show()
        }
    }
}

/** One stored block event, or null when a field that matters is missing. */
internal fun readBlockEvent(json: JSONObject): BlockEvent? = try {
    BlockEvent(
        profileId = json.getString("profileId"),
        displayName = json.optString("displayName"),
        eventType = json.getString("eventType"),
        timestamp = json.getLong("timestamp"),
        packageName = json.optString("packageName").ifEmpty { GRINDR_PACKAGE_NAME }
    )
} catch (_: JSONException) {
    null
}
