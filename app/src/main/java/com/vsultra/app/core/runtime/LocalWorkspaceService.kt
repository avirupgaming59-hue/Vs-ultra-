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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.vsultra.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LocalWorkspaceServiceState(
    val isRunning: Boolean = false,
    val activePort: Int = 0,
    val modeLabel: String = "Standby",
    val wakeLockHeld: Boolean = false,
    val memorySummary: String = "",
)

/**
 * Resilient Foreground Service for local coding sessions (`code-server`, AI Localhost orchestrator,
 * and Built-in Terminal dev servers). Shows active port + JVM memory status in a persistent notification
 * and manages an optional CPU PARTIAL_WAKE_LOCK to prevent ColorOS / Doze throttling while builds run.
 */
class LocalWorkspaceService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseWakeLock()
                _state.value = LocalWorkspaceServiceState(isRunning = false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_WAKELOCK -> {
                val enable = intent.getBooleanExtra(EXTRA_WAKELOCK_ENABLED, !(_state.value.wakeLockHeld))
                val port = intent.getIntExtra(EXTRA_PORT, _state.value.activePort)
                val modeLabel = intent.getStringExtra(EXTRA_MODE_LABEL) ?: _state.value.modeLabel
                if (enable) acquireWakeLock() else releaseWakeLock()
                updateForegroundNotification(port, modeLabel)
                return START_STICKY
            }

            else -> {
                val port = intent?.getIntExtra(EXTRA_PORT, _state.value.activePort) ?: _state.value.activePort
                val modeLabel = intent?.getStringExtra(EXTRA_MODE_LABEL)?.ifBlank { null } ?: "Local Workspace"
                val wantWakeLock = intent?.getBooleanExtra(EXTRA_WAKELOCK_ENABLED, _state.value.wakeLockHeld) ?: false
                if (wantWakeLock) acquireWakeLock() else releaseWakeLock()
                updateForegroundNotification(port, modeLabel)
                return START_STICKY
            }
        }
    }

    private fun updateForegroundNotification(port: Int, modeLabel: String) {
        val mem = currentMemorySummary()
        val held = wakeLock?.isHeld == true
        val portText = if (port > 0) "127.0.0.1:$port" else "No active port"
        val wakeText = if (held) " • WakeLock ON" else ""
        val summary = "$modeLabel • $portText • $mem$wakeText"

        _state.value = LocalWorkspaceServiceState(
            isRunning = true,
            activePort = port,
            modeLabel = modeLabel,
            wakeLockHeld = held,
            memorySummary = mem,
        )

        val notification = buildNotification(summary, held)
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
        } catch (e: Exception) {
            Log.e(TAG, "Unable to promote LocalWorkspaceService to foreground: ${e.message}", e)
            releaseWakeLock()
            _state.value = _state.value.copy(isRunning = false, wakeLockHeld = false)
            stopSelf()
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            val current = wakeLock
            if (current?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                setReferenceCounted(false)
                // Bounded 2-hour timeout for safety against runaway battery drain
                acquire(2 * 60 * 60 * 1000L)
            }
            wakeLock = lock
        }.onFailure {
            Log.w(TAG, "Failed to acquire PARTIAL_WAKE_LOCK: ${it.message}")
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        }
        wakeLock = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Android dataSync foreground service budget reached; releasing WakeLock and stopping.")
        releaseWakeLock()
        _state.value = _state.value.copy(isRunning = false, wakeLockHeld = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        releaseWakeLock()
        _state.value = LocalWorkspaceServiceState(isRunning = false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun currentMemorySummary(): String {
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)).coerceAtLeast(1L)
        val maxMb = (rt.maxMemory() / (1024 * 1024)).coerceAtLeast(usedMb)
        return "${usedMb}MB/${maxMb}MB"
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VS Code Local Workspace",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps local code-server, terminal builds, and localhost dev servers active."
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(summary: String, wakeLockHeld: Boolean): Notification {
        val stopIntent = Intent(this, LocalWorkspaceService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val toggleWakeIntent = Intent(this, LocalWorkspaceService::class.java).apply {
            action = ACTION_TOGGLE_WAKELOCK
            putExtra(EXTRA_WAKELOCK_ENABLED, !wakeLockHeld)
        }
        val toggleWakePending = PendingIntent.getService(
            this,
            2,
            toggleWakeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("${getString(R.string.app_name)} Local Workspace")
            .setContentText(summary)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, if (wakeLockHeld) "WakeLock Off" else "WakeLock On", toggleWakePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    companion object {
        private const val TAG = "LocalWorkspaceSvc"
        private const val CHANNEL_ID = "vsultra_local_workspace_channel"
        private const val NOTIFICATION_ID = 4209
        private const val WAKELOCK_TAG = "vsultra:LocalWorkspaceWakeLock"

        const val EXTRA_PORT = "extra_port"
        const val EXTRA_MODE_LABEL = "extra_mode_label"
        const val EXTRA_WAKELOCK_ENABLED = "extra_wakelock_enabled"
        const val ACTION_STOP = "com.vsultra.app.ACTION_STOP_LOCAL_WORKSPACE"
        const val ACTION_TOGGLE_WAKELOCK = "com.vsultra.app.ACTION_TOGGLE_LOCAL_WAKELOCK"

        private val _state = MutableStateFlow(LocalWorkspaceServiceState())
        val serviceState: StateFlow<LocalWorkspaceServiceState> = _state.asStateFlow()

        fun start(
            context: Context,
            port: Int,
            modeLabel: String,
            wakeLockEnabled: Boolean,
        ): Boolean {
            val intent = Intent(context, LocalWorkspaceService::class.java).apply {
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_MODE_LABEL, modeLabel)
                putExtra(EXTRA_WAKELOCK_ENABLED, wakeLockEnabled)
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
                    Log.w(TAG, "ForegroundServiceStartNotAllowedException while starting LocalWorkspaceService.")
                } else {
                    Log.e(TAG, "Failed to start LocalWorkspaceService: ${e.message}", e)
                }
                false
            }
        }

        fun setWakeLockEnabled(context: Context, enabled: Boolean) {
            val cur = _state.value
            if (!cur.isRunning) {
                _state.value = cur.copy(wakeLockHeld = enabled)
                return
            }
            val intent = Intent(context, LocalWorkspaceService::class.java).apply {
                action = ACTION_TOGGLE_WAKELOCK
                putExtra(EXTRA_WAKELOCK_ENABLED, enabled)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to update WakeLock on LocalWorkspaceService: ${e.message}")
            }
        }

        fun stop(context: Context) {
            _state.value = LocalWorkspaceServiceState(isRunning = false)
            runCatching { context.stopService(Intent(context, LocalWorkspaceService::class.java)) }
        }
    }
}
