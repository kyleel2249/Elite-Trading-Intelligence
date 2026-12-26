package com.scalper.bot.desk.intel

import com.scalper.bot.data.OrderBook
import kotlin.math.abs

/**
 * One reading of the live order book. imbalance is the top-of-book notional imbalance in [-1, 1] after unproven large orders
 * are removed (see [DepthTracker]); rawImbalance keeps them. Depth cannot be backtested (no book history exists), so it is a
 * live confirmation and a veto for scalpers, never a lab-validated entry.
 */
class DepthReading(
    val spreadBps: Double,
    val imbalance: Double,
    val rawImbalance: Double,
    val depthUsd: Double,
    val bidChangePct: Double,
    val askChangePct: Double,
    val spoofSuspected: Boolean,
    val direction: Int,
    val quality: Int,
    val note: String
)

/**
 * Keeps a short history of snapshots. A large order (>= WALL_MULT times the median level on its side) only counts once it has
 * rested for MIN_PERSIST snapshots. One that vanishes sooner while price never reached it is a cancelled wall; two or more
 * recently mark the book as spoof-suspected.
 */
class DepthTracker(private val levels: Int = 10) {
    companion object {
        const val WALL_MULT = 5.0
        const val MIN_PERSIST = 3
        const val CHANGE_LOOKBACK = 5
        private const val HISTORY = 60
        private const val SPOOF_MEMORY = 20
    }

    private class Totals(val bid: Double, val ask: Double)

    private val bidSeen = HashMap<Long, Int>()
    private val askSeen = HashMap<Long, Int>()
    private val totals = ArrayList<Totals>()
    private val spoofAt = ArrayList<Int>()
    private var tick = 0

    private fun key(price: Double) = Math.round(price * 1e8)

    @Synchronized
    fun update(book: OrderBook): DepthReading {
        tick++
        val bids = book.bids.filter { it.price.isFinite() && it.qty.isFinite() && it.qty > 0.0 }.sortedByDescending { it.price }.take(levels)
        val asks = book.asks.filter { it.price.isFinite() && it.qty.isFinite() && it.qty > 0.0 }.sortedBy { it.price }.take(levels)
        if (bids.isEmpty() || asks.isEmpty() || asks.first().price <= bids.first().price) {
            return DepthReading(Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, false, 0, 0, "Two-sided, uncrossed order book unavailable")
        }
        val bestBid = bids.first().price
        val bestAsk = asks.first().price
        val mid = (bestBid + bestAsk) / 2.0
        val spread = (bestAsk - bestBid) / mid * 10_000.0

        fun median(q: List<Double>) = q.sorted().let { it[it.size / 2] }
        val bidWall = WALL_MULT * median(bids.map { it.qty })
        val askWall = WALL_MULT * median(asks.map { it.qty })
        val newBid = HashMap<Long, Int>()
        val newAsk = HashMap<Long, Int>()
        var rawB = 0.0; var rawA = 0.0; var fB = 0.0; var fA = 0.0
        for (b in bids) {
            val n = b.price * b.qty
            rawB += n
            val large = b.qty >= bidWall && bids.size >= 3
            val seen = if (large) (bidSeen[key(b.price)] ?: 0) + 1 else 0
            if (large) newBid[key(b.price)] = seen
            if (!large || seen >= MIN_PERSIST) fB += n
        }
        for (a in asks) {
            val n = a.price * a.qty
            rawA += n
            val large = a.qty >= askWall && asks.size >= 3
            val seen = if (large) (askSeen[key(a.price)] ?: 0) + 1 else 0
            if (large) newAsk[key(a.price)] = seen
            if (!large || seen >= MIN_PERSIST) fA += n
        }
        // walls that disappeared early while the touch never reached them were pulled, not traded
        for ((k, seen) in bidSeen) if (k !in newBid && seen < MIN_PERSIST && bestBid >= k / 1e8) spoofAt += tick
        for ((k, seen) in askSeen) if (k !in newAsk && seen < MIN_PERSIST && bestAsk <= k / 1e8) spoofAt += tick
        bidSeen.clear(); bidSeen.putAll(newBid)
        askSeen.clear(); askSeen.putAll(newAsk)
        spoofAt.removeAll { tick - it > SPOOF_MEMORY }
        val spoof = spoofAt.size >= 2

        totals += Totals(rawB, rawA)
        while (totals.size > HISTORY) totals.removeAt(0)
        val past = if (totals.size > CHANGE_LOOKBACK) totals[totals.size - 1 - CHANGE_LOOKBACK] else null
        fun change(now: Double, then: Double?) = if (then != null && then > 0.0) (now - then) / then * 100.0 else 0.0

        val depth = rawB + rawA
        val rawImb = if (depth > 0.0) (rawB - rawA) / depth else 0.0
        val fd = fB + fA
        val imb = if (fd > 0.0) (fB - fA) / fd else 0.0
        val direction = if (imb >= 0.2) 1 else if (imb <= -0.2) -1 else 0
        val quality = (100.0 - spread * 5.0 + Math.log(1.0 + depth) * 2.0 + abs(imb) * 10.0).toInt().coerceIn(0, 100)
        val note = when {
            spoof -> "Large orders are being pulled before they trade; imbalance is discounted"
            direction == 0 -> "Book is balanced"
            else -> "Persistent top-of-book imbalance"
        }
        return DepthReading(spread, imb, rawImb, depth, change(rawB, past?.bid), change(rawA, past?.ask), spoof, direction, quality, note)
    }
}

/** Turns a depth reading into a veto (scalpers) or a confidence adjustment (everyone). */
object DepthGate {
    class Verdict(val allowed: Boolean, val confidenceDelta: Int, val reason: String)

    fun judge(direction: Int, d: DepthReading, hardGate: Boolean, maxSpreadBps: Double = 8.0, vetoImbalance: Double = 0.35): Verdict {
        if (direction == 0) return Verdict(true, 0, "No direction")
        if (d.spreadBps.isNaN()) return Verdict(!hardGate, 0, d.note)
        if (hardGate && d.spreadBps > maxSpreadBps) return Verdict(false, 0, "Spread ${fmt(d.spreadBps)} bps is above ${fmt(maxSpreadBps)} bps")
        val aligned = d.imbalance * direction
        if (hardGate && aligned <= -vetoImbalance) return Verdict(false, 0, "Book imbalance ${fmt(d.imbalance)} opposes the trade")
        val delta = when {
            d.spoofSuspected -> 0
            aligned >= 0.4 -> 15
            aligned >= 0.2 -> 10
            aligned <= -0.2 -> -10
            else -> 0
        }
        return Verdict(true, delta, d.note)
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.US, "%.2f", v)
}
