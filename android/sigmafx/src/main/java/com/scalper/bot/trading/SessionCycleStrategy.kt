package com.scalper.bot.trading

import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * "Daily bias from the session cycle" (Asia → London → New York) for the Day Trading squad, owned by Lyra.
 * [s] holds CLOSED 15m candles only, oldest first.
 *
 * Asia builds the range (accumulation). What London does with that range decides what New York is expected to do:
 *  A. London takes an Asia extreme and is still beyond it at the New York open (London expanded): New York is expected
 *     to distribute in the OPPOSITE direction of London's sweep.
 *  B. London does not take either Asia extreme: New York is expected to sweep one Asia extreme itself and then
 *     distribute in the opposite direction of that sweep.
 *  C. London takes an Asia extreme and has already turned back through it (London started the distribution): New York
 *     is expected to CONTINUE that distribution.
 * A and C both point away from the Asia extreme London took; B points away from the extreme New York takes.
 * London taking both Asia extremes is no clean signal and is skipped.
 *
 * Bias alone is never an entry. Inside the New York window (08:00–11:30 New York time) a 15m candle must confirm the
 * expected direction: a displacement candle (body ≥ half its range) closing beyond the extreme of the three previous
 * candles, back on the inside of the swept Asia level. Only the FIRST such candle of the day is a signal (one trade per
 * day). The stop goes beyond New York's own extreme so far (the manipulation high/low), the target is the opposite Asia
 * extreme, or the day's opposite extreme when that is not far enough. The entry stop is then managed as the trailing
 * profit stop-loss ([EntryStopPolicy]).
 *
 * Session windows use IANA time zones (daylight saving handled): Asia = Tokyo 09:00–15:00, London = London 08:00 until
 * the New York open, New York = New York 08:00–11:30, matching [SessionAmdIntelligence]. Pure Kotlin, no look-ahead.
 */
object SessionCycleStrategy {
    const val TAG = "session_cycle"
    const val MIN_BARS = 96
    const val ATR_PERIOD = 14
    const val MIN_SL = 0.35
    const val MAX_SL = 1.7
    const val MIN_RR = 1.8
    const val MAX_RR = 4.0
    const val SCORE_BASE = 68
    /** Share of the expected 15m candles that must be present for a session range to be trusted. */
    const val MIN_COVERAGE = 0.8
    const val BODY_SHARE = 0.5
    const val STRUCTURE_LOOKBACK = 3
    private const val BAR_MS = 900_000L

    private val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")
    private val LONDON: ZoneId = ZoneId.of("Europe/London")
    private val NEW_YORK: ZoneId = ZoneId.of("America/New_York")
    private val NY_OPEN: LocalTime = LocalTime.of(8, 0)
    private val NY_ENTRY_END: LocalTime = LocalTime.of(11, 30)

    enum class Scenario(val label: String) {
        LONDON_EXPANDED("A: London took the Asia %s and held beyond it; New York is expected to distribute the opposite way"),
        LONDON_INSIDE("B: London stayed inside the Asia range; New York swept the Asia %s, so it is expected to distribute the opposite way"),
        LONDON_DISTRIBUTING("C: London took the Asia %s and has already turned back; New York is expected to continue that distribution")
    }

    /** The day's session map, or null when a window is missing or incomplete. Times are bar open times (ms). */
    class Day(
        val asiaHigh: Double, val asiaLow: Double,
        val londonHigh: Double, val londonLow: Double, val londonClose: Double,
        val nyOpenMs: Long, val nyEndMs: Long
    ) {
        val londonTookHigh: Boolean get() = londonHigh > asiaHigh
        val londonTookLow: Boolean get() = londonLow < asiaLow
    }

    private fun at(date: LocalDate, time: LocalTime, zone: ZoneId): Long = ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()

