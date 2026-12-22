package com.grindrplus.hooks.notify

import com.grindrplus.hooks.notify.ChatNotification.Unsend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatNotificationTest {
    private fun conversation(category: String? = "msg", group: String? = "100:200", sender: String? = "200") =
        ChatNotification.conversationId(category, group, sender)

    @Test
    fun chatWithKnownSenderIsRecognised() {
        assertEquals("100:200", conversation())
        assertEquals("100:200", conversation(sender = "100"))
    }

    @Test
    fun unknownSenderStillCounts() {
        assertEquals("100:200", conversation(sender = null))
        assertEquals("100:200", conversation(sender = ""))
        assertEquals("100:200", conversation(sender = "0"))
    }

    @Test
    fun senderOutsideTheConversationIsRefused() {
        assertNull(conversation(sender = "300"))
        // Part of an id is not the id.
        assertNull(conversation(sender = "20"))
    }

    @Test
    fun otherNotificationsAreLeftAlone() {
        assertNull(conversation(group = null))
        assertNull(conversation(group = ""))
        assertNull(conversation(category = "recommendation"))
        assertNull(conversation(category = null))
        assertNull(conversation(group = "promotions"))
        assertNull(conversation(group = "100:"))
        assertNull(conversation(group = "100:200:300"))
    }

    @Test
    fun notificationIdMatchesGrindrs() {
        assertEquals("100:200".hashCode(), ChatNotification.notificationId("100:200"))
    }

    @Test
    fun sameMessageIsShownOnce() {
        val history = listOf(ChatLine("hi", 10, 1), ChatLine("there", 20, null))
        assertTrue(ChatNotification.positionOf(history, ChatLine("changed", 99, 1)) >= 0)
        assertTrue(ChatNotification.positionOf(history, ChatLine("there", 20, 7)) >= 0)
    }

    @Test
    fun repeatedTextIsANewMessage() {
        val history = listOf(ChatLine("hi", 10, 1))
        assertEquals(-1, ChatNotification.positionOf(history, ChatLine("hi", 11, 2)))
    }

    @Test
    fun myOwnReplyNeverHidesTheirMessage() {
        val history = listOf(ChatLine("ok", 10, null, fromMe = true))
        assertEquals(-1, ChatNotification.positionOf(history, ChatLine("ok", 10, 2)))
    }

    @Test
    fun unknownIdsAreNotTheSameMessage() {
        val history = listOf(ChatLine("a", 10, null))
        assertEquals(-1, ChatNotification.positionOf(history, ChatLine("b", 11, null)))
    }

    @Test
    fun messageThatArrivedMeanwhileIsKept() {
        // My reply was added to a copy made before "second" arrived.
        val known = listOf(ChatLine("first", 1, 5), ChatLine("second", 2, 6))
        val current = listOf(ChatLine("first", 1, 5), ChatLine("mine", 3, null, fromMe = true))
        val missing = ChatNotification.missingFrom(current, known)
        assertEquals(listOf(1), missing)
        assertEquals(
            listOf(true to 0, false to 1, true to 1),
            ChatNotification.inOrder(current, known, missing)
        )
    }

    @Test
    fun nothingIsMissingFromAnUpToDateNotification() {
        val known = listOf(ChatLine("first", 1, 5))
        assertEquals(emptyList<Int>(), ChatNotification.missingFrom(known + ChatLine("next", 2, null), known))
        assertEquals(emptyList<Int>(), ChatNotification.missingFrom(emptyList(), emptyList()))
    }

    @Test
    fun theirTextDoesNotStandInForMyReply() {
        val known = listOf(ChatLine("ok", 1, null, fromMe = true))
        assertEquals(listOf(0), ChatNotification.missingFrom(listOf(ChatLine("ok", 1, 5)), known))
    }

    @Test
    fun sameMessageInBothFormatsIsShownOnce() {
        val lines = listOf(ChatLine("hi", 1_000, 5), ChatLine("hi", 3_000, null), ChatLine("yo", 4_000, null))
        assertEquals(listOf(0, 2), ChatNotification.withoutRepeats(lines))
        assertTrue(ChatNotification.positionOf(listOf(ChatLine("hi", 3_000, null)), ChatLine("hi", 1_000, 5)) >= 0)
    }

    @Test
    fun sameShortTextTwiceStaysTwoMessages() {
        val lines = listOf(ChatLine("?", 1_000, 5), ChatLine("?", 1_200, null), ChatLine("?", 2_500, null))
        assertEquals(listOf(0, 2), ChatNotification.withoutRepeats(lines))
    }

    @Test
    fun exactRepeatOfAPairedLineIsDropped() {
        val inOlder = ChatLine("?", 1_200, null)
        assertEquals(listOf(0), ChatNotification.withoutRepeats(listOf(ChatLine("?", 1_000, 5), inOlder, inOlder)))
        val inNewer = ChatLine("?", 1_000, 5)
        assertEquals(listOf(0), ChatNotification.withoutRepeats(listOf(ChatLine("?", 1_200, null), inNewer, inNewer)))
    }

    @Test
    fun oncePairedAnotherIdIsANewMessage() {
        // "hi" came without an id, was paired with 5, and now a second "hi" arrives.
        val history = listOf(ChatLine("hi", 1_000, 5))
        assertEquals(-1, ChatNotification.positionOf(history, ChatLine("hi", 1_500, 6)))
    }

    @Test
    fun reallySayingItTwiceIsShownTwice() {
        fun shown(vararg lines: ChatLine) = ChatNotification.withoutRepeats(lines.toList())
        // Same format: different ids, or different times.
        assertEquals(listOf(0, 1), shown(ChatLine("hi", 1_000, 5), ChatLine("hi", 2_000, 6)))
        assertEquals(listOf(0, 1), shown(ChatLine("hi", 1_000, null), ChatLine("hi", 2_000, null)))
        // Across formats, but too far apart.
        assertEquals(listOf(0, 1), shown(ChatLine("hi", 1_000, 5), ChatLine("hi", 60_000, null)))
    }

    @Test
    fun conversationIdPutsTheSmallerNumberFirst() {
        assertEquals("20:100", ChatNotification.between("100", "20"))
        assertEquals("20:100", ChatNotification.between("20", "100"))
    }

    @Test
    fun noConversationWithoutTwoPeople() {
        for (bad in listOf(null, "", "0", "-5", "abc")) {
            assertNull(ChatNotification.between("100", bad))
            assertNull(ChatNotification.between(bad, "100"))
        }
        assertNull(ChatNotification.between("100", "100"))
    }

    @Test
    fun otherPersonIsFoundOnlyInMyOwnChats() {
        assertEquals("200", ChatNotification.other("100:200", "100"))
        assertEquals("100", ChatNotification.other("100:200", "200"))
        assertNull(ChatNotification.other("100:200", "300"))
        assertNull(ChatNotification.other("100:200", null))
        assertNull(ChatNotification.other("nonsense", "100"))
    }

    @Test
    fun tapsAreKnownByTheirChannel() {
        assertTrue(ChatNotification.isTap("id_grindr_notifications_channel_tap_v2"))
        assertFalse(ChatNotification.isTap("id_grindr_notifications_channel_individual_v2"))
        assertFalse(ChatNotification.isTap(null))
    }

    @Test
    fun unsendingTheOnlyMessageRemovesTheNotification() {
        assertEquals(Unsend.RemoveAll, ChatNotification.unsend(listOf(ChatLine("a", 1, 5)), 5))
        // My reply alone is no reason to keep it.
        val replied = listOf(ChatLine("a", 1, 5), ChatLine("mine", 2, null, fromMe = true))
        assertEquals(Unsend.RemoveAll, ChatNotification.unsend(replied, 5))
    }

    @Test
    fun unsendingOneOfSeveralKeepsTheRest() {
        val lines = listOf(ChatLine("a", 1, 5), ChatLine("mine", 2, null, fromMe = true), ChatLine("b", 3, 6))
        assertEquals(Unsend.Keep(listOf(1, 2)), ChatNotification.unsend(lines, 5))
    }

    @Test
    fun unsendingAnUnknownMessageChangesNothing() {
        assertEquals(Unsend.NotHere, ChatNotification.unsend(listOf(ChatLine("a", 1, 5)), 9))
        assertEquals(Unsend.NotHere, ChatNotification.unsend(emptyList(), 9))
    }
}

