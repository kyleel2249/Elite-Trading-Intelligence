package com.sigmael.bot.domain

data class ResearchRiskMetrics(
    val tradeCount: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val expectancyPct: Double,
    val averageWinPct: Double,
    val averageLossPct: Double,
    val payoffRatio: Double?,
    val maxConsecutiveLosses: Int,
    val grossProfitPct: Double,
    val grossLossPct: Double
)

/** Descriptive analytics over completed research trades; not portfolio risk approval. */
object ResearchRiskAnalytics {
    fun calculate(trades: List<BacktestTrade>): ResearchRiskMetrics {
        val returns = trades.map { it.netReturnPct }.filter { it.isFinite() }
        val wins = returns.filter { it > 0.0 }
        val losses = returns.filter { it < 0.0 }
        var streak = 0
        var maxStreak = 0
        returns.forEach {
            if (it < 0.0) { streak++; maxStreak = maxOf(maxStreak, streak) } else streak = 0
        }
        val grossProfit = wins.sum()
        val grossLoss = -losses.sum()
        val avgWin = wins.average().takeIf { it.isFinite() } ?: 0.0
        val avgLoss = losses.average().takeIf { it.isFinite() } ?: 0.0
        return ResearchRiskMetrics(
            returns.size, wins.size, losses.size,
            if (returns.isEmpty()) 0.0 else wins.size.toDouble() / returns.size * 100.0,
            returns.average().takeIf { it.isFinite() } ?: 0.0,
            avgWin, avgLoss,
            if (avgLoss < 0.0) avgWin / -avgLoss else null,
            maxStreak, grossProfit, grossLoss
        )
    }
}
