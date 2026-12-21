package com.grindrplus.hooks

/**
 * Deadline gate for the WebSocket keep-alive window.
 *
 * [openFor] arms it for [durationMs] from [nowMs]; [isOpen] is true until the deadline; [close]
 * ends it early (the app returned to the foreground). No Android types, so the logic is
 * unit-testable on the JVM — the caller supplies the clock (the hook uses
 * `SystemClock.elapsedRealtime()`, a monotonic clock unaffected by wall-clock changes).
 */
class KeepAliveWindow {
    @Volatile
    private var deadlineMs: Long? = null

    /** Open (or re-open) the window so it stays open until [nowMs] + [durationMs]. */
    fun openFor(nowMs: Long, durationMs: Long) {
        deadlineMs = nowMs + durationMs
    }

    /** Close the window immediately. */
    fun close() {
        deadlineMs = null
    }

    /** True while the window is open at [nowMs] (strictly before the deadline). */
    fun isOpen(nowMs: Long): Boolean {
        val d = deadlineMs ?: return false
        return nowMs < d
    }
}
