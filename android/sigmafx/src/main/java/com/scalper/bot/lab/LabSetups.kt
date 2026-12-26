package com.scalper.bot.lab

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.BreakRetestStrategy
import com.scalper.bot.trading.DeptDecision
import com.scalper.bot.trading.MagicLinesStrategy
import com.scalper.bot.trading.SessionCycleStrategy
import com.scalper.bot.trading.TradingDept
import kotlin.math.max

/**
 * The Day squad's dedicated setups, each testable ON ITS OWN. The Day department backtest only sees what the council
 * finally approves, so it cannot say whether Magic Lines, the session cycle or break-and-retest earn by themselves. The lab
 * therefore replays each setup's raw signal (no council, no other bot) through the same cost and exit model as every other
 * strategy, and judges it with the same gates: out-of-sample, walk-forward, Monte Carlo, cost stress, regime and session.
 *
 * [id] starts with "setup:" so a forward test can tell a setup from a department. [firstBar] is the first bar worth asking.
 */
enum class LabSetup(val id: String, val label: String, val firstBar: Int) {
    MAGIC_LINES("setup:magic_lines", "Magic Lines (Vega)", 300),
    SESSION_CYCLE("setup:session_cycle", "Session cycle (Lyra)", 96),
    BREAK_RETEST("setup:break_retest", "Break and retest (Vector)", 260);

    /** What this setup alone says about the last candle of [view] (closed 15m candles, oldest first). */
    fun evaluate(view: Series): DeptDecision = when (this) {
        MAGIC_LINES -> MagicLinesStrategy.evaluate(view, emptySet())
        SESSION_CYCLE -> SessionCycleStrategy.evaluate(view, emptySet())
        BREAK_RETEST -> BreakRetestStrategy.evaluate(view, emptySet())
    }

    companion object {
        fun byId(id: String): LabSetup? = values().firstOrNull { it.id == id }
    }
}

object LabSetups {
    /** The squad reads at most this many closed candles at a time, so the replay shows each setup the same window. */
    const val WINDOW = 600
    private const val BAR_MS = 900_000L

    /**
     * Trades [setup] would have made on closed 15m candles [s]. A signal on a closed bar opens the trade at the NEXT open
     * (no look-ahead); exits, costs and the time limit are those of the Day department ([TradingDept.DAY]).
     */
    fun trades(s: Series, setup: LabSetup, check: () -> Unit = {}): List<LabTrade> {
        if (s.size < setup.firstBar + 2) return emptyList()
        val atr = Indicators.atr(s.h, s.l, s.c, 14)
        val maxBars = max(8, (TradingDept.DAY.maxHoldMs / BAR_MS).toInt())
        return LabEngine.simulate(s, setup.firstBar, atr, LabRunner.describer(s), check) { i ->
            val view = s.slice(max(0, i + 1 - WINDOW), i + 1)
            val signal = setup.evaluate(view).signal
            if (signal == null) null else SignalPlan(signal.direction, signal.tpPercent, signal.slPercent, maxBars)
        }
    }
}
