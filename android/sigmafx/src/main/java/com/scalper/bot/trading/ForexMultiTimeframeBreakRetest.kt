package com.scalper.bot.trading
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import kotlin.math.max
import kotlin.math.min

/** Closed-candle-only Forex H4/H1/M5 breakout-retest evaluator. */
object ForexMultiTimeframeBreakRetest {
    const val TAG = "forex_mtf_break_retest"
    const val STRATEGY_ID = "FOREX:MTF_BREAK_RETEST"
    val SUPPORTED_PAIRS = setOf("GBPUSDUSDT")
    const val MIN_H4_BARS = 55
    const val MIN_H1_BARS = 25
    const val MIN_M5_BARS = 60
    /** M5 bars (one hour) searched for a touch of the broken zone. The Forex council's Retest Agent reads the same value. */
    const val RETEST_LOOKBACK = 12
    /** The rejection close may be the latest closed M5 candle or one of the previous [CONFIRM_GRACE_BARS] - 1, so a late scan does not lose the setup. */
    private const val CONFIRM_GRACE_BARS = 3
    private const val ZONE_BARS = 20
    private const val BREAK_LOOKBACK = 8
    private const val ATR_PERIOD = 14
    private const val RETEST_TOL_ATR = 0.35
    private const val MIN_WICK_SHARE = 0.30
    private const val MIN_CLOSE_LOCATION = 0.65
    private const val RR = 2.0

