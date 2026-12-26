package com.scalper.bot.trading

/**
 * One public trade print. [buy] is true when the aggressor lifted the ask. [source] says how the aggressor was decided:
 * the exchange's taker side, or the quote / tick rule when the exchange did not report one ([AggressorClassifier]).
 * A print parsed without a side carries [AggressorSource.UNKNOWN] until it is classified.
 */
data class TapePrint(
    val id: String,
    val atMs: Long,
    val price: Double,
    val size: Double,
    val buy: Boolean,
    val source: AggressorSource = AggressorSource.EXCHANGE
) {
    /** +1 buyer aggressor, -1 seller aggressor, 0 not yet classified. */
    val aggressor: Int get() = if (source == AggressorSource.UNKNOWN) 0 else if (buy) 1 else -1
}

/**
 * Aggression over the recent window: [buyShare] is aggressive buy volume / total over the last minute; [delta] is that
 * minute's buy minus sell volume; [cvd] is cumulative delta over the last 5 minutes (rolling); [cvdSlope] = delta / volume.
 */
data class TapeReading(
    val prints: Int, val buyShare: Double, val delta: Double, val cvd: Double, val cvdSlope: Double,
    /** Price change across the window, in percent. Aggression without progress means it is being absorbed. */
    val priceChangePct: Double = 0.0,
    /** Rolling CVD (buy minus sell aggressor volume) over the last 1, 5 and 15 minutes. */
    val cvd1m: Double = delta,
    val cvd5m: Double = cvd,
    val cvd15m: Double = cvd,
    /** cvd5m / volume over 5 minutes, in [-1, 1]. */
    val cvdSlope5m: Double = cvdSlope,
    /** True when the feed was unbroken across the whole last minute / five minutes: the figures are complete, not sampled. */
    val complete1m: Boolean = false,
    val complete5m: Boolean = false,
    /** Share of the last minute's volume whose aggressor the exchange reported (the rest was inferred). */
    val exchangeClassifiedShare: Double = 1.0,
    /** Signed volume of the largest-decile prints in the last minute (big aggressive orders). */
    val largePrintDelta: Double = 0.0
) {
    /**
     * Rolling CVD agrees with [dir]: the last minute's slope leans that way and, when five complete minutes exist, the
     * 5-minute CVD has the same sign. A sampled (incomplete) minute needs a stronger lean.
     */
    fun cvdConfirms(dir: Int): Boolean {
        if (dir == 0) return false
        val need = if (complete1m) 0.05 else 0.15
        if (cvdSlope * dir <= need) return false
        return !complete5m || cvd5m * dir > 0.0
    }

    /** Aggressor volume share agrees with [dir]; a sampled minute needs a larger majority. */
    fun aggressionConfirms(dir: Int): Boolean {
        val share = if (dir > 0) buyShare else if (dir < 0) 1.0 - buyShare else return false
        return share >= if (complete1m) 0.55 else 0.60
    }
}

/**
 * Rolling, de-duplicated tape for one symbol. It accepts pushed stream prints and polled REST batches, keeps one-second
 * buckets for 15 minutes (rolling CVD) and raw prints for the last minute (shares, large prints), and tracks whether the
 * feed covered each window in full.
 */
class TradeTape(private val keepMs: Long = 15 * 60_000L, private val windowMs: Long = 60_000L) {
    companion object {
        const val MIN_PRINTS = 20
        private const val SEEN_MS = 3 * 60_000L
    }

    private class Second(var buy: Double = 0.0, var sell: Double = 0.0)

    private val recent = LinkedHashMap<String, TapePrint>()
    private val seen = LinkedHashMap<String, Long>()
    private val seconds = java.util.TreeMap<Long, Second>()
    private val classifier = AggressorClassifier()
    private var lastPrice = Double.NaN
    val coverage = FeedCoverage(maxGapMs = 15_000L)

    /** A polled batch (REST). Coverage continues only if the batch overlaps prints already seen. */
    @Synchronized
    fun add(batch: List<TapePrint>, nowMs: Long, bestBid: Double? = null, bestAsk: Double? = null): List<TapePrint> {
        val valid = batch.filter { it.size.isFinite() && it.size > 0.0 && it.price.isFinite() && it.price > 0.0 }
        if (valid.isEmpty()) { prune(nowMs); return emptyList() }
        val overlapped = valid.any { seen.containsKey(it.id) }
        val fresh = ingest(valid, bestBid, bestAsk)
        coverage.polled(valid.minOf { it.atMs }, nowMs, overlapped)
        prune(nowMs)
        return fresh
    }

