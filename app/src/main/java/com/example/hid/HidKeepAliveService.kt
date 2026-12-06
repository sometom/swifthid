package com.example.hid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.example.MainActivity
import com.example.R
import com.example.SwiftHidApplication

/**
 * Lightweight connected-device foreground service that keeps the Bluetooth HID session alive
 * while the screen is locked or the user switches away briefly.
 */
class HidKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val app = application as? SwiftHidApplication
        if (app != null && !app.hasConnectPermission()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val hostName = intent?.getStringExtra(EXTRA_HOST_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: (app?.connectionState as? ConnectionState.Connected)?.hostName
            ?: getString(R.string.app_name)

        promoteToForeground(hostName)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        (application as? SwiftHidApplication)?.apply {
            disconnect()
            pauseHidIfIdle()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun promoteToForeground(hostName: String) {
        val notification = buildNotification(hostName)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: IllegalStateException) {
            stopSelf()
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(hostName: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_swifthid)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_connected_text, hostName))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(contentIntent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "swifthid_connection"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_HOST_NAME = "extra_host_name"
        const val ACTION_STOP = "com.example.hid.ACTION_STOP_KEEP_ALIVE"

        fun start(context: Context, hostName: String) {
            val intent = Intent(context, HidKeepAliveService::class.java)
                .putExtra(EXTRA_HOST_NAME, hostName)
            try {
                context.startForegroundService(intent)
            } catch (_: IllegalStateException) {
                // Background FGS launch restricted by platform state.
            } catch (_: SecurityException) {
                // Missing Bluetooth Connect permission.
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, HidKeepAliveService::class.java))
            } catch (_: IllegalStateException) {
                // Ignored
            }
        }
    }
}
