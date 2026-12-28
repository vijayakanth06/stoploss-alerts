package com.stoploss.app

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.stoploss.core.Kind
import com.stoploss.core.Market

object Notify {
    const val ALERTS = "alerts"
    const val WATCHING = "watching"
    const val ONGOING_ID = 1
    const val RESUME_ID = 2_000_001

    private fun open(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun ongoing(ctx: Context, text: String): Notification =
        NotificationCompat.Builder(ctx, WATCHING)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Stop-loss")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open(ctx))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .build()

    fun appEnabled(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** True when alerts can actually show: notifications allowed and the alerts channel not turned off. */
    fun enabled(ctx: Context): Boolean {
        if (!appEnabled(ctx)) return false
        val ch = NotificationManagerCompat.from(ctx).getNotificationChannel(ALERTS) ?: return true
        return ch.importance != android.app.NotificationManager.IMPORTANCE_NONE
    }

    /** Shown when the background check couldn't restart by itself at market open. */
    fun resume(ctx: Context) {
        if (!enabled(ctx)) return
        val n = NotificationCompat.Builder(ctx, ALERTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Tap to resume price checks")
            .setContentText("Your phone stopped the background check. Open the app to watch your stops again.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open(ctx))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(RESUME_ID, n) } catch (_: SecurityException) {}
    }

    private const val GROUP = "stoploss.alerts"
    private const val SUMMARY_ID = 2_000_002
    private val lastShown = mutableMapOf<String, Long>()
    private val active = linkedMapOf<Int, String>()

    /**
     * Only essential alerts reach the phone: stop hit, profit target, new high, IPO dates and the day's close.
     * A near-stop warning and a new high show at most once a day per stock. Moving the stop up stays inside the app.
     */
    fun shouldShow(kind: Kind, key: String, t: Long): Boolean = synchronized(lastShown) {
        when (kind) {
            Kind.STOP_RAISED -> false
            Kind.NEAR_STOP, Kind.NEW_HIGH -> { // at most once a day per stock
                val k = "${kind.name}:$key"; val last = lastShown[k]
                val day = Market.now(t).toLocalDate()
                if (last != null && Market.now(last).toLocalDate() == day) false else { lastShown[k] = t; true }
            }
            else -> {
                val k = "${kind.name}:$key"; val last = lastShown[k]
                if (last != null && t - last < 10 * 60) false else { lastShown[k] = t; true }  // no repeats within 10 minutes
            }
        }
    }

    /** One notification per stock (or IPO): a newer alert replaces the older one, and they group under one summary. */
    fun alert(ctx: Context, kind: Kind, key: String, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val id = 1000 + (key.hashCode() and 0xFFFFF)
        val urgent = kind == Kind.STOP_HIT
        val n = NotificationCompat.Builder(ctx, ALERTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(if (urgent) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (urgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setSilent(kind == Kind.SUMMARY)
            .setOnlyAlertOnce(!urgent)
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setContentIntent(open(ctx))
            .apply { if (kind == Kind.SUMMARY) setStyle(NotificationCompat.BigTextStyle().bigText(body)) }
            .build()
        val nm = NotificationManagerCompat.from(ctx)
        try {
            nm.notify(id, n)
            synchronized(active) {
                val live = ctx.getSystemService(android.app.NotificationManager::class.java).activeNotifications.map { it.id }.toSet()
                active.keys.retainAll(live)
                active[id] = title
                if (active.size > 1) {
                    val sum = NotificationCompat.Builder(ctx, ALERTS)
                        .setSmallIcon(R.drawable.ic_stat)
                        .setContentTitle("${active.size} alerts")
                        .setStyle(NotificationCompat.InboxStyle().also { st -> active.values.toList().takeLast(5).reversed().forEach { st.addLine(it) } })
                        .setGroup(GROUP).setGroupSummary(true).setSilent(true).setAutoCancel(true)
                        .setContentIntent(open(ctx))
                        .build()
                    nm.notify(SUMMARY_ID, sum)
                }
            }
        } catch (_: SecurityException) {}
    }
}
