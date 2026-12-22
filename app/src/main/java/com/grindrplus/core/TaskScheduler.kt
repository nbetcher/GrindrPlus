package com.grindrplus.core

import com.grindrplus.core.connections.HumanDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class TaskScheduler(private val scope: CoroutineScope) {
    // Touched from the caller's thread and from the jobs themselves.
    private val runningJobs = ConcurrentHashMap<String, Job>()

    /**
     * Runs [action] after a jittered [initialDelayMs], then again after a jittered [intervalMs]
     * (at least a minute, whatever the settings say) each time. Periodic tasks make account traffic, so both waits use [HumanDelay].
     */
    fun periodic(
        name: String,
        intervalMs: Long,
        initialDelayMs: Long = 0,
        action: suspend () -> Unit
    ): Job {
        val job = scope.launch {
            HumanDelay.pause("task.$name.start", initialDelayMs)
            while (true) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Throwable: Xposed reflection failures are Errors, and one escaping
                    // here would crash Grindr.
                    Logger.e("$name failed: ${e.message}", LogSource.MODULE)
                    Logger.writeRaw(e.stackTraceToString())
                }
                HumanDelay.pause("task.$name.interval", intervalMs.coerceAtLeast(MIN_INTERVAL_MS))
            }
        }
        // Never two under one name: the one replaced would run on with nothing left to stop it.
        runningJobs.put(name, job)?.cancel()
        return job
    }

    fun once(name: String, action: suspend () -> Unit): Job {
        val job = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e("$name failed: ${e.message}", LogSource.MODULE)
                Logger.writeRaw(e.stackTraceToString())
            } finally {
                runningJobs.remove(name, coroutineContext.job) // Not the one that replaced this.
            }
        }
        // Never two under one name: the one replaced would run on with nothing left to stop it.
        runningJobs.put(name, job)?.cancel()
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
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (attempt == retries - 1) {
                            // Logged, not rethrown: an uncaught failure here would crash Grindr.
                            Logger.e("$name failed after $retries attempts: ${e.message}", LogSource.MODULE)
                            Logger.writeRaw(e.stackTraceToString())
                        } else {
                            Logger.w("$name retry ${attempt+1}/$retries", LogSource.MODULE)
                            HumanDelay.pause("task.$name.retry", delayMs)
                        }
                    }
                }
            } finally {
                runningJobs.remove(name, coroutineContext.job) // Not the one that replaced this.
            }
        }
        // Never two under one name: the one replaced would run on with nothing left to stop it.
        runningJobs.put(name, job)?.cancel()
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

    private companion object {
        const val MIN_INTERVAL_MS = 60_000L
    }
}
