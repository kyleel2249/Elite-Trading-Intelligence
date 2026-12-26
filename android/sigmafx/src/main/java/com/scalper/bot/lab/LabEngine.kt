package com.scalper.bot.lab

import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.Backtester
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.StrategySpec
import com.scalper.bot.trading.BacktestReport
import com.scalper.bot.trading.DeptBacktester
import com.scalper.bot.trading.FxBreakoutRetest
import com.scalper.bot.trading.RetestParams
import com.scalper.bot.trading.InstitutionalCandleIntelligence
import com.scalper.bot.trading.MarketCandle
import com.scalper.bot.trading.ProfitFirstScalpingPolicy
import com.scalper.bot.trading.ProfitLockExit
import com.scalper.bot.trading.SetupDirection
import com.scalper.bot.trading.StrategyIndicatorLibrary
import com.scalper.bot.trading.TakeProfitLadder
import com.scalper.bot.trading.TradingDept

/** A trade a strategy wants: direction, targets and how long it may stay open. Percentages are of the entry price. */
class SignalPlan(val side: Int, val tpPct: Double, val slPct: Double, val maxBars: Int)

/**
 * The replay shared by every strategy kind. A signal on a closed bar opens a trade at the NEXT bar's open (no look-ahead),
 * costs are paid on both sides, and exits follow the same [ProfitLockExit] model as Live trading: a structural
 * stop-loss, a profit-lock trailing stop, the take-profit ladder, a time exit only in profit and simulated liquidation.
 * A trade still open when the data ends is not counted, because its result is not known yet.
 */
object LabEngine {
    const val FEE_PCT_PER_SIDE = 0.06
    /** 0.02% slippage plus half of a 0.02% spread, paid on every fill. */
    const val SLIPPAGE_PCT = 0.03

    fun simulate(
        s: Series,
        firstBar: Int,
        atr: DoubleArray,
        describe: (Int) -> Pair<String, String> = { "" to "" },
        check: () -> Unit = {},
        signalAt: (Int) -> SignalPlan?
    ): List<LabTrade> {
        val out = ArrayList<LabTrade>()
        val slip = SLIPPAGE_PCT / 100.0
        var i = maxOf(firstBar, 1)
        while (i < s.size - 1) {
            check()
            val plan = signalAt(i)
            if (plan == null || plan.side == 0 || !(plan.slPct > 0.0) || !(plan.tpPct > 0.0)) { i++; continue }
            val dir = if (plan.side > 0) 1 else -1
            val entryIdx = i + 1
            val entry = s.o[entryIdx] * (1 + dir * slip)
            if (!(entry > 0.0)) { i++; continue }
            val trade = ProfitLockExit.Trade(
                dir, entry, entry * plan.slPct / 100.0, entry * (1 + dir * plan.tpPct / 100.0),
                ProfitLockExit.DEFAULT_LEVERAGE, levels = TakeProfitLadder.DEFAULT_LEVELS
            )
            var exit = Double.NaN
            var reason = ""
            var j = entryIdx
            var bars = 0
            while (j < s.size) {
                bars++
                val hit = trade.check(s.o[j], s.h[j], s.l[j])
                if (hit != null) { exit = hit.price; reason = hit.reason; break }
                if (bars >= plan.maxBars && dir * (s.c[j] / entry - 1.0) * 100.0 > TakeProfitLadder.ROUND_TRIP_PCT) {
                    exit = s.c[j]
                    reason = ProfitLockExit.REASON_TIME
                    break
                }
                trade.advance(s.c[j], atr.getOrElse(j) { Double.NaN })
                j++
            }
            if (exit.isNaN()) break
            val net = trade.grossPct(exit, slip) - 2 * FEE_PCT_PER_SIDE
            if (net.isFinite()) {
                val (regime, session) = describe(entryIdx)
                out += LabTrade(s.t[entryIdx], s.t[j], dir, net, reason, regime, session)
            }
            i = j + 1
        }
        return out
    }
}

/** Turns each strategy kind into trades on a candle series. Pure computation: no network, no Android. */
object LabRunner {
    const val CONSENSUS_ID = "library_consensus"
    private const val LIB_WARMUP = 80
    private const val LIB_WINDOW = 300
    private const val LIB_MAX_BARS = 48
    private const val RETEST_FIRST = 40
    private const val RETEST_MAX_BARS = 96

    fun regimeAt(s: Series, idx: Int): String = try { RegimeDetector.detect(s, idx).regime.name } catch (_: Exception) { "" }

    /** Regime and trading session at a bar, attached to every trade for the breakdowns. */
    fun describer(s: Series): (Int) -> Pair<String, String> = { idx -> regimeAt(s, idx) to DeptBacktester.sessionLabel(s.t[idx]) }

    fun libraryName(id: String): String =
        if (id == CONSENSUS_ID) "Library consensus (all votes combined)" else id.replace('_', ' ')

