package com.scalper.bot.desk

import com.scalper.bot.desk.intel.Intel
import com.scalper.bot.desk.intel.IntelCache
import com.scalper.bot.desk.intel.VolState
import com.scalper.bot.strategy.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Signal builders for the institutional scalpers and day traders. Each reads the shared [Intel] (computed once per series,
 * causal) and returns +1 / -1 / 0 for bar i using only bars up to i. StyleParams are reused with agent-specific meanings,
 * stated per agent, so the lab can search them like any other style.
 */
internal object InstitutionalSignals {
    private const val MIN_BARS = 60

    fun build(style: AgentStyle, s: Series, p: StyleParams): (Int) -> Int {
        val x = IntelCache.of(s)
        return when (style) {
            AgentStyle.INST_SWEEP_SCALP -> sweepScalp(s, x, p)
            AgentStyle.INST_ABSORPTION_SCALP -> absorptionScalp(s, x, p)
            AgentStyle.INST_FVG_SCALP -> fvgScalp(s, x, p)
            AgentStyle.INST_DELTA_SCALP -> deltaScalp(s, x, p)
            AgentStyle.INST_AUCTION_SCALP -> auctionScalp(s, x, p)
            AgentStyle.INST_SESSION_LIQUIDITY -> sessionLiquidity(s, x, p)
            AgentStyle.INST_STRUCTURE_OB -> structureOb(s, x, p)
            AgentStyle.INST_VALUE_AREA -> valueArea(s, x, p)
            AgentStyle.INST_VWAP_TREND -> vwapTrend(s, x, p)
            AgentStyle.INST_REGIME_ADAPTIVE -> regimeAdaptive(s, x, p)
            else -> { _ -> 0 }
        }
    }

    private fun side(long: Boolean, short: Boolean) = if (long == short) 0 else if (long) 1 else -1

    private fun sweptRecently(x: Intel, i: Int, window: Int, dir: Int, minDepth: Double, dayOnly: Boolean): Boolean {
        for (j in max(0, i - window)..i) {
            if (x.liquidity.sweep[j] == dir && x.liquidity.sweepDepthAtr[j] >= minDepth && (!dayOnly || x.liquidity.sweepDay[j])) return true
        }
        return false
    }

    private fun near(x: Intel, i: Int, px: Double, levels: DoubleArray) =
        levels.any { !it.isNaN() && abs(it - px) <= 0.75 * x.atr[i] }

