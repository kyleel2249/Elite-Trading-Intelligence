package com.scalper.bot.trading

import com.scalper.bot.data.OrderBook
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Real order-flow primitives built from exchange trade prints and order-book updates. Pure Kotlin, no Android.
 *
 *  - [AggressorClassifier]: who crossed the spread on each print (exchange side, else quote rule, else tick rule).
 *  - [FeedCoverage]: the time span over which the feed is known to be unbroken. Nothing is "measured" outside it.
 *  - [FlowBarRecorder]: per-bar buy/sell aggressor volume, print counts and measured absorption, for any bar multiple.
 *  - [DepthFlowTracker]: order-flow imbalance at the touch (Cont, Kukanov & Stoikov) and liquidity added / cancelled /
 *    consumed by trades across the visible book.
 *  - [AbsorptionMeter]: aggressive volume executed into a resting price level that held, measured against the size
 *    that was displayed there (refill ratio).
 */

/** How the aggressor side of a print was decided. */
enum class AggressorSource { EXCHANGE, QUOTE, TICK, UNKNOWN }

/**
 * Classifies the aggressor of each print. The exchange's taker side is used when it reports one. Otherwise the quote rule
 * (trade at/above the ask or above the mid = buyer; at/below the bid or below the mid = seller), then the tick rule
 * (up-tick = buyer, down-tick = seller, zero-tick = same as the previous print). Stateful per symbol.
 */
class AggressorClassifier {
    private var lastPrice = Double.NaN
    private var lastSide = 0

    /** Returns +1 buyer, -1 seller, 0 undecidable, and the rule that decided it. */
    fun classify(price: Double, exchangeSide: Int, bestBid: Double?, bestAsk: Double?): Pair<Int, AggressorSource> {
        val result = when {
            exchangeSide > 0 -> 1 to AggressorSource.EXCHANGE
            exchangeSide < 0 -> -1 to AggressorSource.EXCHANGE
            else -> quote(price, bestBid, bestAsk) ?: tick(price)
        }
        if (price.isFinite() && price > 0.0) lastPrice = price
        if (result.first != 0) lastSide = result.first
        return result
    }

    private fun quote(price: Double, bid: Double?, ask: Double?): Pair<Int, AggressorSource>? {
        if (bid == null || ask == null || !(bid > 0.0) || !(ask > bid)) return null
        val mid = (bid + ask) / 2.0
        return when {
            price >= ask || price > mid -> 1 to AggressorSource.QUOTE
            price <= bid || price < mid -> -1 to AggressorSource.QUOTE
            else -> null // exactly at the mid: fall through to the tick rule
        }
    }

    private fun tick(price: Double): Pair<Int, AggressorSource> = when {
        lastPrice.isNaN() -> 0 to AggressorSource.UNKNOWN
        price > lastPrice -> 1 to AggressorSource.TICK
        price < lastPrice -> -1 to AggressorSource.TICK
        lastSide != 0 -> lastSide to AggressorSource.TICK
        else -> 0 to AggressorSource.UNKNOWN
    }
}

/**
 * Continuous coverage of a feed. A stream extends it while messages keep arriving within [maxGapMs]; a polled batch
 * extends it only if it overlaps what was already seen (otherwise prints were missed and coverage restarts).
 */
class FeedCoverage(private val maxGapMs: Long = 10_000L) {
    var fromMs: Long = Long.MIN_VALUE
        private set
    var toMs: Long = Long.MIN_VALUE
        private set

    val active: Boolean get() = fromMs != Long.MIN_VALUE

    /** A live stream delivered something at [nowMs]. */
    fun heard(nowMs: Long) {
        if (!active || nowMs - toMs > maxGapMs) fromMs = nowMs
        toMs = max(toMs, nowMs)
    }

    /**
     * A polled batch whose oldest print is [oldestMs] arrived at [nowMs]. [overlapped] is true when the batch contained a
     * print already seen, which proves nothing was missed between the polls.
     */
    fun polled(oldestMs: Long, nowMs: Long, overlapped: Boolean) {
        if (!active || !overlapped || oldestMs > toMs) fromMs = oldestMs
        toMs = max(toMs, nowMs)
    }

    fun covers(startMs: Long, endMs: Long): Boolean = active && fromMs <= startMs && toMs >= endMs