    /** Prints pushed by a live stream; [nowMs] also counts as a heartbeat of an unbroken feed. */
    @Synchronized
    fun push(batch: List<TapePrint>, nowMs: Long, bestBid: Double? = null, bestAsk: Double? = null): List<TapePrint> {
        val fresh = ingest(batch.filter { it.size.isFinite() && it.size > 0.0 && it.price.isFinite() && it.price > 0.0 }, bestBid, bestAsk)
        coverage.heard(nowMs)
        prune(nowMs)
        return fresh
    }

    /** The stream is alive (book or ticker message) even if no trade printed. */
    @Synchronized
    fun heartbeat(nowMs: Long) = coverage.heard(nowMs)

    /** Adds new prints (classifying any without a side) and returns them. */
    private fun ingest(batch: List<TapePrint>, bestBid: Double?, bestAsk: Double?): List<TapePrint> {
        val out = ArrayList<TapePrint>()
        for (raw in batch.sortedBy { it.atMs }) {
            if (seen.containsKey(raw.id)) continue
            val (side, source) = classifier.classify(raw.price, if (raw.source == AggressorSource.UNKNOWN) 0 else if (raw.buy) 1 else -1, bestBid, bestAsk)
            val p = if (raw.source == AggressorSource.UNKNOWN) raw.copy(buy = side > 0, source = if (side == 0) AggressorSource.UNKNOWN else source) else raw
            seen[p.id] = p.atMs
            recent[p.id] = p
            val sec = seconds.getOrPut(Math.floorDiv(p.atMs, 1000L)) { Second() }
            when (p.aggressor) {
                1 -> sec.buy += p.size
                -1 -> sec.sell += p.size
                else -> { sec.buy += p.size / 2.0; sec.sell += p.size / 2.0 }
            }
            lastPrice = p.price
            out += p
        }
        return out
    }

    private fun prune(nowMs: Long) {
        recent.values.removeAll { nowMs - it.atMs > windowMs }
        seen.values.removeAll { nowMs - it > SEEN_MS }
        val oldest = Math.floorDiv(nowMs - keepMs, 1000L)
        while (seconds.isNotEmpty() && seconds.firstKey() < oldest) seconds.pollFirstEntry()
    }

    private fun cvd(nowMs: Long, spanMs: Long): Pair<Double, Double> {
        var d = 0.0; var v = 0.0
        for (sec in seconds.tailMap(Math.floorDiv(nowMs - spanMs, 1000L) + 1, true).values) { d += sec.buy - sec.sell; v += sec.buy + sec.sell }
        return d to v
    }

    /** Null when there are too few recent prints to say anything. */
    @Synchronized
    fun reading(nowMs: Long): TapeReading? {
        prune(nowMs)
        val window = recent.values.filter { nowMs - it.atMs <= windowMs }
        if (window.size < MIN_PRINTS) return null
        val total = window.sumOf { it.size }
        if (total <= 0.0) return null
        val buy = window.sumOf { if (it.aggressor > 0) it.size else if (it.aggressor == 0) it.size / 2.0 else 0.0 }
        val delta = buy - (total - buy)
        val ordered = window.sortedBy { it.atMs }
        val change = (ordered.last().price / ordered.first().price - 1.0) * 100.0
        val (c5, v5) = cvd(nowMs, 5 * 60_000L)
        val (c15, _) = cvd(nowMs, 15 * 60_000L)
        val exch = window.filter { it.source == AggressorSource.EXCHANGE }.sumOf { it.size } / total
        val sizes = window.map { it.size }.sorted()
        val cut = sizes[(sizes.size * 9) / 10]
        val large = window.filter { it.size >= cut }.sumOf { it.size * it.aggressor }
        return TapeReading(
            window.size, buy / total, delta, c5, delta / total, change,
            cvd1m = delta, cvd5m = c5, cvd15m = c15, cvdSlope5m = if (v5 > 0.0) c5 / v5 else 0.0,
            complete1m = coverage.coversUntil(nowMs - windowMs, nowMs),
            complete5m = coverage.coversUntil(nowMs - 5 * 60_000L, nowMs),
            exchangeClassifiedShare = exch, largePrintDelta = large
        )
    }
}
