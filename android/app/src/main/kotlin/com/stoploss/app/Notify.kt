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

    fun alert(ctx: Context, id: Int, kind: Kind, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(ctx, ALERTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (kind == Kind.STOP_HIT) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (kind == Kind.STOP_HIT) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setContentIntent(open(ctx))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}
