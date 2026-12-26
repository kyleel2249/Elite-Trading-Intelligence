package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.SecretBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Alerts and a remote stop through the user's own Telegram bot. The token is sealed on the device and never logged.
 * Commands are read while the app process is alive (the trading service keeps it alive).
 */
object TelegramBridge {
    private const val POLL_MS = 5_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    @Volatile private var token: String? = null
    @Volatile private var chatId: String = ""

    var status by mutableStateOf("Telegram not configured")
        private set

    val configured: Boolean get() = token != null && chatId.isNotEmpty()

    @Synchronized
    fun start(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_telegram", Context.MODE_PRIVATE)
        prefs = p
        scope.launch {
            token = p.getString("token", null)?.let { SecretBox.open(it) }
            chatId = p.getString("chat", "").orEmpty()
            if (configured) show("Telegram connected")
            while (isActive) {
                try { poll(p) } catch (e: CancellationException) { throw e } catch (_: Exception) { show("Telegram unreachable; retrying") }
                delay(POLL_MS)
            }
        }
    }

    private suspend fun show(text: String) = withContext(Dispatchers.Main) { status = text }

    fun configure(botToken: String, chat: String) {
        val t = botToken.trim()
        val c = chat.trim()
        if (!Regex("^\\d{5,}:[A-Za-z0-9_-]{20,}$").matches(t) || !Regex("^-?\\d{3,}$").matches(c)) {
            status = "Not saved: check the bot token and numeric chat id"
            return
        }
        scope.launch {
            val sealed = SecretBox.seal(t)
            if (sealed == null) {
                show("Not saved: secure storage is unavailable")
                return@launch
            }
            prefs?.edit()?.putString("token", sealed)?.putString("chat", c)?.putLong("offset", 0L)?.apply()
            token = t
            chatId = c
            show(if (send("JP SIGMA connected. " + RemoteCommands.HELP)) "Telegram connected; test message sent" else "Saved, but the test message failed")
        }
    }

    fun clear() {
        prefs?.edit()?.clear()?.apply()
        token = null
        chatId = ""
        status = "Telegram not configured"
    }

    fun alert(text: String) {
        if (!configured) return
        scope.launch { try { send(text) } catch (e: CancellationException) { throw e } catch (_: Exception) { show("Telegram alert failed") } }
    }

    private suspend fun send(text: String): Boolean {
        val t = token ?: return false
        return try {
            val body = JSONObject().put("chat_id", chatId).put("text", text.take(1000)).toString()
            ApiClient.send("POST", "https://api.telegram.org/bot$t/sendMessage", mapOf("content-type" to "application/json"), body).code == 200
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    private suspend fun poll(p: SharedPreferences) {
        val t = token ?: return
        if (chatId.isEmpty()) return
        val offset = p.getLong("offset", 0L)
        val r = ApiClient.getUrl("https://api.telegram.org/bot$t/getUpdates?timeout=0&offset=$offset")
        if (r.code != 200) {
            show("Telegram refused the bot token (HTTP ${r.code})")
            return
        }
        for (u in RemoteCommands.parseUpdates(r.body)) {
            // Advance first so a command can never run twice.
            p.edit().putLong("offset", u.id + 1).apply()
            val command = RemoteCommands.accept(u, chatId, System.currentTimeMillis() / 1000) ?: continue
            send(withContext(Dispatchers.Main) { run(command) })
        }
    }

    private fun run(command: RemoteCommand): String = when (command) {
        RemoteCommand.Status -> (if (AutoTradeController.isRunning) "RUNNING • " else "STOPPED • ") + AutoTradeController.statusLine() +
            (DeptRecords.blackout(System.currentTimeMillis())?.let { " • $it" } ?: "")
        RemoteCommand.Stop -> {
            AutoTradeController.stop("[REMOTE STOP] Stopped from Telegram.")
            "Bot stopped. ${EntryStopPolicy.openPositionProtection}"
        }
        is RemoteCommand.Pause -> {
            DeptRecords.pauseFor(command.minutes * 60_000L)
            "New entries paused for ${command.minutes} minutes."
        }
        RemoteCommand.Resume -> {
            DeptRecords.pauseFor(0L)
            "Pause lifted." + if (AutoTradeController.isRunning) "" else " The bot is still stopped; start it in the app."
        }
        RemoteCommand.Help -> RemoteCommands.HELP
    }
}
