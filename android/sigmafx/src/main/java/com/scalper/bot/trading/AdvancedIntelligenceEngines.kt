package com.scalper.bot.trading

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scalper.bot.data.OrderBook
import kotlin.math.abs
import kotlin.math.sqrt

data class LiquidityMap(
    val buySideLiquidity: Double?,
    val sellSideLiquidity: Double?,
    val nearestPool: String,
    val sweepDetected: Boolean,
    val confidence: Int,
    val notes: List<String>
)
data class RegimeAssessment(val regime: String, val volatilityPct: Double, val trendEfficiency: Double, val confidence: Int)
data class CorrelationLink(val symbol: String, val correlation: Double, val leadLagBars: Int, val samples: Int)
data class ExecutionAssessment(val method: String, val bookImbalancePct: Double?, val spreadBps: Double?, val depthUsd: Double, val quality: Int, val warning: String?)
data class PortfolioAssessment(val activePositions: Int, val grossNotionalUsd: Double, val largestSymbolSharePct: Double, val directionalNotionalUsd: Double, val warnings: List<String>)
data class ValidationAssessment(val samples: Int, val winRatePct: Double?, val expectancyPct: Double?, val profitFactor: Double?, val maxDrawdownPct: Double?, val status: String)
data class AdvancedIntelligenceSnapshot(
    val symbol: String = "—",
    val exchange: String = "—",
    val updatedAt: Long = 0L,
    val liquidity: LiquidityMap? = null,
    val regime: RegimeAssessment? = null,
    val trend: TrendAnalysisResult? = null,
    val correlations: List<CorrelationLink> = emptyList(),
    val execution: ExecutionAssessment? = null,
    val portfolio: PortfolioAssessment? = null,
    val validation: ValidationAssessment? = null,
    val dataWarnings: List<String> = listOf("Waiting for the autonomous scanner to publish a market analysis.")
)

/** Deterministic, explainable decision-support engines. No engine submits or modifies orders. */
object AdvancedIntelligenceEngines {
    var snapshot by mutableStateOf(AdvancedIntelligenceSnapshot())
        private set

    data class Exposure(val symbol: String, val side: String, val notionalUsd: Double)

    fun evaluate(
        symbol: String,
        exchange: String,
        candles: List<MarketCandle>,
        book: OrderBook?,
        peers: Map<String, List<MarketCandle>>,
        exposures: List<Exposure>,
        closedTradeReturnsPct: List<Double>
    ): AdvancedIntelligenceSnapshot {
        val warnings = mutableListOf<String>()
        val valid = candles.takeLast(300).filter { it.isValid() }
        val liquidity = liquidity(valid)
        val regime = regime(valid)
        val trend = TrendAnalysisEngine.evaluate(valid)
        if (valid.size < 60) warnings += "Liquidity/regime analysis has fewer than 60 valid bars."
        if (!trend.valid) warnings += "Trend analysis requires at least 60 valid, ordered closed candles."
        if (book == null || book.bids.isEmpty() || book.asks.isEmpty()) warnings += "Order book unavailable; execution quality is unscored."
        val links = peers.mapNotNull { (peer, bars) -> correlation(symbol, valid, peer, bars) }
            .sortedByDescending { abs(it.correlation) }
        if (links.isEmpty()) warnings += "Correlation/lead-lag unavailable: insufficient timestamp-aligned peer candles."
        val portfolio = portfolio(exposures)
        val validation = validate(closedTradeReturnsPct)
        if (validation.samples < 30) warnings += "Strategy validation requires at least 30 closed, fee-adjusted outcomes; no learning adjustment is enabled."
        val result = AdvancedIntelligenceSnapshot(
            symbol = symbol, exchange = exchange, updatedAt = System.currentTimeMillis(),
            liquidity = liquidity, regime = regime, trend = trend, correlations = links,
            execution = execution(book), portfolio = portfolio, validation = validation, dataWarnings = warnings
        )
        snapshot = result
        return result
    }

