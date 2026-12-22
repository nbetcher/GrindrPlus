package com.grindrplus.hooks.notify

import kotlin.math.abs

/** One line of a chat notification, without Android types so the rules below can be tested. */
data class ChatLine(
    val text: String,
    val timestamp: Long,
    /** The notification id Grindr gave this message, when known. Grindr's "unsend" refers to it. */
    val messageId: Int?,
    val fromMe: Boolean = false,
)

/** The rules for Grindr's chat and tap notifications. */
object ChatNotification {
    /**
     * The tag Grindr's own chat notifications use. Grindr clears this tag when a chat or the inbox is
     * opened, and posts the "you replied" update under it.
     */
    const val TAG = "notification_chat_message"

    private const val CATEGORY_MESSAGE = "msg"
    private const val SAME_MESSAGE_MS = 2_000L
    private val tapChannels = setOf("id_grindr_notifications_channel_tap_v2", "id_grindr_notifications_channel_tap")
    private val conversationPattern = Regex("^(\\d+):(\\d+)$")

    /**
     * The conversation a notification is about, or null when it isn't clearly one chat. [senderId] is the sender
     * Grindr recorded on it (absent or "0" when unknown); one that isn't part of the conversation means the two
     * disagree, so nothing is offered rather than risk a reply to the wrong person.
     */
    fun conversationId(category: String?, group: String?, senderId: String?): String? {
        if (category != CATEGORY_MESSAGE || group == null) return null
        val ids = people(group) ?: return null
        val sender = senderId?.trim().orEmpty()
        if (sender.isNotEmpty() && sender != "0" && sender !in ids) return null
        return group
    }

    private fun people(conversationId: String): List<String>? =
        conversationPattern.matchEntire(conversationId)?.destructured?.toList()

    fun isTap(channelId: String?): Boolean = channelId in tapChannels

    /** Grindr's id for the conversation between two people (smaller id first), or null when either is unknown. */
    fun between(ownId: String?, otherId: String?): String? {
        val own = ownId?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val other = otherId?.toLongOrNull()?.takeIf { it > 0 && it != own } ?: return null
        return "${minOf(own, other)}:${maxOf(own, other)}"
    }

    /** The other person in [conversationId], or null when [ownId] isn't in it. */
    fun other(conversationId: String, ownId: String?): String? {
        val ids = people(conversationId) ?: return null
        return if (ownId in ids) ids.firstOrNull { it != ownId } else null
    }

    /** The id Grindr uses for a conversation's notification. */
    fun notificationId(conversationId: String): Int = conversationId.hashCode()

    /**
     * Only the newer format gives a message an id, so the same message in both formats is one line with an id and
     * one without, and their times can differ a little. Two with ids, or two without, are told apart as they are.
     */
    private fun same(a: ChatLine, b: ChatLine): Boolean {
        if (a.fromMe != b.fromMe) return false
        if (a.messageId != null && a.messageId == b.messageId) return true
        if (a.text != b.text) return false
        val acrossFormats = !a.fromMe && (a.messageId == null) != (b.messageId == null)
        return a.timestamp == b.timestamp || (acrossFormats && abs(a.timestamp - b.timestamp) <= SAME_MESSAGE_MS)
    }

    /** Where [incoming] already is in [history] (the same message can arrive twice), or -1. */
    fun positionOf(history: List<ChatLine>, incoming: ChatLine): Int = history.indexOfFirst { same(it, incoming) }

    /**
     * Positions in [lines] to show: everything except a message that is already there. A line of one format stands
     * for at most one line of the other, so the same short text sent twice stays two messages.
     */
    fun withoutRepeats(lines: List<ChatLine>): List<Int> {
        val kept = ArrayList<Int>()
        // For a kept line, the same message in the other format.
        val pairedWith = HashMap<Int, ChatLine>()
        for (i in lines.indices) {
            val line = lines[i]
            fun repeats(other: ChatLine) = (other.messageId == null) == (line.messageId == null) && same(other, line)
            if (kept.any { repeats(lines[it]) || pairedWith[it]?.let(::repeats) == true }) continue
            val otherFormat = kept.firstOrNull { it !in pairedWith && same(lines[it], line) }
            if (otherFormat != null) pairedWith[otherFormat] = line else kept += i
        }
        return kept
    }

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
 * Works out whether each reply went through. Grindr reports a rejected reply only in its log, but it posts the
 * updated notification just before finishing one that was accepted; a reply that finishes without that update
 * didn't get through.
 */
class ReplyTracker {
    /** One reply being sent. */
    class Reply internal constructor(val conversationId: String, val text: String) {
        internal var confirmed = false
    }

    private val running = ArrayList<Reply>()

    @Synchronized
    fun begin(conversationId: String, text: String): Reply = Reply(conversationId, text).also { running += it }

    /**
     * Grindr posted the "you replied" update showing [text]. Belongs to the oldest waiting reply with that text, or,
     * when Grindr shows it differently, to the oldest one waiting. Ignored when no reply is being sent.
     * With [exact], [text] is what was really sent, so another text means another message (one typed in the chat);
     * only when it couldn't be read (empty) is the oldest one taken.
     */
    @Synchronized
    fun confirm(conversationId: String, text: String, exact: Boolean = false) {
        val waiting = running.filter { it.conversationId == conversationId && !it.confirmed }
        val match = waiting.firstOrNull { it.text == text }
            ?: if (exact && text.isNotEmpty()) waiting.firstOrNull { it.text.trim() == text.trim() }
            else waiting.firstOrNull()
        match?.confirmed = true
    }

    /** True while a reply to [conversationId] is being sent. */
    @Synchronized
    fun isRunning(conversationId: String): Boolean = running.any { it.conversationId == conversationId }

    /** [reply] finished. True when it was confirmed. */
    @Synchronized
    fun finish(reply: Reply): Boolean {
        running.remove(reply)
        return reply.confirmed
    }
}
