package com.scalper.bot.trading

import com.scalper.bot.engine.ActiveScalpPosition

/** One open position together with the exit rules it was opened with. */
data class ManagedPosition(
    val position: ActiveScalpPosition,
    val tpPercent: Double,
    val slPercent: Double,
    val strategyId: String?,
    val leverage: Int,
    val trailing: TrailingStopState? = null,
    /** Null for scanner and manual positions. */
    val dept: TradingDept? = null,
    val openedAtMs: Long = 0L,
    /** Profit already booked by a partial exit, and whether it happened. */
    val bankedUsd: Double = 0.0,
    val partialTaken: Boolean = false,
    val initialCapitalUsd: Double = position.allocatedCapitalUsd,
    /** Take-profit levels already booked, and the level whose breach ends the trade. */
    val tpLevel: Int = 0,
    val invalidationPrice: Double? = null,
    /** The net-profit stop in force (null until the price has moved far enough), and the user's own choice for it. */
    val profitStopPrice: Double? = null,
    val wantedStopPrice: Double? = null
) {
    val notionalUsd: Double get() = position.allocatedCapitalUsd * leverage

    fun expired(nowMs: Long): Boolean = dept != null && openedAtMs > 0L && nowMs - openedAtMs >= dept.maxHoldMs
}

/** Rules for holding several positions at once. Pure Kotlin. */
object PositionRules {
    /** Positions are not limited by count, symbol or department: always null. */
    fun refusal(open: List<ManagedPosition>, symbol: String, dept: TradingDept?, cfg: DepartmentConfig): String? {
        return null
    }
}
