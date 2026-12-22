package com.grindrplus.utils

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.TaskScheduler
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.connections.OutboxMessage
import com.grindrplus.tasks.AlwaysOnline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlin.reflect.KClass

class TaskManager(private val scheduler: TaskScheduler? = null) {
    // Tasks are registered from Grindr's thread and reloaded from the manager link's worker.
    private val lock = Any()
    private val tasks = mutableMapOf<KClass<out Task>, Task>()

    fun registerTasks(startTasks: Boolean = true) {
        synchronized(lock) {
            val taskList = createTasks()

            taskList.forEach { task ->
                task.register()
            }

            tasks.clear()
            taskList.forEach { task ->
                tasks[task::class] = task

                if (startTasks && task.isTaskEnabled()) {
                    task.start()
                    Logger.i("Started task: ${task.id}", LogSource.MODULE)
                } else if (!startTasks) {
                    Logger.i("Registered task: ${task.id}", LogSource.MODULE)
                } else {
                    Logger.i("Task ${task.id} is disabled", LogSource.MODULE)
                }
            }
        }
    }

    fun reloadTasks() {
        synchronized(lock) {
            tasks.values.forEach { task -> task.stop() }
            tasks.clear()
            registerTasks()
            Logger.s("Reloaded tasks", LogSource.MODULE)
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Task> getTask(taskClass: KClass<T>): T? {
        return synchronized(lock) { tasks[taskClass] } as? T
    }

    fun toggleTask(taskId: String, enabled: Boolean) {
        synchronized(lock) {
            val task = tasks.values.find { it.id == taskId } ?: return

            Config.setTaskEnabled(taskId, enabled)

            if (enabled) {
                task.start()
            } else {
                task.stop()
            }
        }
    }

    fun stopAllTasks() {
        synchronized(lock) { tasks.values.forEach { it.stop() } }
    }

    fun startPeriodicTask(
        taskId: String,
        initialDelayMillis: Long,
        intervalMillis: Long,
        action: suspend () -> Unit
    ): Job {
        val scheduler = scheduler ?: error("TaskScheduler is not initialized")

        if (scheduler.isTaskRunning(taskId)) {
            scheduler.cancelTask(taskId)
        }

        // Both waits are jittered by the scheduler: first the initial delay, then the
        // interval before each later run.
        return scheduler.periodic(
            name = taskId,
            intervalMs = intervalMillis,
            initialDelayMs = initialDelayMillis,
            action = action
        )
    }

    fun startOnceTask(taskId: String, action: suspend () -> Unit): Job {
        val scheduler = scheduler ?: error("TaskScheduler is not initialized")
        return scheduler.once(taskId, action)
    }

    fun startTaskWithRetry(
        taskId: String,
        retries: Int = 3,
        delayMs: Long = 1000,
        action: suspend () -> Unit
    ): Job {
        val scheduler = scheduler ?: error("TaskScheduler is not initialized")
        return scheduler.withRetry(taskId, retries, delayMs, action)
    }

    fun triggerTask(taskId: String) {
        val task = synchronized(lock) { tasks.values.find { it.id == taskId } } ?: run {
            // Tasks are registered once Grindr has built its own parts.
            Logger.w("Can't run task $taskId yet", LogSource.MODULE)
            GrindrPlus.showToast(android.widget.Toast.LENGTH_LONG, "Still starting, try again in a moment")
            return
        }
        GrindrPlus.executeAsync {
            val startTime = System.currentTimeMillis()
            try {
                Logger.i("Manually triggering task: ${task.id}", LogSource.MODULE)
                // The user asked for this run: its calls must not be dropped like background ones.
                val success = task.execute(CallPriority.USER)
                val durationMs = System.currentTimeMillis() - startTime
                try {
                    GrindrPlus.managerLink.send(
                        OutboxMessage.TaskRun(
                            task.id, success,
                            if (!success) (task.lastError ?: "Task returned false") else null,
                            durationMs
                        )
                    )
                } catch (_: Exception) {}
                if (success) {
                    Logger.s("Manual run of task ${task.id} succeeded", LogSource.MODULE)
                    GrindrPlus.showToast(android.widget.Toast.LENGTH_SHORT, "Task ${task.id} succeeded")
                } else {
                    Logger.w("Manual run of task ${task.id} failed", LogSource.MODULE)
                    GrindrPlus.showToast(android.widget.Toast.LENGTH_LONG, "Task ${task.id} failed. Check logs.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val durationMs = System.currentTimeMillis() - startTime
                try {
                    GrindrPlus.managerLink.send(
                        OutboxMessage.TaskRun(task.id, false, e.message, durationMs)
                    )
                } catch (_: Throwable) {}
                Logger.e("Manual run of task ${task.id} failed with error: ${e.message}", LogSource.MODULE)
                Logger.writeRaw(e.stackTraceToString())
                GrindrPlus.showToast(android.widget.Toast.LENGTH_LONG, "Task ${task.id} failed: ${e.message}")
            }
        }
    }

    fun isTaskRunning(taskId: String): Boolean {
        return scheduler?.isTaskRunning(taskId) ?: false
    }

    fun cancelTask(taskId: String) {
        scheduler?.cancelTask(taskId)
    }

    companion object {
        /** Every task this build has. */
        fun createTasks(): List<Task> = listOf(
            AlwaysOnline(),
        )
    }
}
