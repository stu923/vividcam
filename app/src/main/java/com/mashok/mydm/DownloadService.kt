package com.mashok.mydm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** Keeps downloads alive when the app is in the background. */
class DownloadService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private val tick = object : Runnable {
        override fun run() {
            if (Engine.activeCount() == 0) { finish(); return }
            getSystemService(NotificationManager::class.java).notify(1, build())
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(1, build())
        } catch (e: Throwable) {
            // the download still runs while the app is open
        }
        if (wake == null) {
            wake = runCatching {
                (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mydm:download")
                    .apply { acquire(6L * 3600 * 1000) }
            }.getOrNull()
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        return START_NOT_STICKY
    }

    private fun build(): Notification {
        val active = Engine.downloads.filter { it.state == State.RUNNING || it.state == State.QUEUED }
        val first = active.firstOrNull()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "dl")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (active.size > 1) "Downloading ${active.size} videos" else (first?.title ?: "Downloading"))
            .setContentText(first?.status ?: "")
            .setProgress(100, first?.progress?.toInt() ?: 0, first == null)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun finish() {
        runCatching { wake?.release() }; wake = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        runCatching { wake?.release() }
        super.onDestroy()
    }
}
