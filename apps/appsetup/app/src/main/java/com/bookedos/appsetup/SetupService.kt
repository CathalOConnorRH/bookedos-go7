// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Keeps the process in the foreground while a setup runs, so leaving the page (or the screen going off) neither
 * freezes nor reclaims the download and install (review 2026-11-16, finding 8). It does no work itself: [Work]
 * does; this only holds the process up, with one quiet ongoing notification that opens the page.
 */
class SetupService : Service() {
    // While setup runs: the CPU stays awake with the screen off, and Wi-Fi leaves its power-saving mode (measured on the
    // Go 7: power save on cuts throughput). Both are let go when the service stops.
    private var wake: android.os.PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App setup", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_store)
            .setContentTitle("Installing apps")
            .setContentText("Open App stores & microG to see each step.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (wake == null) wake = getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "appsetup:setup").apply { setReferenceCounted(false); acquire(60 * 60 * 1000L) }
        @Suppress("DEPRECATION")
        if (wifi == null) wifi = getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "appsetup:setup").apply { setReferenceCounted(false); acquire() }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "setup"
        /** False when Android refused (the page is not in front, or a limit was reached). */
        fun start(ctx: Context): Boolean = runCatching { ctx.startForegroundService(Intent(ctx, SetupService::class.java)) }.isSuccess
        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, SetupService::class.java)) } }
    }
}
