package com.grindrplus.core

import com.grindrplus.core.connections.HumanDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class TaskScheduler(private val scope: CoroutineScope) {
    private val runningJobs = mutableMapOf<String, Job>()

    /**
     * Runs [action] after a jittered [initialDelayMs], then again after a jittered [intervalMs]
     * each time. Periodic tasks make account traffic, so both waits use [HumanDelay].
     */
    fun periodic(
        name: String,
        intervalMs: Long,
        initialDelayMs: Long = 0,
        action: suspend () -> Unit
    ): Job {
        val job = scope.launch {
            HumanDelay.pause(initialDelayMs)
            while (true) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e("$name failed: ${e.message}", LogSource.MODULE)
                    Logger.writeRaw(e.stackTraceToString())
                }
                HumanDelay.pause(intervalMs)
            }
        }
        runningJobs[name] = job
        return job
    }

    fun once(name: String, action: suspend () -> Unit): Job {
        val job = scope.launch {
            try {
                action()
            } catch (e: Exception) {
                Logger.e("$name failed: ${e.message}", LogSource.MODULE)
                Logger.writeRaw(e.stackTraceToString())
            } finally {
                runningJobs.remove(name)
            }
        }
        runningJobs[name] = job
        return job
    }

    fun withRetry(
        name: String,
        retries: Int = 3,
        delayMs: Long = 1000,
        action: suspend () -> Unit
    ): Job {
        val job = scope.launch {
            try {
                repeat(retries) { attempt ->
                    try {
                        action()
                        return@launch
                    } catch (e: Exception) {
                        if (attempt == retries - 1) {
                            Logger.e("$name failed after $retries attempts", LogSource.MODULE)
                            Logger.writeRaw(e.stackTraceToString())
                            throw e
                        } else {
                            Logger.w("$name retry ${attempt+1}/$retries", LogSource.MODULE)
                            HumanDelay.pause(delayMs)
                        }
                    }
                }
            } finally {
                runningJobs.remove(name)
            }
        }
        runningJobs[name] = job
        return job
    }

    fun isTaskRunning(name: String): Boolean {
        return runningJobs[name]?.isActive == true
    }

    fun cancelTask(name: String) {
        runningJobs[name]?.cancel()
        runningJobs.remove(name)
    }

    fun cancelAllTasks() {
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
    }
}