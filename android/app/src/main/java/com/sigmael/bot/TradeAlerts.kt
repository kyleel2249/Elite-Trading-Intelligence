package com.sigmael.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.sigmael.bot.data.TradeApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Native trade notifications. A WebView cannot receive browser push, so the app reads the same feed itself. */
object TradeAlerts {
    private const val CHANNEL = "trade-alerts"

    suspend fun check(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Trade alerts", NotificationManager.IMPORTANCE_HIGH))
        val prefs = context.getSharedPreferences("trade-alerts", Context.MODE_PRIVATE)
        val api = TradeApiClient()
        for (mode in listOf("demo", "live")) {
            val notes = runCatching { api.notifications(mode) }.getOrNull() ?: continue
            val last = prefs.getLong(mode, -1L)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            if (last >= 0) notes.filter { it.at > last }.take(8).reversed().forEach {
                manager.notify(it.id, 1, Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle((if (mode == "live") "LIVE · " else "Demo · ") + it.title)
                    .setContentText(it.body)
                    .setStyle(Notification.BigTextStyle().bigText(it.body))
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setAutoCancel(true).build())
            }
            prefs.edit().putLong(mode, maxOf(last, notes.maxOfOrNull { it.at } ?: 0L)).apply()
        }
    }

    /** Fallback while the auto-trade service is off. Android allows no more than one run every 15 minutes. */
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(52) != null) return
        scheduler.schedule(JobInfo.Builder(52, ComponentName(context, TradeAlertJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60_000L).setPersisted(true).build())
    }
}

class TradeAlertJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        CoroutineScope(Dispatchers.Main).launch {
            runCatching { TradeAlerts.check(applicationContext) }
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
