package com.stoploss.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(Notify.ALERTS, "Stop-loss alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Stop hit, near stop, targets, IPO dates"
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(Notify.WATCHING, "Watching", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Shown while prices are being checked"
            setShowBadge(false)
        })
    }
}
