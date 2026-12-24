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
import com.stoploss.core.IpoScore
import com.stoploss.core.IpoTimeline
import com.stoploss.core.Nse
import com.stoploss.core.Kind
import com.stoploss.core.Market
import com.stoploss.core.Rule
import com.stoploss.core.Yahoo
import com.stoploss.core.inr
import com.stoploss.core.retune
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
        /** Starts the background check. Returns false if the phone refused, for example from the background on Android 12+. */
        fun start(ctx: Context): Boolean {
            if (Store.state.value.items.isEmpty() && Store.state.value.ipos.isEmpty()) return true
            return try { ContextCompat.startForegroundService(ctx, Intent(ctx, Watcher::class.java)); true } catch (_: Exception) { false }
        }
        private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.ENGLISH)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val poke = Channel<Unit>(Channel.CONFLATED)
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
            val open = Market.isOpen(t) || Market.justClosed(t) // one more look just after 3:30 PM for the day's last candle
            val count = Store.state.value.items.count { !it.pos.hit }
            if (open && count > 0) {
                holdWake()
                runCatching { Checker.check(this@Watcher) }
                ongoing("Watching $count stock${if (count == 1) "" else "s"}")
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

    private var shown = ""
    private fun ongoing(text: String) {
        if (text == shown) return  // only touch the quiet notice when its words change
        shown = text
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
        // An exact alarm lets the app restart its background check at the open; without it, Android 12+ may refuse.
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
        } catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi) }
    }

    private fun alert(kind: Kind, title: String, body: String, t: Long) = Checker.alert(this, kind, title, body, t)

    /** 9:00 IPO date notes and Auto stop refresh; 15:35 summary. Once a day each. */
    private fun daily(t: Long) {
        val d = Market.now(t)
        val today = d.toLocalDate().toString()
        val trading = Market.isTradingDay(d.toLocalDate())
        if (d.hour >= 9 && Store.kv["morning"] != today) {
            Store.setKv("morning", today)
            for ((_, i) in Store.state.value.ipos) IpoScore.dateAlerts(IpoTimeline.filled(i), today).firstOrNull()?.let { (title, body) -> Checker.alert(this, Kind.IPO, title, body, t, i.name) }
            newIpos(t)
            if (trading) refreshAuto()
        }
        if (trading && (d.hour > 15 || (d.hour == 15 && d.minute >= 35)) && Store.kv["summary"] != today) {
            Store.setKv("summary", today)
            val items = Store.state.value.items
            if (items.isNotEmpty()) {
                val body = items.joinToString("\n") { i ->
                    val price = i.live ?: i.pos.lastPrice ?: i.pos.buy
                    "${i.symbol}  ${inr(price)}  ${"%+.1f".format(i.pos.gainPct(price) ?: 0.0)}%" + if (i.pos.hit) "  stop hit" else ""
                }
                alert(Kind.SUMMARY, "Today's close", body, t)
            }
        }
    }

    /** Tells you once about each new IPO that NSE lists as open or upcoming. The first run only learns the current list. */
    private fun newIpos(t: Long) {
        val found = runCatching { com.stoploss.core.IpoFeed.load(Market.now(t).toLocalDate()) }.getOrNull()?.takeIf { it.source != null }?.open ?: return
        val seen = Store.kv["seenIpos"]?.split("\n")?.toSet()
        val fresh = found.distinctBy { it.name }.filter { seen != null && it.name !in seen }
        // One notification for all new IPOs found this morning.
        if (fresh.size == 1) {
            val i = fresh.first(); val f = IpoTimeline.filled(i)
            alert(Kind.IPO, "New IPO: ${i.name}", listOfNotNull(f.openDate?.let { "Opens ${short(it)}" }, i.band, if (i.sme) "SME" else null).joinToString(" · "), t)
        } else if (fresh.size > 1) {
            alert(Kind.IPO, "${fresh.size} new IPOs", fresh.take(4).joinToString(", ") { it.name } + if (fresh.size > 4) " and more" else "", t)
        }
        Store.setKv("seenIpos", ((seen ?: emptySet()) + found.map { it.name }).toList().takeLast(300).joinToString("\n"))
    }

    private fun short(d: String) = runCatching { java.time.LocalDate.parse(d).format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)) }.getOrDefault(d)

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
    override fun onReceive(context: Context, intent: Intent) { if (!Watcher.start(context)) Notify.resume(context) }
}

class Boot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { if (!Watcher.start(context)) Notify.resume(context) }
}