    /** Covered from [startMs] up to now: the feed has been heard within the allowed gap of [nowMs]. */
    fun coversUntil(startMs: Long, nowMs: Long): Boolean = active && fromMs <= startMs && nowMs - toMs <= maxGapMs

    /** Covered milliseconds inside [startMs, endMs]. */
    fun coveredWithin(startMs: Long, endMs: Long): Long =
        if (!active) 0L else max(0L, min(endMs, toMs) - max(startMs, fromMs))
}

/** One aggregated bar of real trade flow. */
class FlowBar(val startMs: Long) {
    var buyVolume = 0.0
    var sellVolume = 0.0
    var unknownVolume = 0.0
    var prints = 0
    var exchangeClassified = 0
    var largestPrint = 0.0
    var notional = 0.0
    /** Measured absorption seen in this bar: +1 bids absorbed sellers, -1 offers absorbed buyers. */
    var absorption = 0
    var absorptionScore = 0.0
}

/**
 * Records real per-bar aggressor volume at [barMs] resolution (default 1 minute) and serves it for any series whose bar is
 * a whole multiple of it. A bar is "covered" only when the feed coverage spans the whole bar.
 */
class FlowBarRecorder(
    private val barMs: Long = 60_000L,
    private val keepBars: Int = 24 * 60,
    /** Shared with the tape that feeds this recorder, so both agree on what was seen. */
    val coverage: FeedCoverage = FeedCoverage()
) {
    private val bars = java.util.TreeMap<Long, FlowBar>()

    private fun bucket(atMs: Long) = Math.floorDiv(atMs, barMs) * barMs

    fun add(atMs: Long, price: Double, size: Double, side: Int, source: AggressorSource) {
        if (!(size > 0.0) || !size.isFinite() || !(price > 0.0)) return
        val b = bars.getOrPut(bucket(atMs)) { FlowBar(bucket(atMs)) }
        when {
            side > 0 -> b.buyVolume += size
            side < 0 -> b.sellVolume += size
            else -> b.unknownVolume += size
        }
        b.prints++
        if (source == AggressorSource.EXCHANGE) b.exchangeClassified++
        b.largestPrint = max(b.largestPrint, size)
        b.notional += size * price
        while (bars.size > keepBars) bars.pollFirstEntry()
    }

    fun markAbsorption(atMs: Long, side: Int, score: Double) {
        val b = bars.getOrPut(bucket(atMs)) { FlowBar(bucket(atMs)) }
        if (score > b.absorptionScore) { b.absorption = side; b.absorptionScore = score }
    }

    fun bar(startMs: Long): FlowBar? = bars[bucket(startMs)]

    /**
     * Real flow aligned to a series with open times [t] and bar length [seriesBarMs] (a multiple of the recorder's bar).
     * Bars the feed did not fully cover are flagged uncovered and carry zero volume.
     */
    fun barFlow(t: LongArray, seriesBarMs: Long): com.scalper.bot.desk.intel.BarFlow {
        val n = t.size
        val buy = DoubleArray(n)
        val sell = DoubleArray(n)
        val covered = BooleanArray(n)
        val absorb = IntArray(n)
        val score = DoubleArray(n)
        val step = max(barMs, seriesBarMs - seriesBarMs % barMs)
        for (i in 0 until n) {
            val start = t[i]
            val end = start + step
            if (!coverage.covers(start, end)) continue
            covered[i] = true
            var k = bucket(start)
            while (k < end) {
                bars[k]?.let { b ->
                    // Undecidable prints are split evenly so they add volume without inventing direction.
                    buy[i] += b.buyVolume + b.unknownVolume / 2.0
                    sell[i] += b.sellVolume + b.unknownVolume / 2.0
                    if (b.absorption != 0 && b.absorptionScore > score[i]) { absorb[i] = b.absorption; score[i] = b.absorptionScore }
                }
                k += barMs
            }
        }
        return com.scalper.bot.desk.intel.BarFlow(buy, sell, covered, absorb, score)
    }
}

