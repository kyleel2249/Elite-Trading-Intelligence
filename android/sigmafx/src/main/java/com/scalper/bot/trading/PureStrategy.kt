package com.scalper.bot.trading

/**
 * Legacy strategy scoring helpers. Simulated execution is disabled; these functions cannot create or submit trades.
 */
object PureStrategy {
    /** Marks positions opened by this mode; persisted with the position as its strategy id. */
    const val ID_PREFIX = "PURE:"

    /** Estimated taker fee per side, retained for decoding historical simulated-strategy metrics. */
    const val TAKER_FEE_RATE = 0.00055

    /** Simulated strategy execution has been retired. */
    fun isActive(enabled: Boolean, mode: String): Boolean = false

    /** "LONG" / "SHORT" from the library consensus, or null when the strategies give no direction. */
    fun side(result: StrategyLibraryResult): String? {
        if (!result.indicators.valid) return null
        return when (result.direction) {
            SetupDirection.LONG -> "LONG"
            SetupDirection.SHORT -> "SHORT"
            else -> null
        }
    }

    /** Strategy id listing the strategies that voted for [side], used for per-strategy scoring. */
    fun strategyId(result: StrategyLibraryResult, side: String): String =
        ID_PREFIX + result.signals
            .filter { it.score >= 55 && it.direction.name == side }
            .map { it.strategyId }.distinct().joinToString("+")

    fun strategiesOf(strategyId: String): List<String> =
        strategyId.removePrefix(ID_PREFIX).split('+').filter { it.isNotBlank() }

    /** An exchange would liquidate here: the adverse move has consumed the whole margin. */
    fun isLiquidated(movePct: Double, leverage: Int): Boolean = movePct * leverage <= -100.0

    fun fees(capitalUsd: Double, leverage: Int): Double = capitalUsd * leverage * TAKER_FEE_RATE * 2.0

    /** Loss can never exceed the margin; fees come on top of price PnL but the total is still floored at -margin. */
    fun netPnl(grossUsd: Double, capitalUsd: Double, leverage: Int): Double =
        (grossUsd - fees(capitalUsd, leverage)).coerceAtLeast(-capitalUsd)

    /** Picks the next slice of ranked candidates so successive scans walk the whole list instead of repeating the top. */
    fun <T> window(ranked: List<T>, cursor: Int, size: Int): List<T> {
        if (ranked.isEmpty() || size <= 0) return emptyList()
        val start = Math.floorMod(cursor, ranked.size)
        return List(minOf(size, ranked.size)) { ranked[(start + it) % ranked.size] }
    }
}

data class Score(val trades: Int = 0, val wins: Int = 0, val netUsd: Double = 0.0) {
    val winRatePct: Double get() = if (trades == 0) 0.0 else wins * 100.0 / trades
    fun add(net: Double) = Score(trades + 1, wins + if (net > 0.0) 1 else 0, netUsd + net)
}

/** Running scoreboard of a Pure Strategy Test. */
data class PureStats(
    val total: Score = Score(),
    val grossProfitUsd: Double = 0.0,
    val grossLossUsd: Double = 0.0,
    val feesUsd: Double = 0.0,
    val peakUsd: Double = 0.0,
    val maxDrawdownUsd: Double = 0.0,
    val liquidations: Int = 0,
    val byBot: Map<String, Score> = emptyMap(),
    val byStrategy: Map<String, Score> = emptyMap()
) {
    /** Null until there is at least one losing trade. */
    val profitFactor: Double? get() = if (grossLossUsd > 0.0) grossProfitUsd / grossLossUsd else null

    fun record(bot: String, strategies: List<String>, netUsd: Double, fees: Double, liquidated: Boolean): PureStats {
        if (!netUsd.isFinite() || !fees.isFinite()) return this
        val next = total.add(netUsd)
        val peak = maxOf(peakUsd, next.netUsd)
        val perStrategy = byStrategy.toMutableMap()
        strategies.forEach { perStrategy[it] = (perStrategy[it] ?: Score()).add(netUsd) }
        return PureStats(
            next,
            grossProfitUsd + netUsd.coerceAtLeast(0.0),
            grossLossUsd + (-netUsd).coerceAtLeast(0.0),
            feesUsd + fees,
            peak,
            maxOf(maxDrawdownUsd, peak - next.netUsd),
            liquidations + if (liquidated) 1 else 0,
            byBot + (bot to (byBot[bot] ?: Score()).add(netUsd)),
            perStrategy
        )
    }

    fun encode(): String = buildString {
        append(listOf("T", total.trades, total.wins, total.netUsd, grossProfitUsd, grossLossUsd, feesUsd, peakUsd, maxDrawdownUsd, liquidations).joinToString("\t"))
        byBot.forEach { (k, v) -> append("\nB\t$k\t${v.trades}\t${v.wins}\t${v.netUsd}") }
        byStrategy.forEach { (k, v) -> append("\nS\t$k\t${v.trades}\t${v.wins}\t${v.netUsd}") }
    }

    companion object {
        /** Corrupt or missing data yields an empty scoreboard. */
        fun decode(text: String?): PureStats {
            if (text.isNullOrBlank()) return PureStats()
            return try {
                var s = PureStats()
                val bots = LinkedHashMap<String, Score>()
                val strategies = LinkedHashMap<String, Score>()
                text.split('\n').forEach { line ->
                    val f = line.split('\t')
                    when (f[0]) {
                        "T" -> s = PureStats(Score(f[1].toInt(), f[2].toInt(), f[3].toDouble()), f[4].toDouble(), f[5].toDouble(), f[6].toDouble(), f[7].toDouble(), f[8].toDouble(), f[9].toInt())
                        "B" -> bots[f[1]] = Score(f[2].toInt(), f[3].toInt(), f[4].toDouble())
                        "S" -> strategies[f[1]] = Score(f[2].toInt(), f[3].toInt(), f[4].toDouble())
                    }
                }
                s.copy(byBot = bots, byStrategy = strategies)
            } catch (_: RuntimeException) {
                PureStats()
            }
        }
    }
}
