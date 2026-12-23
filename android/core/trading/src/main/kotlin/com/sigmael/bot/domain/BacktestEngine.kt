package com.sigmael.bot.domain

data class BacktestConfig(
    val fastEmaPeriod: Int = 9,
    val slowEmaPeriod: Int = 21,
    val feeBpsPerSide: Double = 5.0,
    val slippageBpsPerSide: Double = 2.0
) {
    init {
        require(fastEmaPeriod >= 2)
        require(slowEmaPeriod > fastEmaPeriod)
        require(feeBpsPerSide.isFinite() && feeBpsPerSide in 0.0..500.0)
        require(slippageBpsPerSide.isFinite() && slippageBpsPerSide in 0.0..500.0)
    }
}

data class BacktestTrade(
    val direction: StrategySignal,
    val entryTimeMillis: Long,
    val exitTimeMillis: Long,
    val entryPrice: Double,
    val exitPrice: Double,
    val netReturnPct: Double
)

data class BacktestResult(
    val barsUsed: Int,
    val trades: List<BacktestTrade>,
    val totalReturnPct: Double,
    val maxDrawdownPct: Double,
    val winRatePct: Double,
    val profitFactor: Double?,
    val averageTradeReturnPct: Double,
    val endingEquity: Double,
    val notes: List<String>
)

/**
 * Long/short EMA crossover research backtest.
 * Signals are calculated on a completed candle and filled at the next candle open.
 * Fees and slippage are charged on both entry and exit. No broker calls or orders.
 */
object BacktestEngine {
    fun run(bars: List<MarketBar>, config: BacktestConfig = BacktestConfig(), startingEquity: Double = 10_000.0): BacktestResult {
        require(startingEquity.isFinite() && startingEquity > 0.0)
        val valid = bars.filter { it.isValid() }.distinctBy { it.openedAtMillis }.sortedBy { it.openedAtMillis }
        require(valid.size >= config.slowEmaPeriod + 3) { "Insufficient valid bars for backtest." }
        val cost = (config.feeBpsPerSide + config.slippageBpsPerSide) / 10_000.0
        val roundTripCost = 2.0 * cost
        var equity = startingEquity
        var peak = equity
        var maxDrawdown = 0.0
        var position = StrategySignal.FLAT
        var entryPrice = 0.0
        var entryTime = 0L
        val trades = mutableListOf<BacktestTrade>()
        val equityReturns = mutableListOf<Double>()

        for (signalIndex in config.slowEmaPeriod until valid.lastIndex) {
            val history = valid.subList(0, signalIndex + 1)
            val decision = StrategyEngine.evaluate(history, StrategyParameters(config.fastEmaPeriod, config.slowEmaPeriod))
            val nextBar = valid[signalIndex + 1]
            val desired = decision.signal
            if (desired != position) {
                if (position != StrategySignal.FLAT) {
                    val gross = if (position == StrategySignal.LONG) nextBar.open / entryPrice - 1.0 else entryPrice / nextBar.open - 1.0
                    val net = gross - roundTripCost
                    equity *= (1.0 + net).coerceAtLeast(0.0)
                    trades += BacktestTrade(position, entryTime, nextBar.openedAtMillis, entryPrice, nextBar.open, net * 100.0)
                    peak = maxOf(peak, equity)
                    maxDrawdown = maxOf(maxDrawdown, if (peak > 0.0) (peak - equity) / peak else 0.0)
                    equityReturns += net
                }
                position = desired
                if (position != StrategySignal.FLAT) {
                    entryPrice = nextBar.open * (1.0 + if (position == StrategySignal.LONG) cost else -cost)
                    entryTime = nextBar.openedAtMillis
                }
            }
        }
        if (position != StrategySignal.FLAT) {
            val last = valid.last()
            val gross = if (position == StrategySignal.LONG) last.close / entryPrice - 1.0 else entryPrice / last.close - 1.0
            val net = gross - cost
            equity *= (1.0 + net).coerceAtLeast(0.0)
            trades += BacktestTrade(position, entryTime, last.openedAtMillis, entryPrice, last.close, net * 100.0)
            peak = maxOf(peak, equity)
            maxDrawdown = maxOf(maxDrawdown, if (peak > 0.0) (peak - equity) / peak else 0.0)
            equityReturns += net
        }
        val wins = trades.count { it.netReturnPct > 0.0 }
        val gains = trades.filter { it.netReturnPct > 0.0 }.sumOf { it.netReturnPct }
        val losses = -trades.filter { it.netReturnPct < 0.0 }.sumOf { it.netReturnPct }
        val avg = trades.map { it.netReturnPct }.average().takeIf { it.isFinite() } ?: 0.0
        return BacktestResult(
            barsUsed = valid.size,
            trades = trades,
            totalReturnPct = (equity / startingEquity - 1.0) * 100.0,
            maxDrawdownPct = maxDrawdown * 100.0,
            winRatePct = if (trades.isEmpty()) 0.0 else wins.toDouble() / trades.size * 100.0,
            profitFactor = if (losses > 0.0) gains / losses else if (gains > 0.0) null else 0.0,
            averageTradeReturnPct = avg,
            endingEquity = equity,
            notes = listOf(
                "Research only; not a forecast or order instruction.",
                "Signals use completed candles and enter at the following candle open.",
                "Fees and slippage are estimates; funding, spread, latency and market impact are not modelled.",
                "No out-of-sample validation is implied by this single backtest."
            )
        )
    }
}
