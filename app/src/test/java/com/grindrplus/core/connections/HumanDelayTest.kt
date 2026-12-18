package com.grindrplus.core.connections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class HumanDelayTest {
    private val random = Random(42)

    @Test
    fun factor_sameSeedAndPlace_sameFactor() {
        val seed = HumanDelay.seedFor("0123456789abcdef")
        val first = HumanDelay.placeFactor(seed, "serverCall.space")
        repeat(10) {
            assertEquals(first, HumanDelay.placeFactor(seed, "serverCall.space"), 0.0)
        }
    }

    @Test
    fun factor_differentSeeds_spreadAcrossRange() {
        val factors = List(2_000) { HumanDelay.placeFactor(random.nextLong(), "serverCall.space") }
        factors.forEach { assertTrue("$it out of range", it in 0.80..1.25) }
        // Spread: low and high ends both reached, and every tenth of the range is used.
        assertTrue("min ${factors.min()}", factors.min() < 0.82)
        assertTrue("max ${factors.max()}", factors.max() > 1.22)
        val buckets = factors.map { ((it - 0.80) / 0.45 * 10).toInt().coerceIn(0, 9) }.toSet()
        assertEquals(10, buckets.size)
    }

    @Test
    fun factor_differentPlacesOnOneInstall_differ() {
        val seed = HumanDelay.seedFor("0123456789abcdef")
        val places = listOf(
            "serverCall.space", "serverCall.backoff", "serverCall.authPause",
            "albumBackup.download", "import.blocks", "import.favorites", "ownId.retry"
        )
        val factors = places.map { HumanDelay.placeFactor(seed, it) }
        assertEquals(places.size, factors.toSet().size)
        assertTrue("factors too close: $factors", factors.max() - factors.min() > 0.02)
    }

    @Test
    fun wait_staysWithin15PercentOfPlaceBase() {
        repeat(200) {
            val seed = random.nextLong()
            val factor = HumanDelay.placeFactor(seed, "serverCall.space")
            val placeBase = 10_000 * factor
            repeat(200) {
                val value = HumanDelay.jitter(seed, "serverCall.space", 10_000, random)
                assertTrue(
                    "$value outside ±15% of $placeBase",
                    value >= placeBase * 0.85 - 1e-6 && value <= placeBase * 1.15 + 1e-6
                )
            }
        }
    }

    @Test
    fun wait_clampsExtremeGaussian() {
        assertTrue(HumanDelay.waitMs(10_000, 1.0, -100.0) in 8_500L..8_501L)
        assertTrue(HumanDelay.waitMs(10_000, 1.0, 100.0) in 11_499L..11_500L)
        assertEquals(10_000L, HumanDelay.waitMs(10_000, 1.0, 0.0))
        assertEquals(0L, HumanDelay.waitMs(0, 1.0, 1.0))
        assertEquals(0L, HumanDelay.waitMs(-5, 1.0, 1.0))
    }

    @Test
    fun wait_clustersNearPlaceBase_andVariesPerCall() {
        val seed = HumanDelay.seedFor("fedcba9876543210")
        val placeBase = 10_000 * HumanDelay.placeFactor(seed, "outbox.retry")
        val draws = List(10_000) { HumanDelay.jitter(seed, "outbox.retry", 10_000, random) }.sorted()
        val median = (draws[4_999] + draws[5_000]) / 2.0
        assertTrue("median $median not near $placeBase", abs(median - placeBase) < placeBase * 0.01)
        assertTrue("only ${draws.toSet().size} distinct values", draws.toSet().size >= 50)
    }

    @Test
    fun seed_stableForSameId() {
        assertEquals(HumanDelay.seedFor("0123456789abcdef"), HumanDelay.seedFor("0123456789abcdef"))
    }

    @Test
    fun seed_differsForDifferentIds() {
        val ids = List(1_000) { i -> "%016x".format(i.toLong() * 7_919 + 12_345) }
        val seeds = ids.map { HumanDelay.seedFor(it) }
        assertEquals(ids.size, seeds.toSet().size)
        assertNotEquals(HumanDelay.seedFor("a"), HumanDelay.seedFor("b"))
    }

    @Test
    fun seed_knownValue() {
        // Pins the mapping: SHA-256("grindrplus-delay-v1:abc"), first 8 bytes big-endian.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("grindrplus-delay-v1:abc".toByteArray(Charsets.UTF_8))
        val expected = digest.take(8).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        assertEquals(expected, HumanDelay.seedFor("abc"))
    }
}
