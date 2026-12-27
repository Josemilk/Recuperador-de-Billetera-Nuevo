package com.example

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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps generation / blockchain query work alive under modern Android limits.
 * Does not start duplicate work; reflects real running state in the notification.
 */
class RecoveryForegroundService : Service() {

    @Volatile
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Stop requested")
                stopWorkAndSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_STATUS -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Recuperación activa"
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Trabajo en curso"
                if (started) {
                    val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(title, text))
                }
                return START_STICKY
            }
            else -> {
                if (started) {
                    Log.i(TAG, "Already running — skip duplicate start")
                    val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(
                        NOTIFICATION_ID,
                        buildNotification("Recuperación activa", "Generación o consulta en curso")
                    )
                    return START_STICKY
                }
                createNotificationChannel()
                val notification = buildNotification(
                    "Recuperación activa",
                    "Generación o consulta a la blockchain en curso"
                )
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    started = true
                    Log.i(TAG, "Foreground started")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start foreground", e)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        started = false
        Log.i(TAG, "Service destroyed")
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep running if work is in progress; system may still kill under pressure
        Log.i(TAG, "Task removed — service continues if started=$started")
        super.onTaskRemoved(rootIntent)
    }

    private fun stopWorkAndSelf() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) { }
        started = false
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Recuperación en segundo plano",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Estado real de generación y consultas blockchain"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, RecoveryForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Detener", stopPending)
            .build()
    }

    companion object {
        private const val TAG = "RecoveryFgService"
        const val CHANNEL_ID = "recovery_fg_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.example.action.STOP_RECOVERY"
        const val ACTION_UPDATE_STATUS = "com.example.action.UPDATE_STATUS"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"

        fun start(context: Context) {
            val i = Intent(context, RecoveryForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            val i = Intent(context, RecoveryForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "stop: ${e.message}")
            }
        }

        fun updateStatus(context: Context, title: String, text: String) {
            val i = Intent(context, RecoveryForegroundService::class.java).apply {
                action = ACTION_UPDATE_STATUS
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
            }
            try {
                context.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "updateStatus: ${e.message}")
            }
        }
    }
}
