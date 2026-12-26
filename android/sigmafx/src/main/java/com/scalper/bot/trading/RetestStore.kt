package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Persisted FX retest agent switches plus each agent's latest status, observable by Compose. */
object RetestStore {
    private var prefs: SharedPreferences? = null

    var enabled by mutableStateOf(true)
        private set
    var disabled by mutableStateOf<Set<String>>(emptySet())
        private set
    val status = mutableStateMapOf<RetestAgent, String>()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_fx_retest", Context.MODE_PRIVATE)
        prefs = p
        enabled = p.getBoolean("enabled", true)
        disabled = p.getString("disabled", "").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
    }

    fun agentOn(a: RetestAgent): Boolean = a.name !in disabled

    fun setEnabledAll(on: Boolean) { enabled = on; save() }
    fun toggle(a: RetestAgent) { disabled = if (a.name in disabled) disabled - a.name else disabled + a.name; save() }

    private fun save() {
        prefs?.edit()?.putBoolean("enabled", enabled)?.putString("disabled", disabled.joinToString(","))?.apply()
    }
}
