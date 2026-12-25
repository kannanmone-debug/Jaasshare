package com.example.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

class TransferForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var isForegroundStarted: Boolean = false
    private var lastWakeLockAcquireElapsedMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        pendingStartRequested = false
        activeInstance = this
        ensureChannel(this)
        // Immediately promote to foreground in onCreate() so Android's startForegroundService()
        // contract is always satisfied even if an ACTION_STOP arrives right after start.
        promoteToForeground(
            buildNotification(
                title = getString(R.string.app_name),
                text = "JAAS SHARE local transfer active",
                progress = -1,
                openProgressScreen = false
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        when (intent?.action) {
            ACTION_STOP -> {
                if (!isForegroundStarted) {
                    promoteToForeground(
                        buildNotification(
                            title = getString(R.string.app_name),
                            text = "Stopping transfer service",
                            progress = -1,
                            openProgressScreen = false
                        )
                    )
                }
                releaseTransferLocks()
                runCatching {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
                isForegroundStarted = false
                // Use stopSelf(startId) so a newer queued start command is not cancelled prematurely.
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_RECEIVER -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.notification_receiver_title)
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Ready to receive offline transfers"
                promoteToForeground(buildNotification(title, text, -1, openProgressScreen = false))
                releaseTransferLocks()
            }
            ACTION_TRANSFER -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.notification_transfer_title)
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "Transferring files offline…"
                val progress = intent.getIntExtra(EXTRA_PROGRESS, -1)
                promoteToForeground(buildNotification(title, text, progress, openProgressScreen = true))
                acquireTransferLocks()
            }
            else -> {
                promoteToForeground(
                    buildNotification(
                        title = getString(R.string.app_name),
                        text = "JAAS SHARE local transfer active",
                        progress = -1,
                        openProgressScreen = false
                    )
                )
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ (API 35+) dataSync foreground service timeout handler.
     * Cleanly releases WakeLock/WifiLock and stops the service to avoid RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached (fgsType=$fgsType); releasing locks and stopping.")
        releaseTransferLocks()
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        isForegroundStarted = false
        stopSelf(startId)
    }

    override fun onDestroy() {
        isServiceRunning = false
        isForegroundStarted = false
        if (activeInstance === this) {
            activeInstance = null
        }
        releaseTransferLocks()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isForegroundStarted = true
        }.onFailure { err ->
            Log.w(TAG, "Typed startForeground failed (${err.message}); falling back to untyped startForeground")
            runCatching {
                startForeground(NOTIFICATION_ID, notification)
                isForegroundStarted = true
            }
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        progress: Int,
        openProgressScreen: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (openProgressScreen) {
                putExtra(EXTRA_OPEN_TRANSFER_PROGRESS, true)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            if (openProgressScreen) 2 else 0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jaas_share)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (progress in 0..100) {
            builder.setProgress(100, progress, false)
        }
        return builder.build()
    }

    @Suppress("DEPRECATION")
    private fun acquireTransferLocks() {
        runCatching {
            val now = SystemClock.elapsedRealtime()
            val shouldAcquire = wakeLock?.isHeld != true ||
                (now - lastWakeLockAcquireElapsedMs) >= WAKELOCK_RENEW_INTERVAL_MS
            if (shouldAcquire) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val lock = wakeLock ?: pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "JaasShare::TransferWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
                lock?.acquire(WAKELOCK_TIMEOUT_MS)
                wakeLock = lock
                lastWakeLockAcquireElapsedMs = now
            }
        }
        runCatching {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "JaasShare::HighPerfWifiLock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    internal fun renewWakeLockIfActive() {
        if (wakeLock != null) {
            acquireTransferLocks()
        }
    }

    private fun releaseTransferLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        lastWakeLockAcquireElapsedMs = 0L
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    companion object {
        private const val TAG = "TransferFGS"
        private const val CHANNEL_ID = "jaas_share_transfer_channel"
        private const val NOTIFICATION_ID = 4821
        private const val ACTION_RECEIVER = "com.example.transfer.ACTION_RECEIVER"
        private const val ACTION_TRANSFER = "com.example.transfer.ACTION_TRANSFER"
        private const val ACTION_STOP = "com.example.transfer.ACTION_STOP"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_PROGRESS = "extra_progress"
        const val EXTRA_OPEN_TRANSFER_PROGRESS = "com.example.transfer.EXTRA_OPEN_TRANSFER_PROGRESS"
        private const val WAKELOCK_TIMEOUT_MS = 60L * 60L * 1000L // 60 min guard, renewed during active transfers
        private const val WAKELOCK_RENEW_INTERVAL_MS = 15L * 60L * 1000L

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var pendingStartRequested: Boolean = false

        @Volatile
        private var activeInstance: TransferForegroundService? = null

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_transfer_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_transfer_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }

        private fun dispatchServiceIntent(context: Context, intent: Intent) {
            pendingStartRequested = true
            // If service is already running in foreground (e.g. Receiver Mode active while screen is OFF),
            // use startService() so Android 12+ never raises ForegroundServiceStartNotAllowedException.
            if (isServiceRunning) {
                val delivered = runCatching {
                    context.startService(intent)
                    true
                }.getOrDefault(false)
                if (delivered) return
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                pendingStartRequested = false
                Log.w(TAG, "Unable to start foreground service (${intent.action}): ${err.message}")
            }
        }

        fun startReceiverNotification(context: Context, deviceName: String, port: Int) {
            ensureChannel(context)
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_RECEIVER
                putExtra(EXTRA_TITLE, "JAAS SHARE Receiver Active")
                putExtra(EXTRA_TEXT, "$deviceName ready to receive")
            }
            dispatchServiceIntent(context, intent)
        }

        fun startTransferNotification(context: Context, title: String, text: String, progressPercent: Int) {
            ensureChannel(context)
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_TRANSFER
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_PROGRESS, progressPercent)
            }
            dispatchServiceIntent(context, intent)
        }

        fun updateProgress(context: Context, title: String, text: String, progressPercent: Int) {
            ensureChannel(context)
            activeInstance?.renewWakeLockIfActive()
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TRANSFER_PROGRESS, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                2,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_jaas_share)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(pendingIntent)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setProgress(100, progressPercent.coerceIn(0, 100), false)
                .build()
            runCatching { nm.notify(NOTIFICATION_ID, notification) }
        }

        fun showCompletionNotification(context: Context, title: String, text: String) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    COMPLETE_CHANNEL_ID,
                    "JAAS SHARE Completed Transfers",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notifies when offline file transfers finish"
                }
                nm.createNotificationChannel(channel)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TRANSFER_PROGRESS, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, COMPLETE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_jaas_share)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            runCatching { nm.notify(COMPLETE_NOTIFICATION_ID, notification) }
        }

        fun stop(context: Context) {
            // Avoid spinning up the service solely to stop it when it was never started.
            if (!isServiceRunning && !pendingStartRequested) return
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        private const val COMPLETE_CHANNEL_ID = "jaas_share_complete_channel"
        private const val COMPLETE_NOTIFICATION_ID = 4822
    }
}