/** Depth-change reading over recent book updates. All USD figures are notional. */
data class DepthFlowReading(
    val updates: Int,
    /** Order-flow imbalance at the touch over the short / long window, in base units (positive = buying pressure). */
    val ofiShort: Double,
    val ofiLong: Double,
    /**
     * Net OFI over gross OFI in the long window, in [-1, 1]: how one-sided the changes at the touch have been.
     * |value| >= [OFI_PRESSURE] is directional pressure; random churn scores near 0.
     */
    val ofiNormalized: Double,
    val bidAddedUsd: Double,
    val bidCancelledUsd: Double,
    val askAddedUsd: Double,
    val askCancelledUsd: Double,
    /** Resting liquidity removed by trades (not cancels) on each side. */
    val bidConsumedUsd: Double,
    val askConsumedUsd: Double,
    val windowMs: Long
) {
    /** Net liquidity change: positive when bids are being built and offers pulled. */
    val netLiquidityBias: Double get() {
        val bid = bidAddedUsd - bidCancelledUsd
        val ask = askAddedUsd - askCancelledUsd
        val scale = bidAddedUsd + bidCancelledUsd + askAddedUsd + askCancelledUsd
        return if (scale > 0.0) ((bid - ask) / scale).coerceIn(-1.0, 1.0) else 0.0
    }

    /** +1 / -1 when OFI and liquidity changes agree on a side, else 0. */
    val direction: Int get() = when {
        ofiNormalized >= OFI_PRESSURE && netLiquidityBias > -0.1 -> 1
        ofiNormalized <= -OFI_PRESSURE && netLiquidityBias < 0.1 -> -1
        else -> 0
    }

    companion object {
        const val OFI_PRESSURE = 0.3
    }
}

/**
 * Tracks successive book snapshots. For each update it computes the OFI contribution at the touch and, per visible level,
 * how much liquidity was added or removed. Removed size is split into "consumed" (traded through prints at that price since
 * the previous snapshot) and "cancelled" (the rest).
 */
class DepthFlowTracker(private val shortMs: Long = 10_000L, private val longMs: Long = 60_000L, private val levels: Int = 15) {
    private class Event(
        val atMs: Long, val ofi: Double, val touchSize: Double,
        val bidAdd: Double, val bidCancel: Double, val askAdd: Double, val askCancel: Double,
        val bidConsumed: Double, val askConsumed: Double
    )

    private var prevBids: Map<Long, Double> = emptyMap()
    private var prevAsks: Map<Long, Double> = emptyMap()
    private var prevBestBid = Double.NaN
    private var prevBestAsk = Double.NaN
    private var prevBidSize = 0.0
    private var prevAskSize = 0.0
    private val tradedAt = HashMap<Long, Double>() // size traded per price since the last snapshot
    private val events = ArrayDeque<Event>()
    var bestBid: Double = Double.NaN
        private set
    var bestAsk: Double = Double.NaN
        private set

    private fun key(p: Double) = Math.round(p * 1e8)

    /** Records a print so that size removed from the book at that price is attributed to trading, not cancellation. */
    fun onTrade(price: Double, size: Double) {
        if (price > 0.0 && size > 0.0) tradedAt.merge(key(price), size, Double::plus)
    }

