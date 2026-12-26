package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The switch is permanently off so no order can skip a protection. */
object PureStrategyStore {
    @Volatile private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf(false)
        private set
    var stats by mutableStateOf(PureStats())
        private set

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_pure_strategy", Context.MODE_PRIVATE)
        prefs = p
        enabled = false
        stats = PureStats.decode(p.getString("stats", null))
    }

    fun updateEnabled(value: Boolean) {
        enabled = false
    }

    fun record(bot: String, strategies: List<String>, netUsd: Double, fees: Double, liquidated: Boolean) =
        save(stats.record(bot, strategies, netUsd, fees, liquidated))

    fun resetStats() = save(PureStats())

    private fun save(next: PureStats) {
        stats = next
        prefs?.edit()?.putString("stats", next.encode())?.apply()
    }
}
