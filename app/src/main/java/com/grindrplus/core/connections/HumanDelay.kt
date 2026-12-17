package com.grindrplus.core.connections

import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Human-like randomness for every delay that shows up in account traffic.
 *
 * A delay lands in `[0.8 * base, 1.3 * base]`, clustered around `base`: the factor is
 * log-normal with median 1 (so the median delay is `base`), then clamped to the bounds.
 * Internal waits (manager timeouts and reconnects) must not use this.
 */
object HumanDelay {
    private const val SIGMA = 0.12

    fun jitter(baseMs: Long, random: Random = Random.Default): Long {
        if (baseMs <= 0) return 0

        val lower = (baseMs * 8 + 9) / 10 // ceil(0.8 * base)
        val upper = baseMs * 13 / 10      // floor(1.3 * base)

        val factor = exp(SIGMA * gaussian(random))
        return (baseMs * factor).roundToLong().coerceIn(lower, upper)
    }

    suspend fun pause(baseMs: Long) {
        val ms = jitter(baseMs)
        if (ms > 0) delay(ms)
    }

    // Box-Muller transform: one standard normal draw.
    private fun gaussian(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-12)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
}
