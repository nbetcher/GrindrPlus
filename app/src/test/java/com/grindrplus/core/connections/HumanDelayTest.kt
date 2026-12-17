package com.grindrplus.core.connections

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HumanDelayTest {
    private val random = Random(42)

    @Test
    fun jitter_staysWithinBounds() {
        repeat(10_000) {
            val value = HumanDelay.jitter(10_000, random)
            assertTrue("$value out of bounds", value in 8_000..13_000)
        }
    }

    @Test
    fun jitter_medianNearBase() {
        val draws = List(10_000) { HumanDelay.jitter(10_000, random) }.sorted()
        val median = (draws[4_999] + draws[5_000]) / 2
        assertTrue("median $median not near 10000", median in 9_500..10_500)
    }

    @Test
    fun jitter_variesBetweenCalls() {
        val distinct = List(100) { HumanDelay.jitter(10_000, random) }.toSet().size
        assertTrue("only $distinct distinct values", distinct >= 50)
    }
}
