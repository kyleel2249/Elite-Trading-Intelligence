package com.scalper.bot.trading

import org.json.JSONObject

sealed interface RemoteCommand {
    object Status : RemoteCommand
    object Stop : RemoteCommand
    data class Pause(val minutes: Int) : RemoteCommand
    object Resume : RemoteCommand
    object Help : RemoteCommand
}

data class RemoteUpdate(val id: Long, val chatId: String, val sentAtSec: Long, val text: String)

/** Parsing for the Telegram remote control. Only stopping and pausing are offered, plus lifting a pause. */
object RemoteCommands {
    const val RESUME_MAX_AGE_SEC = 120L
    const val HELP = "/status, /stop, /pause <minutes>, /resume (lifts a pause). Starting the bot is only possible in the app."

    fun parse(text: String): RemoteCommand? {
        val parts = text.trim().split(Regex("\\s+"))
        return when (parts.first().substringBefore('@').lowercase()) {
            "/status" -> RemoteCommand.Status
            "/stop" -> RemoteCommand.Stop
            "/pause" -> RemoteCommand.Pause(parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 1440) ?: 60)
            "/resume" -> RemoteCommand.Resume
            "/help", "/start" -> RemoteCommand.Help
            else -> null
        }
    }

    /** The command to run, or null for strangers, unknown text and out-of-date resume requests. */
    fun accept(update: RemoteUpdate, allowedChatId: String, nowSec: Long): RemoteCommand? {
        if (allowedChatId.isBlank() || update.chatId != allowedChatId) return null
        val command = parse(update.text) ?: return null
        return if (command == RemoteCommand.Resume && nowSec - update.sentAtSec > RESUME_MAX_AGE_SEC) null else command
    }

    fun parseUpdates(body: String): List<RemoteUpdate> {
        val root = try { JSONObject(body) } catch (_: Exception) { return emptyList() }
        val rows = if (root.optBoolean("ok")) root.optJSONArray("result") else null
        if (rows == null) return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val o = rows.optJSONObject(i) ?: return@mapNotNull null
            val m = o.optJSONObject("message")
            RemoteUpdate(o.optLong("update_id"), m?.optJSONObject("chat")?.opt("id")?.toString().orEmpty(), m?.optLong("date") ?: 0L, m?.optString("text").orEmpty())
        }
    }
}
