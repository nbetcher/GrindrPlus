package com.grindrplus.utils

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.connections.OutboxMessage
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

abstract class Task(
    val id: String,
    val description: String,
    val initialDelayMillis: Long = 30 * 1000, // 30 seconds
    val intervalMillis: Long = 10 * 60 * 1000 // 10 minutes
) {
    private var job: Job? = null

    open val enabledByDefault: Boolean = true

    open var lastError: String? = null
        protected set

    /**
     * Check if the task is enabled in config
     */
    fun isTaskEnabled(): Boolean {
        return Config.isTaskEnabled(id)
    }

    /**
     * Override this method to implement task-specific logic.
     * Return true if the task executed successfully, false otherwise.
     * [priority] is the server-line priority for the task's calls: BACKGROUND for timed
     * runs, USER when the user asked for a run now.
     */
    abstract suspend fun execute(priority: CallPriority = CallPriority.BACKGROUND): Boolean

    /**
     * Start the task if it's enabled in config
     */
    fun start() {
        if (!isTaskEnabled()) {
            logi("Task $id is disabled")
            return
        }

        job = GrindrPlus.taskManager.startPeriodicTask(
            taskId = id,
            initialDelayMillis = initialDelayMillis,
            intervalMillis = intervalMillis,
            action = action@{
                // The task may have been turned off since it was started.
                if (!isTaskEnabled()) {
                    logd("Task $id is disabled, skipping this run")
                    return@action
                }
                val startTime = System.currentTimeMillis()
                try {
                    val success = execute(CallPriority.BACKGROUND)
                    val durationMs = System.currentTimeMillis() - startTime
                    try {
                        GrindrPlus.managerLink.send(
                            OutboxMessage.TaskRun(
                                id, success,
                                if (!success) (lastError ?: "Task returned false") else null,
                                durationMs
                            )
                        )
                    } catch (_: Exception) {}
                    if (success) {
                        logd("Task $id executed successfully")
                    } else {
                        logw("Task $id run was unsuccessful")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val durationMs = System.currentTimeMillis() - startTime
                    try {
                        GrindrPlus.managerLink.send(
                            OutboxMessage.TaskRun(id, false, e.message, durationMs)
                        )
                    } catch (_: Throwable) {}
                    loge("Task $id failed: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
        )

        logi("Task $id started")
    }

    /**
     * Stop the task
     */
    fun stop() {
        job?.let {
            if (GrindrPlus.taskManager.isTaskRunning(id)) {
                GrindrPlus.taskManager.cancelTask(id)
                logi("Task $id stopped")
            }
        }
        job = null
    }

    /**
     * Called when task is first registered
     */
    open fun register() {
        Config.initTaskSettings(
            id,
            description,
            enabledByDefault
        )
    }
}
