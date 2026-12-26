package com.scalper.bot.risk

import java.time.DayOfWeek
import java.time.LocalDate

/** Hard limits applied before any order intent leaves the device. The backend re-validates independently. */
data class RiskLimits(
    // Capital, notional, leverage and loss-budget ceilings are enforced by the exchange, not the app.

    val blockWeekends: Boolean = false
)

data class OrderIntent(
    val symbol: String,
    val broker: String,
    val side: String,          // "LONG" | "SHORT"
    val capitalUsd: Double,
    val leverage: Int,
    val tpPercent: Double,
    val slPercent: Double,
    /** A closed 15m candle beyond this price invalidates the setup and ends the trade. */
    val invalidationPrice: Double? = null
)

data class RiskVerdict(val allowed: Boolean, val reasons: List<String>)

class RiskGuard(
    private val limits: RiskLimits = RiskLimits(),
    private val today: () -> LocalDate = { LocalDate.now() },
    /** Legacy test hook; production Live execution never enables a bypass. */
    private val bypass: () -> Boolean = { false }
) {
    @Volatile var killSwitch: Boolean = false
    private var realizedTodayUsd: Double = 0.0
    private var realizedDay: LocalDate = today()

    @Synchronized
    fun recordRealized(pnlUsd: Double) {
        if (!pnlUsd.isFinite()) return
        rollDay()
        realizedTodayUsd += pnlUsd
    }

    /**
     * Replaces today's realised figure with an exact one from the Live ledger, so the figure is never the sum of two
     * sources and an imported trade cannot be counted twice.
     */
    @Synchronized
    fun syncRealizedToday(pnlUsd: Double) {
        if (!pnlUsd.isFinite()) return
        rollDay()
        realizedTodayUsd = pnlUsd
    }

    @Synchronized
    fun realizedToday(): Double {
        rollDay()
        return realizedTodayUsd
    }

    @Synchronized
    fun evaluate(intent: OrderIntent): RiskVerdict {
        rollDay()
        val reasons = mutableListOf<String>()
        if (killSwitch) reasons += "Kill switch is engaged."
        if (bypass()) {
            // Only refuse orders that are not computable; every limit below is deactivated.
            if (intent.side != "LONG" && intent.side != "SHORT") reasons += "Side must be LONG or SHORT."
            if (intent.symbol.isBlank()) reasons += "Symbol is required."
            if (!intent.capitalUsd.isFinite() || intent.capitalUsd <= 0.0) reasons += "Capital must be a finite value above 0."
            if (intent.leverage < 1) reasons += "Leverage must be at least 1x."
            if (!intent.tpPercent.isFinite() || intent.tpPercent <= 0.0) reasons += "Take-profit must be a finite value above 0%."
            return RiskVerdict(reasons.isEmpty(), reasons)
        }
        if (limits.blockWeekends && today().dayOfWeek.let { it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY }) {
            reasons += "Weekend guard: auto-execution is paused on Saturday/Sunday."
        }
        if (intent.side != "LONG" && intent.side != "SHORT") reasons += "Side must be LONG or SHORT."
        if (intent.symbol.isBlank()) reasons += "Symbol is required."
        if (!intent.capitalUsd.isFinite() || intent.capitalUsd <= 0.0) reasons += "Capital must be a finite value above 0."
        if (intent.leverage < 1) reasons += "Leverage must be a positive integer."
        if (!intent.tpPercent.isFinite() || intent.tpPercent <= 0.0) reasons += "Take-profit must be a finite value above 0%."
        return RiskVerdict(reasons.isEmpty(), reasons)
    }

    private fun rollDay() {
        val d = today()
        if (d != realizedDay) {
            realizedDay = d
            realizedTodayUsd = 0.0
        }
    }
}