    fun liquidity(bars: List<MarketCandle>): LiquidityMap? {
        if (bars.size < 30) return null
        val recent = bars.takeLast(80)
        val last = recent.last()
        val prior = recent.dropLast(1).takeLast(40)
        val high = prior.maxOf { it.high }
        val low = prior.minOf { it.low }
        val tolerance = (last.close * 0.0015).coerceAtLeast(1e-10)
        val equalHighs = prior.count { abs(it.high - high) <= tolerance }
        val equalLows = prior.count { abs(it.low - low) <= tolerance }
        val buyPool = high.takeIf { equalHighs >= 2 }
        val sellPool = low.takeIf { equalLows >= 2 }
        val sweep = (last.high > high && last.close < high) || (last.low < low && last.close > low)
        val nearest = listOfNotNull(buyPool?.let { "BUY-SIDE @ $it" }, sellPool?.let { "SELL-SIDE @ $it" })
            .minByOrNull { label -> abs(label.substringAfter("@ ").toDouble() - last.close) } ?: "No confirmed equal-high/low pool"
        val notes = buildList {
            if (buyPool != null) add("Repeated highs suggest resting buy-side liquidity.")
            if (sellPool != null) add("Repeated lows suggest resting sell-side liquidity.")
            if (sweep) add("Latest candle swept and reclaimed/rejected a prior swing.")
            if (isEmpty()) add("No repeated swing pool confirmed; levels remain provisional.")
        }
        return LiquidityMap(buyPool, sellPool, nearest, sweep, (45 + (equalHighs + equalLows).coerceAtMost(5) * 8).coerceIn(0, 85), notes)
    }

    fun regime(bars: List<MarketCandle>): RegimeAssessment? {
        if (bars.size < 30) return null
        val data = bars.takeLast(60)
        val last = data.last()
        val tr = data.zipWithNext().map { (p, c) -> maxOf(c.high - c.low, abs(c.high - p.close), abs(c.low - p.close)) }
        val atrPct = tr.takeLast(14).average() / last.close * 100.0
        // Path length is the sum of close-to-close moves; efficiency is the net move over that path.
        val path = data.zipWithNext().sumOf { (previous, current) -> abs(current.close - previous.close) }
        val slope = last.close - data.first().close
        val efficiency = if (path > 0.0) (abs(slope) / path).coerceIn(0.0, 1.0) else 0.0
        val regime = when {
            atrPct >= 2.5 -> "HIGH VOLATILITY"
            efficiency >= 0.55 && slope > 0 -> "TRENDING UP"
            efficiency >= 0.55 && slope < 0 -> "TRENDING DOWN"
            else -> "RANGING / ROTATIONAL"
        }
        return RegimeAssessment(regime, atrPct, efficiency, (50 + efficiency * 40).toInt().coerceIn(0, 90))
    }

    fun correlation(symbol: String, a: List<MarketCandle>, peer: String, b: List<MarketCandle>): CorrelationLink? {
        if (a.size < 25 || b.size < 25) return null
        val ar = a.zipWithNext().associate { (x, y) -> y.openTime to (y.close / x.close - 1.0) }
        val br = b.zipWithNext().associate { (x, y) -> y.openTime to (y.close / x.close - 1.0) }
        val times = ar.keys.intersect(br.keys).sorted()
        if (times.size < 20) return null
        var best = 0.0
        var bestLag = 0
        for (lag in -3..3) {
            val pairs = times.mapIndexedNotNull { i, t ->
                val j = i + lag
                if (j in times.indices) (ar[t] ?: return@mapIndexedNotNull null) to (br[times[j]] ?: return@mapIndexedNotNull null) else null
            }
            val corr = pearson(pairs)
            if (abs(corr) > abs(best)) { best = corr; bestLag = lag }
        }
        return CorrelationLink(peer, best, bestLag, times.size)
    }

    private fun pearson(pairs: List<Pair<Double, Double>>): Double {
        if (pairs.size < 15) return 0.0
        val mx = pairs.map { it.first }.average()
        val my = pairs.map { it.second }.average()
        val cov = pairs.sumOf { (x, y) -> (x - mx) * (y - my) }
        val dx = sqrt(pairs.sumOf { (x, _) -> (x - mx) * (x - mx) })
        val dy = sqrt(pairs.sumOf { (_, y) -> (y - my) * (y - my) })
        return if (dx > 0 && dy > 0) (cov / (dx * dy)).coerceIn(-1.0, 1.0) else 0.0
    }

