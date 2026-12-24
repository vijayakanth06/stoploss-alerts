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
class QuoteFilter(private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    companion object { const val MAX_AGE = 15 * 60; const val JUMP = 5.0; const val CONFIRM = 1.0 }
    private class Last(var price: Double, var ts: Long, var pending: Quote? = null, var repeats: Int = 0)
    private val last = mutableMapOf<String, Last>()

    fun seed(symbol: String, price: Double) { last.getOrPut(symbol) { Last(price, 0) } }

    fun check(q: Quote): Double? {
        if (clock() - q.ts > MAX_AGE) return null
        val l = last[q.symbol] ?: run { last[q.symbol] = Last(q.price, q.ts); return q.price }
        if (q.ts < l.ts) return null
        val p = l.pending
        if (p != null) {
            val agrees = abs(q.price - p.price) / p.price * 100 <= CONFIRM
            if (agrees && p.source == q.source && q.ts > p.ts) {
                l.repeats++
                if (l.repeats < 3) { l.pending = q; return null }
            }
            l.pending = null
            if (agrees && (p.source != q.source || l.repeats >= 3)) {
                l.price = q.price; l.ts = q.ts; l.repeats = 0; return q.price
            }
            l.repeats = 0
            if (abs(q.price - l.price) / l.price * 100 <= JUMP) { l.price = q.price; l.ts = q.ts; return q.price }
            l.pending = q; l.repeats = 1; return null
        }
        if (abs(q.price - l.price) / l.price * 100 > JUMP) { l.pending = q; l.repeats = 1; return null }
        l.price = q.price; l.ts = q.ts
        return q.price
    }
}

/** For "candle close only": returns the previous candle's close when a tick starts a new candle. */
class CandleCloser(minutes: Int = 5) {
    private val secs = minutes * 60L
    private val open = mutableMapOf<String, Pair<Long, Double>>()
    fun add(symbol: String, ts: Long, price: Double): Double? {
        val b = ts / secs
        val prev = open[symbol]
        open[symbol] = b to price
        return if (prev != null && b > prev.first) prev.second else null
    }
}
