package com.scalper.bot.trading

import com.scalper.bot.desk.MarketRegime
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.desk.intel.DepthReading
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series

data class BacktestReport(
    val dept: TradingDept,
    val symbol: String,
    val bars: Int,
    val trades: List<DeptTrade>,
    /** Market regime when each trade was entered, parallel to [trades]. */
    val regimes: List<MarketRegime> = emptyList(),
    val firstMs: Long = 0L,
    val lastMs: Long = 0L
) {
    val stats: TradeStats get() = TradeStats.of(trades.map { it.netPct })
    val bySession: Map<String, TradeStats> get() = trades.groupBy { it.session }.mapValues { e -> TradeStats.of(e.value.map { it.netPct }) }
}

/**
 * Replays a department strategy over closed candles. Entry is the next bar's open with slippage; exits follow the live
 * model ([ProfitLockExit]): a structural stop-loss, a profit-lock trailing stop, target, max hold or simulated liquidation;
 * fees apply to both sides and half the spread is paid with slippage on every fill; profit is taken at TP1..TP4 like the live book. History holds no order
 * book or tape, so scalping is replayed with a neutral book and candle-derived flow: treat its figures as indicative.
 */
object DeptBacktester {
    const val FEE_PCT_PER_SIDE = 0.06
    const val SLIPPAGE_PCT = 0.02
    /** Half the quoted spread, paid on every fill on top of slippage. */
    const val HALF_SPREAD_PCT = 0.01

    private val NEUTRAL_BOOK = DepthReading(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, false, 0, 50, "backtest")

    private fun window(d: TradingDept): Int = if (d == TradingDept.SCALPING) 240 else 600
    private fun minBars(d: TradingDept): Int = if (d == TradingDept.SCALPING) ScalpingStrategy.MIN_BARS else DayTradingStrategy.MIN_BARS

    fun sessionLabel(atMs: Long): String =
        SessionSchedule.status(atMs).open.joinToString("+") { it.label }.ifEmpty { "Off-session" }

    fun run(dept: TradingDept, symbol: String, s: Series, sessionsOnly: Boolean): BacktestReport {
        val trades = ArrayList<DeptTrade>()
        val regimes = ArrayList<MarketRegime>()
        val size = window(dept)
        val barMs = if (dept == TradingDept.SCALPING) 60_000L else 900_000L
        val maxBars = (dept.maxHoldMs / barMs).toInt()
        val slip = (SLIPPAGE_PCT + HALF_SPREAD_PCT) / 100.0
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        var i = minBars(dept)
        while (i < s.size - 1) {
            val view = s.slice(maxOf(0, i + 1 - size), i + 1)
            val decision = if (dept == TradingDept.SCALPING) ScalpingStrategy.evaluate(view, NEUTRAL_BOOK, null) else DayTradingSquad.evaluate(view)
            val signal = decision.signal
            val entryBar = i + 1
            if (signal == null || (sessionsOnly && !SessionSchedule.status(s.t[entryBar]).canTrade)) { i++; continue }
            val dir = signal.direction
            val entry = s.o[entryBar] * (1 + dir * slip)
            val trade = ProfitLockExit.Trade(dir, entry, entry * signal.slPercent / 100.0, entry * (1 + dir * signal.tpPercent / 100.0), ProfitLockExit.DEFAULT_LEVERAGE)
            var remaining = 1.0
            var banked = 0.0
            var taken = 0
            val levels = TakeProfitLadder.DEFAULT_LEVELS
            var j = entryBar
            var exit = Double.NaN
            while (j < s.size) {
                val hit = trade.check(s.o[j], s.h[j], s.l[j])
                if (hit != null) { exit = hit.price; break }
                // TP1..TPn-1 close equal shares; the stop then locks profit from the next bar.
                while (true) {
                    val best = dir * ((if (dir > 0) s.h[j] else s.l[j]) / entry - 1.0) * 100.0
                    val level = TakeProfitLadder.due(best, signal.tpPercent, levels, taken) ?: break
                    val price = entry * (1 + dir * TakeProfitLadder.triggerPct(signal.tpPercent, levels, level) / 100.0)
                    banked += (1.0 / levels) * dir * (price * (1 - dir * slip) / entry - 1.0) * 100.0
                    remaining -= 1.0 / levels
                    taken = level
                }
                if (j - entryBar + 1 >= maxBars && dir * (s.c[j] / entry - 1.0) * 100.0 > TakeProfitLadder.ROUND_TRIP_PCT) { exit = s.c[j]; break }
                trade.advance(s.c[j], atr[j])
                if (taken > 0) {
                    val lock = TakeProfitLadder.lockStop(if (dir > 0) "LONG" else "SHORT", entry, signal.tpPercent, levels, taken)
                    if (dir * (s.c[j] - lock) > 0.0) trade.stop = if (!trade.armed) lock else if (dir > 0) maxOf(trade.stop, lock) else minOf(trade.stop, lock)
                }
                j++
            }
            // A trade still open when the data ends is not counted: its result is unknown.
            if (exit.isNaN()) break
            val gross = banked + remaining * dir * (exit * (1 - dir * slip) / entry - 1.0) * 100.0
            trades += DeptTrade(s.t[j], dept, symbol, false, gross - 2 * FEE_PCT_PER_SIDE, signal.tags, sessionLabel(s.t[entryBar]))
            regimes += RegimeDetector.detect(s, entryBar).regime
            i = j + 1
        }
        return BacktestReport(dept, symbol, s.size, trades, regimes, if (s.size > 0) s.t[0] else 0L, if (s.size > 0) s.t[s.size - 1] else 0L)
    }
}