    /** Sweep scalper. fast: bars allowed between the sweep and the micro-structure shift. thr: minimum sweep depth in ATRs. */
    private fun sweepScalp(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS) 0 else {
            val flow = x.flow.aggression[i] + x.flow.aggression[i - 1] + x.flow.aggression[i - 2]
            val long = x.micro.event[i] > 0 && sweptRecently(x, i, p.fast, 1, p.thr, false) && flow > 0.0
            val short = x.micro.event[i] < 0 && sweptRecently(x, i, p.fast, -1, p.thr, false) && flow < 0.0
            side(long, short)
        }
    }

    /** Absorption scalper. fast: bars back to the absorption candle. thr: minimum absorption score. Needs a confirming close. */
    private fun absorptionScalp(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS) 0 else {
            var long = false
            var short = false
            for (j in max(0, i - p.fast) until i) {
                if (x.flow.absorption[j] == 1 && x.flow.absorptionScore[j] >= p.thr && s.c[i] > s.h[j] &&
                    near(x, i, s.l[j], doubleArrayOf(x.liquidity.sellPool[j], x.auction.localPoc[j], x.auction.vwap[j], x.auction.pdValueLow[j], x.auction.pdPoc[j]))) long = true
                if (x.flow.absorption[j] == -1 && x.flow.absorptionScore[j] >= p.thr && s.c[i] < s.l[j] &&
                    near(x, i, s.h[j], doubleArrayOf(x.liquidity.buyPool[j], x.auction.localPoc[j], x.auction.vwap[j], x.auction.pdValueHigh[j], x.auction.pdPoc[j]))) short = true
            }
            side(long, short)
        }
    }

    /** FVG scalper. fast: bars the micro trend must already hold. slow: oldest gap allowed. thr: minimum gap size in ATRs. */
    private fun fvgScalp(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        val dir = x.micro.fvgRetest[i]
        if (i < MIN_BARS || dir == 0) 0 else {
            val size = (x.micro.fvgHi[i] - x.micro.fvgLo[i]) / max(x.atr[i - 1], 1e-12)
            var held = true
            for (j in i - p.fast + 1..i) if (x.micro.trend[j] != dir) held = false
            val htfOk = x.h1.trend[i] != -dir
            val reaction = if (dir > 0) s.c[i] > s.o[i] else s.c[i] < s.o[i]
            if (held && htfOk && reaction && size >= p.thr && x.micro.fvgAge[i] <= p.slow) dir else 0
        }
    }

    /** Delta-divergence scalper. fast: bars back to the divergence. thr: stretch from VWAP in standard deviations. */
    private fun deltaScalp(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS) 0 else {
            var bull = false
            var bear = false
            for (j in max(0, i - p.fast)..i) {
                if (x.flow.divergence[j] == 1) bull = true
                if (x.flow.divergence[j] == -1) bear = true
            }
            val long = bull && s.c[i] > s.o[i] && s.c[i] > s.c[i - 1] && x.auction.vwapZ[i] <= -p.thr
            val short = bear && s.c[i] < s.o[i] && s.c[i] < s.c[i - 1] && x.auction.vwapZ[i] >= p.thr
            side(long, short)
        }
    }

    /** Local-POC scalper. fast: bars price must already have stayed on one side. thr: distance from the local POC in ATRs. */
    private fun auctionScalp(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        val poc = x.auction.localPoc[i]
        if (i < MIN_BARS || poc.isNaN()) 0 else {
            var below = true
            var above = true
            for (j in i - p.fast until i) {
                if (s.c[j] >= x.auction.localPoc[j] || x.auction.localPoc[j].isNaN()) below = false
                if (s.c[j] <= x.auction.localPoc[j] || x.auction.localPoc[j].isNaN()) above = false
            }
            val stretch = (poc - s.c[i]) / max(x.atr[i - 1], 1e-12)
            val long = below && stretch >= p.thr && s.c[i] > s.o[i] && x.flow.aggression[i] > 0.0
            val short = above && -stretch >= p.thr && s.c[i] < s.o[i] && x.flow.aggression[i] < 0.0
            side(long, short)
        }
    }

    /** Day-level liquidity trader. fast: bars after a prior-day/day-pool sweep. thr: minimum sweep depth in ATRs. */
    private fun sessionLiquidity(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS) 0 else {
            val shiftUp = x.micro.event[i] > 0 || x.major.event[i] > 0
            val shiftDown = x.micro.event[i] < 0 || x.major.event[i] < 0
            val long = shiftUp && sweptRecently(x, i, p.fast, 1, p.thr, true) && x.h1.trend[i] >= 0
            val short = shiftDown && sweptRecently(x, i, p.fast, -1, p.thr, true) && x.h1.trend[i] <= 0
            side(long, short)
        }
    }

    /** Order-block trader. fast..slow: age window of the block in bars. thr: widest block allowed in ATRs. */
    private fun structureOb(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        val dir = x.major.obRetest[i]
        if (i < MIN_BARS || dir == 0) 0 else {
            val height = (x.major.obHi[i] - x.major.obLo[i]) / max(x.atr[i - 1], 1e-12)
            val reaction = if (dir > 0) s.c[i] > s.o[i] else s.c[i] < s.o[i]
            val age = x.major.obAge[i]
            if (x.major.trend[i] == dir && x.h4.trend[i] != -dir && reaction && height <= p.thr && age >= p.fast && age <= p.slow) dir else 0
        }
    }

    /** Value-area trader. fast: bars into the day before trading. thr: migration (ATRs) the move must agree with. */
    private fun valueArea(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS || x.auction.dayBars[i] < p.fast) 0 else {
            val a = x.auction
            val long = (a.rejection[i] == 1 && a.migration[i] >= -p.thr) || (a.acceptStart[i] == 1 && a.migration[i] >= p.thr)
            val short = (a.rejection[i] == -1 && a.migration[i] <= p.thr) || (a.acceptStart[i] == -1 && a.migration[i] <= -p.thr)
            side(long, short)
        }
    }

    /** VWAP trend trader. fast: bars into the day. slow: persistence window. thr: how close to VWAP the pullback must reach, in ATRs. */
    private fun vwapTrend(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS || x.auction.dayBars[i] < p.fast) 0 else {
            var above = 0
            for (j in i - p.slow + 1..i) if (s.c[j] > x.auction.vwap[j]) above++
            val share = above.toDouble() / p.slow
            val vw = x.auction.vwap[i]
            val long = x.h1.trend[i] >= 1 && share >= 0.7 && s.l[i] <= vw + p.thr * x.atr[i - 1] && s.c[i] > vw && s.c[i] > s.o[i]
            val short = x.h1.trend[i] <= -1 && share <= 0.3 && s.h[i] >= vw - p.thr * x.atr[i - 1] && s.c[i] < vw && s.c[i] < s.o[i]
            side(long, short)
        }
    }

    /**
     * Regime-adaptive trader. Trend: continuation break of structure. Range: fade the developing value-area edge.
     * Volatile: expansion out of compression. fast: compression look-back. thr: minimum confirming body in ATRs.
     */
    private fun regimeAdaptive(s: Series, x: Intel, p: StyleParams): (Int) -> Int = { i ->
        if (i < MIN_BARS) 0 else {
            val strong = abs(s.c[i] - s.o[i]) >= p.thr * x.atr[i - 1]
            when (x.regime[i]) {
                MarketRegime.TRENDING -> if (strong && x.major.event[i] == 1 && x.major.trend[i] > 0) 1
                    else if (strong && x.major.event[i] == -1 && x.major.trend[i] < 0) -1 else 0
                MarketRegime.RANGING -> {
                    val lowEdge = x.auction.valueLow[i]
                    val highEdge = x.auction.valueHigh[i]
                    if (!lowEdge.isNaN() && strong && s.c[i] < lowEdge && s.c[i] > s.o[i]) 1
                    else if (!highEdge.isNaN() && strong && s.c[i] > highEdge && s.c[i] < s.o[i]) -1 else 0
                }
                MarketRegime.VOLATILE -> {
                    var compressed = false
                    for (j in max(0, i - p.fast) until i) if (x.volState[j] == VolState.COMPRESSION) compressed = true
                    if (compressed && x.volState[i] == VolState.EXPANSION && strong) x.micro.displacement[i] else 0
                }
                else -> 0
            }
        }
    }
}