    fun onBook(book: OrderBook, nowMs: Long) {
        val bids = book.bids.filter { it.price > 0.0 && it.qty > 0.0 && it.price.isFinite() && it.qty.isFinite() }
            .sortedByDescending { it.price }.take(levels)
        val asks = book.asks.filter { it.price > 0.0 && it.qty > 0.0 && it.price.isFinite() && it.qty.isFinite() }
            .sortedBy { it.price }.take(levels)
        if (bids.isEmpty() || asks.isEmpty() || asks.first().price <= bids.first().price) return
        val bb = bids.first().price; val bs = bids.first().qty
        val ba = asks.first().price; val asz = asks.first().qty
        val nowBids = bids.associate { key(it.price) to it.qty }
        val nowAsks = asks.associate { key(it.price) to it.qty }
        if (!prevBestBid.isNaN()) {
            // Cont-Kukanov-Stoikov order-flow imbalance at the touch.
            var e = 0.0
            if (bb >= prevBestBid) e += bs
            if (bb <= prevBestBid) e -= prevBidSize
            if (ba <= prevBestAsk) e -= asz
            if (ba >= prevBestAsk) e += prevAskSize
            var bidAdd = 0.0; var bidCancel = 0.0; var bidConsumed = 0.0
            var askAdd = 0.0; var askCancel = 0.0; var askConsumed = 0.0
            // Only compare price levels inside the range both snapshots can see, so levels scrolling in or out of the
            // visible window are not mistaken for orders added or pulled.
            val bidFloor = max(bids.last().price, prevBids.keys.minOrNull()?.let { it / 1e8 } ?: bids.last().price)
            val askCap = min(asks.last().price, prevAsks.keys.maxOrNull()?.let { it / 1e8 } ?: asks.last().price)
            for (k in nowBids.keys + prevBids.keys) {
                val price = k / 1e8
                if (price < bidFloor) continue
                val change = (nowBids[k] ?: 0.0) - (prevBids[k] ?: 0.0)
                if (change > 0.0) bidAdd += change * price
                else if (change < 0.0) {
                    val traded = min(-change, tradedAt[k] ?: 0.0)
                    bidConsumed += traded * price
                    bidCancel += (-change - traded) * price
                }
            }
            for (k in nowAsks.keys + prevAsks.keys) {
                val price = k / 1e8
                if (price > askCap) continue
                val change = (nowAsks[k] ?: 0.0) - (prevAsks[k] ?: 0.0)
                if (change > 0.0) askAdd += change * price
                else if (change < 0.0) {
                    val traded = min(-change, tradedAt[k] ?: 0.0)
                    askConsumed += traded * price
                    askCancel += (-change - traded) * price
                }
            }
            events.addLast(Event(nowMs, e, (bs + asz) / 2.0, bidAdd, bidCancel, askAdd, askCancel, bidConsumed, askConsumed))
        }
        tradedAt.clear()
        prevBids = nowBids; prevAsks = nowAsks
        prevBestBid = bb; prevBestAsk = ba; prevBidSize = bs; prevAskSize = asz
        bestBid = bb; bestAsk = ba
        while (events.isNotEmpty() && nowMs - events.first().atMs > longMs) events.removeFirst()
    }

    /** Null until at least [minUpdates] book updates fall inside the long window. */
    fun reading(nowMs: Long, minUpdates: Int = 10): DepthFlowReading? {
        val recent = events.filter { nowMs - it.atMs <= longMs }
        if (recent.size < minUpdates) return null
        val short = recent.filter { nowMs - it.atMs <= shortMs }
        val ofiLong = recent.sumOf { it.ofi }
        val gross = recent.sumOf { abs(it.ofi) }
        return DepthFlowReading(
            recent.size, short.sumOf { it.ofi }, ofiLong, if (gross > 0.0) ofiLong / gross else 0.0,
            recent.sumOf { it.bidAdd }, recent.sumOf { it.bidCancel }, recent.sumOf { it.askAdd }, recent.sumOf { it.askCancel },
            recent.sumOf { it.bidConsumed }, recent.sumOf { it.askConsumed }, longMs
        )
    }
}

/** A measured absorption event at one resting price level. */
data class AbsorptionEvent(
    /** +1: bids absorbed aggressive sellers (bullish); -1: offers absorbed aggressive buyers (bearish). */
    val side: Int,
    val price: Double,
    val aggressiveVolume: Double,
    val avgDisplayed: Double,
    /** aggressiveVolume / avgDisplayed: above 1 means the level was refilled while it was being hit. */
    val refillRatio: Double,
    /** Share of all same-side aggressive volume in the window that hit this level. */
    val shareOfAggression: Double,
    val firstHitMs: Long,
    val lastHitMs: Long,
    /** Worst move through the level while it was being hit, in basis points (0 = never traded through). */
    val penetrationBps: Double,
    val score: Double
)

/**
 * Measures absorption from prints and the book: aggressive sellers hitting the best bid (or buyers lifting the best ask) at
 * one price level, with more volume executed there than was ever displayed (the level kept refilling), while price did not
 * trade through it. Thresholds are deliberately strict; the result is evidence of passive size, not a guarantee.
 */
