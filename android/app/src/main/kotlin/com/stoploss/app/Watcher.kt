package com.stoploss.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.stoploss.core.Advisor
import com.stoploss.core.CandleCloser
import com.stoploss.core.GoogleFinance
import com.stoploss.core.IpoScore
import com.stoploss.core.Kind
import com.stoploss.core.Market
import com.stoploss.core.Nse
import com.stoploss.core.QuoteFilter
import com.stoploss.core.Rotator
import com.stoploss.core.Rule
import com.stoploss.core.Yahoo
import com.stoploss.core.inr
import com.stoploss.core.retune
import com.stoploss.core.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Runs in the background with a quiet "Watching" notice. During market hours it asks one
 * price source every 20 seconds, in turn, and pops up an alert when a stop is hit.
 */
class Watcher : Service() {
    companion object {
        const val TICK_MS = 20_000L
        fun start(ctx: Context) {
            if (Store.state.value.items.isEmpty() && Store.state.value.ipos.isEmpty()) return
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, Watcher::class.java)) } catch (_: Exception) {}
        }
        private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.ENGLISH)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private val rotator = Rotator(listOf(Yahoo, Nse, GoogleFinance))
    private val filter = QuoteFilter()
    private val closer = CandleCloser(5)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notify.ONGOING_ID, Notify.ongoing(this, "Starting"), type)
        if (loop?.isActive != true) loop = scope.launch { run() }
        poke.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun now() = System.currentTimeMillis() / 1000

    private suspend fun run() {
        while (scope.isActive) {
            val t = now()
            runCatching { daily(t) }
            val open = Market.isOpen(t)
            val count = Store.state.value.items.count { !it.pos.hit }
            if (open && count > 0) {
                holdWake()
                runCatching { tick(t) }
                ongoing("Watching $count · ${Market.now(now()).format(TIME)}")
                withTimeoutOrNull(TICK_MS) { poke.receive() }
            } else {
                releaseWake()
                val next = Market.nextOpen(t + 60)
                ongoing(if (count == 0) "All stops hit or nothing to watch" else "Market closed · opens ${Market.now(next).format(DAY)}")
                scheduleWake(next - 30)
                val untilNine = nextNineAm(t) - t
                withTimeoutOrNull(minOf(next - t, untilNine, 3600).coerceAtLeast(30) * 1000) { poke.receive() }
            }
        }
    }

    private fun nextNineAm(t: Long): Long {
        val d = Market.now(t)
        var nine = d.toLocalDate().atTime(9, 0).atZone(Market.IST).toEpochSecond()
        if (nine <= t) nine += 86400
        val close = d.toLocalDate().atTime(15, 35).atZone(Market.IST).toEpochSecond()
        return if (close > t) minOf(nine, close) else nine
    }

    private fun ongoing(text: String) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.notify(Notify.ONGOING_ID, Notify.ongoing(this, text))
    }

    private fun holdWake() {
        val w = wake ?: (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stoploss:watch").also { wake = it }
        w.acquire(10 * 60 * 1000L) // renewed every check; lapses by itself if anything goes wrong
    }

    private fun releaseWake() { wake?.let { if (it.isHeld) it.release() } }

    private fun scheduleWake(at: Long) {
        val am = getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(this, 1, Intent(this, Wake::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
    }

    private fun tick(t: Long) {
        val active = Store.state.value.items.filter { !it.pos.hit }
        val wanted = active.map { it.symbol to it.exchange }.distinct()
        if (wanted.isEmpty()) return
        val (quotes, log) = rotator.fetch(wanted)
        val accepted = mutableMapOf<String, Triple<Double, Long, Pair<String, Double?>>>()
        for ((sym, q) in quotes) {
            active.firstOrNull { it.symbol == sym }?.pos?.lastPrice?.let { filter.seed(sym, it) }
            val price = filter.check(q) ?: continue
            accepted[sym] = Triple(price, q.ts, q.source to closer.add(sym, q.ts, price))
        }
        for (a in active) {
            val cur = Store.item(a.id) ?: continue // removed while fetching
            if (cur.pos.hit) continue
            val (price, ts, sc) = accepted[cur.symbol] ?: continue
            val p = cur.pos.copy()
            val use = if (p.rule.closeOnly) sc.second else price
            if (use != null) for (e in update(p, use)) alert(e.kind, e.title, e.body, t)
            Store.put(cur.copy(pos = p, live = price, at = ts, source = sc.first,
                history = (cur.history + Triple(ts, price, p.stop)).takeLast(400)))
        }
        val next = rotator.next()
        Store.setStatus(rotator.sources.map { s -> com.stoploss.app.SourceState(s.name, rotator.health.getValue(s.name).waitUntil <= now(), s.name == next) }, t, log)
    }

    private fun alert(kind: Kind, title: String, body: String, t: Long) {
        val id = Store.addAlert(kind, title, body, t)
        if (kind != Kind.STOP_RAISED) Notify.alert(this, id.toInt(), kind, title, body)
    }

    /** 9:00 IPO date notes and Auto stop refresh; 15:35 summary. Once a day each. */
    private fun daily(t: Long) {
        val d = Market.now(t)
        val today = d.toLocalDate().toString()
        val trading = Market.isTradingDay(d.toLocalDate())
        if (d.hour >= 9 && Store.kv["morning"] != today) {
            Store.setKv("morning", today)
            for ((_, i) in Store.state.value.ipos) for ((title, body) in IpoScore.dateAlerts(i, today)) alert(Kind.IPO, title, body, t)
            if (trading) refreshAuto()
        }
        if (trading && (d.hour > 15 || (d.hour == 15 && d.minute >= 35)) && Store.kv["summary"] != today) {
            Store.setKv("summary", today)
            val items = Store.state.value.items
            if (items.isNotEmpty()) {
                val body = items.joinToString("\n") { i ->
                    val price = i.live ?: i.pos.lastPrice ?: i.pos.buy
                    "${i.symbol} ${inr(price)} · stop ${inr(i.pos.stop)} · ${"%+.1f".format(i.pos.gainPct(price) ?: 0.0)}%" + if (i.pos.hit) " · hit" else ""
                }
                alert(Kind.SUMMARY, "Today's close", body, t)
            }
        }
    }

    private fun refreshAuto() {
        for (i in Store.state.value.items.filter { it.auto }) {
            val s = runCatching { Advisor.suggest(Yahoo.daily(i.symbol, i.exchange)) }.getOrNull() ?: continue
            val cur = Store.item(i.id) ?: continue
            val old = cur.pos.rule
            val p = cur.pos.copy()
            retune(p, Rule(s.stopPct, old.mode, if (old.targetPct != null) s.targetPct else null,
                if (old.breakevenPct != null) s.breakevenPct else null, if (old.tiers.isNotEmpty()) listOf(s.tier) else emptyList(),
                old.nearPct, old.closeOnly))
            Store.put(cur.copy(pos = p))
        }
    }
}

class Wake : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Watcher.start(context)
}

class Boot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Watcher.start(context)
}
