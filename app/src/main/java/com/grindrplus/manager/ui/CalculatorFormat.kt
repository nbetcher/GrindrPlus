package com.grindrplus.manager.ui

import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs

/**
 * Text the disguise calculator shows for [result]. Whole numbers show without ".0" and
 * without the overflow of `toInt()` (99999 × 99999 must not show 2147483647). Decimals are
 * rounded like on a real calculator, so 0.1 + 0.2 shows 0.3.
 */
internal fun formatCalculatorResult(result: Double): String {
    if (result.isNaN() || result.isInfinite()) return "Error"
    if (result % 1 != 0.0) {
        if (abs(result) < 1e-10) return "0"
        val exact = BigDecimal(result)
        // Never round the part before the point.
        val wholeDigits = exact.precision() - exact.scale()
        val rounding = MathContext((wholeDigits + 2).coerceIn(10, 16))
        return exact.round(rounding).stripTrailingZeros().toPlainString()
    }
    // Whole numbers inside the Long range are exact; larger ones go through BigDecimal.
    return if (result >= Long.MIN_VALUE.toDouble() && result < Long.MAX_VALUE.toDouble()) {
        result.toLong().toString()
    } else {
        BigDecimal(result).toPlainString()
    }
}

/** [first] [op] [second] for the calculator's four operators; dividing by 0 gives infinity. */
internal fun calculate(first: Double, op: String, second: Double): Double = when (op) {
    "+" -> first + second
    "-" -> first - second
    "×" -> first * second
    "÷" -> if (second != 0.0) first / second else Double.POSITIVE_INFINITY
    else -> second
}
