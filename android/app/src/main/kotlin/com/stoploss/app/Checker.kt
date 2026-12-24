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
        val active = Store.state.value.items.filter { !it.pos.hit }
        val wanted = active.map { it.symbol to it.exchange }.distinct()
        if (wanted.isEmpty()) return@withLock
        val (quotes, log) = rotator.fetch(wanted)
        val accepted = mutableMapOf<String, Pair<Double, com.stoploss.core.Quote>>()
        for ((sym, q) in quotes) {
            // Only judge jumps against a real earlier price, never against the buy price typed in.
            active.firstOrNull { it.symbol == sym && it.at != null }?.live?.let { filter.seed(sym, it) }
            val price = filter.check(q) ?: continue
            accepted[sym] = price to q
        }
        val marketOpen = Market.isOpen(t)
        for (a in active) {
            val cur = Store.item(a.id) ?: continue
            if (cur.pos.hit) continue
            val (price, q) = accepted[cur.symbol] ?: continue
            val p = cur.pos.copy()
            val close = closer.add(cur.symbol + cur.id, q.ts, price)
            val use = if (p.rule.closeOnly && marketOpen) close else price
            if (use != null) for (e in update(p, use)) alert(ctx, e.kind, e.title, e.body, t)
            val hist = if (cur.history.lastOrNull()?.first == q.ts) cur.history else (cur.history + Triple(q.ts, price, p.stop)).takeLast(400)
            Store.put(cur.copy(pos = p, live = price, at = q.ts, source = q.source, prevClose = q.prevClose ?: cur.prevClose, history = hist))
        }
        val next = rotator.next()
        val problem = if (quotes.isEmpty()) (rotator.errors().firstOrNull() ?: "No source answered") else null
        Store.setStatus(rotator.sources.map { s -> SourceState(s.name, rotator.health.getValue(s.name).waitUntil <= now(), s.name == next) },
            t, log, problem)
    }

    fun alert(ctx: Context, kind: Kind, title: String, body: String, t: Long) {
        val id = Store.addAlert(kind, title, body, t)
        if (kind != Kind.STOP_RAISED) Notify.alert(ctx, id.toInt(), kind, title, body)
    }
}
