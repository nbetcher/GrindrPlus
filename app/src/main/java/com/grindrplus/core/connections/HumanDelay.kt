package com.grindrplus.core.connections

import kotlinx.coroutines.delay
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Human-like waits for everything that shows up in account traffic.
 *
 * Timing is steady per install, not the same for every GrindrPlus user:
 * - Each install gets a random seed that is never sent to Grindr ([setSeedSource]; see
 *   [DelaySeed] for where it is read from and kept).
 * - Each call site names its place (for example "serverCall.space"). The place gets its own
 *   pace on this install: `baseMs × factor`, with factor in [0.80, 1.25] ([placeFactor]).
 * - Each wait varies a little around that pace: `× (1 + gaussian × 0.05)`, kept within ±15%
 *   ([waitMs]).
 *
 * Until the seed is resolved (very early start-up) a per-process random seed is used.
 * The seed is never logged. Internal waits (manager timeouts and reconnects) must not use this.
 *
 * The math functions take no Android types so they can be unit-tested on the JVM.
 */
object HumanDelay {
    const val MIN_FACTOR = 0.80
    const val MAX_FACTOR = 1.25
    const val CALL_SIGMA = 0.05
    const val CALL_LIMIT = 0.15

    private val processSeed: Long = Random.Default.nextLong()

    @Volatile
    private var seedSource: (() -> Long?)? = null

    @Volatile
    private var installSeed: Long? = null

    /**
     * Tells HumanDelay where to read this install's seed (see [DelaySeed]). Read lazily on the
     * next wait; once a value comes back, it is kept for the rest of the process. The seed must
     * be a random value that Grindr never sees, so the timing stays unpredictable to it.
     */
    fun setSeedSource(source: () -> Long?) {
        seedSource = source
    }

    /** Clears the source and the cached seed so each test starts fresh. Test-only. */
    internal fun resetForTest() {
        seedSource = null
        installSeed = null
    }

    /**
     * This install's seed, or the per-process fallback while the seed is not yet resolved. The source is asked
     * once: if it has no seed (nothing could be read or written), the per-process seed is kept for the rest of
     * the process instead of reading the disk again on every wait.
     */
    private fun currentSeed(): Long {
        installSeed?.let { return it }
        val source = seedSource ?: return processSeed
        val seed = try {
            source()
        } catch (_: Throwable) {
            null
        } ?: processSeed
        installSeed = seed
        return seed
    }

    /** One wait for [place] on this install, in ms. */
    fun jitter(place: String, baseMs: Long, random: Random = Random.Default): Long =
        jitter(currentSeed(), place, baseMs, random)

    /** One wait for [place] with an explicit [seed]. No Android types; for tests. */
    fun jitter(seed: Long, place: String, baseMs: Long, random: Random): Long =
        waitMs(baseMs, placeFactor(seed, place), gaussian(random))

    /**
     * One jittered value for [place] within ±[maxFraction] of [baseMs], on this install. Fresh each
     * call; a stable per-install lean plus a per-call Gaussian, hard-clamped to ±[maxFraction].
     * Used for the WebSocket keep-alive window.
     */
    fun jitterWithin(place: String, baseMs: Long, maxFraction: Double, random: Random = Random.Default): Long =
        jitterWithin(currentSeed(), place, baseMs, maxFraction, random)

    /** [jitterWithin] with an explicit [seed]. No Android types; for tests. */
    fun jitterWithin(seed: Long, place: String, baseMs: Long, maxFraction: Double, random: Random): Long =
        withinMs(baseMs, leanFactor(seed, place, maxFraction), gaussian(random), maxFraction)

    /** Waits a human-like time for [place]: about `baseMs`, steady on this install. */
    suspend fun pause(place: String, baseMs: Long) {
        val ms = jitter(place, baseMs)
        if (ms > 0) delay(ms)
    }

    /**
     * Pace of [place] on the install with [seed], in [MIN_FACTOR, MAX_FACTOR].
     * A hash of seed and place gives u in [0, 1); u maps log-uniformly onto the range
     * (smooth, and symmetric around 1 since 0.8 × 1.25 = 1).
     */
    fun placeFactor(seed: Long, place: String): Double {
        val bytes = MessageDigest.getInstance("SHA-256").run {
            update(seed.toBytes())
            update(place.toByteArray(Charsets.UTF_8))
            digest()
        }
        val u = (bytes.toLong(0) ushr 11).toDouble() / (1L shl 53).toDouble()
        val lo = ln(MIN_FACTOR)
        val hi = ln(MAX_FACTOR)
        return exp(lo + u * (hi - lo)).coerceIn(MIN_FACTOR, MAX_FACTOR)
    }

    /**
     * One wait: place base = `baseMs × factor`, then `× (1 + gaussian × 0.05)`, kept within
     * ±15% of the place base (bounds rounded inwards so the result never leaves them).
     */
    fun waitMs(baseMs: Long, factor: Double, gaussian: Double): Long {
        if (baseMs <= 0) return 0
        val placeBase = baseMs * factor
        val lower = ceil(placeBase * (1 - CALL_LIMIT)).toLong()
        val upper = floor(placeBase * (1 + CALL_LIMIT)).toLong()
        val raw = (placeBase * (1 + gaussian * CALL_SIGMA)).roundToLong()
        if (lower > upper) return placeBase.roundToLong().coerceAtLeast(0)
        return raw.coerceIn(lower, upper)
    }

    /**
     * Stable per-install lean for [place], in [1 - maxFraction/2, 1 + maxFraction/2]: a hash of
     * seed and place gives u in [0, 1), mapped onto that band. At most half the clamp, so the
     * per-call Gaussian in [withinMs] rarely reaches the ±[maxFraction] edge.
     */
    fun leanFactor(seed: Long, place: String, maxFraction: Double): Double {
        val bytes = MessageDigest.getInstance("SHA-256").run {
            update(seed.toBytes())
            update(place.toByteArray(Charsets.UTF_8))
            update("lean".toByteArray(Charsets.UTF_8))
            digest()
        }
        val u = (bytes.toLong(0) ushr 11).toDouble() / (1L shl 53).toDouble()
        val half = maxFraction / 2.0
        return (1.0 - half + u * maxFraction).coerceIn(1.0 - half, 1.0 + half)
    }

    /**
     * One keep-alive value: `baseMs × lean`, then `× (1 + gaussian × maxFraction/4)`, hard-clamped
     * to ±[maxFraction] of [baseMs] (bounds rounded inwards so the result never leaves them).
     */
    fun withinMs(baseMs: Long, lean: Double, gaussian: Double, maxFraction: Double): Long {
        if (baseMs <= 0) return 0
        val lower = ceil(baseMs * (1 - maxFraction)).toLong()
        val upper = floor(baseMs * (1 + maxFraction)).toLong()
        if (lower > upper) return baseMs.coerceAtLeast(0)
        val raw = (baseMs * lean * (1 + gaussian * (maxFraction / 4.0))).roundToLong()
        return raw.coerceIn(lower, upper)
    }

    // Box-Muller transform: one standard normal draw.
    private fun gaussian(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-12)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun ByteArray.toLong(offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (this[offset + i].toLong() and 0xFF)
        return v
    }

    private fun Long.toBytes(): ByteArray = ByteArray(8) { i -> (this ushr (56 - 8 * i)).toByte() }
}