    /** Builds the Asia and London ranges for the New York day of the last candle. */
    fun day(s: Series): Day? {
        if (s.size == 0) return null
        val last = s.size - 1
        val nyDate = Instant.ofEpochMilli(s.t[last]).atZone(NEW_YORK).toLocalDate()
        // Tokyo's calendar date for that morning is the New York date: Tokyo 09:00 is the previous New York evening.
        val asiaStart = at(nyDate, LocalTime.of(9, 0), TOKYO)
        val asiaEnd = at(nyDate, LocalTime.of(15, 0), TOKYO)
        val londonStart = at(nyDate, LocalTime.of(8, 0), LONDON)
        val nyOpen = at(nyDate, NY_OPEN, NEW_YORK)
        val nyEnd = at(nyDate, NY_ENTRY_END, NEW_YORK)
        if (!(asiaStart < asiaEnd && asiaEnd <= londonStart && londonStart < nyOpen)) return null
        var aH = Double.NEGATIVE_INFINITY; var aL = Double.POSITIVE_INFINITY; var aN = 0
        var lH = Double.NEGATIVE_INFINITY; var lL = Double.POSITIVE_INFINITY; var lN = 0; var lC = Double.NaN
        for (i in 0..last) {
            val t = s.t[i]
            if (t >= asiaStart && t < asiaEnd) { aH = max(aH, s.h[i]); aL = min(aL, s.l[i]); aN++ }
            else if (t >= londonStart && t < nyOpen) { lH = max(lH, s.h[i]); lL = min(lL, s.l[i]); lN++; lC = s.c[i] }
        }
        val needAsia = ((asiaEnd - asiaStart) / BAR_MS * MIN_COVERAGE).toInt()
        val needLondon = ((nyOpen - londonStart) / BAR_MS * MIN_COVERAGE).toInt()
        if (aN < needAsia || lN < needLondon || lC.isNaN() || aH <= aL) return null
        return Day(aH, aL, lH, lL, lC, nyOpen, nyEnd)
    }

    private fun f(v: Double) = String.format(Locale.US, "%.2f", v)

    /** The New York confirmation candle at [i] for direction [dir]: displacement beyond the last three candles' extreme. */
    private fun confirms(s: Series, i: Int, dir: Int, level: Double): Boolean {
        if (i < STRUCTURE_LOOKBACK) return false
        val range = s.h[i] - s.l[i]
        if (range <= 0.0) return false
        val body = (s.c[i] - s.o[i]) * dir
        if (body < BODY_SHARE * range) return false
        var extreme = if (dir > 0) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
        for (k in i - STRUCTURE_LOOKBACK until i) extreme = if (dir > 0) max(extreme, s.h[k]) else min(extreme, s.l[k])
        val broke = if (dir > 0) s.c[i] > extreme else s.c[i] < extreme
        // Back on the inside of the swept Asia level (short below the Asia high, long above the Asia low).
        val inside = if (dir > 0) s.c[i] > level else s.c[i] < level
        return broke && inside
    }

    /** Expected New York direction and scenario at candle [i] (bias uses only candles up to [i]). */
    private fun bias(s: Series, d: Day, nyFrom: Int, i: Int): Pair<Int, Scenario>? {
        if (d.londonTookHigh && d.londonTookLow) return null
        if (d.londonTookHigh) return -1 to (if (d.londonClose < d.asiaHigh) Scenario.LONDON_DISTRIBUTING else Scenario.LONDON_EXPANDED)
        if (d.londonTookLow) return 1 to (if (d.londonClose > d.asiaLow) Scenario.LONDON_DISTRIBUTING else Scenario.LONDON_EXPANDED)
        // B: London stayed inside; New York must take one Asia extreme first (and only one).
        var nyHigh = Double.NEGATIVE_INFINITY; var nyLow = Double.POSITIVE_INFINITY
        for (k in nyFrom..i) { nyHigh = max(nyHigh, s.h[k]); nyLow = min(nyLow, s.l[k]) }
        val tookHigh = nyHigh > d.asiaHigh
        val tookLow = nyLow < d.asiaLow
        return when {
            tookHigh && !tookLow -> -1 to Scenario.LONDON_INSIDE
            tookLow && !tookHigh -> 1 to Scenario.LONDON_INSIDE
            else -> null
        }
    }

