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
 * - Each install gets a seed from the Android ID Grindr sees ([seedFor]).
 * - Each call site names its place (for example "serverCall.space"). The place gets its own
 *   pace on this install: `baseMs × factor`, with factor in [0.80, 1.25] ([placeFactor]).
 * - Each wait varies a little around that pace: `× (1 + gaussian × 0.05)`, kept within ±15%
 *   ([waitMs]).
 *
 * Until the Android ID is known (very early start-up) a per-process random seed is used.
 * The ID and the seed are never logged. Internal waits (manager timeouts and reconnects) must
 * not use this.
 *
 * The math functions take no Android types so they can be unit-tested on the JVM.
 */
object HumanDelay {
    const val MIN_FACTOR = 0.80
    const val MAX_FACTOR = 1.25
    const val CALL_SIGMA = 0.05
    const val CALL_LIMIT = 0.15

    private const val SEED_PREFIX = "grindrplus-delay-v1:"

    private val processSeed: Long = Random.Default.nextLong()

    @Volatile
    private var androidIdSource: (() -> String?)? = null

    @Volatile
    private var installSeed: Long? = null

    /**
     * Tells HumanDelay where to read the Android ID Grindr sees. Read lazily on the next wait;
     * once a non-empty ID comes back, its seed is kept for the rest of the process.
     */
    fun setAndroidIdSource(source: () -> String?) {
        androidIdSource = source
    }

    /** This install's seed, or the per-process fallback while the Android ID is unknown. */
    private fun currentSeed(): Long {
        installSeed?.let { return it }
        val source = androidIdSource ?: return processSeed
        val id = try {
            source()
        } catch (_: Throwable) {
            null
        }
        if (id.isNullOrBlank()) return processSeed
        val seed = seedFor(id)
        installSeed = seed
        return seed
    }

    /** One wait for [place] on this install, in ms. */
    fun jitter(place: String, baseMs: Long, random: Random = Random.Default): Long =
        jitter(currentSeed(), place, baseMs, random)

    /** One wait for [place] with an explicit [seed]. No Android types; for tests. */
    fun jitter(seed: Long, place: String, baseMs: Long, random: Random): Long =
        waitMs(baseMs, placeFactor(seed, place), gaussian(random))

    /** Waits a human-like time for [place]: about `baseMs`, steady on this install. */
    suspend fun pause(place: String, baseMs: Long) {
        val ms = jitter(place, baseMs)
        if (ms > 0) delay(ms)
    }

    /** Install seed: first 8 bytes of SHA-256("grindrplus-delay-v1:" + androidId). */
    fun seedFor(androidId: String): Long =
        sha256(SEED_PREFIX + androidId).toLong(0)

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

    // Box-Muller transform: one standard normal draw.
    private fun gaussian(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-12)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private fun ByteArray.toLong(offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (this[offset + i].toLong() and 0xFF)
        return v
    }

    private fun Long.toBytes(): ByteArray = ByteArray(8) { i -> (this ushr (56 - 8 * i)).toByte() }
}
