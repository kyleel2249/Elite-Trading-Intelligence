package com.sigmael.bot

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
import com.sigmael.bot.data.TradeApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps the app running while auto-trade is on and shows the agents' latest status. Trading itself runs on the server. */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var poll: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Auto-trade", NotificationManager.IMPORTANCE_LOW))
        val first = notification("Auto-trade is ON")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, first)
        if (poll?.isActive != true) poll = scope.launch {
            val api = TradeApiClient()
            while (isActive) {
                runCatching { TradeAlerts.check(applicationContext) }
                try {
                    val status = api.agentStatus()
                    if (!status.enabled) {
                        stopSelf()
                        break
                    }
                    manager.notify(ID, notification(status.text))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    manager.notify(ID, notification("Auto-trade is ON · status unavailable, retrying"))
                }
                delay(60_000)
            }
        }
        return START_STICKY
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sigmael auto-trade")
            .setContentText(text.lineSequence().first())
            .setStyle(Notification.BigTextStyle().bigText(text.take(600)))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "autotrade"
        private const val ID = 41

        /** Android refuses a background start; the next visible refresh starts it. */
        fun set(context: Context, on: Boolean) {
            val intent = Intent(context, AgentService::class.java)
            runCatching { if (on) context.startForegroundService(intent) else context.stopService(intent) }
        }
    }
}
