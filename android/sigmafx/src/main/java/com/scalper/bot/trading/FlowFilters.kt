package com.scalper.bot.trading

import kotlin.math.abs

data class Liquidation(val symbol: String, val longLiquidated: Boolean, val usd: Double, val atMs: Long)

/** Rolling liquidation totals per symbol. Pure Kotlin. */
class LiquidationWindow(private val windowMs: Long = 5 * 60_000L) {
    private val events = ArrayList<Liquidation>()

    @Synchronized
    fun add(l: Liquidation, nowMs: Long) {
        if (l.usd.isFinite() && l.usd > 0.0) events.add(l)
        events.removeAll { nowMs - it.atMs > windowMs }
    }

    /** Long and short USDT liquidated inside the window. */
    @Synchronized
    fun totals(symbol: String, nowMs: Long): Pair<Double, Double> {
        val mine = events.filter { it.symbol == symbol && nowMs - it.atMs <= windowMs }
        return mine.filter { it.longLiquidated }.sumOf { it.usd } to mine.filterNot { it.longLiquidated }.sumOf { it.usd }
    }
}

data class InterestChange(val interestPct: Double, val pricePct: Double)

/** Open-interest and price samples per symbol. Pure Kotlin. */
class OpenInterestTrack(private val windowMs: Long = 5 * 60_000L, private val minSpanMs: Long = 2 * 60_000L) {
    private class Sample(val atMs: Long, val interest: Double, val price: Double)

    private val samples = HashMap<String, ArrayList<Sample>>()

    @Synchronized
    fun add(symbol: String, atMs: Long, interest: Double, price: Double) {
        if (!interest.isFinite() || !price.isFinite() || interest <= 0.0 || price <= 0.0) return
        val list = samples.getOrPut(symbol) { ArrayList() }
        if (list.isNotEmpty() && atMs - list.last().atMs < 5_000L) return
        list.add(Sample(atMs, interest, price))
        list.removeAll { atMs - it.atMs > windowMs }
    }

    @Synchronized
    fun change(symbol: String, nowMs: Long): InterestChange? {
        val list = samples[symbol]?.filter { nowMs - it.atMs <= windowMs } ?: return null
        if (list.size < 2 || list.last().atMs - list.first().atMs < minSpanMs) return null
        val a = list.first()
        val b = list.last()
        return InterestChange((b.interest / a.interest - 1.0) * 100.0, (b.price / a.price - 1.0) * 100.0)
    }
}

/** Entry vetoes from order flow. Missing data never blocks. Pure Kotlin. */
object MarketPressure {
    const val ABSORB_SHARE = 0.65
    const val ABSORB_MOVE_PCT = 0.02
    const val CASCADE_USD = 250_000.0
    const val CASCADE_RATIO = 3.0
    const val UNWIND_PCT = -1.0
    const val CHASE_PCT = 0.3

    fun refusal(side: String, tape: TapeReading?, liquidations: Pair<Double, Double>?, interest: InterestChange?): String? {
        val long = side == "LONG"
        if (tape != null) {
            val share = if (long) tape.buyShare else 1.0 - tape.buyShare
            val progress = if (long) tape.priceChangePct else -tape.priceChangePct
            if (share >= ABSORB_SHARE && progress <= ABSORB_MOVE_PCT) {
                return "${if (long) "buy" else "sell"} aggression is being absorbed (${"%.0f".format(share * 100)}% of volume, no price progress)"
            }
        }
        if (liquidations != null) {
            val same = if (long) liquidations.first else liquidations.second
            val other = if (long) liquidations.second else liquidations.first
            if (same >= CASCADE_USD && same >= other * CASCADE_RATIO) {
                return "${if (long) "long" else "short"} liquidation cascade (${"%.0f".format(same / 1000)}k USDT in 5 minutes)"
            }
        }
        if (interest != null && interest.interestPct <= UNWIND_PCT && abs(interest.pricePct) >= CHASE_PCT && (interest.pricePct > 0) == long) {
            return "move is driven by positions closing (open interest ${"%.1f".format(interest.interestPct)}%)"
        }
        return null
    }
}

/** Decides the Live partial exit: half the position at 1R, then the stop moves just past the entry. Pure Kotlin. */
object LivePartial {
    /** Covers round-trip fees so a stopped remainder does not turn into a loss. */
    const val BREAKEVEN_OFFSET_PCT = TakeProfitLadder.BREAKEVEN_PCT

    fun quantity(side: String, entry: Double, mark: Double, slPercent: Double, size: Double, qtyStep: Double, minQty: Double): Double? {
        if (!(entry > 0.0) || !(mark > 0.0) || !(slPercent > 0.0) || !(size > 0.0) || !(qtyStep > 0.0)) return null
        val dir = if (side == "SHORT") -1.0 else 1.0
        val movePct = dir * (mark / entry - 1.0) * 100.0
        if (movePct < maxOf(slPercent * PartialExit.AT_R, BREAKEVEN_OFFSET_PCT * 1.5)) return null
        val half = OrderMath.floorToStep(size * PartialExit.FRACTION, qtyStep)
        return half.takeIf { it > 0.0 && it >= minQty && size - it >= minQty - 1e-12 && size - it > 1e-12 }
    }

    fun breakevenStop(side: String, entry: Double, tick: Double): Double {
        val dir = if (side == "SHORT") -1.0 else 1.0
        return OrderMath.roundToTick(entry * (1.0 + dir * BREAKEVEN_OFFSET_PCT / 100.0), tick)
    }
}
