package com.sigmael.bot.domain

import kotlin.math.abs
import kotlin.math.sqrt

/** The jp-sigma-fx specialists, read from real market data. Advisory only: none of them places orders. */
enum class Lean { LONG, SHORT, NEUTRAL, VETO, NO_DATA }

data class Bar(val openedAt: Long, val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double)
data class Quote(val bid: Double, val ask: Double, val bidSize: Double, val askSize: Double)
data class Reading(val name: String, val role: String, val lean: Lean, val note: String)

object SpecialistSquad {
    /** Pass Bitget closed bars, oldest first. [spot] is Twelve Data 15m candles by portfolio symbol. */
    fun read(
        bars: List<Bar>, hourly: List<Bar>, quote: Quote?,
        symbol: String = "", spot: Map<String, List<Bar>> = emptyMap(), now: Long = 0L, spotError: String? = null
    ): List<Reading> {
        // A candle that opened in the last 15 minutes is still forming; data older than an hour is stale.
        val closed = spot.mapValues { entry -> entry.value.filter { it.openedAt + 900_000L <= now } }
        val fresh = closed.filterValues { it.size >= 30 && now - it.last().openedAt <= 3_600_000L }
        val spotMissing = spotError ?: "Twelve Data candles are stale or unavailable (FX is closed at weekends)"
        fun of(name: String, role: String, need: Boolean, result: () -> Pair<Lean, String>): Reading {
            val (lean, note) = if (need) result() else Lean.NO_DATA to "Not enough market data yet"
            return Reading(name, role, lean, note)
        }
        val ok = bars.size >= 30
        val closes = bars.map { it.close }
        fun side(up: Boolean, down: Boolean) = if (up) Lean.LONG else if (down) Lean.SHORT else Lean.NEUTRAL
        fun ema(v: List<Double>, n: Int) = v.drop(1).fold(v.first()) { a, x -> a + (x - a) * 2.0 / (n + 1) }
        fun rsi(v: List<Double>): Double {
            val d = v.takeLast(15).zipWithNext { a, b -> b - a }
            val gain = d.filter { it > 0 }.sum()
            val loss = -d.filter { it < 0 }.sum()
            return if (gain + loss == 0.0) 50.0 else 100 * gain / (gain + loss)
        }
        fun vwap(v: List<Bar>): Double {
            val volume = v.sumOf { it.volume }
            return if (volume > 0) v.sumOf { (it.high + it.low + it.close) / 3 * it.volume } / volume else v.last().close
        }
        fun atr(v: List<Bar>) = v.takeLast(14).map { it.high - it.low }.average()
        fun returns(v: List<Bar>) = v.takeLast(31).zipWithNext { a, b -> b.close / a.close - 1 }
        fun correlation(a: List<Double>, b: List<Double>): Double {
            val n = minOf(a.size, b.size)
            val x = a.takeLast(n)
            val y = b.takeLast(n)
            val mx = x.average()
            val my = y.average()
            val den = sqrt(x.sumOf { (it - mx) * (it - mx) } * y.sumOf { (it - my) * (it - my) })
            return if (den == 0.0) 0.0 else x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / den
        }
        fun prior(n: Int) = bars.dropLast(1).takeLast(n)

        return listOf(
            of("Nyx", "Top-of-book imbalance", quote != null && quote.bidSize + quote.askSize > 0) {
                val share = quote!!.bidSize / (quote.bidSize + quote.askSize)
                side(share > 0.6, share < 0.4) to "Bids are ${(share * 100).toInt()}% of best-price size"
            },
            of("Vega", "Liquidity sweep and rejection", ok) {
                val last = bars.last()
                val low = prior(20).minOf { it.low }
                val high = prior(20).maxOf { it.high }
                side(last.low < low && last.close > low, last.high > high && last.close < high) to "20-bar range $low to $high"
            },
            of("Cipher", "Break of structure and fair value gap", ok) {
                val last = bars.last()
                val before = bars[bars.size - 3]
                val up = last.close > prior(10).maxOf { it.high }
                val down = last.close < prior(10).minOf { it.low }
                val gap = if (last.low > before.high) "bullish gap" else if (last.high < before.low) "bearish gap" else "no gap"
                side(up, down) to (if (up || down) "Structure broken, $gap" else "Inside structure, $gap")
            },
            of("Razor", "Spread cost veto", quote != null && quote.bid > 0 && quote.ask >= quote.bid) {
                val bps = (quote!!.ask - quote.bid) / quote.bid * 10_000
                (if (bps > 5) Lean.VETO else Lean.NEUTRAL) to "Spread %.2f bps, limit 5".format(bps)
            },
            of("Pulse", "Relative volume and momentum", ok) {
                val average = prior(20).map { it.volume }.average()
                val ratio = if (average > 0) bars.last().volume / average else 0.0
                val move = bars.last().close - bars.last().open
                side(ratio > 1.5 && move > 0, ratio > 1.5 && move < 0) to "Volume %.1fx average".format(ratio)
            },
            of("Wraith", "RSI reversal context", ok) {
                val value = rsi(closes)
                side(value < 30, value > 70) to "RSI ${value.toInt()}"
            },
            of("Vector", "Breakout and retest", ok) {
                val base = bars.dropLast(5).takeLast(20)
                val high = base.maxOf { it.high }
                val low = base.minOf { it.low }
                val recent = bars.takeLast(5)
                val last = bars.last()
                side(
                    recent.dropLast(1).any { it.close > high } && last.low <= high && last.close > high,
                    recent.dropLast(1).any { it.close < low } && last.high >= low && last.close < low
                ) to "Levels $low and $high"
            },
            of("Shade", "VWAP mean reversion", ok) {
                val mean = vwap(bars)
                val distance = if (atr(bars) > 0) (closes.last() - mean) / atr(bars) else 0.0
                side(distance < -2, distance > 2) to "%.1f ranges from VWAP".format(distance)
            },
            of("Atlas", "Higher timeframe context", hourly.size >= 30) {
                val values = hourly.map { it.close }
                val fast = ema(values, 9)
                val slow = ema(values, 21)
                side(fast > slow, fast < slow) to "1h EMA 9 is " + (if (fast > slow) "above" else "below") + " EMA 21"
            },
            of("Lyra", "Opening range, UTC day", ok) {
                val day = bars.last().openedAt / 86_400_000L
                val today = bars.filter { it.openedAt / 86_400_000L == day }
                if (today.size <= 4) Lean.NEUTRAL to "Opening hour still forming"
                else {
                    val high = today.take(4).maxOf { it.high }
                    val low = today.take(4).minOf { it.low }
                    side(today.last().close > high, today.last().close < low) to "Opening range $low to $high"
                }
            },
            of("Kestrel", "EMA and VWAP trend", ok) {
                val fast = ema(closes, 9)
                val slow = ema(closes, 21)
                val mean = vwap(bars)
                side(fast > slow && closes.last() > mean, fast < slow && closes.last() < mean) to "EMA 9/21 checked against VWAP"
            },
            of("Morpheus", "Momentum exhaustion", ok) {
                val now = closes.last() - closes[closes.size - 4]
                val then = closes[closes.size - 4] - closes[closes.size - 7]
                val fading = abs(now) < abs(then) / 2
                side(fading && then < 0, fading && then > 0) to (if (fading) "Last move is fading" else "Momentum still intact")
            },
            of("Oracle", "Event shock watch, Twelve Data", symbol in fresh) {
                val own = fresh.getValue(symbol)
                val usual = atr(own.dropLast(2))
                val ratio = if (usual > 0) own.takeLast(2).maxOf { it.high - it.low } / usual else 0.0
                (if (ratio > 2.5) Lean.VETO else Lean.NEUTRAL) to "Spot range %.1fx usual. Not a news calendar".format(ratio)
            }.let { if (it.lean == Lean.NO_DATA) it.copy(note = spotMissing) else it },
            of("Titan", "Market regime", ok) {
                val v = closes.takeLast(21)
                val path = v.zipWithNext { a, b -> abs(b - a) }.sum()
                val efficiency = if (path > 0) abs(v.last() - v.first()) / path else 0.0
                Lean.NEUTRAL to (if (efficiency > 0.35) "Trending" else "Ranging") + ", efficiency %.2f".format(efficiency)
            },
            of("Solstice", "Volatility emergency veto", ok) {
                val usual = atr(bars.dropLast(1))
                val ratio = if (usual > 0) (bars.last().high - bars.last().low) / usual else 0.0
                (if (ratio > 3) Lean.VETO else Lean.NEUTRAL) to "Last bar %.1fx the usual range".format(ratio)
            },
            of("Meridian", "Portfolio correlation, Twelve Data", symbol in fresh && fresh.size > 1) {
                val own = fresh.getValue(symbol).associateBy { it.openedAt }
                val text = fresh.filterKeys { it != symbol }.entries.joinToString(", ") { (other, list) ->
                    val shared = list.filter { it.openedAt in own }
                    if (shared.size < 30) "$other not enough overlap"
                    else "$other %.2f".format(correlation(returns(shared.map { own.getValue(it.openedAt) }), returns(shared)))
                }
                Lean.NEUTRAL to text
            }.let { if (it.lean == Lean.NO_DATA) it.copy(note = spotMissing) else it }
        )
    }
}
