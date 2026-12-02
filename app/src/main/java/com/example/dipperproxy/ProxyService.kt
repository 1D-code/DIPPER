package com.example.dipperproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import engine.Engine
import java.io.File

/**
 * Keeps the Go proxy alive in the background and (optionally) points the phone at it.
 * Safety rules so you can't get stuck offline:
 *  - the phone proxy is only switched on AFTER the engine started successfully
 *  - it is always switched off when the service stops
 *  - START_STICKY: if Android kills us while the phone proxy is on, the system restarts us
 */
class ProxyService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Proxy status", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Dipper is running")
            .setContentText("Listening on $ADDR")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setColor(0xFFA855F7.toInt())
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }

        try {
            Engine.setPassthrough(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_PASSTHROUGH, true))
            if (!Engine.isRunning()) {
                Engine.start(ADDR, File(filesDir, "ca").path)
            }
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_AUTO_PROXY, true)) {
                SystemProxy.set(this)
            }
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        SystemProxy.clearIfOurs(this) // first: make sure the phone can reach the internet again
        try {
            Engine.stop()
        } catch (e: Exception) {
            // ignore: we are shutting down anyway
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "proxy"
        const val ADDR = "127.0.0.1:8080"
        const val PREFS = "prefs"
        const val KEY_AUTO_PROXY = "auto_proxy"
        const val KEY_PASSTHROUGH = "passthrough"

        @Volatile
        var lastError: String? = null
    }
}
