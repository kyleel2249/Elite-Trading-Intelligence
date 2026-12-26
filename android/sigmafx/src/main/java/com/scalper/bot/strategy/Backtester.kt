package com.scalper.bot.strategy

import com.scalper.bot.trading.ProfitLockExit
import kotlin.math.max

data class BacktestConfig(
    val feePctPerSide: Double = 0.06,   // taker-like fee
    val slippagePct: Double = 0.02,
    val warmupBars: Int = 60,
    /** Account leverage used only to simulate exchange liquidation, the hard floor beyond the structural stop. */
    val leverage: Int = ProfitLockExit.DEFAULT_LEVERAGE
)

/** One simulated trade, kept so the Critic can point at the exact losers. */
data class TradeRecord(
    val entryIdx: Int,
    val exitIdx: Int,
    val side: Int,            // +1 long, -1 short
    val pct: Double,          // net % after costs
    val exitReason: String    // TP | TRAIL (profit-lock trailing stop) | LIQ | TIME | END
)

data class BacktestResult(
    val trades: Int,
    val winRate: Double,
    val netPct: Double,          // sum of per-trade % returns after costs (unleveraged)
    val profitFactor: Double,
    val maxDrawdownPct: Double,  // on cumulative per-trade % curve
    val tradePcts: List<Double>,
    val records: List<TradeRecord> = emptyList()
) {
    companion object {
        fun of(p: List<Double>, records: List<TradeRecord> = emptyList()): BacktestResult {
            val wins = p.filter { it > 0 }
            val grossW = wins.sum()
            val grossL = -p.filter { it < 0 }.sum()
            var cum = 0.0
            var peak = 0.0
            var dd = 0.0
            for (x in p) {
                cum += x
                peak = max(peak, cum)
                dd = max(dd, peak - cum)
            }
            val pf = when {
                grossL > 0 -> grossW / grossL
                grossW > 0 -> 99.0
                else -> 0.0
            }
            return BacktestResult(p.size, if (p.isEmpty()) 0.0 else wins.size.toDouble() / p.size, p.sum(), pf, dd, p, records)
        }
    }
}

object Backtester {
    /**
     * Next-bar-open entries (no look-ahead), one position at a time, costs on both sides.
     *
     * Exit model mirrors Live execution ([com.scalper.bot.trading.EntryStopPolicy]): structural stop-loss at entry, profit-only trailing.
     * spec.slPct is only the R reference. A profit-lock stop arms at break-even + fee buffer once the close has reached
     * 0.5R, trails by max(1.5 ATR, 0.15%) from 1R, and only tightens. Adverse exits are otherwise only TIME or a
     * simulated liquidation at 100/leverage %. Within a bar, the armed stop and liquidation are checked before the
     * target (conservative); the trailing stop is updated from the bar's close, so it never uses the same bar's future.
     */
    fun run(s: Series, spec: StrategySpec, cfg: BacktestConfig = BacktestConfig(), from: Int = 0, to: Int = s.size): BacktestResult {
        val cs = CompiledStrategy(spec, s)
        val end = minOf(to, s.size)
        var i = max(from, cfg.warmupBars)
        val pcts = ArrayList<Double>()
        val records = ArrayList<TradeRecord>()
        val slip = cfg.slippagePct / 100.0
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        while (i < end - 1) {
            val sig = cs.signalAt(i)
            if (sig == 0) { i++; continue }
            val entryIdx = i + 1
            val entry = s.o[entryIdx] * (1 + sig * slip)
            val trade = ProfitLockExit.Trade(sig, entry, entry * spec.slPct / 100.0, entry * (1 + sig * spec.tpPct / 100.0), cfg.leverage, levels = com.scalper.bot.trading.TakeProfitLadder.DEFAULT_LEVELS)
            var exit = Double.NaN
            var reason = "END"
            var j = entryIdx
            var bars = 0
            while (j < end) {
                bars++
                val hit = trade.check(s.o[j], s.h[j], s.l[j])
                if (hit != null) { exit = hit.price; reason = hit.reason; break }
                if (bars >= spec.maxBars && sig * (s.c[j] / entry - 1.0) * 100.0 > com.scalper.bot.trading.TakeProfitLadder.ROUND_TRIP_PCT) { exit = s.c[j]; reason = ProfitLockExit.REASON_TIME; break }
                trade.advance(s.c[j], atr[j])
                j++
            }
            if (exit.isNaN()) { exit = s.c[end - 1]; j = end - 1 }
            val exitAdj = exit * (1 - sig * slip)
            val pct = trade.grossPct(exit, slip) - 2 * cfg.feePctPerSide
            pcts += pct
            records += TradeRecord(entryIdx, j, sig, pct, reason)
            i = j + 1
        }
        return BacktestResult.of(pcts, records)
    }
}
