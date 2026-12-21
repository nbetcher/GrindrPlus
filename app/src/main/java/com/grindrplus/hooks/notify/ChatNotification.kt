package com.grindrplus.hooks.notify

/** One line of a chat notification, without Android types so the rules below can be tested. */
data class ChatLine(
    val text: String,
    val timestamp: Long,
    /** The notification id Grindr gave this message, when known. Grindr's "unsend" refers to it. */
    val messageId: Int?,
    val fromMe: Boolean = false,
)

/** The rules for Grindr's chat notifications. */
object ChatNotification {
    /**
     * The tag Grindr's own chat notifications use. Grindr clears this tag when a chat or the inbox is
     * opened, and posts the "you replied" update under it.
     */
    const val TAG = "notification_chat_message"

    private const val CATEGORY_MESSAGE = "msg"
    private val conversationPattern = Regex("^(\\d+):(\\d+)$")

    /**
     * The conversation a notification is about, or null when it isn't clearly one chat. [senderId] is the sender
     * Grindr recorded on it (absent or "0" when unknown); one that isn't part of the conversation means the two
     * disagree, so nothing is offered rather than risk a reply to the wrong person.
     */
    fun conversationId(category: String?, group: String?, senderId: String?): String? {
        if (category != CATEGORY_MESSAGE || group == null) return null
        val ids = conversationPattern.matchEntire(group)?.destructured?.toList() ?: return null
        val sender = senderId?.trim().orEmpty()
        if (sender.isNotEmpty() && sender != "0" && sender !in ids) return null
        return group
    }

    /** The id Grindr uses for a conversation's notification. */
    fun notificationId(conversationId: String): Int = conversationId.hashCode()

    /** True when [incoming] is already in [history] (the same message can arrive twice). */
    fun alreadyShown(history: List<ChatLine>, incoming: ChatLine): Boolean = history.any {
        !it.fromMe && (
            (it.messageId != null && it.messageId == incoming.messageId) ||
                (it.text == incoming.text && it.timestamp == incoming.timestamp)
            )
    }

    private fun same(a: ChatLine, b: ChatLine): Boolean = a.fromMe == b.fromMe && (
        (a.messageId != null && a.messageId == b.messageId) || (a.text == b.text && a.timestamp == b.timestamp)
        )

    /** Positions in [known] of the lines [current] doesn't have. */
    fun missingFrom(current: List<ChatLine>, known: List<ChatLine>): List<Int> =
        known.indices.filter { i -> current.none { same(it, known[i]) } }

    /**
     * [current] plus the [missing] lines of [known], oldest first, as (is from current, position) pairs. Lines at
     * the same moment keep the order they had.
     */
    fun inOrder(current: List<ChatLine>, known: List<ChatLine>, missing: List<Int>): List<Pair<Boolean, Int>> =
        (current.indices.map { true to it } + missing.map { false to it })
            .sortedBy { (isCurrent, i) -> if (isCurrent) current[i].timestamp else known[i].timestamp }

    /** What to do with a conversation's notification when one of its messages is unsent. */
    sealed interface Unsend {
        /** The message isn't in this notification. */
        object NotHere : Unsend

        /** Nothing else from the other person is left, so the whole notification goes. */
        object RemoveAll : Unsend

        /** Only the lines at these positions stay. */
        data class Keep(val positions: List<Int>) : Unsend
    }

    fun unsend(lines: List<ChatLine>, messageId: Int): Unsend {
        if (lines.none { it.messageId == messageId }) return Unsend.NotHere
        val kept = lines.indices.filter { lines[it].messageId != messageId }
        return if (kept.none { !lines[it].fromMe }) Unsend.RemoveAll else Unsend.Keep(kept)
    }
}

/**
 * Works out whether a reply went through. Grindr reports a rejected reply only in its log, but it posts the updated
 * notification just before finishing one that was accepted; a reply that finishes without that update didn't
 * get through.
 */
class ReplyTracker {
    private class State(var running: Int = 0, var confirmed: Int = 0)

    private val states = HashMap<String, State>()

    @Synchronized
    fun begin(conversationId: String) {
        states.getOrPut(conversationId) { State() }.running++
    }

    /** Grindr posted the "you replied" update. Ignored when no reply is being sent. */
    @Synchronized
    fun confirm(conversationId: String) {
        states[conversationId]?.let { it.confirmed++ }
    }

    /** A reply finished. True when it was confirmed. */
    @Synchronized
    fun finish(conversationId: String): Boolean {
        val state = states[conversationId] ?: return false
        val ok = state.confirmed > 0
        if (ok) state.confirmed--
        if (--state.running <= 0) states.remove(conversationId)
        return ok
    }
}
