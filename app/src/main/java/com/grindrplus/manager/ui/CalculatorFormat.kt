package com.grindrplus.manager.ui

import java.math.BigDecimal

/**
 * Text the disguise calculator shows for [result]. Whole numbers show without ".0" and
 * without the overflow of `toInt()` (99999 × 99999 must not show 2147483647).
 */
internal fun formatCalculatorResult(result: Double): String {
    if (result.isNaN() || result.isInfinite() || result % 1 != 0.0) return result.toString()
    // Whole numbers inside the Long range are exact; larger ones go through BigDecimal.
    return if (result >= Long.MIN_VALUE.toDouble() && result < Long.MAX_VALUE.toDouble()) {
        result.toLong().toString()
    } else {
        BigDecimal(result).toPlainString()
    }
}
