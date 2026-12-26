package com.scalper.bot.trading

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.scalper.bot.AppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keep-alive for [AutoTradeController]. It does no trading itself: it makes Android treat the app as actively working
 * (foreground service + notification), holds a partial wake lock so the CPU keeps running with the screen off, and
 * restarts the process (START_STICKY) if the system kills it, at which point the controller restores its saved state.
 * It also keeps the FX retest CFD engine ([FxRetestCfdEngine]) alive for as long as auto-trading runs.
 */
class AutoTradeService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var heartbeat: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AppGraph.init(applicationContext)
            AutoTradeController.stop("[AUTO STOPPED] Stopped from the notification.")
            shutdown()
            return START_NOT_STICKY
        }
        // Must happen within seconds of startForegroundService, so do it before anything heavy.
        if (!promoteToForeground()) {
            shutdown()
            return START_NOT_STICKY
        }
        // After a process kill there is no Activity, so rebuild the app graph here; this also restores the controller.
        AppGraph.init(applicationContext)
        if (!AutoTradeController.isRunning) {
            shutdown()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        acquireWifiLock()
        startHeartbeat()
        PhoneWatchdog.beat(force = true)
        return START_STICKY
    }

    private fun promoteToForeground(): Boolean {
        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun startHeartbeat() {
        heartbeat?.cancel()
        heartbeat = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (!AutoTradeController.isRunning) {
                    shutdown()
                    return@launch
                }
                acquireWakeLock() // renew; the lock is time-limited so a crash can never leave it held forever
                acquireWifiLock() // no-op while held; re-takes it if the system dropped it
                PhoneWatchdog.beat()
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification())
            }
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jpsigmafx:autotrade").also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    /** Keeps Wi-Fi from sleeping with the screen off, so price feeds and orders keep flowing on a locked phone. Best effort. */
    private fun acquireWifiLock() {
        try {
            if (wifiLock?.isHeld == true) return
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            @Suppress("DEPRECATION")
            val lock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "scalperbot:autotrade")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (_: Exception) { /* no Wi-Fi hardware or the system refused; mobile data is unaffected */ }
    }

    private fun releaseWakeLock() {
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) { /* already released */ }
        wakeLock = null
        try { wifiLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) { /* already released */ }
        wifiLock = null
    }

    private fun shutdown() {
        heartbeat?.cancel()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        PhoneWatchdog.beat(force = true) // reports a deliberate stop, so it is not mistaken for silence
        heartbeat?.cancel()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Auto-trading status", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while the bots are trading in the background."
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, com.scalper.bot.hostLaunchIntent(this), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, AutoTradeService::class.java).setAction(ACTION_STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Sigmael Auto Trade is auto-trading")
            .setContentText(AutoTradeController.statusLine())
            .setStyle(NotificationCompat.BigTextStyle().bigText(AutoTradeController.statusLine()))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Stop auto-trading", stop)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.scalper.bot.action.STOP_AUTOTRADE"
        private const val CHANNEL_ID = "autotrade_status"
        private const val NOTIFICATION_ID = 4101
        private const val HEARTBEAT_MS = 15_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 3 * 60_000L

        /** False when Android refuses a foreground start (for example from a restricted background state). */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, AutoTradeService::class.java))
            true
        } catch (e: Exception) {
            false
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, AutoTradeService::class.java)) } catch (_: Exception) { /* not running */ }
        }
    }
}

/**
 * Phones aggressively limit network and CPU for apps that are not exempt from battery optimisation, even with a
 * foreground service. This lets the UI show whether the exemption is granted and open the right system screen.
 */
object BackgroundRunSupport {
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** Direct "allow" prompt; callers fall back to [fallbackIntent] if no activity handles it. */
    fun requestIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun fallbackIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
