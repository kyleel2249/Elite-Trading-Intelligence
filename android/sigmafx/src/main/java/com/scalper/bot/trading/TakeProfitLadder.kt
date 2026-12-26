package com.scalper.bot.trading

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Exit plan shared by Live and the backtesters. Pure Kotlin.
 *
 *  - TP1..TPn sit at equal steps of the signal's target distance and close equal shares; the last level is the full
 *    target (Live: the exchange-side take-profit closes whatever is left).
 *  - After TP1 the stop moves to net break-even, after TPn to the price of TPn-1. Every such stop locks profit.
 *  - The maximum holding time only closes a trade that is in profit after fees; a losing trade is left to its stop.
 */
object TakeProfitLadder {
    const val DEFAULT_LEVELS = 4
    const val MAX_LEVELS = 5
    /** Round-trip cost components in percent of price. Break-even is the sum plus a tick-rounding margin, never fees alone. */
    const val FEE_ROUND_TRIP_PCT = 0.12      // taker 0.06% in + out
    const val SLIPPAGE_ROUND_TRIP_PCT = 0.05 // market-order slippage allowance, both legs
    const val SPREAD_PCT = 0.02              // half-spread crossed on exit
    const val FUNDING_BUFFER_PCT = 0.01      // one funding interval at a typical rate
    const val TICK_MARGIN_PCT = 0.03
    /** Estimated all-in round-trip cost in percent of price. A stop or time exit must be beyond this to count as profit. */
    const val ROUND_TRIP_PCT = FEE_ROUND_TRIP_PCT + SLIPPAGE_ROUND_TRIP_PCT + SPREAD_PCT + FUNDING_BUFFER_PCT
    /** Stop offset past the entry after TP1; above the all-in round trip so tick rounding still stays in profit. */
    const val BREAKEVEN_PCT = ROUND_TRIP_PCT + TICK_MARGIN_PCT

    private fun dir(side: String) = if (side.equals("SHORT", true)) -1.0 else 1.0

    /** Favourable move in percent at which [level] (1-based) is reached. */
    fun triggerPct(tpPercent: Double, levels: Int, level: Int): Double = tpPercent * level / levels

    /** The partial level that is due now (1-based), or null. The final level is never returned: it is the full target. */
    fun due(movePct: Double, tpPercent: Double, levels: Int, taken: Int): Int? {
        val next = taken + 1
        if (levels < 2 || next >= levels || !(tpPercent > 0.0)) return null
        // A level inside the fee band would lock a loss, so it waits until the move clears costs.
        return next.takeIf { movePct >= maxOf(triggerPct(tpPercent, levels, next), BREAKEVEN_PCT * 1.5) }
    }

    /** Rounds down to the quantity step. Kept here so the server runner can compile this file without the Android-bound order code. */
    private fun floorToStep(value: Double, step: Double): Double {
        if (!(value > 0.0) || !(step > 0.0) || !value.isFinite() || !step.isFinite()) return 0.0
        val units = Math.floor(value / step + 1e-9)
        val decimals = maxOf(0, BigDecimal(step.toString()).stripTrailingZeros().scale())
        return BigDecimal(units * step).setScale(decimals, RoundingMode.HALF_UP).toDouble()
    }

    /** Quantity to close at one level: an equal share of the original size, leaving a tradable remainder. */
    fun quantity(originalSize: Double, currentSize: Double, levels: Int, qtyStep: Double, minQty: Double): Double? {
        if (levels < 2 || !(originalSize > 0.0) || !(currentSize > 0.0) || !(qtyStep > 0.0)) return null
        val part = floorToStep(originalSize / levels, qtyStep)
        return part.takeIf { it > 0.0 && it >= minQty && currentSize - it >= minQty - 1e-12 && currentSize - it > 1e-12 }
    }

    /** Where the stop goes once [level] has been taken. */
    fun lockStop(side: String, entry: Double, tpPercent: Double, levels: Int, level: Int): Double {
        val previous = if (level <= 1) 0.0 else triggerPct(tpPercent, levels, level - 1)
        return entry * (1.0 + dir(side) * maxOf(previous, BREAKEVEN_PCT) / 100.0)
    }

    fun timeExitDue(openedAtMs: Long, nowMs: Long, maxHoldMs: Long, movePct: Double): Boolean =
        openedAtMs > 0L && maxHoldMs > 0L && nowMs - openedAtMs >= maxHoldMs && movePct > ROUND_TRIP_PCT

    /** True when a closed candle's close is back beyond the level that made the setup valid. */
    fun invalidated(side: String, close: Double, level: Double?): Boolean =
        level != null && level > 0.0 && close > 0.0 && if (side.equals("SHORT", true)) close > level else close < level

    /** Maximum holding time of a strategy order, or null for manual and scanner orders. */
    fun maxHoldMs(strategyId: String?): Long? = when {
        strategyId == null -> null
        strategyId.startsWith("FXBR:") || strategyId.startsWith("DAYSTYLE:") -> TradingDept.DAY.maxHoldMs
        else -> DeptTradeCodec.parseStrategyId(strategyId)?.first?.maxHoldMs
    }
}
