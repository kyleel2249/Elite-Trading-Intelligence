package com.scalper.bot.trading

/**
 * Bar-by-bar exit model shared by every simulator (strategy Backtester, desk lab, shadow book, department backtester), so
 * that research, validation and forward trading match Live execution ([EntryStopPolicy]):
 *
 *  - One stop-loss, placed at [riskDistance] from the entry on the first bar, is a trailing profit stop-loss: it
 *    ratchets behind the best close at the initial risk distance (so risk shrinks with every favourable close), then
 *    becomes a profit lock: it arms at break-even + fee buffer once a close reaches 0.5R, trails by
 *    max(1.5 ATR, 0.15%) from 1R, stays behind the close and only tightens. It is never placed at or behind the entry.
 *  - Otherwise a trade ends on take-profit, its time limit (only when in profit), or a simulated liquidation at 100/leverage %.
 *
 * Within a bar the armed stop and liquidation are checked before the target (conservative). The stop is updated from the
 * bar's close and only applies from the next bar, so it never uses the same bar's future. A bar that gaps through the stop
 * fills at its open.
 */
object ProfitLockExit {
    data class Hit(val price: Double, val reason: String)

    /** Mutable per-trade state; [stop] is NaN until the profit lock arms (the structural stop applies until then). */
    class Trade(
        val dir: Int,
        val entry: Double,
        val riskDistance: Double,
        val takeProfit: Double,
        leverage: Int,
        var stop: Double = Double.NaN,
        var best: Double = entry,
        /** TP ladder size; 1 keeps the single-target behaviour. TP1..TPn-1 close equal shares, the last level is [takeProfit]. */
        val levels: Int = 1
    ) {
        /** Share of the position still open, percent already banked (of entry, before costs) and the last level taken. */
        var remaining: Double = 1.0
        var banked: Double = 0.0
        var taken: Int = 0
        private val tpPercent: Double = Math.abs(takeProfit / entry - 1.0) * 100.0
        private val sideName: String get() = if (dir > 0) "LONG" else "SHORT"

        /** Blended gross result in percent for a final exit at [exit], with [slip] (fraction) applied to every fill. */
        fun grossPct(exit: Double, slip: Double): Double =
            banked + remaining * dir * (exit * (1 - dir * slip) / entry - 1.0) * 100.0

        val liquidation: Double = entry * (1 - dir * (1.0 / leverage.coerceIn(1, 125)))
        val armed: Boolean get() = !stop.isNaN()
        val structuralStop: Double = if (riskDistance > 0.0) entry - dir * riskDistance else Double.NaN

        /** The entry stop trailed behind the best close at the initial risk distance; never looser than [structuralStop]. */
        val trailingEntryStop: Double get() =
            if (structuralStop.isNaN()) Double.NaN
            else if (dir > 0) maxOf(structuralStop, best - riskDistance) else minOf(structuralStop, best + riskDistance)

        /** Checks one bar for an exit, before the bar's close is used to move the stop. */
        fun check(open: Double, high: Double, low: Double): Hit? {
            if (armed && (if (dir > 0) low <= stop else high >= stop)) {
                return Hit(if (dir > 0) minOf(stop, open) else maxOf(stop, open), REASON_TRAIL)
            }
            // The trailing entry stop wins unless it sits beyond the liquidation price.
            val entryStop = trailingEntryStop
            if (!armed && !entryStop.isNaN() && dir * (entryStop - liquidation) > 0.0 &&
                (if (dir > 0) low <= entryStop else high >= entryStop)) {
                return Hit(if (dir > 0) minOf(entryStop, open) else maxOf(entryStop, open), REASON_STOP)
            }
            if (if (dir > 0) low <= liquidation else high >= liquidation) return Hit(liquidation, REASON_LIQ)
            if (if (dir > 0) high >= takeProfit else low <= takeProfit) return Hit(takeProfit, REASON_TP)
            takePartials(if (dir > 0) high else low)
            return null
        }

        /** Banks every partial level the bar's best price reached; the stop then locks profit from the next bar. */
        private fun takePartials(extreme: Double, slip: Double = 0.0) {
            while (true) {
                val move = dir * (extreme / entry - 1.0) * 100.0
                val level = TakeProfitLadder.due(move, tpPercent, levels, taken) ?: break
                val price = entry * (1 + dir * TakeProfitLadder.triggerPct(tpPercent, levels, level) / 100.0)
                banked += (1.0 / levels) * dir * (price * (1 - dir * slip) / entry - 1.0) * 100.0
                remaining -= 1.0 / levels
                taken = level
            }
        }

        /** Updates the best close and the profit-lock stop from a closed bar. */
        fun advance(close: Double, atr: Double) {
            if (!close.isFinite() || close <= 0.0 || !(riskDistance > 0.0)) return
            if (taken > 0) {
                val lock = TakeProfitLadder.lockStop(sideName, entry, tpPercent, levels, taken)
                if (dir * (close - lock) > 0.0) stop = if (!armed) lock else if (dir > 0) maxOf(stop, lock) else minOf(stop, lock)
            }
            best = if (dir > 0) maxOf(best, close) else minOf(best, close)
            val r = dir * (best - entry) / riskDistance
            var candidate = Double.NaN
            if (r >= EntryStopPolicy.BREAK_EVEN_AT_R) candidate = entry * (1 + dir * EntryStopPolicy.FEE_BUFFER_PCT / 100.0)
            if (r >= EntryStopPolicy.TRAIL_AT_R) {
                val a = atr.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                val dist = maxOf(a * EntryStopPolicy.ATR_MULTIPLE, close * EntryStopPolicy.MIN_TRAIL_DISTANCE_PCT / 100.0)
                val trail = close - dir * dist
                candidate = if (candidate.isNaN()) trail else if (dir > 0) maxOf(candidate, trail) else minOf(candidate, trail)
            }
            if (candidate.isNaN()) return
            candidate = if (dir > 0) minOf(candidate, close * 0.9995) else maxOf(candidate, close * 1.0005)
            if (!EntryStopPolicy.isProfitLock(if (dir > 0) "LONG" else "SHORT", entry, candidate)) return
            stop = if (!armed) candidate else if (dir > 0) maxOf(stop, candidate) else minOf(stop, candidate)
        }
    }

    const val REASON_TP = "TP"
    const val REASON_TRAIL = "TRAIL"
    const val REASON_STOP = "SL"
    const val REASON_LIQ = "LIQ"
    const val REASON_TIME = "TIME"

    /** Default simulated account leverage for liquidation (matches the app's default trading setting). */
    const val DEFAULT_LEVERAGE = 20
}
