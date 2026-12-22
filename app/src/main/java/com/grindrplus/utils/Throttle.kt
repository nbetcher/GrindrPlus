package com.grindrplus.utils

/** Says yes at most once per [everyMs] for each key. Plain Kotlin, safe from any thread. */
internal class Throttle(private val everyMs: Long, private val clock: () -> Long) {
    private val lastYes = HashMap<String, Long>()

    @Synchronized
    fun allow(key: String = ""): Boolean {
        val now = clock()
        lastYes.values.removeAll { now - it >= everyMs }
        if (key in lastYes) return false
        lastYes[key] = now
        return true
    }
}
