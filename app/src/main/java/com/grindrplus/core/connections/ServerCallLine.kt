package com.grindrplus.core.connections

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

enum class CallPriority { USER, BACKGROUND }

/** What one server call produced: the HTTP status (or -1 when none) and the value for the caller. */
data class CallOutcome<T>(val status: Int, val value: T?)

data class LineTimings(
    val startupHoldMs: Long = 15_000,
    val spacingMs: Long = 2_500,
    val backgroundShelfLifeMs: Long = 60_000,
    val backoffStartMs: Long = 30_000,
    val backoffMaxMs: Long = 600_000
)

/**
 * The single paced line every one of the mod's own calls to Grindr's servers goes through.
 *
 * - One call at a time, on one worker coroutine in [scope].
 * - Held after start until [markAppSettled] (Grindr's first grid load) or [LineTimings.startupHoldMs].
 * - Calls are spaced by [HumanDelay.jitter] of [LineTimings.spacingMs].
 * - USER calls go first and are never dropped. BACKGROUND calls expire after
 *   [LineTimings.backgroundShelfLifeMs], are dropped during a backoff, and merge by dedupe key.
 * - 429/5xx back off (jittered, doubling up to the max). 401 stops the line until [resume].
 *
 * [call] returns `null` when the call was dropped, the line is stopped, or the request threw.
 */
class ServerCallLine(
    private val scope: CoroutineScope,
    private val timings: LineTimings = LineTimings(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default
) {
    private class Entry(
        var priority: CallPriority,
        val dedupeKey: String?,
        val enqueuedAt: Long,
        val request: suspend () -> CallOutcome<*>,
        val result: CompletableDeferred<Any?> = CompletableDeferred()
    )

    private val lock = Any()
    private val pending = ArrayList<Entry>()
    private val byKey = HashMap<String, Entry>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val settled = CompletableDeferred<Unit>()
    private val createdAt = clock()

    private var stopped = false
    private var nextAllowedAt = 0L
    private var backoffUntil = 0L
    private var currentBackoffMs = 0L

    init {
        scope.launch { runWorker() }
    }

    suspend fun <T> call(
        priority: CallPriority,
        dedupeKey: String? = null,
        request: suspend () -> CallOutcome<T>
    ): T? {
        val result: CompletableDeferred<Any?>
        synchronized(lock) {
            if (stopped) return null
            if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null

            val existing = dedupeKey?.let { byKey[it] }
            if (existing != null) {
                // Merge with the pending or running call. A user call lifts a queued
                // background call to user priority so it is no longer droppable.
                if (priority == CallPriority.USER && existing in pending) {
                    existing.priority = CallPriority.USER
                }
                result = existing.result
            } else {
                val entry = Entry(priority, dedupeKey, clock(), request)
                pending.add(entry)
                dedupeKey?.let { byKey[it] = entry }
                result = entry.result
            }
        }
        wake.trySend(Unit)

        @Suppress("UNCHECKED_CAST")
        return result.await() as T?
    }

    /** Grindr's own first grid load came back: end the startup hold early. */
    fun markAppSettled() {
        settled.complete(Unit)
        wake.trySend(Unit)
    }

    /** The session was rebuilt: let calls flow again after a 401. */
    fun resume() {
        synchronized(lock) { stopped = false }
        wake.trySend(Unit)
    }

    private suspend fun runWorker() {
        while (true) {
            try {
                if (!hasRunnable()) {
                    wake.receive()
                    continue
                }

                awaitStartupHold()

                val wait = synchronized(lock) { nextAllowedAt } - clock()
                if (wait > 0) {
                    delay(wait)
                    continue
                }

                val entry = takeNext() ?: continue
                execute(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log("Server line worker error: ${t.message}")
            }
        }
    }

    private fun hasRunnable(): Boolean = synchronized(lock) { !stopped && pending.isNotEmpty() }

    private suspend fun awaitStartupHold() {
        if (settled.isCompleted) return
        val remaining = createdAt + timings.startupHoldMs - clock()
        if (remaining > 0) {
            withTimeoutOrNull(remaining) { settled.await() }
        }
        settled.complete(Unit)
    }

    private fun takeNext(): Entry? {
        val dropped = mutableListOf<Entry>()
        val next = synchronized(lock) {
            if (stopped) return@synchronized null

            val now = clock()
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.priority == CallPriority.BACKGROUND &&
                    now - entry.enqueuedAt > timings.backgroundShelfLifeMs
                ) {
                    iterator.remove()
                    forgetKey(entry)
                    dropped.add(entry)
                }
            }

            val picked = pending.firstOrNull { it.priority == CallPriority.USER }
                ?: pending.firstOrNull()
            picked?.let { pending.remove(it) }
            picked
        }
        dropped.forEach { it.result.complete(null) }
        return next
    }

    private suspend fun execute(entry: Entry) {
        val outcome = try {
            entry.request()
        } catch (e: CancellationException) {
            synchronized(lock) { forgetKey(entry) }
            entry.result.complete(null)
            throw e
        } catch (t: Throwable) {
            log("Server call failed: ${t.message}")
            null
        }

        val status = outcome?.status ?: -1
        val dropped = mutableListOf<Entry>()
        synchronized(lock) {
            forgetKey(entry)
            val now = clock()
            when {
                status == 401 -> {
                    stopped = true
                    dropped.addAll(pending)
                    pending.clear()
                    dropped.forEach { forgetKey(it) }
                    nextAllowedAt = now + HumanDelay.jitter(timings.spacingMs, random)
                }
                status == 429 || status in 500..599 -> {
                    currentBackoffMs = if (currentBackoffMs == 0L) {
                        timings.backoffStartMs
                    } else {
                        (currentBackoffMs * 2).coerceAtMost(timings.backoffMaxMs)
                    }
                    nextAllowedAt = now + HumanDelay.jitter(currentBackoffMs, random)
                    backoffUntil = nextAllowedAt
                    val background = pending.filter { it.priority == CallPriority.BACKGROUND }
                    pending.removeAll(background)
                    background.forEach { forgetKey(it) }
                    dropped.addAll(background)
                }
                else -> {
                    currentBackoffMs = 0L
                    nextAllowedAt = now + HumanDelay.jitter(timings.spacingMs, random)
                }
            }
        }

        when {
            status == 401 -> log("Server answered 401: line stopped until the session is rebuilt")
            status == 429 || status in 500..599 ->
                log("Server answered $status: backing off ${currentBackoffMs / 1000}s")
        }

        entry.result.complete(outcome?.value)
        dropped.forEach { it.result.complete(null) }
    }

    private fun forgetKey(entry: Entry) {
        val key = entry.dedupeKey ?: return
        if (byKey[key] === entry) byKey.remove(key)
    }

    private fun log(message: String) {
        try {
            Logger.w(message, LogSource.HTTP)
        } catch (_: Throwable) {
        }
    }
}
