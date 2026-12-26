package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Which bots also run their day version (every bot, from the first start of this build), what they have traded, and the last bar each acted on. */
object DayStyleStore {
    private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf<Set<String>>(emptySet())
        private set
    var results by mutableStateOf<Map<String, List<Double>>>(emptyMap())
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_day_style", Context.MODE_PRIVATE)
        prefs = p
        enabled = p.getStringSet("enabled", emptySet()).orEmpty().toSet()
        // Every bot and agent trades Live, including its day version. Runs once, so a bot switched off later by hand stays off.
        if (!p.getBoolean("all_live_v1", false)) {
            enabled = DayStyle.bots.map { it.first }.toSet()
            p.edit().putStringSet("enabled", enabled).putBoolean("all_live_v1", true).apply()
        }
        results = DayStyle.bots.map { it.first }.associateWith { id ->
            p.getString("results:$id", "").orEmpty().split(',').mapNotNull { it.toDoubleOrNull() }
        }
    }

    fun toggle(botId: String) {
        enabled = if (botId in enabled) enabled - botId else enabled + botId
        prefs?.edit()?.putStringSet("enabled", enabled)?.apply()
    }

    fun record(botId: String, netPct: Double) {
        val next = (results[botId].orEmpty() + netPct).takeLast(1000)
        results = results + (botId to next)
        prefs?.edit()?.putString("results:$botId", next.joinToString(","))?.apply()
    }

    fun usedBar(key: String): Long = prefs?.getLong("bar:$key", 0L) ?: 0L

    fun markBar(key: String, barT: Long) {
        prefs?.edit()?.putLong("bar:$key", barT)?.apply()
    }
}
