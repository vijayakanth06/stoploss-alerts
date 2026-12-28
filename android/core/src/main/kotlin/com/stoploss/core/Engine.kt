package com.stoploss.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Trailing stop-loss rules. The stop only moves up; only an edit by the user can lower it.
 * Same rules as the server version (stoploss/engine.py).
 */
data class Rule(
    val stopPct: Double,
    val mode: Mode = Mode.TRAIL,
    val targetPct: Double? = null,
    val breakevenPct: Double? = null,
    val tiers: List<Pair<Double, Double>> = emptyList(), // (gain %, stop %)
    val nearPct: Double = 1.0,
    val closeOnly: Boolean = false,
) {
    init {
        require(stopPct > 0 && stopPct < 100) { "Stop must be between 0 and 100%" }
        require(targetPct == null || targetPct > 0) { "Profit target must be above 0%" }
        require(breakevenPct == null || breakevenPct > 0) { "Break-even must be above 0%" }
        require(nearPct > 0) { "Warning gap must be above 0%" }
        tiers.forEach { require(it.first > 0 && it.second > 0 && it.second < 100) { "Check the tighter stop values" } }
    }
    val sortedTiers get() = tiers.sortedBy { it.first }
}

enum class Mode { TRAIL, FIXED }
enum class Kind { STOP_HIT, NEAR_STOP, TARGET, STOP_RAISED, SUMMARY, IPO, NEW_HIGH }
data class Event(val kind: Kind, val title: String, val body: String)

const val RAISE_NOTE_PCT = 1.0
/** A new high is told only when it is this much above the last one told, so a steady climb doesn't alert on every tick. */
const val NEW_HIGH_STEP_PCT = 5.0

data class Position(
    var symbol: String,
    var buy: Double,
    var rule: Rule,
    var qty: Double? = null,
    var high: Double = buy,
    var stop: Double = 0.0,
    var hit: Boolean = false,
    var warned: Boolean = false,
    var targetHit: Boolean = false,
    var notedStop: Double = 0.0,
    var lastPrice: Double? = null,
    var notedHigh: Double = 0.0, // last new high we told you about; 0 means none yet (count from the buy price)
) {
    fun gainPct(price: Double? = lastPrice): Double? = price?.let { (it - buy) / buy * 100 }
    fun gapPct(): Double? = if (hit) null else lastPrice?.let { (it - stop) / it * 100 }
    fun moneyAtStop(): Double? = qty?.takeIf { it > 0 }?.let { r2((stop - buy) * it) }

    companion object {
        fun new(symbol: String, buy: Double, rule: Rule, qty: Double? = null): Position {
            require(buy > 0) { "Buy price must be above 0" }
            val p = Position(symbol.uppercase(), buy, rule, qty, high = buy, lastPrice = buy)
            p.stop = candidate(p)
            p.notedStop = p.stop
            return p
        }
    }
}

fun r2(x: Double) = round(x * 100) / 100

fun currentGap(p: Position): Double {
    var gap = p.rule.stopPct
    if (p.rule.mode == Mode.TRAIL) {
        val peak = (p.high - p.buy) / p.buy * 100
        for ((g, s) in p.rule.sortedTiers) if (peak >= g) gap = min(gap, s)
    }
    return gap
}

internal fun candidate(p: Position): Double {
    val base = if (p.rule.mode == Mode.TRAIL) p.high else p.buy
    var s = base * (1 - currentGap(p) / 100)
    val be = p.rule.breakevenPct
    if (be != null && (p.high - p.buy) / p.buy * 100 >= be) s = max(s, p.buy)
    return r2(s)
}

fun inr(x: Double): String {
    val neg = x < 0
    val v = Math.abs(x)
    val whole = v.toLong()
    val paise = Math.round((v - whole) * 100).let { if (it == 100L) 0L else it }
    val w = if (Math.round((v - whole) * 100) == 100L) whole + 1 else whole
    val s = w.toString()
    val grouped = if (s.length <= 3) s else {
        val last3 = s.takeLast(3)
        val rest = s.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        "$rest,$last3"
    }
    return (if (neg) "-" else "") + "₹" + grouped + "." + paise.toString().padStart(2, '0')
}

/** Feed one accepted price. Returns the events it caused. */
fun update(p: Position, price: Double): List<Event> {
    if (!(price > 0) || price.isInfinite()) return emptyList()
    if (p.hit) return emptyList()
    p.lastPrice = price
    val out = mutableListOf<Event>()
    val newHigh = price > p.high
    if (newHigh) p.high = price
    val ns = candidate(p)
    if (ns > p.stop) {
        p.stop = ns
        if (p.stop >= p.notedStop * (1 + RAISE_NOTE_PCT / 100)) {
            out += Event(Kind.STOP_RAISED, "${p.symbol}: stop moved up", "New stop ${inr(p.stop)}")
            p.notedStop = p.stop
        }
    }
    val t = p.rule.targetPct
    if (t != null && !p.targetHit && price >= p.buy * (1 + t / 100)) {
        p.targetHit = true
        out += Event(Kind.TARGET, "${p.symbol}: up ${fmt(t)}%", "Now ${inr(price)}. Stop is ${inr(p.stop)}")
    }
    val told = if (p.notedHigh > 0) p.notedHigh else p.buy
    if (newHigh && price >= told * (1 + NEW_HIGH_STEP_PCT / 100)) {
        p.notedHigh = price
        if (out.none { it.kind == Kind.TARGET }) // the profit alert already says it
            out += Event(Kind.NEW_HIGH, "${p.symbol}: new high ${inr(price)}",
                "Up ${"%.1f".format((price - p.buy) / p.buy * 100)}% since you bought. Stop now ${inr(p.stop)}")
    }
    if (price <= p.stop) {
        p.hit = true
        out += Event(Kind.STOP_HIT, "${p.symbol}: stop hit", "Now ${inr(price)}, below your stop ${inr(p.stop)}")
        return out
    }
    val gap = (price - p.stop) / price * 100
    if (gap < p.rule.nearPct && !p.warned) {
        p.warned = true
        out += Event(Kind.NEAR_STOP, "${p.symbol}: near stop", "Now ${inr(price)}, stop ${inr(p.stop)} (${"%.1f".format(gap)}% away)")
    } else if (gap >= 2 * p.rule.nearPct) p.warned = false
    return out
}

fun fmt(x: Double): String = if (x == Math.floor(x)) x.toLong().toString() else x.toString()

/** The user changed the buy price or rule: the stop is worked out again and may go down. */
fun applyEdit(p: Position, buy: Double, rule: Rule, qty: Double?) {
    require(buy > 0) { "Buy price must be above 0" }
    p.buy = buy; p.rule = rule; p.qty = qty
    p.high = max(p.high, buy)
    p.stop = candidate(p)
    p.notedStop = p.stop
    p.warned = false
    p.targetHit = rule.targetPct != null && p.high >= buy * (1 + rule.targetPct / 100)
    val lp = p.lastPrice
    if (p.hit && lp != null && lp > p.stop) p.hit = false
}

/** Auto changed the rule. Unlike an edit, this never lowers the stop. */
fun retune(p: Position, rule: Rule) {
    val old = p.stop
    p.rule = rule
    p.stop = max(old, candidate(p))
}

/** Watch again after a hit, from the current price. */
fun rearm(p: Position, price: Double) {
    p.hit = false; p.warned = false
    p.high = price; p.lastPrice = price; p.notedHigh = price
    p.stop = r2(price * (1 - p.rule.stopPct / 100))
    p.notedStop = p.stop
}
