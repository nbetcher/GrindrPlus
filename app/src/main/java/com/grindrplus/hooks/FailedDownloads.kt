package com.grindrplus.hooks

import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers downloads that failed, so the same link isn't asked for again on every redraw. The same
 * link may be tried again after [waitMs]; a new link for the same item at once.
 *
 * No Android types: the caller supplies the clock (the hook uses `SystemClock.elapsedRealtime()`).
 */
class FailedDownloads<K : Any>(private val waitMs: Long) {
    private class Failed(val url: String, val until: Long)

    private val failed = ConcurrentHashMap<K, Failed>()

    fun mayTry(key: K, url: String, nowMs: Long): Boolean {
        val last = failed[key] ?: return true
        return last.url != url || nowMs >= last.until
    }

    fun onFailure(key: K, url: String, nowMs: Long) {
        failed[key] = Failed(url, nowMs + waitMs)
    }

    fun onSuccess(key: K) {
        failed.remove(key)
    }
}
