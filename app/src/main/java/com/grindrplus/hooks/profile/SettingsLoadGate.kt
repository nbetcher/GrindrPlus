package com.grindrplus.hooks.profile

/**
 * Decides when Grindr's account settings are asked for: until they have arrived once for the account in use, with
 * at least [retryMs] between two tries. Plain Kotlin, safe from any thread.
 */
internal class SettingsLoadGate(
    private val clock: () -> Long,
    private val retryMs: Long = 60_000L,
    /** A load that has given no answer for this long no longer counts as running. */
    private val stuckMs: Long = 5 * 60_000L,
) {
    private var loadedFor: String? = null
    private var triedFor: String? = null
    private var triedAt = 0L
    private var running = false

    /** True when the caller should start a load for [account] now. */
    @Synchronized
    fun start(account: String?): Boolean {
        if (account == null || account == loadedFor) return false
        if (account == triedFor) {
            val since = clock() - triedAt
            if (since < retryMs || (running && since < stuckMs)) return false
        }
        triedFor = account
        triedAt = clock()
        running = true
        return true
    }

    /** The load for [account] ended, well or not. */
    @Synchronized
    fun finished(account: String?) {
        if (account == triedFor) running = false
    }

    /** The settings of [account] arrived. */
    @Synchronized
    fun loaded(account: String?) {
        if (account != null) loadedFor = account
    }
}
