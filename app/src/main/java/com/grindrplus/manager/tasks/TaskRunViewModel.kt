package com.grindrplus.manager.tasks

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.manager.ui.components.FilterTimeRange
import com.grindrplus.manager.ui.components.TaskLogFilters
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.FileOperationHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.grindrplus.core.Config
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TaskRunViewModel : ViewModel() {
    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** True when the history couldn't be read: an empty list then doesn't mean "no runs". */
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    private val _events = MutableStateFlow<List<TaskRunEvent>>(emptyList())
    val events: StateFlow<List<TaskRunEvent>> = _events.asStateFlow()

    private val _filters = MutableStateFlow(TaskLogFilters())
    val filters: StateFlow<TaskLogFilters> = _filters.asStateFlow()

    private val _filteredEvents = MutableStateFlow<List<TaskRunEvent>>(emptyList())
    val filteredEvents: StateFlow<List<TaskRunEvent>> = _filteredEvents.asStateFlow()

    private val _taskHealthScores = MutableStateFlow<List<TaskHealth>>(emptyList())
    val taskHealthScores: StateFlow<List<TaskHealth>> = _taskHealthScores.asStateFlow()

    /** The apps from the history that are still on the phone; a removed clone gets no score. */
    @Volatile
    private var installedPackages: Set<String> = emptySet()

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
                if (event.success) currentFilters.showSuccess else currentFilters.showFailures
            }
            .applyTimeFilter(currentFilters.timeRange)
        
        calculateHealthScores()
    }

    private fun calculateHealthScores() {
        val now = System.currentTimeMillis()
        _taskHealthScores.value = _events.value
            .groupBy { it.packageName to it.taskId }
            .mapNotNull { (app, runs) ->
                val (packageName, taskId) = app
                if (packageName !in installedPackages) return@mapNotNull null

                val expectedIntervalMs = when (taskId) {
                    "Always Online" ->
                        // Same limits as the task itself uses.
                        (Config.getForPackage(packageName, "always_online_interval_mins", 15) as Number)
                            .toLong().coerceIn(1, 1440) * 60 * 1000
                    else -> 10 * 60 * 1000L
                }
                taskHealth(runs, expectedIntervalMs, now, Config.isTaskEnabled(taskId, packageName))
                    ?.let { TaskHealth(taskId, packageName, it) }
            }
    }

    fun updateFilters(newFilters: TaskLogFilters) {
        _filters.value = newFilters
    }

    fun loadRuns(context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = _events.value.isEmpty()
            try {
                val runsArray = GrindrPlus.bridgeClient.getTaskRuns()
                _loadFailed.value = runsArray == null
                if (runsArray == null) return@launch

                val runsList = mutableListOf<TaskRunEvent>()
                var skipped = 0

                for (i in 0 until runsArray.length()) {
                    // One damaged record must not hide all the others.
                    val run = runsArray.optJSONObject(i)?.let(::readTaskRun)
                    if (run == null) skipped++ else runsList.add(run)
                }
                if (skipped > 0) Logger.w("Skipped $skipped unreadable task runs", LogSource.MANAGER)

                runsList.sortByDescending { it.timestamp }
                installedPackages = runsList.map { it.packageName }.distinct()
                    .filter { AppCloneUtils.isInstalled(appContext, it) }.toSet()
                _events.value = runsList
                // Again even when nothing new came in: "24h" and the scores depend on the time
                // too. On the main thread, like the collectors above.
                withContext(Dispatchers.Main) { applyFilters() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _loadFailed.value = true
                Logger.e("Failed to load task runs: ${e.message}", LogSource.MANAGER)
                Logger.writeRaw(e.stackTraceToString())
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun clearRuns(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                GrindrPlus.bridgeClient.clearTaskRuns()
                loadRuns(context)
            } catch (e: Exception) {
                Logger.e("Failed to clear task runs: ${e.message}", LogSource.MANAGER)
                Logger.writeRaw(e.stackTraceToString())
            }
        }
    }

    fun exportRunsJson(): String {
        // With a filter set, export what it matches, even if that is nothing.
        val runsToExport = if (_filters.value.isActive) _filteredEvents.value else _events.value
        val jsonArray = JSONArray()

        runsToExport.forEach { run ->
            val jsonObject = JSONObject()
            jsonObject.put("taskId", run.taskId)
            jsonObject.put("success", run.success)
            jsonObject.put("error", run.error ?: JSONObject.NULL)
            jsonObject.put("timestamp", run.timestamp)
            jsonObject.put("durationMs", run.durationMs)
            jsonObject.put("packageName", run.packageName)
            jsonArray.put(jsonObject)
        }

        return jsonArray.toString(4)
    }

    fun exportRunsToFile(context: Context) {
        val jsonContent = exportRunsJson()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "task_runs_$timestamp.json"
        val appContext = context.applicationContext
        FileOperationHandler.exportFile(filename, jsonContent) { saved ->
            Toast.makeText(appContext, if (saved) "Saved" else "Not saved", Toast.LENGTH_SHORT).show()
        }
    }
}

