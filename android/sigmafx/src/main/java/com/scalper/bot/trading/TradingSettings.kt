package com.scalper.bot.trading

import android.content.Context
import android.content.SharedPreferences

/** Legacy settings shape; there are no monetary exposure ceilings and no position-count limit. */
data class RiskConfig(
    val maxOpenPositions: Int = Int.MAX_VALUE,
    val dailyLossLimitUsd: Double = Double.POSITIVE_INFINITY, // profit-first: no daily drawdown stop; still tracked
    val maxConsecutiveLosses: Int = Int.MAX_VALUE, // loss streak is analytics, not an auto-stop
    val maxPriceAgeMs: Long = 20_000L
)

/** Everything the always-on trading runtime needs to survive a process restart: on/off state, parameters and risk limits. */
object TradingSettings {
    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) synchronized(this) {
            if (prefs == null) prefs = context.applicationContext.getSharedPreferences("jp_sigma_autotrade", Context.MODE_PRIVATE)
        }
    }

    private fun str(key: String, default: String): String = prefs?.getString(key, default) ?: default
    private fun put(key: String, value: String) { prefs?.edit()?.putString(key, value)?.apply() }

    var autoEnabled: Boolean
        get() = prefs?.getBoolean("auto_enabled", false) ?: false
        set(v) { prefs?.edit()?.putBoolean("auto_enabled", v)?.apply() }

    var directFallback: Boolean
        get() = prefs?.getBoolean("direct_fallback", true) ?: true
        set(v) { prefs?.edit()?.putBoolean("direct_fallback", v)?.apply() }

    /**
     * Opt-in: while Bitget refuses the server's network, send Live orders (agent orders included) from this device with the
     * keys in its vault. Off until the user turns it on, because server-side validation is not involved on this route.
     */
    var deviceExecution: Boolean
        get() = prefs?.getBoolean("device_execution", false) ?: false
        set(v) { prefs?.edit()?.putBoolean("device_execution", v)?.apply() }

    /** Legacy compatibility: currency concentration no longer blocks an otherwise valid entry. */
    var maxPerCurrency: Int
        get() = Int.MAX_VALUE
        set(@Suppress("UNUSED_PARAMETER") v) { prefs?.edit()?.remove("max_per_currency")?.apply() }

    /** Comma-separated pairs per department; null until the user changes the default. */
    var scalpPairs: String?
        get() = prefs?.getString("pairs_scalp", null)
        set(v) { prefs?.edit()?.putString("pairs_scalp", v)?.apply() }

    var dayPairs: String?
        get() = prefs?.getString("pairs_day", null)
        set(v) { prefs?.edit()?.putString("pairs_day", v)?.apply() }

    /** Separate persistent selections for Bitget CFD Forex; never mixed with USDT perpetual symbols. */
    var forexScalpPairs: String?
        get() = prefs?.getString("forex_pairs_scalp", null)
        set(v) { prefs?.edit()?.putString("forex_pairs_scalp", v)?.apply() }

    var forexDayPairs: String?
        get() = prefs?.getString("forex_pairs_day", null)
        set(v) { prefs?.edit()?.putString("forex_pairs_day", v)?.apply() }

    /** Rest a post-only entry briefly before paying the taker fee. */
    var makerFirst: Boolean
        get() = prefs?.getBoolean("maker_first", true) ?: true
        set(v) { prefs?.edit()?.putBoolean("maker_first", v)?.apply() }

    /** Number of take-profit levels (TP1..TPn); the last one is the full target. */
    var takeProfitLevels: Int
        get() = (prefs?.getInt("tp_levels", TakeProfitLadder.DEFAULT_LEVELS) ?: TakeProfitLadder.DEFAULT_LEVELS).coerceIn(1, TakeProfitLadder.MAX_LEVELS)
        set(v) { prefs?.edit()?.putInt("tp_levels", v.coerceIn(1, TakeProfitLadder.MAX_LEVELS))?.apply() }

    /** Take profit in equal parts at each TP level and lock the stop in profit behind it. */
    var livePartials: Boolean
        get() = prefs?.getBoolean("live_partials", true) ?: true
        set(v) { prefs?.edit()?.putBoolean("live_partials", v)?.apply() }

    var capitalUsd: Double
        get() = str("capital", "1").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        set(v) = put("capital", v.toString())

    var leverage: Int
        get() = str("leverage", "20").toIntOrNull()?.coerceAtLeast(1) ?: 20
        set(v) = put("leverage", v.toString())

    var tpPercent: Double
        get() = str("tp", "0.45").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 0.45
        set(v) = put("tp", v.toString())

    var slPercent: Double
        get() = str("sl", "0.20").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 0.20
        set(v) = put("sl", v.toString())

    var marginMode: String
        get() = str("margin", "Cross")
        set(v) = put("margin", v)

    var botName: String
        get() = str("bot", "")
        set(v) = put("bot", v)

    var alphaName: String
        get() = str("alpha", "")
        set(v) = put("alpha", v)

    /** Legacy compatibility only: capital preservation is no longer the bot objective. */
    var protectCapital: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") v) { prefs?.edit()?.putBoolean("protect", false)?.apply() }

    /** Pairs the bots may trade, as "exchange:SYMBOL" keys (for example "bitget:GBPUSDUSDT"). Empty means the default watchlist. */
    var watchlist: Set<String>
        get() = str("watchlist", "").split('|').filter { it.isNotBlank() }.toSet()
        set(v) = put("watchlist", v.joinToString("|"))

    var risk: RiskConfig
        get() {
            val d = RiskConfig()
            return RiskConfig(
                maxOpenPositions = Int.MAX_VALUE,
                dailyLossLimitUsd = Double.POSITIVE_INFINITY, // legacy saved daily limits are intentionally non-blocking in profit-first mode
                maxConsecutiveLosses = Int.MAX_VALUE, // streaks remain observable but do not suspend scalping
                maxPriceAgeMs = str("r_age", d.maxPriceAgeMs.toString()).toLongOrNull()?.coerceIn(5_000L, 120_000L) ?: d.maxPriceAgeMs
            )
        }
        set(v) {
            prefs?.edit()
                ?.putString("r_daily", v.dailyLossLimitUsd.toString())
                ?.putString("r_streak", v.maxConsecutiveLosses.toString())
                ?.putString("r_age", v.maxPriceAgeMs.toString())
                ?.apply()
        }

    // --- Persisted realised PnL and losing streak for performance analytics (not automatic trading stops) ---
    fun dailyRealized(mode: String, epochDay: Long): Double {
        if (str("pnl_day_$mode", "") != epochDay.toString()) return 0.0
        return str("pnl_$mode", "0").toDoubleOrNull() ?: 0.0
    }

    fun addRealized(mode: String, epochDay: Long, pnlUsd: Double): Double {
        val next = dailyRealized(mode, epochDay) + pnlUsd
        prefs?.edit()?.putString("pnl_day_$mode", epochDay.toString())?.putString("pnl_$mode", next.toString())?.apply()
        return next
    }

    fun consecutiveLosses(mode: String): Int = str("streak_$mode", "0").toIntOrNull() ?: 0
    fun setConsecutiveLosses(mode: String, n: Int) = put("streak_$mode", n.toString())

    // --- Latched suspension (survives restarts until the user resumes) ---
    var latchedReason: String?
        get() = str("latched_reason", "").takeIf { it.isNotEmpty() }
        set(v) = put("latched_reason", v ?: "")
}
