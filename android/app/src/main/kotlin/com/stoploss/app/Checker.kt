package com.stoploss.app

import android.content.Context
import com.stoploss.core.CandleCloser
import com.stoploss.core.GoogleFinance
import com.stoploss.core.Kind
import com.stoploss.core.Market
import com.stoploss.core.Nse
import com.stoploss.core.QuoteFilter
import com.stoploss.core.Rotator
import com.stoploss.core.Yahoo
import com.stoploss.core.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One price check, shared by the background watcher and the open app. */
object Checker {
    private val rotator = Rotator(listOf(Yahoo, Nse, GoogleFinance))
    private val filter = QuoteFilter()
    private val closer = CandleCloser(5)
    private val mutex = Mutex()
    @Volatile var lastRun = 0L
        private set

    private fun now() = System.currentTimeMillis() / 1000

    /** Fetches prices for every stock being watched. Skips if another check ran in the last [minGap] seconds. */
    suspend fun check(ctx: Context, minGap: Long = 15) = mutex.withLock {
        val t = now()
        if (t - lastRun < minGap) return@withLock
        lastRun = t
        // Prices are fetched for every stock, so a stock whose stop was hit still shows today's price.
        val active = Store.state.value.items
        val wanted = active.map { it.symbol to it.exchange }.distinct()
        if (wanted.isEmpty()) { Store.setStatus(Store.state.value.sources, t, Store.state.value.log, null); return@withLock }
        val (quotes, log) = rotator.fetch(wanted)
        val accepted = mutableMapOf<String, Pair<Double, com.stoploss.core.Quote>>()
        val shown = mutableMapOf<String, com.stoploss.core.Quote>() // after hours: last price to show, not to judge
        for ((sym, q) in quotes) {
            // Only judge jumps against a real earlier price, never against the buy price typed in.
            active.firstOrNull { it.symbol == sym && it.at != null }?.live?.let { filter.seed(sym, it) }
            val price = filter.check(q)
            if (price != null) accepted[sym] = price to q
            else if (t - q.ts > QuoteFilter.MAX_AGE && QuoteFilter.showable(q, t)) shown[sym] = q
        }
        val marketOpen = Market.isOpen(t)
        for (a in active) {
            val cur = Store.item(a.id) ?: continue
            val key = cur.symbol + cur.id
            val p = cur.pos.copy()
            // Candle-close mode: once a candle has ended, judge its last price even if no newer price came (3:30 PM).
            if (p.rule.closeOnly && !p.hit) closer.flush(key, t)?.let { c -> for (e in update(p, c)) alert(ctx, e.kind, e.title, e.body, t, cur.symbol) }
            val (price, q) = accepted[cur.symbol] ?: run {
                val s = shown[cur.symbol]
                val base = if (p != cur.pos) cur.copy(pos = p) else cur
                val curAt = cur.at
                if (s != null && (curAt == null || s.ts > curAt))
                    Store.put(base.copy(live = s.price, at = s.ts, source = s.source, prevClose = s.prevClose ?: cur.prevClose))
                else if (p != cur.pos) Store.put(base)
                null
            } ?: continue
            if (!p.hit) {
                val close = if (p.rule.closeOnly && marketOpen) closer.add(key, q.ts, price) else null
                val use = if (p.rule.closeOnly && marketOpen) close else price
                if (use != null) for (e in update(p, use)) alert(ctx, e.kind, e.title, e.body, t, cur.symbol)
            }
            val hist = if (cur.history.lastOrNull()?.first == q.ts) cur.history else (cur.history + Triple(q.ts, price, p.stop)).takeLast(400)
            Store.put(cur.copy(pos = p, live = price, at = q.ts, source = q.source, prevClose = q.prevClose ?: cur.prevClose, history = hist))
        }
        val next = rotator.next()
        val problem = if (quotes.isEmpty()) (rotator.errors().firstOrNull() ?: "No source answered") else null
        Store.setStatus(rotator.sources.map { s -> SourceState(s.name, rotator.health.getValue(s.name).waitUntil <= now(), s.name == next) },
            t, log, problem)
    }

    /** Saves the alert in the app's list, and shows a phone notification only when it matters (see Notify.shouldShow). */
    fun alert(ctx: Context, kind: Kind, title: String, body: String, t: Long, key: String = title) {
        Store.addAlert(kind, title, body, t)
        if (Notify.shouldShow(kind, key, t)) Notify.alert(ctx, kind, key, title, body)
    }
}
