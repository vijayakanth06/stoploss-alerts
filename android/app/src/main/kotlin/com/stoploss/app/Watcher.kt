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
import com.stoploss.core.Kind
import com.stoploss.core.Market
import com.stoploss.core.Rule
import com.stoploss.core.Schedule
import com.stoploss.core.Yahoo
import com.stoploss.core.inr
import com.stoploss.core.retune
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Smart checking. Most of the day nothing runs: a short alarm wakes the app every 5 minutes in market hours,
 * checks prices once and goes back to sleep. When a stock comes within 2% of its stop, this service starts,
 * shows a quiet "Watching closely" notice and checks every 20 seconds until the stock moves away or the market closes.
 * Outside market hours, on weekends and on holidays nothing runs; the next alarm is the next open.
 */
class Watcher : Service() {
    companion object {
        private const val CHECK = 1
        private const val MORNING = 2
        private const val CLOSE = 3

        /** Works out what should run now and sets it up. Safe to call often. */
        fun start(ctx: Context): Boolean = plan(ctx)

        fun gaps(): List<Double?> = Store.state.value.items.filter { !it.pos.hit }.map { i ->
            if (i.at == null) null else i.pos.gapPct()
        }

        fun plan(ctx: Context): Boolean {
            val app = ctx.applicationContext
            val now = System.currentTimeMillis() / 1000
            val st = Store.state.value
            val d = Schedule.decide(now, gaps())
            var ok = true
            if (d.fast) {
                ok = try { ContextCompat.startForegroundService(app, Intent(app, Watcher::class.java)); true } catch (_: Exception) { false }
                if (!ok) alarm(app, CHECK, now + Schedule.FAST, Intent(app, Wake::class.java)) // try again shortly
            } else {
                app.stopService(Intent(app, Watcher::class.java))
                val next = d.nextAt
                if (next != null) alarm(app, CHECK, next, Intent(app, Wake::class.java)) else cancel(app, CHECK, Intent(app, Wake::class.java))
            }
            if (st.items.isNotEmpty() || st.ipos.isNotEmpty()) {
                alarm(app, MORNING, Schedule.nextAt(now, 9, 0, tradingOnly = false), Intent(app, Daily::class.java).putExtra("job", "morning"))
                if (st.items.isNotEmpty()) alarm(app, CLOSE, Schedule.nextAt(now, 15, 35, tradingOnly = true), Intent(app, Daily::class.java).putExtra("job", "close"))
            }
            return ok
        }

        private fun pi(ctx: Context, code: Int, i: Intent) =
            PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun cancel(ctx: Context, code: Int, i: Intent) = ctx.getSystemService(AlarmManager::class.java).cancel(pi(ctx, code, i))

        /** An exact wake-up, so checks happen on time and may start the service; falls back to an inexact one. */
        private fun alarm(ctx: Context, code: Int, at: Long, i: Intent) {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val p = pi(ctx, code, i)
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            try {
                if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, p)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, p)
            } catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, p) }
        }

        private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        private fun short(d: String) = runCatching { java.time.LocalDate.parse(d).format(SHORT) }.getOrDefault(d)

        /** 9:00 AM: IPO dates, new IPOs and Auto stop refresh. Once a day. */
        fun morning(ctx: Context, t: Long) {
            val d = Market.now(t)
            val today = d.toLocalDate().toString()
            if (Store.kv["morning"] == today) return
            Store.setKv("morning", today)
            for ((_, i) in Store.state.value.ipos)
                IpoScore.dateAlerts(IpoTimeline.filled(i), today).firstOrNull()?.let { (title, body) -> Checker.alert(ctx, Kind.IPO, title, body, t, i.name) }
            newIpos(ctx, t)
            if (Market.isTradingDay(d.toLocalDate())) refreshAuto()
        }

        /** 3:35 PM on trading days: one quiet summary of the day's close. */
        fun close(ctx: Context, t: Long) {
            val today = Market.now(t).toLocalDate().toString()
            if (Store.kv["summary"] == today || !Market.isTradingDay(Market.now(t).toLocalDate())) return
            Store.setKv("summary", today)
            val items = Store.state.value.items
            if (items.isEmpty()) return
            val body = items.joinToString("\n") { i ->
                val price = i.live ?: i.pos.lastPrice ?: i.pos.buy
                "${i.symbol}  ${inr(price)}  ${"%+.1f".format(i.pos.gainPct(price) ?: 0.0)}%" + if (i.pos.hit) "  stop hit" else ""
            }
            Checker.alert(ctx, Kind.SUMMARY, "Today's close", body, t)
        }

        /** Tells you once about new IPOs. The first run only learns the current list. */
        private fun newIpos(ctx: Context, t: Long) {
            val found = runCatching { com.stoploss.core.IpoFeed.load(Market.now(t).toLocalDate()) }.getOrNull()?.takeIf { it.source != null }?.open ?: return
            val seen = Store.kv["seenIpos"]?.split("\n")?.toSet()
            val fresh = found.distinctBy { it.name }.filter { seen != null && it.name !in seen }
            if (fresh.size == 1) {
                val i = fresh.first()
                Checker.alert(ctx, Kind.IPO, "New IPO: ${i.name}", listOfNotNull(i.openDate?.let { "Opens ${short(it)}" }, i.band, if (i.sme) "SME" else null).joinToString(" · "), t)
            } else if (fresh.size > 1) {
                Checker.alert(ctx, Kind.IPO, "${fresh.size} new IPOs", fresh.take(4).joinToString(", ") { it.name } + if (fresh.size > 4) " and more" else "", t)
            }
            Store.setKv("seenIpos", ((seen ?: emptySet()) + found.map { it.name }).toList().takeLast(300).joinToString("\n"))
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notify.ONGOING_ID, Notify.ongoing(this, closeText()), type)
        if (loop?.isActive != true) loop = scope.launch { run() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun closeText(): String {
        val near = Store.state.value.items.filter { !it.pos.hit && (it.pos.gapPct() ?: 99.0) < Schedule.NEAR }.map { it.symbol }
        return if (near.isEmpty()) "Watching closely" else "Watching ${near.take(3).joinToString(", ")} closely"
    }

    /** Every 20 seconds while a stock is near its stop; hands back to the 5-minute alarm when none is. */
    private suspend fun run() {
        while (scope.isActive) {
            val w = (wake ?: (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stoploss:check").also { wake = it })
            w.acquire(60_000L)
            runCatching { withTimeoutOrNull(40_000) { Checker.check(this@Watcher, minGap = 10) } }
            if (w.isHeld) w.release()
            val d = Schedule.decide(System.currentTimeMillis() / 1000, gaps())
            if (!d.fast) { plan(this); stopSelf(); return }
            val text = closeText()
            if (text != shown) { shown = text; getSystemService(android.app.NotificationManager::class.java).notify(Notify.ONGOING_ID, Notify.ongoing(this, text)) }
            delay(Schedule.FAST * 1000)
        }
    }
}

/** The 5-minute (or market-open) wake-up: one price check, then plan the next step. */
class Wake : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(40_000) { Checker.check(context, minGap = 10) }
                if (!Watcher.plan(context)) Notify.resume(context)
            } finally { done.finish() }
        }
    }
}

/** 9:00 AM and 3:35 PM jobs. */
class Daily : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val t = System.currentTimeMillis() / 1000
                withTimeoutOrNull(45_000) { if (intent.getStringExtra("job") == "close") Watcher.close(context, t) else Watcher.morning(context, t) }
                Watcher.plan(context)
            } finally { done.finish() }
        }
    }
}

class Boot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { Watcher.plan(context) }
}
