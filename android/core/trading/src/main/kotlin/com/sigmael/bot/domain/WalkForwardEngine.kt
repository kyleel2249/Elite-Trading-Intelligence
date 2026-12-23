package com.sigmael.bot.domain

data class WalkForwardConfig(
    val trainingBars: Int = 240,
    val testingBars: Int = 60,
    val stepBars: Int = 60,
    val backtest: BacktestConfig = BacktestConfig()
) {
    init {
        require(trainingBars >= backtest.slowEmaPeriod + 3)
        require(testingBars >= 3)
        require(stepBars >= 1)
    }
}

data class WalkForwardFold(
    val index: Int,
    val trainingStartMillis: Long,
    val trainingEndMillis: Long,
    val testStartMillis: Long,
    val testEndMillis: Long,
    val trades: Int,
    val netReturnPct: Double,
    val maxDrawdownPct: Double,
    val winRatePct: Double
)

data class WalkForwardResult(
    val barsUsed: Int,
    val folds: List<WalkForwardFold>,
    val aggregateReturnPct: Double,
    val aggregateMaxDrawdownPct: Double,
    val aggregateWinRatePct: Double,
    val notes: List<String>
)

/**
 * Chronological, non-overlapping out-of-sample evaluation of a fixed strategy.
 * The training segment supplies historical context only; no parameter fitting
 * occurs. Each test segment is evaluated after a warm-up tail from training.
 */
object WalkForwardEngine {
    fun run(bars: List<MarketBar>, config: WalkForwardConfig = WalkForwardConfig()): WalkForwardResult {
        val valid = bars.filter { it.isValid() }.distinctBy { it.openedAtMillis }.sortedBy { it.openedAtMillis }
        require(valid.size >= config.trainingBars + config.testingBars) { "Insufficient bars for one complete walk-forward fold." }
        val folds = mutableListOf<WalkForwardFold>()
        var start = 0
        var index = 1
        while (start + config.trainingBars + config.testingBars <= valid.size) {
            val trainEnd = start + config.trainingBars
            val testEnd = trainEnd + config.testingBars
            val train = valid.subList(start, trainEnd)
            val test = valid.subList(trainEnd, testEnd)
            val warmupSize = (config.backtest.slowEmaPeriod + 2).coerceAtMost(train.size)
            val combined = train.takeLast(warmupSize) + test
            val raw = BacktestEngine.run(combined, config.backtest)
            val testStartTime = test.first().openedAtMillis
            val testTrades = raw.trades.filter { it.entryTimeMillis >= testStartTime }
            var equity = 1.0
            var peak = 1.0
            var drawdown = 0.0
            testTrades.forEach { trade ->
                equity *= (1.0 + trade.fillFraction * trade.netReturnPct / 100.0).coerceAtLeast(0.0)
                peak = maxOf(peak, equity)
                drawdown = maxOf(drawdown, if (peak > 0.0) (peak - equity) / peak else 0.0)
            }
            folds += WalkForwardFold(
                index, train.first().openedAtMillis, train.last().openedAtMillis,
                test.first().openedAtMillis, test.last().openedAtMillis,
                testTrades.size, (equity - 1.0) * 100.0, drawdown * 100.0,
                if (testTrades.isEmpty()) 0.0 else testTrades.count { it.netReturnPct > 0.0 }.toDouble() / testTrades.size * 100.0
            )
            start += config.stepBars
            index++
        }
        val aggregateEquity = folds.fold(1.0) { acc, fold -> acc * (1.0 + fold.netReturnPct / 100.0) }
        val totalTrades = folds.sumOf { it.trades }
        val weightedWin = if (totalTrades == 0) 0.0 else folds.sumOf { it.winRatePct * it.trades } / totalTrades
        var peak = 1.0
        var maxDrawdown = 0.0
        var curve = 1.0
        folds.forEach {
            curve *= (1.0 + it.netReturnPct / 100.0)
            peak = maxOf(peak, curve)
            val betweenFoldDrawdown = if (peak > 0.0) (peak - curve) / peak else 0.0
            maxDrawdown = maxOf(maxDrawdown, betweenFoldDrawdown, it.maxDrawdownPct / 100.0)
        }
        return WalkForwardResult(
            valid.size, folds, (aggregateEquity - 1.0) * 100.0, maxDrawdown * 100.0, weightedWin,
            listOf(
                "Out-of-sample test windows are chronological and non-overlapping.",
                "The fixed strategy parameters are not optimized on training windows.",
                "Training bars are used only for indicator warm-up; trades entered before a test window are excluded.",
                "Each fold uses the same configurable fee, slippage, spread, market-impact, funding-reserve and partial-fill assumptions as its backtest.",
                "Funding is a flat estimate rather than historical exchange funding; latency and actual fill paths are not simulated.",
                "Research only; no broker requests or execution permission."
            )
        )
    }
}
