package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class TrailingStopState(
    val stopPrice: Double,
    val bestPrice: Double,
    val activated: Boolean,
    val breakEvenLocked: Boolean,
    val stage: String,
    val favorableR: Double,
    val initialRiskDistance: Double
)

data class TrailingStopInput(
    val side: String,
    val entryPrice: Double,
    val currentPrice: Double,
    val currentStop: Double,
    val atr: Double,
    val recentCandles: List<MarketCandle>,
    val feeBufferPct: Double = EntryStopPolicy.FEE_BUFFER_PCT,
    val breakEvenAtR: Double = EntryStopPolicy.BREAK_EVEN_AT_R,
    val trailAtR: Double = EntryStopPolicy.TRAIL_AT_R,
    val atrMultiple: Double = EntryStopPolicy.ATR_MULTIPLE,
    val minTrailDistancePct: Double = EntryStopPolicy.MIN_TRAIL_DISTANCE_PCT
)

/**
 * Stop policy: stop-losses are OFF. Trades carry a take-profit only; slPercent remains the risk distance used for sizing
 * and strategy reward-to-risk, and is never sent to the exchange. When [ATTACH_STOP_LOSS_AT_ENTRY] is true again, every
 * trade is opened WITH one stop-loss at that structural distance, which trails behind the best price (break-even + costs
 * at 0.5R, ATR/structure trailing from 1R) and only ever tightens. The backend has the matching STOP_LOSS_ENABLED switch.
 */
object EntryStopPolicy {
    /** Master stop-loss switch. False: no stop is attached, repaired, trailed or enforced; take-profit only. */
    const val ATTACH_STOP_LOSS_AT_ENTRY = false

    /** What a new Live entry really carries on the exchange. Every screen and log uses this, so none can overstate it. */
    val entryProtection: String
        get() = if (ATTACH_STOP_LOSS_AT_ENTRY) "Stop-loss and take-profit are attached on the exchange."
        else "The entry carries a take-profit. A stop is added only once the price has moved into net profit, so until then a losing position stays open until you close it or it is liquidated."

    /** What open Live positions are left with when the app stops managing them. */
    val openPositionProtection: String
        get() = if (ATTACH_STOP_LOSS_AT_ENTRY) "Open Live positions keep their exchange-side stop-loss and take-profit."
        else "Open Live positions keep their exchange-side take-profit, and any net-profit stop already placed. Without the app running, no new stop is added or moved."

    // Shared trailing parameters: the Live engine and the strategy Backtester (Critic, gates, Breaker) use the same ones.
    const val FEE_BUFFER_PCT = TakeProfitLadder.BREAKEVEN_PCT
    const val BREAK_EVEN_AT_R = 0.5
    const val TRAIL_AT_R = 1.0
    const val ATR_MULTIPLE = 1.5
    const val MIN_TRAIL_DISTANCE_PCT = 0.15

    /** True when [stop] locks profit after fees: beyond the entry by the round-trip cost, in the trade's favour. */
    fun isProfitLock(side: String, entryPrice: Double, stop: Double?): Boolean {
        if (stop == null || !stop.isFinite() || stop <= 0.0 || !entryPrice.isFinite() || entryPrice <= 0.0) return false
        val needed = entryPrice * (TakeProfitLadder.ROUND_TRIP_PCT / 100.0) - entryPrice * 1e-9
        return if (side.equals("SHORT", true)) entryPrice - stop >= needed else side.equals("LONG", true) && stop - entryPrice >= needed
    }

    /** Structural stop price from the entry and slPercent. */
    fun referenceStop(side: String, entryPrice: Double, slPercent: Double): Double? {
        if (!entryPrice.isFinite() || entryPrice <= 0.0 || !slPercent.isFinite() || slPercent <= 0.0) return null
        val stop = entryPrice * (1.0 + (if (side.equals("SHORT", true)) 1 else -1) * slPercent / 100.0)
        return stop.takeIf { it.isFinite() && it > 0.0 }
    }
}

