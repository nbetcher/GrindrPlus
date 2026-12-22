package com.grindrplus.hooks.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class RefusalsTest {
    private var now = 1_000L
    private val refusals = Refusals(sameMs = 1_500L, maxRefs = 3) { now }

    @Test
    fun aRetryOfTheSameMessageCountsAgain() {
        assertEquals(Refusal.FIRST, refusals.note("a"))
        now += 1_500
        assertEquals(Refusal.RETRIED, refusals.note("a"))
        now += 60_000
        assertEquals(Refusal.RETRIED, refusals.note("a"))
    }

    @Test
    fun oneRefusalSeenTwiceCountsOnce() {
        assertEquals(Refusal.FIRST, refusals.note("a"))
        now += 1_000
        assertEquals(Refusal.SAME, refusals.note("a"))
        now += 500 // counted from the first time, not from the last
        assertEquals(Refusal.RETRIED, refusals.note("a"))
    }

    @Test
    fun messagesAreCountedByThemselvesAndTheOldestIsForgotten() {
        for (ref in listOf("a", "b", "c", "d")) assertEquals(Refusal.FIRST, refusals.note(ref))
        now += 5_000
        assertEquals(Refusal.RETRIED, refusals.note("d"))
        assertEquals(Refusal.FIRST, refusals.note("a"))
    }
}
