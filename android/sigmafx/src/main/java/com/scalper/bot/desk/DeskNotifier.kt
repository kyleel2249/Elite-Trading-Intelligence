package com.scalper.bot.desk

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat

/** System notifications for desk lifecycle changes and the daily report. A denied notification permission is simply ignored. */
object DeskNotifier {
    private const val CHANNEL = "desk_events"

    fun send(context: Context, id: Int, title: String, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trading desk", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val open = PendingIntent.getActivity(
                context, id, com.scalper.bot.hostLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            nm.notify(id, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(text.lineSequence().first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build())
        } catch (e: Exception) {
            Log.w("DeskNotifier", "notification not shown", e)
        }
    }
    /** High-priority channel for risk and execution-integrity alerts. */
    fun sendCritical(context: Context, id: Int, title: String, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = "desk_critical"
            if (nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(NotificationChannel(channel, "Critical trading alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Risk, execution and account-integrity alerts"
                    enableVibration(true)
                })
            }
            val open = PendingIntent.getActivity(
                context, id, com.scalper.bot.hostLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            nm.notify(id, NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text.lineSequence().first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build())
        } catch (e: Exception) {
            Log.w("DeskNotifier", "critical notification not shown", e)
        }
    }
}
