package com.grindrplus.core.connections

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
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
    val backoffMaxMs: Long = 600_000,
    val authPauseStartMs: Long = 60_000,
    val authPauseMaxMs: Long = 600_000
)

/**
 * The single paced line every one of the mod's own calls to Grindr's servers goes through.
 *
 * - One call at a time, on one worker coroutine in [scope].
 * - Held after start until [markAppSettled] (Grindr's first grid load) or [LineTimings.startupHoldMs].
 * - Calls are spaced by [HumanDelay.jitter] of [LineTimings.spacingMs] (place "serverCall.space";
 *   back-off and 401 pause use "serverCall.backoff" and "serverCall.authPause").
 * - USER calls go first and are never dropped. BACKGROUND calls expire after
 *   [LineTimings.backgroundShelfLifeMs], are dropped during a back-off or a 401 pause, and
 *   merge by dedupe key.
 * - 429/5xx back off (jittered, doubling up to the max).
 * - 401 pauses the line (jittered, starting at [LineTimings.authPauseStartMs] and doubling up
 *   to [LineTimings.authPauseMaxMs]); queued BACKGROUND calls are dropped, USER calls wait.
 *   When the pause ends one call goes out as a probe. [resume], or a login token other than the
 *   refused one, ends the pause at once.
 * - A request that throws (network error, no HTTP answer) is a failed call: normal spacing,
 *   no back-off.
 *
 * [call] returns `null` when the call was dropped or the request threw. A caller that is cancelled while its
 * call still waits takes the call out of the line, unless it has a dedupe key (others may be waiting for it).
 */
