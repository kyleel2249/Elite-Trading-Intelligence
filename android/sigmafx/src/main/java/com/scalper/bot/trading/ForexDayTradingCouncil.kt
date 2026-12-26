package com.scalper.bot.trading

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import kotlin.math.max

/** Five independent Forex Day bot assessments over H4/H1/M5 closed candles. */
object ForexDayTradingCouncil {
    private const val H4_MS = 4L * 60L * 60L * 1000L
    private fun h4From(h1: Series): Series {
        val groups = h1.t.indices.groupBy { h1.t[it] / H4_MS }.toSortedMap().values.filter { it.size == 4 && h1.t[it.last()] - h1.t[it.first()] == 3L * 60L * 60L * 1000L }
        return Series(
            LongArray(groups.size) { h1.t[groups[it].first()] },
            DoubleArray(groups.size) { h1.o[groups[it].first()] },
            DoubleArray(groups.size) { g -> groups[g].maxOf { h1.h[it] } },
            DoubleArray(groups.size) { g -> groups[g].minOf { h1.l[it] } },
            DoubleArray(groups.size) { g -> h1.c[groups[g].last()] },
            DoubleArray(groups.size) { g -> groups[g].sumOf { h1.v[it] } }
        )
    }

    fun evaluate(symbol: String, h1: Series, m5: Series, paused: Set<String> = emptySet()): DeptDecision {
        val decision = ForexMultiTimeframeBreakRetest.evaluateFromH1(symbol, h1, m5, paused)
        val h4 = h4From(h1)
        val enough = h4.size >= ForexMultiTimeframeBreakRetest.MIN_H4_BARS &&
            h1.size >= ForexMultiTimeframeBreakRetest.MIN_H1_BARS &&
            m5.size >= ForexMultiTimeframeBreakRetest.MIN_M5_BARS
        val dir = if (h4.size >= 55) {
            val e20 = Indicators.ema(h4.c, 20); val e50 = Indicators.ema(h4.c, 50); val i = h4.size - 1
            when {
                !e20[i].isNaN() && !e50[i].isNaN() && e20[i] > e50[i] && h4.c[i] > e50[i] -> 1
                !e20[i].isNaN() && !e50[i].isNaN() && e20[i] < e50[i] && h4.c[i] < e50[i] -> -1
                else -> 0
            }
        } else 0
        val lastH4 = h4.size - 1
        val zone = if (dir != 0 && lastH4 >= 20) {
            if (dir > 0) (lastH4 - 20 until lastH4).maxOf { h4.h[it] }
            else (lastH4 - 20 until lastH4).minOf { h4.l[it] }
        } else Double.NaN
        val h1Last = h1.size - 1
        val breakoutFrom = max(0, h1Last - 7)
        val breakoutIndex = if (dir != 0 && h1Last >= 0) (breakoutFrom..h1Last).lastOrNull { i ->
            if (dir > 0) h1.c[i] > zone && h1.c[i] > h1.o[i] else h1.c[i] < zone && h1.c[i] < h1.o[i]
        } else null
        val breakout = breakoutIndex != null && (h1.c[h1Last] - zone) * dir > 0.0
        val m5Last = m5.size - 1
        val m5Atr = if (m5Last >= 14) Indicators.atr(m5.h, m5.l, m5.c, 14)[m5Last] else Double.NaN
        val retestTolerance = if (m5Atr.isFinite() && m5Atr > 0.0) m5Atr * 0.35 else 0.0
        val breakoutClosedAt = breakoutIndex?.let { h1.t[it] + 60L * 60L * 1000L } ?: Long.MAX_VALUE
        // Same retest window as the evaluator, so the Retest Agent and the Vector signal never disagree about a touch.
        val retestTouched = dir != 0 && m5Last >= 0 && zone.isFinite() && retestTolerance > 0.0 &&
            (max(0, m5Last - ForexMultiTimeframeBreakRetest.RETEST_LOOKBACK + 1)..m5Last).any { i ->
                m5.t[i] >= breakoutClosedAt && (if (dir > 0) m5.l[i] <= zone + retestTolerance else m5.h[i] >= zone - retestTolerance)
            }
        val h1Atr = if (h1.size >= 15) Indicators.atr(h1.h, h1.l, h1.c, 14)[h1.size - 1] else Double.NaN
        val volatilityPct = if (h1.size > 0 && h1.c.last() > 0.0 && h1Atr.isFinite()) h1Atr / h1.c.last() * 100.0 else Double.NaN
        val regimeAcceptable = enough && volatilityPct.isFinite() && volatilityPct in 0.005..1.5
        val signal = decision.signal
        val candidateDirection = signal?.direction ?: dir
        val candidate = if (candidateDirection > 0) "LONG" else if (candidateDirection < 0) "SHORT" else "NONE"
        fun assessment(id: String, name: String, role: String, qualifies: Boolean, evidence: List<String>, waiting: String) =
            DayBotAssessment(id, name, if (!enough || !qualifies) "WAITING" else "QUALIFIED",
                if (!enough) "$role: insufficient closed H4/H1/M5 history" else if (qualifies) "$role: independent assessment supports $candidate" else "$role: $waiting",
                if (qualifies) candidateDirection else 0, if (qualifies) 80 else 0, 0.2, evidence,
                if (qualifies) emptyList() else listOf(waiting))

        val assessments = listOf(
            assessment("day_atlas", "Atlas", "H4 Trend Agent", dir != 0,
                listOf("H4 EMA20/EMA50 trend " + (if (dir > 0) "bullish" else if (dir < 0) "bearish" else "neutral")),
                "H4 directional bias is not established"),
            assessment("day_vega", "Vega", "H4 Zone Agent", zone.isFinite(),
                listOf("H4 structural " + (if (dir > 0) "resistance" else "support") + " zone " + zone),
                "H4 structural zone is unavailable"),
            assessment("day_vector", "Vector", "H1 Structure and M5 Confirmation Agent", signal != null,
                signal?.reasons ?: listOf(decision.note), decision.note),
            assessment("day_lyra", "Lyra", "Retest Agent", breakout && retestTouched,
                listOf("H1 breakout fresh=$breakout", "M5 retest touched=$retestTouched"),
                "confirmed H1 breakout and fresh M5 retest are both required"),
            assessment("day_sage", "Sage", "Independent Volatility and Regime Agent", regimeAcceptable && dir != 0,
                listOf("H1 ATR/price volatility " + volatilityPct + "%", "Volatility regime within configured 0.005%-1.5% band"),
                "volatility regime is unavailable or outside the configured band")
        )
        val approved = signal != null && (assessments.all { it.status == "QUALIFIED" } || EntryPolicy.bypass("Forex council unanimity"))
        return DeptDecision(
            if (approved) signal else null,
            if (approved) "Forex council approved " + signal!!.side + ": " + assessments.count { it.status == "QUALIFIED" } + "/5 independent assessments passed"
            else "Forex council waiting: " + assessments.filter { it.status != "QUALIFIED" }.joinToString { it.displayName + "=" + it.status } + "; " + decision.note,
            botAssessments = assessments,
            setup = decision.setup
        )
    }
}
