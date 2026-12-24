package com.stoploss.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class Candle(val high: Double, val low: Double, val close: Double)

data class Suggestion(
    val stopPct: Double, val targetPct: Double, val breakevenPct: Double,
    val tier: Pair<Double, Double>, val atrPct: Double?,
)

/** Auto stop: 2.5 x the 14-day average daily swing, 3% to 15%, at least 8% for new listings, 7% with no history. */
object Advisor {
    const val K = 2.5
    fun atrPct(c: List<Candle>, n: Int = 14): Double? {
        if (c.size < 2) return null
        val trs = c.zipWithNext { a, b -> max(b.high - b.low, max(abs(b.high - a.close), abs(b.low - a.close))) }.takeLast(n)
        return trs.average() / c.last().close * 100
    }
    private fun half(x: Double) = round(x * 2) / 2
    fun suggest(c: List<Candle>): Suggestion {
        val a = atrPct(c)
        var stop = if (a == null) 7.0 else min(15.0, max(3.0, half(K * a)))
        if (a != null && c.size < 30 && stop < 8.0) stop = 8.0
        return Suggestion(stop, half(2 * stop), half(stop), half(2 * stop) to max(1.5, half(0.6 * stop)), a)
    }
}
