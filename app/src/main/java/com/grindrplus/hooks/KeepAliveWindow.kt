package com.grindrplus.hooks

/**
 * Deadline gate for the WebSocket keep-alive window.
 *
 * [openFor] arms it, [remaining] tells how long is left, [isOpen] is true until the deadline; [close]
 * ends it early (the app returned to the foreground). No Android types, so the logic is
 * unit-testable on the JVM: the caller supplies the clock (the hook uses
 * `SystemClock.elapsedRealtime()`, a monotonic clock unaffected by wall-clock changes).
 */
class KeepAliveWindow {
    private var deadlineMs: Long? = null

    /** Open the window until [nowMs] + [durationMs]. A window that is still open keeps its deadline. */
    fun openFor(nowMs: Long, durationMs: Long) {
        if (isOpen(nowMs)) return
        deadlineMs = nowMs + durationMs
    }

    /** Close the window immediately. */
    fun close() {
        deadlineMs = null
    }

    /** Milliseconds left at [nowMs]; 0 when the window is closed or over. */
    fun remaining(nowMs: Long): Long {
        val d = deadlineMs ?: return 0
        return (d - nowMs).coerceAtLeast(0)
    }

    /** True while the window is open at [nowMs] (strictly before the deadline). */
    fun isOpen(nowMs: Long): Boolean {
        val d = deadlineMs ?: return false
        return nowMs < d
    }
}
