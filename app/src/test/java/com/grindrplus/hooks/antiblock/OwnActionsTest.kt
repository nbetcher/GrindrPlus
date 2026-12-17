package com.grindrplus.hooks.antiblock

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OwnActionsTest {
    private var now = 1_000_000L

    @Before
    fun setUp() {
        OwnActions.reset()
        OwnActions.clock = { now }
    }

    @After
    fun tearDown() {
        OwnActions.reset()
        OwnActions.clock = { System.nanoTime() / 1_000_000 }
        OwnActions.onPartnersRemoved = null
    }

    @Test
    fun own_explainsDeletedConversationFor60s() {
        val start = now
        OwnActions.noteConversationsDeleted(listOf("1:2"))

        now = start + 59_000
        assertTrue(OwnActions.explains(2, "1:2"))

        now = start + 61_000
        assertFalse(OwnActions.explains(2, "1:2"))
    }

    @Test
    fun own_explainsOwnBlockChange() {
        OwnActions.noteBlockChange("5")
        assertTrue(OwnActions.explains(5, null))
    }

    @Test
    fun own_bulkDeleteExplainsAnything() {
        OwnActions.noteBulkDelete()
        assertTrue(OwnActions.explains(9, "1:9"))
    }

    @Test
    fun own_unrelatedNotExplained() {
        assertFalse(OwnActions.explains(3, "1:3"))
    }

    @Test
    fun own_defaultClockIsMonotonicMillis() {
        OwnActions.clock = { System.nanoTime() / 1_000_000 }
        val first = OwnActions.clock()
        val second = OwnActions.clock()
        assertTrue(second >= first)
    }

    @Test
    fun explainsDelete_knownOwnId_usesPartner() {
        OwnActions.noteBlockChange("5")
        assertTrue(OwnActions.explainsDelete("1:5", 1L))
        assertFalse(OwnActions.explainsDelete("1:6", 1L))
    }

    @Test
    fun explainsDelete_unknownOwnId_acceptsBlockNoteOnEitherNumber() {
        OwnActions.noteBlockChange("5")
        assertTrue(OwnActions.explainsDelete("1:5", null))
        assertTrue(OwnActions.explainsDelete("5:1", null))
        assertFalse(OwnActions.explainsDelete("1:6", null))
    }

    @Test
    fun explainsDelete_unknownOwnId_deleteOfOtherChatDoesNotExplain() {
        // Deleting "1:2" also notes 1 (the user's own id); that must not explain "1:3".
        OwnActions.noteConversationsDeleted(listOf("1:2"))
        assertTrue(OwnActions.explainsDelete("1:2", null))
        assertFalse(OwnActions.explainsDelete("1:3", null))
    }

    @Test
    fun explainsDelete_unknownOwnId_blockNoteExpires() {
        val start = now
        OwnActions.noteBlockChange("5")
        now = start + 61_000
        assertFalse(OwnActions.explainsDelete("1:5", null))
    }

    @Test
    fun removalListener_toldAboutDeletesAndBlocks() {
        val told = mutableListOf<Set<Long>>()
        OwnActions.onPartnersRemoved = { told += it }

        OwnActions.noteConversationsDeleted(listOf("1:2", "1:3"))
        OwnActions.noteBlockChange("7")
        OwnActions.noteBlockChange("not-a-number")
        OwnActions.noteBulkDelete()

        assertEquals(listOf(setOf(1L, 2L, 3L), setOf(7L)), told)
    }

    @Test
    fun removalListener_failureDoesNotLoseNote() {
        OwnActions.onPartnersRemoved = { throw IllegalStateException("boom") }
        OwnActions.noteBlockChange("5")
        assertTrue(OwnActions.explains(5, null))
    }
}
