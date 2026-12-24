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
    val issuePrice: Double? = null, val listingPrice: Double? = null, val listingGain: Double? = null,
    val source: String? = null,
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

/** One date in an IPO's life. [expected] means worked out from SEBI's T+3 timetable, not given by NSE. */
data class Step(val name: String, val date: String, val expected: Boolean)

object IpoTimeline {
    /** Opens, closes, allotment (T+1), shares in demat and refunds (T+2), listing (T+3), where T is the closing day. */
    fun of(i: Ipo, holidays: Set<java.time.LocalDate> = Market.HOLIDAYS): List<Step> = buildList {
        i.openDate?.let { add(Step("Opens", it, false)) }
        val close = i.closeDate ?: return@buildList
        add(Step("Closes", close, false))
        val t = runCatching { java.time.LocalDate.parse(close) }.getOrNull() ?: return@buildList
        fun day(n: Int) = Market.addTradingDays(t, n, holidays).toString()
        add(i.allotmentDate?.let { Step("Allotment", it, false) } ?: Step("Allotment", day(1), true))
        add(Step("Shares in demat, refunds", day(2), true))
        add(i.listingDate?.let { Step("Listing", it, false) } ?: Step("Listing", day(3), true))
    }

    /** The IPO with allotment and listing dates filled in from the timetable where NSE didn't give them. */
    fun filled(i: Ipo, holidays: Set<java.time.LocalDate> = Market.HOLIDAYS): Ipo {
        val steps = of(i, holidays)
        return i.copy(allotmentDate = i.allotmentDate ?: steps.firstOrNull { it.name == "Allotment" }?.date,
            listingDate = i.listingDate ?: steps.firstOrNull { it.name == "Listing" }?.date)
    }

    /** Official pages where you type your PAN or application number to see if you got shares. */
    val ALLOTMENT_PAGES = listOf(
        "BSE" to "https://www.bseindia.com/investors/appli_check",
        "NSE" to "https://www.nseindia.com/invest/check-trades-bids-verify-ipo-bids",
        "KFin Technologies" to "https://ipostatus.kfintech.com/",
        "MUFG Intime" to "https://in.mpms.mufg.com/Initial_Offer/public-issues.html",
    )

    /** Listing-day auction on NSE and BSE (special pre-open session). */
    val LISTING_DAY = listOf(
        "9:00 to 9:45 AM" to "Auction: limit orders only",
        "9:45 to 9:55 AM" to "Opening price is set",
        "10:00 AM" to "Normal trading starts",
    )

    /** Days since listing, or null if not listed yet or no date. */
    fun daysListed(i: Ipo, today: java.time.LocalDate): Long? =
        i.listingDate?.let { runCatching { java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(it), today) }.getOrNull() }?.takeIf { it >= 0 }
}

/** Hold score from daily closes (plus today's price), so Trend and Steadiness mean days, not seconds. */
fun IpoScore.holdFromDaily(daily: List<Candle>, live: Double?, issue: Double, daysListed: Int): Insight {
    val closes = daily.map { it.close }.filter { it > 0 } + listOfNotNull(live?.takeIf { it > 0 })
    val high = (daily.map { it.high } + listOfNotNull(live)).maxOrNull() ?: 0.0
    return hold(closes, issue, high, daysListed)
}

/** Plain words for an IPO list error from [site]. */
fun plainSiteError(site: String, raw: String?): String? {
    val r = raw?.lowercase() ?: return null
    return when {
        "403" in r -> "$site turned the request away. Try Refresh in a minute."
        "429" in r || "busy" in r -> "$site is busy. Try Refresh in a minute."
        "unknownhost" in r || "unable to resolve" in r || "no address" in r || "network is unreachable" in r -> "No internet connection"
        "timeout" in r || "timed out" in r -> "$site is slow to answer. Try Refresh."
        else -> "$site didn't answer. Try Refresh."
    }
}

/** Plain words for a price source error, for the status line. */
fun plainError(raw: String?): String? {
    val r = raw?.lowercase() ?: return null
    return when {
        "429" in r || "403" in r || "rate" in r || "busy" in r -> "Price sites are limiting requests. Trying again shortly."
        "unknownhost" in r || "unable to resolve" in r || "no address" in r || "network is unreachable" in r -> "No internet connection"
        "timeout" in r || "timed out" in r -> "Price sites are slow to answer"
        else -> "Price sites didn't answer. Trying again."
    }
}
