package com.scalper.bot.trading

import com.scalper.bot.data.OrderBook
import com.scalper.bot.desk.intel.BarFlow

/** Everything measured from real prints and the book for one symbol at one moment. */
data class OrderFlowSnapshot(
    val tape: TapeReading?,
    val depth: DepthFlowReading?,
    val absorption: AbsorptionEvent?,
    /** True while the live stream (not REST polling) is feeding this symbol without gaps. */
    val streaming: Boolean
) {
    /** Computed advisory intelligence; it is never consulted by the order submission path. */
    val institutionalFootprint: InstitutionalFootprintAssessment
        get() = InstitutionalFootprintEngine.evaluate(this)

    fun summary(): String = buildList {
        add(if (streaming) "live prints" else "polled prints")
        tape?.let {
            add("CVD 1m ${fmt(it.cvd1m)} / 5m ${fmt(it.cvd5m)}${if (it.complete5m) "" else " (sampled)"}")
            if (it.exchangeClassifiedShare < 0.999) add("${fmt((1 - it.exchangeClassifiedShare) * 100)}% aggressor inferred")
        }
        depth?.let { add("OFI ${fmt(it.ofiNormalized)}") }
        absorption?.let { add("absorption ${if (it.side > 0) "bid" else "ask"} @${it.price} x${fmt(it.refillRatio)}") }
        institutionalFootprint.takeIf { it.status == "available" }?.let { add(it.summary) }
    }.joinToString(", ")

    private fun fmt(v: Double) = String.format(java.util.Locale.US, "%.2f", v)
}

/**
 * Per-symbol real order flow. The live stream pushes every print and book update here as it arrives (so nothing is lost
 * between decisions); REST batches are accepted too and only count as complete when consecutive polls overlap.
 * Thread-safe; one instance for the app.
 */
object OrderFlowHub {
    private const val TRACK_TTL_MS = 10 * 60_000L

    private class SymbolFlow {
        val tape = TradeTape()
        val bars1m = FlowBarRecorder(60_000L, coverage = tape.coverage)
        val depth = DepthFlowTracker()
        val absorption = AbsorptionMeter()
        var lastStreamMs = 0L
        var lastAbsorptionMark = 0L
    }

    private val flows = HashMap<String, SymbolFlow>()
    private val tracked = HashMap<String, Long>()

    private fun flow(symbol: String) = synchronized(flows) { flows.getOrPut(symbol) { SymbolFlow() } }

    /** Asks for [symbol] to be streamed; the stream owner reads [tracked]. */
    fun track(symbol: String, nowMs: Long = System.currentTimeMillis()) = synchronized(tracked) { tracked[symbol] = nowMs }

    fun tracked(nowMs: Long = System.currentTimeMillis()): Set<String> = synchronized(tracked) {
        tracked.values.removeAll { nowMs - it > TRACK_TTL_MS }
        tracked.keys.toSet()
    }

    /** Stream prints, as they arrive. */
    fun onStreamTrades(symbol: String, prints: List<TapePrint>, nowMs: Long) {
        val f = flow(symbol)
        synchronized(f) {
            f.lastStreamMs = nowMs
            val fresh = f.tape.push(prints, nowMs, f.depth.bestBid.takeIf { !it.isNaN() }, f.depth.bestAsk.takeIf { !it.isNaN() })
            record(f, fresh)
            markAbsorption(f, nowMs)
        }
    }

    /** Stream book snapshots, as they arrive. A book message is also proof the feed is alive. */
    fun onStreamBook(symbol: String, book: OrderBook, nowMs: Long) {
        val f = flow(symbol)
        synchronized(f) {
            f.lastStreamMs = nowMs
            f.depth.onBook(book, nowMs)
            f.absorption.onBook(book, nowMs)
            f.tape.heartbeat(nowMs)
            markAbsorption(f, nowMs)
        }
    }

    /** A polled REST batch of recent trades (fallback when the stream is not running for this symbol). */
    fun onPolledTrades(symbol: String, prints: List<TapePrint>, nowMs: Long, book: OrderBook? = null) {
        val f = flow(symbol)
        synchronized(f) {
            // While the stream is live it already saw these prints; adding them again is harmless (de-duplicated by id).
            if (book != null && nowMs - f.lastStreamMs > 5_000L) f.depth.onBook(book, nowMs)
            val bid = f.depth.bestBid.takeIf { !it.isNaN() }
            val ask = f.depth.bestAsk.takeIf { !it.isNaN() }
            val streaming = nowMs - f.lastStreamMs <= 5_000L
            val fresh = if (streaming) f.tape.push(prints, nowMs, bid, ask) else f.tape.add(prints, nowMs, bid, ask)
            record(f, fresh)
        }
    }

    private fun record(f: SymbolFlow, prints: List<TapePrint>) {
        val bid = f.depth.bestBid
        val ask = f.depth.bestAsk
        for (p in prints) {
            f.bars1m.add(p.atMs, p.price, p.size, p.aggressor, p.source)
            f.depth.onTrade(p.price, p.size)
            f.absorption.onTrade(p.atMs, p.price, p.size, p.aggressor, bid, ask)
        }
    }

    private fun markAbsorption(f: SymbolFlow, nowMs: Long) {
        if (nowMs - f.lastAbsorptionMark < 1_000L) return
        f.lastAbsorptionMark = nowMs
        f.absorption.reading(nowMs)?.let { f.bars1m.markAbsorption(it.lastHitMs, it.side, it.score) }
    }

    fun snapshot(symbol: String, nowMs: Long = System.currentTimeMillis()): OrderFlowSnapshot {
        val f = flow(symbol)
        return synchronized(f) {
            OrderFlowSnapshot(f.tape.reading(nowMs), f.depth.reading(nowMs), f.absorption.reading(nowMs), nowMs - f.lastStreamMs <= 5_000L)
        }
    }

    fun tapeReading(symbol: String, nowMs: Long = System.currentTimeMillis()): TapeReading? {
        val f = flow(symbol)
        return synchronized(f) { f.tape.reading(nowMs) }
    }

    /** Real per-candle flow for a series of closed candles of [barMs] length (a multiple of one minute). */
    fun barFlow(symbol: String, t: LongArray, barMs: Long): BarFlow {
        val f = flow(symbol)
        return synchronized(f) { f.bars1m.barFlow(t, barMs) }
    }
}
