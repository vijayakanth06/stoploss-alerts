package com.stoploss.core

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class Ipo(
    val name: String,
    val band: String? = null, val lot: Int? = null,
    val openDate: String? = null, val closeDate: String? = null, val allotmentDate: String? = null, val listingDate: String? = null,
    val qib: Double? = null, val nii: Double? = null, val retail: Double? = null, val overall: Double? = null,
    val gmp: Double? = null, val pe: Double? = null, val industryPe: Double? = null,
    val revenueGrowth: Double? = null, val profitGrowth: Double? = null, val freshShare: Double? = null, val sme: Boolean = false,
    val symbol: String? = null,
)

data class Part(val name: String, val points: Int, val max: Int, val note: String)
data class Insight(val score: Int?, val parts: List<Part>, val verdict: String, val risk: Int)

private fun clamp(x: Double, lo: Double = 0.0, hi: Double = 1.0) = max(lo, min(hi, x))

/** The app's own rules of thumb, not advice. Same as the server version (stoploss/ipo.py). */
object IpoScore {
    fun preListing(i: Ipo): Insight {
        val parts = mutableListOf<Part>()
        (i.qib ?: i.overall)?.let { d ->
            parts += Part("Demand", (30 * clamp(log10(1 + d) / log10(51.0))).roundToInt(), 30, "${fmt(d)}× subscribed")
        }
        i.gmp?.let { parts += Part("Grey market", (20 * clamp(it / 25)).roundToInt(), 20, "${fmt(it)}% premium") }
        if (i.pe != null && i.industryPe != null && i.industryPe > 0) {
            val r = i.pe / i.industryPe
            val pts = if (r <= 0.7) 20.0 else if (r >= 1.6) 0.0 else 20 * (1.6 - r) / 0.9
            parts += Part("Price", pts.roundToInt(), 20, "P/E ${fmt(i.pe)} vs ${fmt(i.industryPe)}")
        }
        val g = listOfNotNull(i.revenueGrowth, i.profitGrowth)
        if (g.isNotEmpty()) {
            val pts = 20 * clamp(g.average() / 30) * if ((i.profitGrowth ?: 0.0) < 0) 0.5 else 1.0
            parts += Part("Growth", pts.roundToInt(), 20, g.joinToString(" / ") { "%+.0f%%".format(it) })
        }
        i.freshShare?.let { parts += Part("Fresh issue", (10 * clamp(it)).roundToInt(), 10, "${(it * 100).roundToInt()}% to company") }
        val have = parts.sumOf { it.max }
        val score = if (have >= 40) (parts.sumOf { it.points } * 100.0 / have).roundToInt() else null
        return Insight(score, parts, verdict(score), risk(i))
    }

    fun verdict(s: Int?) = when { s == null -> "Need more data"; s >= 70 -> "Looks strong"; s >= 50 -> "Mixed"; else -> "Looks weak" }

    fun risk(i: Ipo): Int {
        var p = 0
        if (i.pe != null && i.industryPe != null && i.industryPe > 0 && i.pe / i.industryPe > 1.3) p++
        if ((i.profitGrowth ?: 0.0) < 0) p++
        if (i.sme) p++
        if (i.freshShare != null && i.freshShare < 0.3) p++
        if ((i.gmp ?: 0.0) < 0) p++
        if (i.qib != null && i.qib < 1) p++
        return if (p == 0) 0 else if (p <= 2) 1 else 2
    }

    fun hold(prices: List<Double>, issue: Double, high: Double, daysListed: Int): Insight {
        if (prices.size < 3) return Insight(null, emptyList(), "Need more data", 1)
        val price = prices.last()
        val avg = prices.takeLast(20).average()
        val rets = prices.zipWithNext { a, b -> b / a - 1 }
        val vol = sqrt(rets.sumOf { it * it } / rets.size) * 100
        val vsIssue = (price - issue) / issue * 100
        val trend = (price - avg) / avg * 100
        val offHigh = if (high > 0) (high - price) / high * 100 else 0.0
        val parts = listOf(
            Part("Vs issue", clamp(15 + vsIssue, 0.0, 30.0).roundToInt(), 30, "%+.1f%%".format(vsIssue)),
            Part("Trend", clamp(15 + trend * 5, 0.0, 30.0).roundToInt(), 30, if (trend >= 0) "Rising" else "Falling"),
            Part("Near high", clamp(20 - offHigh * 2, 0.0, 20.0).roundToInt(), 20, "%.1f%% off high".format(offHigh)),
            Part("Steadiness", clamp(20 - vol * 10, 0.0, 20.0).roundToInt(), 20, if (vol < 1) "Calm" else "Jumpy"),
        )
        val s = parts.sumOf { it.points }
        val risk = if (vol > 1.6 || (daysListed < 30 && vol > 1)) 2 else if (vol > 0.8 || daysListed < 30) 1 else 0
        return Insight(s, parts, if (s >= 70) "Holding up" else if (s >= 50) "Mixed" else "Weakening", risk)
    }

    fun dateAlerts(i: Ipo, today: String): List<Pair<String, String>> = buildList {
        if (i.openDate == today) add("${i.name} IPO opens today" to (i.band ?: ""))
        if (i.closeDate == today) add("Last day to apply: ${i.name}" to "Bids close today")
        if (i.allotmentDate == today) add("${i.name} allotment today" to "Check if you got shares")
        if (i.listingDate == today) add("${i.name} lists today" to "Add it to watch with a stop")
    }
}