/**
 * Monotonic, volatility/structure-aware trailing protection.
 * Initial risk is the distance from entry to the original protective stop. Stops only tighten.
 * The fee buffer is a conservative price-move allowance, not a promise of net realised profit.
 */
object IntelligentTrailingStop {
    fun update(input: TrailingStopInput, previous: TrailingStopState? = null): TrailingStopState? {
        val long = input.side.equals("LONG", true)
        if (!long && !input.side.equals("SHORT", true)) return null
        val values = listOf(input.entryPrice, input.currentPrice, input.currentStop, input.atr)
        if (values.any { !it.isFinite() || it <= 0.0 }) return null
        val risk = previous?.initialRiskDistance ?: (if (long) input.entryPrice - input.currentStop else input.currentStop - input.entryPrice)
        if (risk <= 0.0 || !risk.isFinite()) return null

        val best = when {
            previous == null -> input.currentPrice
            long -> max(previous.bestPrice, input.currentPrice)
            else -> min(previous.bestPrice, input.currentPrice)
        }
        val favorable = if (long) best - input.entryPrice else input.entryPrice - best
        val r = favorable / risk
        val feePrice = input.entryPrice * (input.feeBufferPct.coerceIn(0.0, 0.5) / 100.0)
        val breakEven = if (long) input.entryPrice + feePrice else input.entryPrice - feePrice
        val beReached = r >= input.breakEvenAtR || previous?.breakEvenLocked == true

        val distance = max(input.atr * input.atrMultiple.coerceIn(0.5, 4.0),
            input.currentPrice * input.minTrailDistancePct.coerceIn(0.05, 2.0) / 100.0)
        val recent = input.recentCandles.takeLast(8)
        val candlePriceAligned = input.recentCandles.lastOrNull()?.close?.let {
            abs(it / input.currentPrice - 1.0) <= 0.025
        } ?: false
        val swing = recent.let { bars ->
            if (!candlePriceAligned || bars.size < 3) null
            else if (long) bars.minOfOrNull { it.low } else bars.maxOfOrNull { it.high }
        }
        val volatilityStop = if (long) input.currentPrice - distance else input.currentPrice + distance
        val structureStop = swing?.let { if (long) it - input.atr * 0.15 else it + input.atr * 0.15 }
            ?.takeIf { if (long) it < input.currentPrice else it > input.currentPrice }
        val trailCandidate = structureStop?.let { if (long) max(it, volatilityStop) else min(it, volatilityStop) } ?: volatilityStop
        val trailReady = r >= input.trailAtR || previous?.activated == true
        var next = input.currentStop
        var stage = "INITIAL"
        // Trailing from entry: the stop follows the best price at the initial risk distance, so every favourable move
        // reduces the risk until the stop crosses into profit.
        val ratchet = if (long) best - risk else best + risk
        if (if (long) ratchet > next else ratchet < next) {
            next = ratchet
            stage = "TRAILING_FROM_ENTRY"
        }
        if (beReached) {
            next = if (long) max(next, breakEven) else min(next, breakEven)
            stage = "BREAK_EVEN_PROTECTED"
        }
        if (trailReady) {
            next = if (long) max(next, trailCandidate) else min(next, trailCandidate)
            stage = "ATR_STRUCTURE_TRAILING"
        }
        // Never place the stop on/through the current mark; exchange price rounding is handled by execution adapters.
        if (long) next = min(next, input.currentPrice * 0.9995) else next = max(next, input.currentPrice * 1.0005)
        // Monotonicity is absolute: a retracement must never loosen an already tightened stop.
        previous?.let { next = if (long) max(next, it.stopPrice) else min(next, it.stopPrice) }
        val changed = if (long) next > input.currentStop else next < input.currentStop
        return TrailingStopState(
            stopPrice = if (changed) next else input.currentStop,
            bestPrice = best,
            activated = trailReady || previous?.activated == true,
            breakEvenLocked = beReached,
            stage = if (changed) stage else previous?.stage ?: "INITIAL",
            favorableR = r,
            initialRiskDistance = risk
        )
    }
}
