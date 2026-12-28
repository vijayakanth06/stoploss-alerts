package com.stoploss.core

import kotlin.math.abs
import kotlin.math.min

data class Quote(val symbol: String, val price: Double, val ts: Long, val source: String, val prevClose: Double? = null)
open class SourceError(msg: String) : Exception(msg)
class RateLimited(msg: String) : SourceError(msg)

interface Source {
    val name: String
    fun fetch(symbol: String, exchange: String): Quote
    fun fetchMany(items: List<Pair<String, String>>): Map<String, Quote> {
        val out = mutableMapOf<String, Quote>()
        var first: SourceError? = null
        for ((s, e) in items) {
            try { out[s] = fetch(s, e) } catch (r: RateLimited) { throw r } catch (x: SourceError) { if (first == null) first = x }
        }
        if (items.isNotEmpty() && out.isEmpty()) throw first ?: SourceError("$name: no prices")
        return out
    }
}

/** Asks one source per check, in turn. A failing source rests 30 s, 60 s, ... up to 30 min (2 min to start after a rate limit). */
class Rotator(val sources: List<Source>, private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    class Health(var failures: Int = 0, var waitUntil: Long = 0, var lastError: String = "")
    val health = sources.associate { it.name to Health() }
    private var i = 0

    fun fetch(items: List<Pair<String, String>>): Pair<Map<String, Quote>, List<String>> {
        val log = mutableListOf<String>()
        val n = sources.size
        for (k in 0 until n) {
            val s = sources[(i + k) % n]
            val h = health.getValue(s.name)
            if (h.waitUntil > clock()) continue
            try {
                val q = s.fetchMany(items)
                h.failures = 0
                i = (i + k + 1) % n
                return q to log
            } catch (e: SourceError) {
                h.failures++
                val start = if (e is RateLimited) 120L else 30L
                h.waitUntil = clock() + min(1800L, start shl (h.failures - 1).coerceAtMost(10))
                h.lastError = e.message ?: ""
                log += "${s.name} failed"
            }
        }
        i = (i + 1) % n
        log += "No source answered"
        return emptyMap<String, Quote>() to log
    }

    fun next(): String = sources[i % sources.size].name
    fun errors(): List<String> = health.filter { it.value.waitUntil > clock() }.map { it.value.lastError }
}

/** Drops old prices and holds big jumps until another source agrees (or the same one repeats them 3 times). */
/**
 * Drops prices that look wrong before they reach the stop rules.
 * - Prices of 0 or below, older than 15 minutes, or older than the last one are dropped.
 * - A move of more than 5% from the last good price is held for one more look. It is accepted when the
 *   next price agrees with it (another source within 1%, or the same source three times), or when the
 *   next price keeps moving the same way, so a stock that opens far down and keeps falling still alerts.
 * - A move of more than 50% needs agreement; a run of prices can't walk it in.
 * - The first price for a stock is held if it is more than 25% off yesterday's close.
 */
class QuoteFilter(private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    companion object {
        const val MAX_AGE = 15 * 60; const val JUMP = 5.0; const val CONFIRM = 1.0; const val WILD = 50.0; const val FIRST = 25.0
        const val SHOW_AGE = 4 * 86400L
        /** A price too old to judge a stop on can still be shown as the last price, such as the close after hours. */
        fun showable(q: Quote, now: Long) = q.price > 0 && !q.price.isInfinite() && now - q.ts <= SHOW_AGE
    }
    private class Last(var price: Double, var ts: Long, var pending: Quote? = null, var repeats: Int = 0)
    private val last = mutableMapOf<String, Last>()

    fun seed(symbol: String, price: Double) { if (price > 0) last.getOrPut(symbol) { Last(price, 0) } }

    private fun pct(a: Double, b: Double) = (a - b) / b * 100

    fun check(q: Quote): Double? {
        if (!(q.price > 0) || q.price.isInfinite()) return null
        if (clock() - q.ts > MAX_AGE) return null
        val l = last[q.symbol] ?: run {
            val pc = q.prevClose
            if (pc != null && pc > 0 && abs(pct(q.price, pc)) > FIRST) { last[q.symbol] = Last(pc, 0, q, 1); return null }
            last[q.symbol] = Last(q.price, q.ts); return q.price
        }
        if (q.ts < l.ts) return null
        fun take(): Double { l.price = q.price; l.ts = q.ts; l.pending = null; l.repeats = 0; return q.price }
        val move = pct(q.price, l.price)
        val p = l.pending ?: return if (abs(move) <= JUMP) take() else { l.pending = q; l.repeats = 1; null }
        if (q.ts < p.ts) return null
        val agrees = abs(pct(q.price, p.price)) <= CONFIRM
        if (agrees && p.source != q.source) return take()
        if (agrees && p.source == q.source) {
            if (q.ts == p.ts) return null
            l.repeats++
            if (l.repeats >= 3) return take()
            l.pending = q; return null
        }
        val pMove = pct(p.price, l.price)
        val sameWay = q.ts > p.ts && abs(move) > JUMP && (move > 0) == (pMove > 0) && abs(move) <= WILD && abs(pMove) <= WILD
        if (sameWay || abs(move) <= JUMP) return take()
        l.pending = q; l.repeats = 1; return null
    }
}
class CandleCloser(minutes: Int = 5) {
    private val secs = minutes * 60L
    private val open = mutableMapOf<String, Pair<Long, Double>>()
    fun add(symbol: String, ts: Long, price: Double): Double? {
        val b = ts / secs
        val prev = open[symbol]
        open[symbol] = b to price
        return if (prev != null && b > prev.first) prev.second else null
    }
    /** The last price of a candle that has ended by [now] with no newer price, such as the day's last candle at 3:30 PM. */
    fun flush(symbol: String, now: Long): Double? {
        val prev = open[symbol] ?: return null
        if (now < (prev.first + 1) * secs) return null
        open.remove(symbol)
        return prev.second
    }
}