    fun evaluate(s: Series, paused: Set<String> = emptySet()): DeptDecision {
        if (TAG in paused) return DeptDecision(null, "session cycle is paused")
        if (s.size < MIN_BARS) return DeptDecision(null, "needs $MIN_BARS closed 15m candles, have ${s.size}")
        val last = s.size - 1
        val spacing = s.t[last] - s.t[last - 1]
        if (spacing != BAR_MS) return DeptDecision(null, "session cycle needs 15m candles")
        val d = day(s) ?: return DeptDecision(null, "Asia/London ranges for today are incomplete")
        val tLast = s.t[last]
        if (tLast < d.nyOpenMs || tLast >= d.nyEndMs) return DeptDecision(null, "outside the New York window (08:00–11:30 New York); bias only")
        val atr = Indicators.atr(s.h, s.l, s.c, ATR_PERIOD)
        val a = atr[last]
        if (a.isNaN() || a <= 0.0) return DeptDecision(null, "no volatility reading yet")
        var nyFrom = last
        while (nyFrom > 0 && s.t[nyFrom - 1] >= d.nyOpenMs) nyFrom--

        // One trade per day: earlier New York candles must not already have confirmed.
        for (i in nyFrom until last) {
            val (dir, _) = bias(s, d, nyFrom, i) ?: continue
            if (confirms(s, i, dir, if (dir < 0) d.asiaHigh else d.asiaLow)) return DeptDecision(null, "today's New York confirmation already happened")
        }
        val (dir, scenario) = bias(s, d, nyFrom, last)
            ?: return DeptDecision(null, if (d.londonTookHigh && d.londonTookLow) "London took both Asia extremes; no clean bias"
                else "London stayed inside Asia; waiting for New York to sweep one Asia extreme")
        val level = if (dir < 0) d.asiaHigh else d.asiaLow
        val sideWord = if (dir < 0) "high" else "low"
        if (!confirms(s, last, dir, level))
            return DeptDecision(null, scenario.label.format(sideWord) + "; waiting for a New York ${if (dir < 0) "bearish" else "bullish"} displacement candle")

        val price = s.c[last]
        var nyExtreme = if (dir < 0) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
        for (k in nyFrom..last) nyExtreme = if (dir < 0) max(nyExtreme, s.h[k]) else min(nyExtreme, s.l[k])
        val stopPrice = nyExtreme - dir * 0.1 * a
        val structural = (price - stopPrice) * dir / price * 100.0
        if (structural > MAX_SL) return DeptDecision(null, "stop beyond New York's ${if (dir < 0) "high" else "low"} is ${f(structural)}% (max ${f(MAX_SL)}%)")
        val sl = max(structural, MIN_SL)
        val opposite = if (dir < 0) d.asiaLow else d.asiaHigh
        val dayExtreme = if (dir < 0) min(d.asiaLow, d.londonLow) else max(d.asiaHigh, d.londonHigh)
        val targets = listOf(opposite, dayExtreme).map { (it - price) * dir / price * 100.0 }
        val tpRaw = targets.firstOrNull { it >= sl * MIN_RR }
            ?: return DeptDecision(null, "the opposite Asia/day extreme is only ${f((targets.maxOrNull() ?: 0.0) / sl)}R away (needs ${f(MIN_RR)}R)")
        val tp = min(tpRaw, sl * MAX_RR)

        val tags = arrayListOf(TAG, "session_sweep", "asia_range", "ny_distribution", "scenario_" + scenario.name.lowercase(Locale.US))
        val reasons = arrayListOf(
            "Asia range ${f(d.asiaLow)}–${f(d.asiaHigh)}; London ${f(d.londonLow)}–${f(d.londonHigh)}, closed ${f(d.londonClose)}",
            scenario.label.format(sideWord),
            "New York ${if (dir < 0) "bearish" else "bullish"} displacement candle closed beyond the last $STRUCTURE_LOOKBACK candles and back ${if (dir < 0) "below the Asia high" else "above the Asia low"}",
            "stop beyond New York's ${if (dir < 0) "high" else "low"} ${f(nyExtreme)}; target ${if (tpRaw == targets[0]) "the opposite Asia extreme" else "the day's opposite extreme"}" +
                if (tp < tpRaw) " (capped at ${f(MAX_RR)}R)" else ""
        )
        var score = SCORE_BASE
        if (scenario == Scenario.LONDON_DISTRIBUTING) { score += 4; reasons += "London already distributing: New York continues an established move" }
        if (scenario == Scenario.LONDON_INSIDE) { score += 4; tags += "ny_sweep"; reasons += "New York swept the Asia $sideWord itself before reversing" }
        val from = max(0, last - 20)
        val avgVol = (from until last).map { s.v[it] }.average()
        if (!avgVol.isNaN() && avgVol > 0.0 && s.v[last] >= 1.2 * avgVol) { score += 6; tags += "volume_confirmed"; reasons += "confirmation candle volume ${f(s.v[last] / avgVol)}x average" }
        if (abs(tp / sl) >= 3.0) score += 3
        return DeptDecision(DeptSignal(TradingDept.DAY, dir, score.coerceAtMost(95), tp, sl, s.t[last], tags, reasons), "signal")
    }
}
