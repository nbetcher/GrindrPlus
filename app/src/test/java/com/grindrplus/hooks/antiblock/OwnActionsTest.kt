package com.grindrplus.hooks.antiblock

import org.junit.After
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
        OwnActions.clock = { System.currentTimeMillis() }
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
}
