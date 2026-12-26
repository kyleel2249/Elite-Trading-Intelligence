package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Persisted department settings, observable by Compose. */
object DepartmentStore {
    private const val KEY = "departments"
    private var prefs: SharedPreferences? = null

    var config by mutableStateOf(DepartmentConfig())
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("jp_sigma_departments", Context.MODE_PRIVATE)
        prefs = p
        config = DepartmentConfig.decode(p.getString(KEY, null))
        // Every department and bot trades Live, with no promotion requirement. Runs once, so later manual choices stick.
        if (!p.getBoolean("all_live_v1", false)) {
            config = config.copy(scalpingEnabled = true, dayEnabled = true, liveDepartmentStrategies = true,
                liveDaySquadEnabled = true, dayRequiresPromotion = false).sanitized()
            p.edit().putString(KEY, config.encode()).putBoolean("all_live_v1", true).apply()
        }
    }

    fun update(next: DepartmentConfig) {
        config = next.sanitized()
        prefs?.edit()?.putString(KEY, config.encode())?.apply()
    }
}
