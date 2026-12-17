package com.bitchord.hifibridge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.bitchord.hifibridge.runtime.BridgeRuntime

class AddonForegroundService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        BridgeRuntime.init(this)
        val cfg = BridgeRuntime.config.value
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification(cfg.unifiedInstallUrl()))
        BridgeRuntime.startServerLocked()
        return START_STICKY
    }

    override fun onDestroy() {
        BridgeRuntime.stopServerLocked()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "Hi-Fi Bridge Local Server", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(url: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("BitChord Hi-Fi Bridge Running")
            .setContentText(url)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "hifi_bridge_server"
        private const val NOTIFICATION_ID = 1001
    }
}
