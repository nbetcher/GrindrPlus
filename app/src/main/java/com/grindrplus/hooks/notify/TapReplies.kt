package com.grindrplus.hooks.notify

import android.content.SharedPreferences

/**
 * Chats being answered from a tap. Kept on disk: when Grindr is closed while a reply is being sent, Android runs the
 * job again in a new process, which has to know that the reply came from a tap.
 */
class TapReplies(
    private val saved: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private companion object {
        const val KEEP_MS = 7 * 24 * 60 * 60_000L
    }

    /** Written to disk before this returns: the process may end right after. */
    @Synchronized
    fun add(conversationId: String) {
        val edit = saved.edit()
        saved.all.keys.filter { it !in this }.forEach { edit.remove(it) }
        edit.putLong(conversationId, clock()).commit()
    }

    operator fun contains(conversationId: String): Boolean {
        val at = saved.all[conversationId] as? Long ?: return false
        return clock() - at in 0 until KEEP_MS
    }

    fun remove(conversationId: String) {
        saved.edit().remove(conversationId).apply()
    }
}