    /**
     * One pass over the candles asks the whole indicator and agent library what every strategy thinks on each closed bar.
     * Returns +1 (long) or -1 (short) per strategy id and bar; a strategy that never voted is absent. History holds no
     * order book or news, so the order-book and context-agent votes cannot be tested here.
     */
    fun librarySignals(s: Series, fromBar: Int, check: () -> Unit = {}): Map<String, IntArray> {
        val candles = List(s.size) { MarketCandle(s.t[it], s.o[it], s.h[it], s.l[it], s.c[it], s.v[it]) }
        val out = HashMap<String, IntArray>()
        fun mark(id: String, i: Int, dir: Int) { out.getOrPut(id) { IntArray(s.size) }[i] = dir }
        for (i in maxOf(fromBar, LIB_WARMUP) until s.size - 1) {
            check()
            val window = candles.subList(maxOf(0, i - LIB_WINDOW + 1), i + 1)
            val regime = InstitutionalCandleIntelligence.analyze(window).regime
            val result = StrategyIndicatorLibrary.evaluate(window, regime)
            if (!result.indicators.valid) continue
            for (signal in result.signals) {
                if (signal.score >= 55 && signal.direction != SetupDirection.NEUTRAL) {
                    mark(signal.strategyId, i, if (signal.direction == SetupDirection.LONG) 1 else -1)
                }
            }
            if (result.direction != SetupDirection.NEUTRAL) mark(CONSENSUS_ID, i, if (result.direction == SetupDirection.LONG) 1 else -1)
        }
        return out
    }

    /**
     * Trades of one library strategy. It enters when its vote first appears (not on every bar it persists); the stop is
     * 1.5 ATR, kept inside the structural-stop limit, and the target is twice the stop.
     */
    fun libraryTrades(s: Series, votes: IntArray, atr: DoubleArray, fromBar: Int, check: () -> Unit = {}): List<LabTrade> =
        LabEngine.simulate(s, fromBar, atr, describer(s), check) { i ->
            val d = votes[i]
            if (d == 0 || (i > 0 && votes[i - 1] == d)) null
            else {
                val a = atr.getOrElse(i) { Double.NaN }
                val widest = maxOf(0.25, ProfitFirstScalpingPolicy.MAX_STRUCTURAL_STOP_PERCENT)
                val sl = if (a.isFinite() && a > 0.0 && s.c[i] > 0.0) minOf(maxOf(1.5 * a / s.c[i] * 100.0, 0.25), widest) else 0.5
                SignalPlan(d, sl * 2.0, sl, LIB_MAX_BARS)
            }
        }

    /** A department report as lab trades. The entry time is the earliest the entry can have been (exit minus the longest hold). */
    fun deptTrades(report: BacktestReport, dept: TradingDept): List<LabTrade> =
        report.trades.mapIndexed { idx, t ->
            LabTrade(maxOf(t.atMs - dept.maxHoldMs, report.firstMs), t.atMs, 0, t.netPct, "DEPT", report.regimes.getOrNull(idx)?.name ?: "", t.session)
        }

    /** A strategy from the agents' book, replayed with the book's own exit model. */
    fun bookTrades(s: Series, spec: StrategySpec): List<LabTrade> {
        val result = Backtester.run(s, spec, BacktestConfig(slippagePct = LabEngine.SLIPPAGE_PCT))
        val describe = describer(s)
        return result.records.filter { it.exitReason != "END" }.map { rec ->
            val (regime, session) = describe(rec.entryIdx)
            LabTrade(s.t[rec.entryIdx], s.t[minOf(rec.exitIdx, s.size - 1)], rec.side, rec.pct, rec.exitReason, regime, session)
        }
    }

    /** The FX break-and-retest agent replayed on closed 15m candles with the closed-1h trend filter (no look-ahead). */
    fun retestTrades(m15: Series, h1: Series, check: () -> Unit = {}): List<LabTrade> {
        if (m15.size < 150 || h1.size <= RetestParams().emaSlow + 5) return emptyList()
        val atr = Indicators.atr(m15.h, m15.l, m15.c, 14)
        val plans = HashMap<Int, SignalPlan>()
        for (i in RETEST_FIRST until m15.size - 1) {
            check()
            val signal = FxBreakoutRetest.evaluate(m15.slice(0, i + 1), h1).signal ?: continue
            plans[i] = SignalPlan(signal.direction, signal.tpPercent, signal.slPercent, RETEST_MAX_BARS)
        }
        return LabEngine.simulate(m15, RETEST_FIRST, atr, describer(m15), check) { plans[it] }
    }

    fun marketView(symbol: String, s: Series): MarketView {
        val n = s.size
        if (n < 20) return MarketView(symbol, "unknown", 0.0, 0.0, emptyList())
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val last = s.c[n - 1]
        val atrPct = if (last > 0.0 && atr[n - 1].isFinite()) atr[n - 1] / last * 100.0 else 0.0
        val move = if (n > 96 && s.c[n - 97] > 0.0) (last / s.c[n - 97] - 1.0) * 100.0 else 0.0
        return MarketView(symbol, regimeAt(s, n - 1).ifEmpty { "unknown" }, atrPct, move, emptyList())
    }
}
