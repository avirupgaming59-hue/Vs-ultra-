package com.vsultra.app.core.runtime

import android.app.ForegroundServiceStartNotAllowedException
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
import com.vsultra.app.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bounded Keep-Alive Foreground Service for active workspace sync/preview sessions.
 *
 * Android 11-16 Behavior & Limitations:
 * - Android 11-13 (API 30-32): runs as a standard foreground service until stopped.
 * - Android 14 (API 34): requires explicit `FOREGROUND_SERVICE_TYPE_DATA_SYNC` declaration and
 *   runtime `ServiceCompat.startForeground(...)` type binding.
 * - Android 15-16 (API 35-36): `dataSync` foreground services are subject to a cumulative
 *   6-hour/24-hour OS execution budget. When exhausted, the OS invokes `onTimeout(startId, fgsType)`
 *   instead of allowing unlimited background execution. This service handles `onTimeout` cleanly
 *   by calling `stopSelf()` so the app never crashes with `RemoteServiceException`, while local
 *   in-process loopback servers continue running whenever the app is in the foreground.
 */
class RuntimeForegroundService : Service() {
    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isRunning.set(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val activePorts = intent?.getStringExtra(EXTRA_SUMMARY) ?: "Loopback workspace engine active"
        val notification = buildNotification(activePorts)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isRunning.set(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground state: ${e.message}", e)
            isRunning.set(false)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Android OS dataSync foreground budget reached (fgsType=$fgsType); stopping service cleanly.")
        isRunning.set(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        isRunning.set(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VS Shell Local Runtime",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Bounded keep-alive notification for local HTTP workspace servers and finite sync operations."
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(summary: String): Notification {
        val stopIntent = Intent(this, RuntimeForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(summary)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "RuntimeFgService"
        private const val CHANNEL_ID = "vsshell_runtime_channel"
        private const val NOTIFICATION_ID = 4108
        const val EXTRA_SUMMARY = "runtime_summary"
        const val ACTION_STOP = "com.vsultra.app.ACTION_STOP_RUNTIME_FG"

        private val isRunning = AtomicBoolean(false)

        fun isServiceActive(): Boolean = isRunning.get()

        fun start(context: Context, summary: String): Boolean {
            val intent = Intent(context, RuntimeForegroundService::class.java).apply {
                putExtra(EXTRA_SUMMARY, summary)
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "ForegroundServiceStartNotAllowedException: app not in eligible foreground state.")
                } else {
                    Log.e(TAG, "Unable to start RuntimeForegroundService: ${e.message}", e)
                }
                false
            }
        }

        fun stop(context: Context) {
            isRunning.set(false)
            context.stopService(Intent(context, RuntimeForegroundService::class.java))
        }
    }
}