class ReplyTrackerTest {
    private val t = ReplyTracker()

    @Test
    fun confirmedReplyWentThrough() {
        val reply = t.begin("a", "hi")
        t.confirm("a", "hi")
        assertTrue(t.finish(reply))
    }

    @Test
    fun unconfirmedReplyFailed() {
        assertFalse(t.finish(t.begin("a", "hi")))
    }

    @Test
    fun conversationsDoNotMix() {
        val a = t.begin("a", "hi")
        val b = t.begin("b", "hi")
        t.confirm("b", "hi")
        assertFalse(t.finish(a))
        assertTrue(t.finish(b))
    }

    @Test
    fun failureIsReportedForTheReplyThatFailed() {
        val first = t.begin("a", "one")
        val second = t.begin("a", "two")
        t.confirm("a", "one")
        // The failed one finishes first.
        assertFalse(t.finish(second))
        assertTrue(t.finish(first))
    }

    @Test
    fun sameTextTwiceCountsTwice() {
        val first = t.begin("a", "ok")
        val second = t.begin("a", "ok")
        t.confirm("a", "ok")
        assertTrue(t.finish(first))
        assertFalse(t.finish(second))
    }

    @Test
    fun textShownDifferentlyStillCounts() {
        val reply = t.begin("a", " hi ")
        t.confirm("a", "hi")
        assertTrue(t.finish(reply))
    }

    @Test
    fun strayConfirmationDoesNotHideALaterFailure() {
        t.confirm("a", "hi")
        assertFalse(t.finish(t.begin("a", "hi")))
    }

    @Test
    fun anotherMessageSentMeanwhileDoesNotConfirmAReply() {
        val reply = t.begin("a", "one")
        t.confirm("a", "two", exact = true)
        assertFalse(t.finish(reply))
    }

    @Test
    fun exactConfirmationStillMatches() {
        val same = t.begin("a", " one ")
        t.confirm("a", "one", exact = true)
        assertTrue(t.finish(same))
        // The sent text couldn't be read.
        val unread = t.begin("a", "one")
        t.confirm("a", "", exact = true)
        assertTrue(t.finish(unread))
    }

    @Test
    fun aReplyRunsUntilItIsFinished() {
        assertFalse(t.isRunning("a"))
        val reply = t.begin("a", "hi")
        assertTrue(t.isRunning("a"))
        assertFalse(t.isRunning("b"))
        t.finish(reply)
        assertFalse(t.isRunning("a"))
    }
}