/** One stored task run, or null when a field that matters is missing. */
internal fun readTaskRun(json: JSONObject): TaskRunEvent? = try {
    TaskRunEvent(
        taskId = json.getString("taskId"),
        success = json.getBoolean("success"),
        error = if (json.isNull("error")) null else json.optString("error"),
        timestamp = json.getLong("timestamp"),
        durationMs = json.optLong("durationMs"),
        // Older records don't say which app they came from.
        packageName = json.optString("packageName").ifEmpty { GRINDR_PACKAGE_NAME }
    )
} catch (_: JSONException) {
    null
}

private const val HEALTH_WINDOW_MS = 24 * 60 * 60 * 1000L

/**
 * How well one task ran in the last 24 hours, from 0 to 1: how regular its runs were times the
 * share that succeeded. Null when it is switched off and didn't run in that time.
 *
 * Gaps count by their length, so a stop of 12 hours isn't hidden by many good short gaps. While
 * the task is on, the time since the last run is a gap too. A task that runs about once a day is
 * looked at for as long as its next run may take, or it would be at 0 while it is on time.
 */
internal fun taskHealth(
    runs: List<TaskRunEvent>,
    expectedIntervalMs: Long,
    now: Long,
    enabled: Boolean
): Float? {
    val windowMs = maxOf(HEALTH_WINDOW_MS, onTimeLimitMs(expectedIntervalMs))
    val recent = runs.filter { it.timestamp in (now - windowMs)..now }.sortedBy { it.timestamp }
    if (recent.isEmpty()) return if (enabled) 0f else null

    val runTimes = recent.map { it.timestamp }
    val times = if (enabled) runTimes + now else runTimes
    val gaps = times.zipWithNext { earlier, later -> later - earlier }.filter { it > 0 }
    val regularity =
        if (gaps.isEmpty()) 1.0
        else gaps.sumOf { it * runGapScore(it, expectedIntervalMs) } / gaps.sum()

    return (regularity * recent.count { it.success } / recent.size).toFloat()
}

/**
 * Score for one gap between two runs: 1.0 when on time, lower when late.
 * Tasks wait longer or shorter than their interval on purpose ([HumanDelay]), so the longest
 * such wait (plus 10 s for the run itself) counts as on time.
 */
internal fun runGapScore(diffMs: Long, expectedIntervalMs: Long): Double {
    if (diffMs <= 0 || expectedIntervalMs <= 0) return 1.0
    val limitMs = onTimeLimitMs(expectedIntervalMs)
    val ratio = if (diffMs <= limitMs) 1.0 else limitMs.toDouble() / diffMs.toDouble()
    return ratio.coerceIn(0.0, 1.0)
}

private fun onTimeLimitMs(expectedIntervalMs: Long): Long =
    (expectedIntervalMs * HumanDelay.MAX_FACTOR * (1 + HumanDelay.CALL_LIMIT)).toLong() + 10_000

private fun List<TaskRunEvent>.applyTimeFilter(timeRange: FilterTimeRange): List<TaskRunEvent> {
    if (timeRange == FilterTimeRange.ALL_TIME) return this

    val currentTime = System.currentTimeMillis()
    val cutoffTime = when (timeRange) {
        FilterTimeRange.LAST_24H -> currentTime - (24 * 60 * 60 * 1000)
        FilterTimeRange.LAST_WEEK -> currentTime - (7 * 24 * 60 * 60 * 1000)
        FilterTimeRange.LAST_MONTH -> currentTime - (30L * 24 * 60 * 60 * 1000)
        else -> 0
    }

    return this.filter { it.timestamp >= cutoffTime }
}