class ServerCallLine(
    private val scope: CoroutineScope,
    private val timings: LineTimings = LineTimings(),
    // Monotonic: a change to the phone's clock must not stall or rush the line.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val random: Random = Random.Default,
    /** Grindr's current login token (null when none). Only compared in memory, to notice a new login. */
    private val loginToken: () -> String? = { null }
) {
    private class Entry(
        var priority: CallPriority,
        val dedupeKey: String?,
        val enqueuedAt: Long,
        val request: suspend () -> CallOutcome<*>,
        val result: CompletableDeferred<Any?> = CompletableDeferred()
    )

    private companion object {
        const val TOKEN_CHECK_MS = 5_000L
    }

    private val lock = Any()
    private val pending = ArrayList<Entry>()
    private val byKey = HashMap<String, Entry>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val settled = CompletableDeferred<Unit>()
    private val createdAt = clock()

    // All times below are on [clock]; starting them at [createdAt] keeps the differences
    // safe whatever the monotonic clock's origin is.
    private var nextAllowedAt = createdAt
    private var backoffUntil = createdAt
    private var currentBackoffMs = 0L
    private var authPausedUntil = createdAt
    private var authPaused = false
    private var currentAuthPauseMs = 0L
    /** The login token the server refused with the last 401. */
    private var refusedToken: String? = null
    private var running = false

    init {
        scope.launch { runWorker() }
    }

    /**
     * True when a new call would go out normally: the line is not paused after a 401 and
     * not backing off after a 429/5xx.
     */
    val isAccepting: Boolean
        get() {
            resumeOnNewLogin()
            return synchronized(lock) {
                val now = clock()
                now >= authPausedUntil && now >= backoffUntil
            }
        }

    /**
     * True when a new USER call would go out right now: the start-up hold is over, nothing is queued or
     * running, and no wait of any kind is left. The queue lives only in memory, so a call that has to wait
     * is lost when Grindr is closed.
     */
    val canSendAtOnce: Boolean
        get() {
            resumeOnNewLogin()
            return synchronized(lock) {
                val now = clock()
                val holdOver = settled.isCompleted || now >= createdAt + timings.startupHoldMs
                holdOver && pending.isEmpty() && !running &&
                    now >= nextAllowedAt && now >= authPausedUntil && now >= backoffUntil
            }
        }

    /** True while the line is paused because the server answered 401. */
    val isPausedForAuth: Boolean
        get() {
            resumeOnNewLogin()
            return pausedForAuth()
        }

    private fun pausedForAuth(): Boolean = synchronized(lock) { authPaused && clock() < authPausedUntil }

    /** Ends a 401 pause once Grindr has another login token than the one that was refused. */
    private fun resumeOnNewLogin() {
        if (!pausedForAuth()) return
        val token = loginToken()
        if (!token.isNullOrEmpty() && token != synchronized(lock) { refusedToken }) resume()
    }

    suspend fun <T> call(
        priority: CallPriority,
        dedupeKey: String? = null,
        request: suspend () -> CallOutcome<T>
    ): T? {
        resumeOnNewLogin()
        val result: CompletableDeferred<Any?>
        val own: Entry?
        synchronized(lock) {
            val now = clock()
            if (priority == CallPriority.BACKGROUND && (now < backoffUntil || now < authPausedUntil)) {
                return null
            }

            val existing = dedupeKey?.let { byKey[it] }
            if (existing != null) {
                // Merge with the pending or running call. A user call lifts a queued
                // background call to user priority so it is no longer droppable.
                if (priority == CallPriority.USER && existing in pending) {
                    existing.priority = CallPriority.USER
                }
                result = existing.result
                own = null
            } else {
                val entry = Entry(priority, dedupeKey, now, request)
                pending.add(entry)
                dedupeKey?.let { byKey[it] = entry }
                result = entry.result
                own = entry
            }
        }
        wake.trySend(Unit)

        val value = try {
            result.await()
        } catch (e: CancellationException) {
            if (own != null && dedupeKey == null) synchronized(lock) { pending.remove(own) }
            throw e
        }
        @Suppress("UNCHECKED_CAST")
        return value as T?
    }

    /** Grindr's own first grid load came back: end the startup hold early. */
    fun markAppSettled() {
        settled.complete(Unit)
        wake.trySend(Unit)
    }

    /**
     * The session was rebuilt or Grindr's own authenticated call succeeded: end a 401 pause
     * now. Spacing still applies. The pause length keeps growing until a call is answered
     * with something other than 401.
     */
    fun resume() {
        synchronized(lock) {
            authPaused = false
            authPausedUntil = minOf(authPausedUntil, clock())
        }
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
                resumeOnNewLogin()

                val wait = synchronized(lock) { maxOf(nextAllowedAt, authPausedUntil) } - clock()
                if (wait > 0) {
                    // Woken early by [resume] or a new call: just look again.
                    // During a 401 pause, look at the login token every few seconds too.
                    val step = if (pausedForAuth()) minOf(wait, TOKEN_CHECK_MS) else wait
                    withTimeoutOrNull(step) { wake.receive() }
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

    private fun hasRunnable(): Boolean = synchronized(lock) { pending.isNotEmpty() }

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
            picked?.let {
                pending.remove(it)
                running = true
            }
            picked
        }
        dropped.forEach { it.result.complete(null) }
        return next
    }

    private suspend fun execute(entry: Entry) {
        // Read before sending: by the time a 401 comes back Grindr may already have a new one.
        val token = loginToken()
        val outcome = try {
            entry.request()
        } catch (e: CancellationException) {
            synchronized(lock) {
                running = false
                forgetKey(entry)
            }
            entry.result.complete(null)
            throw e
        } catch (t: Throwable) {
            log("Server call failed: ${t.message}")
            null
        }

        val status = outcome?.status ?: -1
        val dropped = mutableListOf<Entry>()
        var pauseMs = 0L
        synchronized(lock) {
            running = false
            forgetKey(entry)
            val now = clock()
            when {
                status == 401 -> {
                    currentAuthPauseMs = if (currentAuthPauseMs == 0L) {
                        timings.authPauseStartMs
                    } else {
                        (currentAuthPauseMs * 2).coerceAtMost(timings.authPauseMaxMs)
                    }
                    pauseMs = HumanDelay.jitter("serverCall.authPause", currentAuthPauseMs, random)
                    authPaused = true
                    refusedToken = token
                    authPausedUntil = now + pauseMs
                    nextAllowedAt = now + HumanDelay.jitter("serverCall.space", timings.spacingMs, random)
                    dropped.addAll(dropBackground())
                }
                status == 429 || status in 500..599 -> {
                    clearAuthPause()
                    currentBackoffMs = if (currentBackoffMs == 0L) {
                        timings.backoffStartMs
                    } else {
                        (currentBackoffMs * 2).coerceAtMost(timings.backoffMaxMs)
                    }
                    nextAllowedAt = now + HumanDelay.jitter("serverCall.backoff", currentBackoffMs, random)
                    backoffUntil = nextAllowedAt
                    dropped.addAll(dropBackground())
                }
                status < 0 -> {
                    // No HTTP answer (the request threw): a failed call, not a server
                    // signal. Normal spacing; back-off and pause state stay as they were.
                    nextAllowedAt = now + HumanDelay.jitter("serverCall.space", timings.spacingMs, random)
                }
                else -> {
                    clearAuthPause()
                    currentBackoffMs = 0L
                    nextAllowedAt = now + HumanDelay.jitter("serverCall.space", timings.spacingMs, random)
                }
            }
        }

        when {
            status == 401 -> log("Server answered 401: mod calls paused for ${pauseMs / 1000}s")
            status == 429 || status in 500..599 ->
                log("Server answered $status: backing off ${currentBackoffMs / 1000}s")
        }

        entry.result.complete(outcome?.value)
        dropped.forEach { it.result.complete(null) }
    }

    /** Caller holds [lock]. */
    private fun clearAuthPause() {
        authPaused = false
        currentAuthPauseMs = 0L
    }

    /** Caller holds [lock]. Removes every queued BACKGROUND call and returns them. */
    private fun dropBackground(): List<Entry> {
        val background = pending.filter { it.priority == CallPriority.BACKGROUND }
        pending.removeAll(background)
        background.forEach { forgetKey(it) }
        return background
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
