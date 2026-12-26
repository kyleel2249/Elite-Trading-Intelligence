package com.scalper.bot.trading

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.BackendConfig
import com.scalper.bot.data.TradingModeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Tells the backend this phone is still trading, so the server can raise a Telegram alert when it goes quiet. */
object PhoneWatchdog {
    private const val EVERY_MS = 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastSentMs = 0L

    var status by mutableStateOf("Watchdog: starts when auto-trading runs")
        private set

    /** Safe to call often; sends at most once a minute unless [force]. Call from the main thread. */
    fun beat(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSentMs < EVERY_MS) return
        lastSentMs = now
        val running = AutoTradeController.isRunning
        val mode = TradingModeStore.current()
        val livePositions = OrderLedger.all().count { it.mode == TradingModeStore.LIVE && it.active }
        scope.launch {
            status = try {
                val token = if (BackendConfig.isConfigured) AuthRepository.idToken() else null
                if (token == null) {
                    "Watchdog off: needs the backend and a signed-in account"
                } else {
                    val body = JSONObject().put("running", running).put("mode", mode).put("livePositions", livePositions).toString()
                    val code = ApiClient.postJson("/api/watchdog/heartbeat", body, token).code
                    if (code == 200) "Watchdog: server heard this phone" else "Watchdog not recorded (HTTP $code)"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Watchdog: server unreachable"
            }
        }
    }
}
