package com.grindrplus.core.connections

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class HumanDelayTest {
    private val random = Random(42)

    // HumanDelay keeps its resolved seed for the process; clear it so tests don't leak into each other.
    @After
    fun clearSeed() = HumanDelay.resetForTest()

    // A couple of fixed install seeds standing in for whatever DelaySeed resolves to.
    private val seedA = 0x0123456789abcdefL
    private val seedB = -0x0123456789abcdefL

    @Test
    fun factor_sameSeedAndPlace_sameFactor() {
        val first = HumanDelay.placeFactor(seedA, "serverCall.space")
        repeat(10) {
            assertEquals(first, HumanDelay.placeFactor(seedA, "serverCall.space"), 0.0)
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
        val places = listOf(
            "serverCall.space", "serverCall.backoff", "serverCall.authPause",
            "albumBackup.download", "import.blocks", "import.favorites", "ownId.retry"
        )
        val factors = places.map { HumanDelay.placeFactor(seedA, it) }
        assertEquals(places.size, factors.toSet().size)
        assertTrue("factors too close: $factors", factors.max() - factors.min() > 0.02)
    }

    @Test
    fun factor_sameBakedSeed_sameFactorsAcrossPlaces() {
        // A seed baked into the app resolves to one Long; every place's pace is fixed by it.
        val baked = DelaySeed.parseSeed(DelaySeed.formatSeed(seedB))!!
        val places = listOf("serverCall.space", "task.sync.interval", "outbox.retry")
        val once = places.map { HumanDelay.placeFactor(baked, it) }
        val again = places.map { HumanDelay.placeFactor(baked, it) }
        assertEquals(once, again)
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
        val placeBase = 10_000 * HumanDelay.placeFactor(seedB, "outbox.retry")
        val draws = List(10_000) { HumanDelay.jitter(seedB, "outbox.retry", 10_000, random) }.sorted()
        val median = (draws[4_999] + draws[5_000]) / 2.0
        assertTrue("median $median not near $placeBase", abs(median - placeBase) < placeBase * 0.01)
        assertTrue("only ${draws.toSet().size} distinct values", draws.toSet().size >= 50)
    }

    @Test
    fun seedSource_resolvedOnceThenCached() {
        var calls = 0
        HumanDelay.setSeedSource { calls++; seedA }
        HumanDelay.jitter("plumbing.place", 1_000, random)
        HumanDelay.jitter("plumbing.place", 1_000, random)
        // The source is read lazily and the resolved seed is then kept for the process.
        assertEquals(1, calls)
    }

    @Test
    fun seedSource_withoutSeed_isAskedOnlyOnce() {
        var calls = 0
        HumanDelay.setSeedSource { calls++; null }
        repeat(5) { HumanDelay.jitter("plumbing.place", 1_000, random) }
        // No seed could be read or written: the per-process seed is kept, and the disk isn't read on every wait.
        assertEquals(1, calls)
    }

    @Test
    fun within_alwaysInsideMaxFraction() {
        repeat(200) {
            val seed = random.nextLong()
            repeat(200) {
                val v = HumanDelay.jitterWithin(seed, "webSocket.keepAlive", 1_800_000, 0.10, random)
                assertTrue("$v outside ±10%", v in 1_620_000L..1_980_000L) // 30 min ±10%
            }
        }
    }

    @Test
    fun within_leanStablePerSeedAndPlace() {
        val a = HumanDelay.leanFactor(seedA, "webSocket.keepAlive", 0.10)
        repeat(10) {
            assertEquals(a, HumanDelay.leanFactor(seedA, "webSocket.keepAlive", 0.10), 0.0)
        }
        assertTrue("lean $a not within ±maxFraction/2", a in 0.95..1.05)
    }

    @Test
    fun within_notEdgePiled_andVaries() {
        val base = 1_800_000L
        val draws = List(10_000) { HumanDelay.jitterWithin(seedB, "webSocket.keepAlive", base, 0.10, random) }
        val atEdge = draws.count { it <= base * 0.9 + 1 || it >= base * 1.1 - 1 }
        assertTrue("too many at the clamp edge: $atEdge", atEdge < draws.size / 20) // < 5%
        assertTrue("only ${draws.toSet().size} distinct values", draws.toSet().size >= 50)
    }

    @Test
    fun within_clampsExtremeGaussian() {
        assertEquals(900L, HumanDelay.withinMs(1_000, 1.0, -100.0, 0.10)) // floor at base-10%
        assertEquals(1_100L, HumanDelay.withinMs(1_000, 1.0, 100.0, 0.10)) // ceil at base+10%
        assertEquals(0L, HumanDelay.withinMs(0, 1.0, 1.0, 0.10))
    }
}