    fun execution(book: OrderBook?): ExecutionAssessment {
        if (book == null || book.bids.isEmpty() || book.asks.isEmpty())
            return ExecutionAssessment("UNAVAILABLE — DO NOT ASSUME LIQUIDITY", null, null, 0.0, 0, "No two-sided depth snapshot.")
        val bid = book.bids.maxByOrNull { it.price }!!
        val ask = book.asks.minByOrNull { it.price }!!
        if (ask.price <= bid.price) return ExecutionAssessment("BLOCKED — INVALID BOOK", null, null, 0.0, 0, "Crossed or invalid order book.")
        val mid = (ask.price + bid.price) / 2.0
        val spread = (ask.price - bid.price) / mid * 10_000.0
        val depth = (book.bids.take(10) + book.asks.take(10)).sumOf { it.price * it.qty }
        val imbalance = book.imbalancePct(10)
        val quality = (100.0 - spread * 8.0 + abs(imbalance) * 0.15 + kotlin.math.ln(1.0 + depth) * 2.0).toInt().coerceIn(0, 100)
        val method = if (spread <= 8.0 && depth >= 5_000.0) "LIMIT / PASSIVE PREFERRED" else "REDUCE SIZE / WAIT FOR BETTER DEPTH"
        return ExecutionAssessment(method, imbalance, spread, depth, quality, if (spread > 15) "Wide spread; estimated market impact is elevated." else null)
    }

    fun portfolio(exposures: List<Exposure>): PortfolioAssessment {
        val valid = exposures.filter { it.notionalUsd.isFinite() && it.notionalUsd > 0.0 }
        val gross = valid.sumOf { it.notionalUsd }
        val largest = valid.groupBy { it.symbol }.values.maxOfOrNull { group -> group.sumOf { it.notionalUsd } } ?: 0.0
        val directional = valid.sumOf { if (it.side.equals("LONG", true)) it.notionalUsd else -it.notionalUsd }
        val warnings = buildList {
            if (gross > 0 && largest / gross > 0.5) add("Single-symbol concentration exceeds 50% of gross exposure.")
            if (gross > 0 && abs(directional) / gross > 0.8) add("Portfolio is heavily one-directional.")
            if (valid.isEmpty()) add("No confirmed open positions were available to aggregate.")
        }
        return PortfolioAssessment(valid.size, gross, if (gross > 0) largest / gross * 100.0 else 0.0, directional, warnings)
    }

    /** Historical walk-forward proxy: every signal sees only prior bars; the next three bars are held out. */
    fun validateCandles(bars: List<MarketCandle>): List<Double> {
        if (bars.size < 120) return emptyList()
        val outcomes = mutableListOf<Double>()
        var i = 60
        while (i + 3 < bars.size) {
            val history = bars.subList(i - 60, i)
            val signal = InstitutionalCandleIntelligence.analyze(history)
            if (signal.score >= 55 && signal.direction != SetupDirection.NEUTRAL) {
                val entry = bars[i].open
                val exit = bars[i + 3].close
                if (entry > 0.0 && exit > 0.0) {
                    val raw = (exit / entry - 1.0) * 100.0
                    outcomes += if (signal.direction == SetupDirection.LONG) raw else -raw
                }
            }
            i += 3
        }
        return outcomes
    }
    fun validate(returns: List<Double>): ValidationAssessment {
        val data = returns.filter { it.isFinite() }
        if (data.size < 30) return ValidationAssessment(data.size, null, null, null, null, "INSUFFICIENT SAMPLE — NO ADAPTATION")
        val train = data.take(data.size * 2 / 3)
        val test = data.drop(train.size)
        val wins = test.count { it > 0 }
        val avg = test.average()
        val grossWin = test.filter { it > 0 }.sum()
        val grossLoss = -test.filter { it < 0 }.sum()
        var equity = 0.0
        var peak = 0.0
        var drawdown = 0.0
        test.forEach { equity += it; peak = maxOf(peak, equity); drawdown = maxOf(drawdown, peak - equity) }
        val status = when {
            test.size < 10 -> "INSUFFICIENT OUT-OF-SAMPLE"
            avg <= 0.0 -> "OUT-OF-SAMPLE EDGE NOT CONFIRMED"
            else -> "OUT-OF-SAMPLE POSITIVE — MONITOR"
        }
        return ValidationAssessment(data.size, wins.toDouble() / test.size * 100.0, avg,
            if (grossLoss > 0) grossWin / grossLoss else if (grossWin > 0) Double.POSITIVE_INFINITY else 0.0,
            drawdown, status)
    }
}
