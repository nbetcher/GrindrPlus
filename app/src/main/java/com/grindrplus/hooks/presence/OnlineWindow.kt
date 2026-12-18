package com.grindrplus.hooks.presence

/**
 * The "is this person online" rule of newer Grindr builds, with the cut-off moved to the user's setting.
 *
 * Newer builds get an "online until" time from the server and show someone as online while the clock is not past
 * it. The server's window is taken to be Grindr's own 10 minutes (what 26.0.1 still worked out in the app), so
 * "online until" minus that window is when the person was last active.
 */
object OnlineWindow {
    /** Grindr's own online window: 10 minutes. */
    const val GRINDR_WINDOW_MS = 600_000L

    /** True when [onlineUntilMs] looks like a real clock time (not, say, a profile id that ended up here). */
    fun isBelievable(onlineUntilMs: Long): Boolean = onlineUntilMs >= 1_000_000_000_000L

    /** Online while [nowMs] is at most [settingMs] past the last active time ([onlineUntilMs] minus [windowMs]). */
    fun isOnline(nowMs: Long, onlineUntilMs: Long, settingMs: Long, windowMs: Long = GRINDR_WINDOW_MS): Boolean =
        nowMs <= onlineUntilMs - windowMs + settingMs
}
