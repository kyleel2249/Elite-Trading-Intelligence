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
import android.os.PowerManager
import com.sigmael.bot.data.PhoneDirect
import com.sigmael.bot.data.TradeApiClient
import com.sigmael.bot.domain.DeskStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps the app running while auto-trade is on and shows the agents' latest status. With manual agents this phone triggers each cycle; orders are sent by the server, or by this phone when phone-direct is on. */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var poll: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastDaySlot = -1L
    private var lastError: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Auto-trade", NotificationManager.IMPORTANCE_LOW))
        val first = notification("Auto-trade is ON")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, first)
        if (poll?.isActive != true) poll = scope.launch {
            val api = TradeApiClient()
            val phone = PhoneDirect(applicationContext)
            while (isActive) {
                runCatching { TradeAlerts.check(applicationContext) }
                val phoneNote = if (phone.needsService) { holdAwake(); phoneCycle(phone, api) } else null
                phoneNote?.let { manager.notify(ID, notification(it)) }
                if (phone.agentsOn && phone.enabled) {
                    delay(65_000)
                    continue
                }
                try {
                    val status = api.agentStatus()
                    if (!status.enabled && phoneNote != null) {
                        delay(65_000) // only guarding this phone's own trades
                        continue
                    }
                    if (!status.enabled) {
                        stopSelf()
                        break
                    }
                    if (status.manual && !(phone.enabled && status.live)) {
                        holdAwake()
                        val slot = System.currentTimeMillis() / 900_000L
                        val due = if (slot == lastDaySlot) listOf(DeskStyle.SCALPING) else DeskStyle.entries.toList()
                        lastError = try {
                            api.runCycle(status, due)
                            lastDaySlot = slot
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.message
                        }
                    }
                    manager.notify(ID, notification(lastError?.let { "Agents did not run: $it" } ?: status.text))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    manager.notify(ID, notification("Auto-trade is ON · status unavailable, retrying"))
                }
                delay(65_000) // stays within the server's demo rate limit
            }
        }
        return START_STICKY
    }

    /** Phone-direct: keep trailing stops in place, then run the styles that are due. */
    private suspend fun phoneCycle(phone: PhoneDirect, api: TradeApiClient): String = try {
        val notes = mutableListOf<String>()
        phone.guard().takeIf { it.isNotBlank() }?.let { notes += it }
        if (phone.agentsOn) {
            val saved = getSharedPreferences("trade_desk", Context.MODE_PRIVATE)
            val leverage = saved.getInt("leverage", 1).coerceAtLeast(1)
            val margin = saved.getString("marginMode", null) ?: "isolated"
            val slot = System.currentTimeMillis() / 900_000L
            val due = if (slot == lastDaySlot) listOf(DeskStyle.SCALPING) else DeskStyle.entries.toList()
            due.forEach { notes += phone.runCycle(api, it, leverage, margin) }
            lastDaySlot = slot
        }
        "Phone-direct · " + (if (phone.agentsOn) "agents ON" else "guarding open trades") + "\n" + notes.joinToString("\n")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Phone-direct · retrying: ${e.message}"
    }

    /** Keeps the CPU on between cycles; renewed each cycle and lapses by itself if the loop ends. */
    private fun holdAwake() {
        val lock = wake ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sigmael:agents")
            .apply { setReferenceCounted(false) }
            .also { wake = it }
        lock.acquire(180_000L)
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
        wake?.let { if (it.isHeld) it.release() }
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