    fun evaluate(symbol: String, h4: Series, h1: Series, m5: Series, paused: Set<String> = emptySet()): DeptDecision {
        val pair = symbol.trim().uppercase()
        fun idle(stage: MtfStage, note: String) = DeptDecision(null, note, setup = MtfEvidence(stage, note))
        if (pair != "GBPUSDUSDT") return idle(MtfStage.DATA_UNAVAILABLE, "GBPUSD Multi-Timeframe Strategy trades only the GBPUSDUSDT perpetual; $pair is disabled")
        if (TAG in paused) return idle(MtfStage.DATA_UNAVAILABLE, "Forex MTF breakout/retest is paused")
        if (h4.size < MIN_H4_BARS || h1.size < MIN_H1_BARS || m5.size < MIN_M5_BARS)
            return idle(MtfStage.DATA_UNAVAILABLE, "insufficient closed candles: H4 ${h4.size}/$MIN_H4_BARS, H1 ${h1.size}/$MIN_H1_BARS, M5 ${m5.size}/$MIN_M5_BARS")
        val e20 = Indicators.ema(h4.c, 20)
        val e50 = Indicators.ema(h4.c, 50)
        val hi = h4.size - 1
        val dir = when {
            !e20[hi].isNaN() && !e50[hi].isNaN() && e20[hi] > e50[hi] && h4.c[hi] > e50[hi] -> 1
            !e20[hi].isNaN() && !e50[hi].isNaN() && e20[hi] < e50[hi] && h4.c[hi] < e50[hi] -> -1
            else -> 0
        }
        val zoneStart = hi - ZONE_BARS
        val resistance = (zoneStart until hi).maxOf { h4.h[it] }
        val support = (zoneStart until hi).minOf { h4.l[it] }
        val h1Last = h1.size - 1
        /** Evidence only: it reports what each rule saw and takes no part in any rule. */
        var seen = MtfEvidence(
            MtfStage.WAITING_BREAKOUT, "", dir, resistance, support, h1.t[h1Last], h1.c[h1Last],
            Indicators.atr(h1.h, h1.l, h1.c, ATR_PERIOD)[h1Last].takeIf { !it.isNaN() }, m5OpenMs = m5.t[m5.size - 1]
        )
        fun no(stage: MtfStage, note: String, why: String = note) =
            DeptDecision(null, note, setup = seen.copy(stage = stage, reason = why))
        if (dir == 0) return no(MtfStage.H4_NEUTRAL, "H4 trend is neutral or unavailable")
        val zone = if (dir > 0) resistance else support
        val fromBreak = max(0, h1Last - BREAK_LOOKBACK + 1)
        val breakout = (fromBreak..h1Last).lastOrNull { i ->
            if (dir > 0) h1.c[i] > zone && h1.c[i] > h1.o[i] else h1.c[i] < zone && h1.c[i] < h1.o[i]
        }
        if (breakout == null) {
            seen = seen.copy(wickOnly = (h1.c[h1Last] - zone) * dir <= 0.0 && ((if (dir > 0) h1.h[h1Last] else h1.l[h1Last]) - zone) * dir > 0.0)
            return no(MtfStage.WAITING_BREAKOUT, "waiting for H1 candle close beyond the H4 structural zone")
        }
        seen = seen.copy(breakoutOpenMs = h1.t[breakout], breakoutClose = h1.c[breakout])
        if ((h1.c[h1Last] - zone) * dir <= 0.0) return no(MtfStage.FAILED, "H1 breakout no longer holds beyond the structural zone")
        val breakoutClosedAt = h1.t[breakout] + 60L * 60L * 1000L
        val h1Atr = Indicators.atr(h1.h, h1.l, h1.c, ATR_PERIOD)[breakout]
        if (h1Atr.isNaN() || h1Atr <= 0.0 || (h1.c[breakout] - zone) * dir < 0.05 * h1Atr)
            return no(MtfStage.WAITING_BREAKOUT, "H1 close did not decisively clear the H4 zone")
        val m5Atr = Indicators.atr(m5.h, m5.l, m5.c, ATR_PERIOD)
        val last = m5.size - 1
        val from = max(0, last - RETEST_LOOKBACK + 1)
        if (m5Atr[last].isNaN() || m5Atr[last] <= 0.0) return no(MtfStage.DATA_UNAVAILABLE, "M5 ATR unavailable")
        val tolerance = RETEST_TOL_ATR * m5Atr[last]
        fun touchedAt(i: Int): Boolean =
            m5.t[i] >= breakoutClosedAt && (if (dir > 0) m5.l[i] <= zone + tolerance else m5.h[i] >= zone - tolerance)
        val touch = (from..last).firstOrNull { touchedAt(it) }
        if (touch == null) {
            val failed = ForexEntryFilters.failedBreak(h1, breakout, zone, dir, h1Atr)
            return no(if (failed) MtfStage.FAILED else MtfStage.BREAKOUT_CONFIRMED, "waiting for M5 retest of the broken H4 zone",
                if (failed) "the H1 breakout failed: a later H1 candle closed back inside the zone" else "waiting for M5 retest of the broken H4 zone")
        }
        seen = seen.copy(retestOpenMs = m5.t[touch])
        ForexEntryFilters.structureRefusal(h1, breakout, zone, dir, h1Atr, m5.c[last], m5.t[last])?.let {
            val failed = ForexEntryFilters.failedBreak(h1, breakout, zone, dir, h1Atr)
            return no(if (failed) MtfStage.FAILED else MtfStage.CONFIRMATION_PENDING, it)
        }
        /** A directional close at [k]: body with the trend, close beyond the zone and, unless [relaxShape], a real rejection wick and close location. */
        fun rejectsAt(k: Int, relaxShape: Boolean): Boolean {
            val candleRange = m5.h[k] - m5.l[k]
            if (candleRange <= 0.0) return false
            if ((m5.c[k] - m5.o[k]) * dir <= 0.0 || (m5.c[k] - zone) * dir <= 0.0) return false
            if (relaxShape) return true
            val wick = if (dir > 0) min(m5.o[k], m5.c[k]) - m5.l[k] else m5.h[k] - max(m5.o[k], m5.c[k])
            val closeLocation = if (dir > 0) (m5.c[k] - m5.l[k]) / candleRange else (m5.h[k] - m5.c[k]) / candleRange
            return wick / candleRange >= MIN_WICK_SHARE && closeLocation >= MIN_CLOSE_LOCATION
        }
        // Newest first. The zone must have been touched at or before the confirming candle, and the structure checks above
        // already ran on the current price, so a stale or run-away setup is refused.
        val earliest = max(from, last - CONFIRM_GRACE_BARS + 1)
        var confirm: Int? = (last downTo earliest).firstOrNull { k -> rejectsAt(k, false) && (from..k).any { touchedAt(it) } }
        if (confirm == null) {
            return no(MtfStage.CONFIRMATION_PENDING, if (m5.h[last] - m5.l[last] <= 0.0) "M5 confirmation candle is invalid" else "M5 retest has not produced a directional rejection close")
        }
        val barsAgo = last - confirm
        val price = m5.c[last]
        var extreme = if (dir > 0) m5.l[last] else m5.h[last]
        for (i in from..last) extreme = if (dir > 0) min(extreme, m5.l[i]) else max(extreme, m5.h[i])
        val structuralStop = (price - (extreme - dir * 0.25 * m5Atr[last])) * dir / price * 100.0
        if (!structuralStop.isFinite() || structuralStop <= 0.0 || structuralStop > 2.0)
            return no(MtfStage.CONFIRMATION_PENDING, "M5 structural invalidation distance is not acceptable")
        val tags = listOf(TAG, "h4_trend", "h4_zone", "h1_close_breakout", "m5_retest", "m5_rejection")
        val reasons = listOf(
            "H4 " + (if (dir > 0) "bullish" else "bearish") + " EMA20/EMA50 trend establishes bias",
            "H4 " + (if (dir > 0) "resistance" else "support") + " zone: $zone",
            "H1 candle closed beyond the H4 zone; wick-only breaks are ignored",
            "M5 returned to the broken zone and printed a directional rejection candle",
            "Target is 2R from structural invalidation"
        ) + (if (barsAgo > 0) listOf("Rejection closed $barsAgo M5 candle(s) ago; price still holds beyond the zone and is not extended") else emptyList())
        // Keyed to the confirming candle, so the same rejection cannot be signalled again on the next scan.
        return DeptDecision(DeptSignal(TradingDept.DAY, dir, 80, structuralStop * RR, structuralStop, m5.t[confirm], tags, reasons,
            botId = "day_vector", botName = "Vector"), "forex MTF breakout/retest qualified",
            setup = seen.copy(stage = MtfStage.ENTRY_READY, reason = "forex MTF breakout/retest qualified"))
    }
    /** Build complete UTC H4 candles from closed H1 bars, then evaluate with the supplied closed M5 series. */
    fun evaluateFromH1(symbol: String, h1: Series, m5: Series, paused: Set<String> = emptySet()): DeptDecision {
        val fourHours = 4L * 60L * 60L * 1000L
        val groups = h1.t.indices.groupBy { h1.t[it] / fourHours }
            .toSortedMap()
            .values
            .filter { it.size == 4 && h1.t[it.last()] - h1.t[it.first()] == 3L * 60L * 60L * 1000L }
        val h4 = Series(
            LongArray(groups.size) { g -> h1.t[groups[g].first()] },
            DoubleArray(groups.size) { g -> h1.o[groups[g].first()] },
            DoubleArray(groups.size) { g -> groups[g].maxOf { h1.h[it] } },
            DoubleArray(groups.size) { g -> groups[g].minOf { h1.l[it] } },
            DoubleArray(groups.size) { g -> h1.c[groups[g].last()] },
            DoubleArray(groups.size) { g -> groups[g].sumOf { h1.v[it] } }
        )
        return evaluate(symbol, h4, h1, m5, paused)
    }

}