class AbsorptionMeter(
    private val windowMs: Long = 30_000L,
    private val minRefill: Double = 1.5,
    private val minShare: Double = 0.25,
    private val maxPenetrationBps: Double = 1.0,
    private val minPrints: Int = 5
) {
    private class Level(val side: Int, val price: Double) {
        var volume = 0.0
        var prints = 0
        var firstMs = Long.MAX_VALUE
        var lastMs = 0L
        var displayedSum = 0.0
        var displayedCount = 0
        var worstThroughBps = 0.0
    }

    private class Hit(val atMs: Long, val side: Int, val key: Long, val size: Double)

    private val levels = HashMap<Long, Level>()
    private val hits = ArrayDeque<Hit>()

    private fun key(side: Int, p: Double) = Math.round(p * 1e8) * 2 + (if (side > 0) 1 else 0)

    /**
     * An aggressive print: [side] is the AGGRESSOR (-1 seller hitting bids, +1 buyer lifting offers). Only prints at the
     * touch (at or through the best bid / ask) are attributed to a resting level.
     */
    fun onTrade(atMs: Long, price: Double, size: Double, side: Int, bestBid: Double, bestAsk: Double) {
        if (side == 0 || !(size > 0.0) || bestBid.isNaN() || bestAsk.isNaN()) return
        val passiveSide = -side // the side that absorbs
        val touch = if (passiveSide > 0) bestBid else bestAsk
        val atTouch = if (passiveSide > 0) price <= touch else price >= touch
        if (!atTouch) return
        // Attribute to the touch level; a print beyond it is a trade-through of that level.
        val k = key(passiveSide, touch)
        val lv = levels.getOrPut(k) { Level(passiveSide, touch) }
        lv.volume += size; lv.prints++
        lv.firstMs = min(lv.firstMs, atMs); lv.lastMs = max(lv.lastMs, atMs)
        val through = if (passiveSide > 0) (touch - price) / touch * 10_000.0 else (price - touch) / touch * 10_000.0
        lv.worstThroughBps = max(lv.worstThroughBps, through)
        hits.addLast(Hit(atMs, passiveSide, k, size))
        prune(atMs)
    }

    /** Samples displayed size at every tracked level, and marks levels as broken when the touch moves through them. */
    fun onBook(book: OrderBook, nowMs: Long) {
        if (book.bids.isEmpty() || book.asks.isEmpty()) return
        val bestBid = book.bids.maxOf { it.price }
        val bestAsk = book.asks.minOf { it.price }
        val bidSize = book.bids.associate { Math.round(it.price * 1e8) to it.qty }
        val askSize = book.asks.associate { Math.round(it.price * 1e8) to it.qty }
        for (lv in levels.values) {
            val pk = Math.round(lv.price * 1e8)
            val shown = if (lv.side > 0) bidSize[pk] else askSize[pk]
            if (shown != null) { lv.displayedSum += shown; lv.displayedCount++ }
            val through = if (lv.side > 0) (lv.price - bestAsk) / lv.price * 10_000.0 else (bestBid - lv.price) / lv.price * 10_000.0
            // The opposite touch crossing the level means it gave way.
            if (through > 0.0) lv.worstThroughBps = max(lv.worstThroughBps, through + maxPenetrationBps + 1.0)
        }
        prune(nowMs)
    }

    private fun prune(nowMs: Long) {
        while (hits.isNotEmpty() && nowMs - hits.first().atMs > windowMs) {
            val h = hits.removeFirst()
            val lv = levels[h.key] ?: continue
            lv.volume -= h.size; lv.prints--
            if (lv.prints <= 0) levels.remove(h.key)
        }
    }

    /** The strongest absorption currently measured, or null. */
    fun reading(nowMs: Long): AbsorptionEvent? {
        prune(nowMs)
        val totals = doubleArrayOf(0.0, 0.0) // [bid-absorbing, ask-absorbing]
        for (lv in levels.values) totals[if (lv.side > 0) 0 else 1] += lv.volume
        var best: AbsorptionEvent? = null
        for (lv in levels.values) {
            if (lv.prints < minPrints || lv.displayedCount == 0 || lv.volume <= 0.0) continue
            if (lv.worstThroughBps > maxPenetrationBps) continue
            val avgShown = lv.displayedSum / lv.displayedCount
            if (avgShown <= 0.0) continue
            val refill = lv.volume / avgShown
            val total = totals[if (lv.side > 0) 0 else 1]
            val share = if (total > 0.0) lv.volume / total else 0.0
            if (refill < minRefill || share < minShare) continue
            val score = refill * share * (1.0 - lv.worstThroughBps / (maxPenetrationBps + 1e-9) * 0.5)
            if (best == null || score > best.score) {
                best = AbsorptionEvent(lv.side, lv.price, lv.volume, avgShown, refill, share, lv.firstMs, lv.lastMs, lv.worstThroughBps, score)
            }
        }
        return best
    }
}
