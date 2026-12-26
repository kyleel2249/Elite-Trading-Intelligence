package com.scalper.bot.trading

import com.scalper.bot.desk.Ind
import com.scalper.bot.desk.MarketRegime as DeskRegime
import com.scalper.bot.desk.RegimeDetector
import com.scalper.bot.desk.intel.AuctionEngine
import com.scalper.bot.desk.intel.LiquidityEngine
import com.scalper.bot.desk.intel.MultiTimeframeEngine
import com.scalper.bot.desk.intel.StructureEngine
import com.scalper.bot.strategy.Series
import java.time.Instant
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Stop and target of a candidate entry, as percentages of the entry price. */
data class DayGeometry(val slPercent: Double, val tpPercent: Double, val basis: String) {
    val rewardRisk: Double get() = tpPercent / slPercent
}

/**
 * One Day bot's independent assessment of the market. It is built from the closed candles only: no analyst ever sees
 * another analyst's view, so a bot can neither copy nor reject a trade because a colleague did.
 *
 * [direction] is +1 / -1, or 0 when the bot has no view. [conviction] is 0..100 and describes how strongly the bot's own
 * evidence supports [direction]. [trigger] is true when the evidence is entry-grade (a structural break, a sweep, a
 * confirmed retest ...) rather than context only. [evidence] and [concerns] are the bot's own reasons for and against.
 */
data class DayBotView(
    val bot: DayTradingBotPersona,
    val direction: Int,
    val conviction: Int,
    val trigger: Boolean,
    val tags: List<String>,
    val evidence: List<String>,
    val concerns: List<String>,
    val geometry: DayGeometry? = null,
    /** The bot's own dedicated setup (break-and-retest, Magic Lines, session cycle), when it found one in [direction]. */
    val setup: DeptSignal? = null,
    /** What the bot is waiting for, when it has no view. */
    val waitingFor: String = ""
) {
    val side: String get() = when { direction > 0 -> "LONG"; direction < 0 -> "SHORT"; else -> "NONE" }

    /** The bot's own risk policy applied to its own proposal. Null means the proposal is acceptable (or there is none). */
    fun riskRefusal(): String? {
        val g = geometry ?: return null
        return when {
            g.slPercent > bot.maxStopPct -> "${bot.displayName} stop ${DayCouncil.f(g.slPercent)}% exceeds bot ceiling ${DayCouncil.f(bot.maxStopPct)}%"
            g.rewardRisk < bot.minRewardRisk -> "${bot.displayName} reward/risk ${DayCouncil.f(g.rewardRisk)}R is below bot floor ${DayCouncil.f(bot.minRewardRisk)}R"
            else -> null
        }
    }
}

/** How the council weighed the independent views. Kept on the decision so the audit trail can show the arithmetic. */
data class DayCouncilReport(
    val direction: Int,
    val consensus: Int,
    val longScore: Double,
    val shortScore: Double,
    val supportWeight: Double,
    val opposeWeight: Double,
    val supporters: List<String>,
    val dissenters: List<String>,
    val owner: String?,
    val outcome: String
)

/** The council's verdict on a set of views: a signal, or the reason there is none. */
class DayCouncilOutcome(val signal: DeptSignal?, val report: DayCouncilReport)

/** Everything the analysts read. Computed once from the same closed candles; it holds data, never opinions. */
class DayMarketRead(val s: Series, val context: ContextInputs? = null) {
    val last: Int = s.size - 1
    val price: Double = s.c[last]
    val atr = Ind.atr(s, 14)
    val st = StructureEngine.compute(s, atr, 3)
    val liq = LiquidityEngine.compute(s, atr, st.trend, 3)
    val auction = AuctionEngine.compute(s, atr)
    val h1 = MultiTimeframeEngine.compute(s, DayTradingStrategy.H1)
    val h4 = MultiTimeframeEngine.compute(s, DayTradingStrategy.H4)
    val htfReady: Boolean get() = h1.ready && h4.ready

    val regime by lazy { RegimeDetector.detect(s) }

    private val candles by lazy {
        (max(0, s.size - 250) until s.size).map { i -> MarketCandle(s.t[i], s.o[i], s.h[i], s.l[i], s.c[i], s.v[i]) }
    }
    val institutional by lazy { InstitutionalCandleIntelligence.analyze(candles) }
    val trendAnalysis by lazy { TrendAnalysisEngine.evaluate(candles) }

    /** The 16 Alpha and Scalping personas' advisory 15m votes (Oracle and Meridian read [context] when it is supplied). */
    val personaVotes: List<StrategySignal> by lazy {
        StrategyIndicatorLibrary.evaluate(candles, institutional.regime, market = context).signals
            .filter { it.strategyId.startsWith("agent_") || it.strategyId.startsWith("bot_") }
    }

    private val structuralLong by lazy { DayTradingStrategy.structuralGeometry(s, atr, st, h1, 1) }
    private val structuralShort by lazy { DayTradingStrategy.structuralGeometry(s, atr, st, h1, -1) }
    fun structural(dir: Int): DayTradingStrategy.GeometryResult = if (dir > 0) structuralLong else structuralShort

    fun within(n: Int, test: (Int) -> Boolean): Boolean = (max(0, last - n + 1)..last).any(test)
    fun word(dir: Int): String = if (dir > 0) "bullish" else "bearish"
    fun ago(i: Int): String = when (val n = last - i) { 0 -> "on the last candle"; 1 -> "1 candle ago"; else -> "$n candles ago" }
}

/** Collects one bot's evidence per direction and resolves it into a [DayBotView]. Paused tags are ignored, as in the Tally. */
private class Scorer(private val paused: Set<String>) {
    private class Item(val dir: Int, val points: Int, val tag: String, val text: String, val trigger: Boolean)

    private val items = ArrayList<Item>()
    private val penalties = ArrayList<Pair<Int, String>>()
    val concerns = ArrayList<String>()
    val info = ArrayList<String>()

    fun add(dir: Int, points: Int, tag: String, text: String, trigger: Boolean = false) {
        if (dir == 0 || points <= 0 || tag in paused) return
        items += Item(dir, points, tag, text, trigger)
    }

    fun note(text: String) { concerns += text }
    fun info(text: String) { info += text }
    fun penalty(points: Int, text: String) { penalties += points to text }

    fun points(dir: Int): Int = items.filter { it.dir == dir }.sumOf { it.points }

    /** +1 / -1 for the side holding more evidence, 0 when there is none or the two sides tie. */
    fun leader(): Int {
        val l = points(1)
        val s = points(-1)
        return when { l > s -> 1; s > l -> -1; else -> 0 }
    }

    fun view(
        bot: DayTradingBotPersona, cap: Int = 100, canTrigger: Boolean = true, geometry: DayGeometry? = null,
        setup: DeptSignal? = null, geometryNote: String? = null
    ): DayBotView {
        val dir = leader()
        if (dir == 0) {
            val conflict = points(1) > 0 && points(1) == points(-1)
            return DayBotView(
                bot, 0, 0, false, emptyList(), info.toList(), concerns.toList(),
                waitingFor = if (conflict) "evidence for both directions is equal" else concerns.firstOrNull() ?: "no evidence in either direction"
            )
        }
        val mine = items.filter { it.dir == dir }
        val against = items.filter { it.dir == -dir }
        val penalty = penalties.sumOf { it.first }
        val conviction = (mine.sumOf { it.points } - against.sumOf { it.points } / 2 - penalty).coerceIn(0, cap.coerceIn(0, 100))
        val allConcerns = concerns + penalties.map { it.second } +
            against.map { "against: ${it.text}" } + listOfNotNull(geometryNote?.takeIf { geometry == null })
        return DayBotView(
            bot, dir, conviction, canTrigger && mine.any { it.trigger }, mine.map { it.tag }.distinct(),
            mine.map { it.text } + info, allConcerns, geometry, setup
        )
    }
}

/** A Day bot's own reading of the market. Implementations receive only the shared data and the paused-tag list. */
interface DayAnalyst {
    val bot: DayTradingBotPersona
    fun assess(r: DayMarketRead, paused: Set<String>): DayBotView
}

private fun noView(bot: DayTradingBotPersona, waitingFor: String) =
    DayBotView(bot, 0, 0, false, emptyList(), emptyList(), emptyList(), waitingFor = waitingFor)

/** Atlas: higher-timeframe market structure and directional bias. */
object AtlasAnalyst : DayAnalyst {
    override val bot = DayTradingBotPersona.ATLAS

    override fun assess(r: DayMarketRead, paused: Set<String>): DayBotView {
        if (!r.htfReady) return noView(bot, "not enough higher-timeframe history")
        val dir = r.h1.trend[r.last]
        if (dir == 0) return noView(bot, "1h structure has no trend, so there is no directional bias")
        val word = r.word(dir)
        val sc = Scorer(paused)
        var cap = 100
        sc.add(dir, 30, "htf_bias", "1h structure is $word")
        val h4 = r.h4.trend[r.last]
        when {
            h4 == dir -> sc.add(dir, 25, "htf_bias", "4h structure is also $word")
            h4 == 0 -> sc.note("4h structure is neutral")
            else -> { sc.note("4h structure opposes the 1h $word bias"); cap = 35 }
        }
        val m15 = r.st.trend[r.last]
        if (m15 == dir) sc.add(dir, 10, "m15_trend", "15m trend agrees with the bias")
        else if (m15 == -dir) sc.note("15m trend still runs against the bias")
        val recent = DayTradingStrategy.STRUCTURE_RECENT
        if (r.within(recent) { r.st.event[it] * dir == 2 }) sc.add(dir, 25, "choch", "$word change of character on 15m", true)
        else if (r.within(recent) { r.st.event[it] * dir == 1 }) sc.add(dir, 20, "bos", "$word break of structure on 15m", true)
        if (r.within(recent) { r.st.event[it] * dir < 0 }) sc.note("a 15m structural break against the bias happened recently")
        if (r.h1.lastEvent[r.last] * dir > 0) sc.add(dir, 10, "h1_break", "the latest 1h structural break is $word")
        val g = r.structural(dir)
        return sc.view(bot, cap, geometry = g.geometry, geometryNote = g.note)
    }
}

/** Vega: liquidity sweeps, inducement and liquidity targets (and the 1h Magic Lines setup). */
object VegaAnalyst : DayAnalyst {
    override val bot = DayTradingBotPersona.VEGA

    override fun assess(r: DayMarketRead, paused: Set<String>): DayBotView {
        val sc = Scorer(paused)
        val recent = DayTradingStrategy.STRUCTURE_RECENT
        var idx = -1
        for (i in r.last downTo max(0, r.last - recent + 1)) if (r.liq.sweep[i] != 0) { idx = i; break }
        if (idx >= 0) {
            val d = r.liq.sweep[idx]
            val taken = if (d > 0) "sell-side" else "buy-side"
            sc.add(d, 35, "htf_liquidity_sweep",
                "$taken liquidity swept and rejected ${r.ago(idx)} (${DayCouncil.f(r.liq.sweepDepthAtr[idx])} ATR beyond the level)", true)
            if (r.liq.stopRun[idx] == d) sc.add(d, 8, "stop_run", "the sweep was a stop run: the wick took at least half of the candle")
            if (r.liq.sweepTouches[idx] >= 2) sc.add(d, 6, "equal_liquidity", "${r.liq.sweepTouches[idx]} touches had built the swept pool")
            if (r.liq.sweepDay[idx]) sc.add(d, 8, "day_level_sweep", "a prior-day high or low was taken")
        }
        for (i in r.last downTo max(0, r.last - recent + 1)) {
            val ind = r.liq.inducement[i]
            if (ind != 0) {
                sc.add(ind, 8, "inducement", "a minor-swing trap ${r.ago(i)} points to ${r.word(ind)} continuation")
                break
            }
        }
        val lines = MagicLinesStrategy.evaluate(r.s, paused).signal
        if (lines != null) sc.add(lines.direction, lines.score, MagicLinesStrategy.TAG,
            lines.reasons.firstOrNull() ?: "1h Magic Lines confirmation", true)

        val lead = sc.leader()
        if (lead != 0) {
            val pool = if (lead > 0) r.h1.buyTarget[r.last] else r.h1.sellTarget[r.last]
            val side = if (lead > 0) "buy-side" else "sell-side"
            val atr = r.atr[r.last]
            if (pool.isNaN() || !(atr > 0.0)) sc.note("no resting 1h $side liquidity target is mapped")
            else {
                val dist = (pool - r.price) * lead / atr
                when {
                    dist >= 2.0 -> sc.add(lead, 10, "liquidity_target", "the next 1h $side liquidity target is ${DayCouncil.f(dist)} ATR away")
                    dist >= 1.0 -> sc.add(lead, 4, "liquidity_target", "the next 1h $side liquidity target is ${DayCouncil.f(dist)} ATR away")
                    else -> sc.penalty(8, "the nearest 1h $side liquidity target is only ${DayCouncil.f(dist)} ATR away (little room)")
                }
            }
        }
        val own = lines?.takeIf { it.direction == lead }
        val geometry = when {
            lead == 0 -> null
            own != null -> DayGeometry(own.slPercent, own.tpPercent, "1h Magic Lines stop and target")
            else -> r.structural(lead).geometry
        }
        return sc.view(bot, geometry = geometry, setup = own, geometryNote = if (lead != 0) r.structural(lead).note else null)
    }
}

/** Vector: breakouts, displacement and retest confirmation (and the 15m break-and-retest setup). */
object VectorAnalyst : DayAnalyst {
    override val bot = DayTradingBotPersona.VECTOR
    private const val RANGE_BARS = 20
    private const val BREAK_WINDOW = 12

    override fun assess(r: DayMarketRead, paused: Set<String>): DayBotView {
        val sc = Scorer(paused)
        val retest = BreakRetestStrategy.evaluate(r.s, paused).signal
        if (retest != null) sc.add(retest.direction, retest.score, BreakRetestStrategy.TAG,
            retest.reasons.firstOrNull() ?: "15m break-and-retest confirmed", true)

        var dd = 0
        var di = -1
        for (i in r.last downTo max(0, r.last - DayTradingStrategy.STRUCTURE_RECENT + 1)) if (r.st.displacement[i] != 0) { dd = r.st.displacement[i]; di = i; break }
        if (dd != 0) {
            sc.add(dd, 25, "displacement", "an impulsive ${r.word(dd)} displacement candle formed ${r.ago(di)}")
            when {
                r.within(DayTradingStrategy.ZONE_RECENT) { r.st.fvgRetest[it] == dd } ->
                    sc.add(dd, 30, "fvg_retest", "price retested a ${r.word(dd)} fair value gap after the displacement", true)
                r.within(DayTradingStrategy.ZONE_RECENT) { r.st.obRetest[it] == dd } ->
                    sc.add(dd, 25, "order_block", "price retested a ${r.word(dd)} order block after the displacement", true)
                else -> sc.note("displacement is on the chart but price has not retested a gap or order block yet")
            }
        }
        val from = r.last - RANGE_BARS - BREAK_WINDOW + 1
        if (from >= 0) {
            var hi = Double.NEGATIVE_INFINITY
            var lo = Double.POSITIVE_INFINITY
            for (i in from until r.last - BREAK_WINDOW + 1) { hi = max(hi, r.s.h[i]); lo = min(lo, r.s.l[i]) }
            val closes = r.s.c
            val brokeUp = closes[r.last] > hi && (r.last - BREAK_WINDOW + 1..r.last).any { closes[it] > hi }
            val brokeDown = closes[r.last] < lo && (r.last - BREAK_WINDOW + 1..r.last).any { closes[it] < lo }
            if (brokeUp && !brokeDown) sc.add(1, 15, "range_breakout", "closed above the prior ${RANGE_BARS}-bar range (a close, not just a wick)")
            else if (brokeDown && !brokeUp) sc.add(-1, 15, "range_breakout", "closed below the prior ${RANGE_BARS}-bar range (a close, not just a wick)")
        }
        val lead = sc.leader()
        if (lead != 0 && r.last >= 25) {
            val recentVol = (r.last - 2..r.last).sumOf { r.s.v[it] } / 3.0
            val priorVol = (r.last - 22..r.last - 3).sumOf { r.s.v[it] } / 20.0
            if (priorVol > 0.0 && recentVol / priorVol >= 1.3) sc.add(lead, 6, "volume_expansion", "volume is ${DayCouncil.f(recentVol / priorVol)}x the prior average")
        }
        val own = retest?.takeIf { it.direction == lead }
        val geometry = when {
            lead == 0 -> null
            own != null -> DayGeometry(own.slPercent, own.tpPercent, "15m break-and-retest stop and target")
            else -> r.structural(lead).geometry
        }
        return sc.view(bot, geometry = geometry, setup = own, geometryNote = if (lead != 0) r.structural(lead).note else null)
    }
}

/** Lyra: session timing, opening ranges and the Asia → London → New York institutional cycle. */
object LyraAnalyst : DayAnalyst {
    override val bot = DayTradingBotPersona.LYRA
    private const val BAR_MS = 900_000L
    private const val HOUR_MS = 3_600_000L

    private fun openMs(session: TradingSession, nowMs: Long): Long = SessionSchedule.openedAt(session, nowMs)

    override fun assess(r: DayMarketRead, paused: Set<String>): DayBotView {
        val sc = Scorer(paused)
        val nowMs = r.s.t[r.last] + BAR_MS
        val active = TradingSession.values().filter { SessionSchedule.isOpen(it, nowMs) }

        val cycle = SessionCycleStrategy.evaluate(r.s, paused).signal
        if (cycle != null) sc.add(cycle.direction, cycle.score, SessionCycleStrategy.TAG,
            cycle.reasons.take(2).joinToString("; ").ifBlank { "Asia → London → New York session cycle confirmed" }, true)

        val range = DayTradingStrategy.asiaRange(r.s)
        if (range != null) {
            val (hi, lo) = range
            val recent = DayTradingStrategy.STRUCTURE_RECENT
            if (r.within(recent) { r.s.l[it] < lo && r.s.c[it] > lo }) sc.add(1, 25, "session_sweep", "the Asia range low was swept and reclaimed", true)
            if (r.within(recent) { r.s.h[it] > hi && r.s.c[it] < hi }) sc.add(-1, 25, "session_sweep", "the Asia range high was swept and reclaimed", true)
            if (r.price > hi) sc.add(1, 12, "session_breakout", "price is above the Asia range")
            else if (r.price < lo) sc.add(-1, 12, "session_breakout", "price is below the Asia range")
        }
        for (session in active) {
            val open = openMs(session, nowMs)
            val end = open + HOUR_MS
            if (r.s.t[r.last] < end) continue
            var hi = Double.NEGATIVE_INFINITY
            var lo = Double.POSITIVE_INFINITY
            var n = 0
            for (i in 0..r.last) if (r.s.t[i] >= open && r.s.t[i] < end) { hi = max(hi, r.s.h[i]); lo = min(lo, r.s.l[i]); n++ }
            if (n < 3 || r.last < 1) continue
            val c1 = r.s.c[r.last]
            val c2 = r.s.c[r.last - 1]
            val label = session.label
            if (c1 > hi && c2 > hi) sc.add(1, 22, "opening_range", "two closes above the $label opening range", true)
            else if (c1 < lo && c2 < lo) sc.add(-1, 22, "opening_range", "two closes below the $label opening range", true)
            if (r.within(4) { r.s.l[it] < lo && r.s.c[it] > lo }) sc.add(1, 25, "opening_range_sweep", "the $label opening-range low was swept and reclaimed", true)
            if (r.within(4) { r.s.h[it] > hi && r.s.c[it] < hi }) sc.add(-1, 25, "opening_range_sweep", "the $label opening-range high was swept and reclaimed", true)
        }
        val day = SessionCycleStrategy.day(r.s)
        if (day != null) sc.info("Asia ${DayCouncil.f(day.asiaLow)}–${DayCouncil.f(day.asiaHigh)}; London " +
            (if (day.londonTookHigh) "took the Asia high" else "kept the Asia high") + ", " +
            (if (day.londonTookLow) "took the Asia low" else "kept the Asia low"))

        val lead = sc.leader()
        if (lead != 0) {
            if (active.isNotEmpty()) sc.add(lead, 8, "session_window", "inside the ${active.joinToString(" + ") { it.label }} execution window")
            else sc.penalty(25, "the FX market is closed: observation only")
        } else if (active.isEmpty()) sc.note("the FX market is closed")
        val own = cycle?.takeIf { it.direction == lead }
        val geometry = when {
            lead == 0 -> null
            own != null -> DayGeometry(own.slPercent, own.tpPercent, "session-cycle stop and target")
            else -> r.structural(lead).geometry
        }
        return sc.view(bot, geometry = geometry, setup = own, geometryNote = if (lead != 0) r.structural(lead).note else null)
    }
}

/**
 * Sage: fundamental context, regime assessment and independent validation. Sage never starts a trade; it confirms or
 * contests one using the 15m institutional candle intelligence, the advisory personas' votes, VWAP/value, the regime
 * and, when a feed is supplied, the macro/event context. Without a feed Sage says so instead of inventing fundamentals.
 */
object SageAnalyst : DayAnalyst {
    override val bot = DayTradingBotPersona.SAGE

    override fun assess(r: DayMarketRead, paused: Set<String>): DayBotView {
        val sc = Scorer(paused)
        var cap = 100
        val inst = r.institutional
        val instDir = when (inst.direction) { SetupDirection.LONG -> 1; SetupDirection.SHORT -> -1; SetupDirection.NEUTRAL -> 0 }
        if (instDir != 0 && inst.score >= 40) {
            sc.add(instDir, (inst.score * 0.6).roundToInt(), "institutional_15m",
                "15m institutional candle intelligence reads ${inst.direction} ${inst.score}/100 (${inst.regime})")
        } else sc.note("15m institutional candle intelligence reads ${inst.direction} ${inst.score}/100, which is not a confirmation")

        val directional = r.personaVotes.filter { it.direction != SetupDirection.NEUTRAL && it.score >= 55 }
        val longs = directional.count { it.direction == SetupDirection.LONG }
        val shorts = directional.count { it.direction == SetupDirection.SHORT }
        if (longs + shorts >= 3 && longs != shorts) {
            val d = if (longs > shorts) 1 else -1
            val share = max(longs, shorts).toDouble() / (longs + shorts)
            sc.add(d, (share * 20).roundToInt(), "persona_consensus",
                "${max(longs, shorts)} of ${longs + shorts} directional advisory personas lean ${r.word(d)}")
        } else sc.info("advisory personas: $longs long / $shorts short at 55+ confidence")

        val lead = sc.leader()
        if (lead != 0) {
            val vwap = r.auction.vwap[r.last]
            if (!vwap.isNaN()) {
                if ((r.price - vwap) * lead > 0.0) sc.add(lead, 8, "vwap", "price is on the ${r.word(lead)} side of VWAP")
                else sc.note("price is on the wrong side of VWAP for a ${r.word(lead)} trade")
            }
            val poc = r.auction.poc[r.last]
            if (r.auction.rejection[r.last] == lead) sc.add(lead, 8, "value_rejection", "rejection at the previous value-area edge")
            else if (!poc.isNaN() && (r.price - poc) * lead > 0.0) sc.add(lead, 5, "volume_profile", "price is on the ${r.word(lead)} side of the point of control")
            val reg = r.regime
            when (reg.regime) {
                DeskRegime.TRENDING -> sc.add(lead, 12, "regime_trending", "regime is trending: ${reg.reason}")
                DeskRegime.RANGING -> sc.penalty(12, "regime is ranging: ${reg.reason}; trend trades have lower expectancy")
                DeskRegime.VOLATILE -> sc.penalty(15, "regime is volatile: ${reg.reason}")
                DeskRegime.LOW_LIQUIDITY -> sc.penalty(20, "regime is thin: ${reg.reason}")
                DeskRegime.UNKNOWN -> sc.note("regime could not be classified: ${reg.reason}")
            }
            val ctx = r.context
            if (ctx == null) sc.info("no macro or event feed was supplied, so fundamentals abstain")
            else when {
                ctx.eventBlocked -> { sc.note("a scheduled economic release is inside its risk window"); cap = min(cap, 40) }
                !ctx.oracleOk -> sc.note("macro proxies are unavailable, so fundamentals abstain")
                else -> {
                    val macro = ContextLean.oracle(ctx)
                    if (macro == lead) sc.add(lead, 8, "macro_context", "macro proxies lean ${r.word(lead)}")
                    else if (macro == -lead) sc.penalty(10, "macro proxies lean against a ${r.word(lead)} trade")
                    val own = ContextLean.meridian(ctx)
                    if (own == lead) sc.add(lead, 5, "asset_context", "the asset's own daily move leans ${r.word(lead)}")
                    else if (own == -lead) sc.penalty(5, "the asset's own daily move leans against a ${r.word(lead)} trade")
                }
            }
        }
        return sc.view(bot, cap, canTrigger = false)
    }
}

/**
 * The Day Trading department's weighted decision framework. The five bots assess the market independently; only then
 * does the council combine their views.
 *
 * - Every bot has a weight ([WEIGHTS]); its vote is weight × conviction on its own side.
 * - The side with the larger weighted score is the candidate direction.
 * - Only views with at least [MIN_SUPPORT_CONVICTION] conviction count; weaker views are abstentions and are reported as
 *   WAITING. A bot supports the candidate when it agrees; a bot that holds the
 *   opposite view at that conviction dissents and its assessment explains its own evidence.
 * - Consensus is the weighted conviction behind the candidate minus the weighted conviction against it, divided by the
 *   weight of the bots that hold a view (0..100).
 * - An entry needs one entry-grade trigger among the supporters, consensus of at least [MIN_CONSENSUS], and an owner
 *   whose own risk policy accepts its own stop and target and whose score floor the consensus meets. Either the evidence
 *   is corroborated (two supporters, weight of at least [MIN_SUPPORT_WEIGHT], dissent below [MAX_OPPOSE_WEIGHT]) or a bot
 *   trades its own confirmed dedicated setup (break-and-retest, Magic Lines, session cycle) and dissent stays below
 *   [LONE_SETUP_MAX_OPPOSE]. A bot with no view abstains; silence never vetoes.
 * - The owner is the supporting bot with an entry-grade trigger and the highest weight × conviction.
 */
object DayCouncil {
    val WEIGHTS: Map<DayTradingBotPersona, Double> = linkedMapOf(
        DayTradingBotPersona.ATLAS to 0.25,
        DayTradingBotPersona.VEGA to 0.20,
        DayTradingBotPersona.VECTOR to 0.20,
        DayTradingBotPersona.LYRA to 0.15,
        DayTradingBotPersona.SAGE to 0.20
    )
    /** Matches the controller's "low confidence" line for advisory votes: below it a view is an abstention. */
    const val MIN_SUPPORT_CONVICTION = 55
    const val MIN_SUPPORTERS = 2
    const val MIN_SUPPORT_WEIGHT = 0.45
    const val MAX_OPPOSE_WEIGHT = 0.35
    /** A bot trading on its own confirmed setup tolerates less dissent: any one of Atlas, Vega, Vector or Sage blocks it. */
    const val LONE_SETUP_MAX_OPPOSE = 0.20
    /** Shortest history any bot can work from (the session cycle); Atlas and the higher-timeframe reads abstain below 400. */
    const val MIN_BARS = 96
    const val MIN_CONSENSUS = 60
    /** Added to the department score when BOS/CHoCH, a liquidity sweep and a FVG/order-block retest all stand together. */
    const val CONFLUENCE_BONUS = 4
    private const val EPS = 1e-9

    val analysts: List<DayAnalyst> = listOf(AtlasAnalyst, VegaAnalyst, VectorAnalyst, LyraAnalyst, SageAnalyst)

    fun f(v: Double): String = String.format(Locale.US, "%.2f", v)
    fun weight(bot: DayTradingBotPersona): Double = WEIGHTS.getValue(bot)

    /** Runs the five analysts on the same candles and lets the council decide. */
    fun evaluate(s: Series, paused: Set<String> = emptySet(), context: ContextInputs? = null): DeptDecision {
        if (s.size < MIN_BARS) {
            val note = "needs $MIN_BARS closed 15m candles, have ${s.size}"
            return DeptDecision(null, note, emptyList(), DayTradingBotPersona.values().map { DayBotAssessment(it.botId, it.displayName, "WAITING", note) })
        }
        val read = DayMarketRead(s, context)
        val sharedTrendEvidence = listOf(
            "[SHARED TREND CONTEXT] 15m ${read.trendAnalysis.direction}/${read.trendAnalysis.state}; " +
                "strength ${read.trendAnalysis.strength}/100; continuation score ${read.trendAnalysis.continuationScore}/100; " +
                "reversal-risk score ${read.trendAnalysis.reversalRiskScore}/100"
        ) + read.trendAnalysis.reasons + read.trendAnalysis.warnings
        // Every analyst receives the same timestamped context in its record; it does not alter independent conviction or votes.
        val views = analysts.map { analyst ->
            analyst.assess(read, paused).let { view -> view.copy(evidence = view.evidence + sharedTrendEvidence) }
        }
        val outcome = decide(views, s.t[read.last])
        val assessments = assessments(views, outcome.report.direction)
        val trend = read.trendAnalysis
        val signal = outcome.signal?.let { original ->
            original.copy(
                tags = original.tags + "institutional_trend_${trend.state.name.lowercase(Locale.US)}",
                reasons = original.reasons + listOf(
                    "15m trend engine: ${trend.direction}/${trend.state}, strength ${trend.strength}/100",
                    "Continuation score ${trend.continuationScore}/100; reversal-risk score ${trend.reversalRiskScore}/100"
                ) + trend.reasons + trend.warnings
            )
        }
        val note = if (signal != null)
            "Day Trading squad: ${signal.botName} selected (council ${signal.side} ${outcome.report.consensus}/100); 15m trend ${trend.state}"
        else "Day Trading council: ${outcome.report.outcome}; 15m trend ${trend.state}"
        return DeptDecision(signal, note, read.personaVotes, assessments, outcome.report)
    }

    /** Combines independent views. Pure: the result depends only on [views] and [barT]. */
    fun decide(views: List<DayBotView>, barT: Long): DayCouncilOutcome {
        val held = views.filter { it.direction != 0 && it.conviction >= MIN_SUPPORT_CONVICTION }
        val longScore = held.filter { it.direction > 0 }.sumOf { weight(it.bot) * it.conviction }
        val shortScore = held.filter { it.direction < 0 }.sumOf { weight(it.bot) * it.conviction }
        fun report(dir: Int, consensus: Int, support: Double, oppose: Double, sup: List<DayBotView>, dis: List<DayBotView>, owner: String?, outcome: String) =
            DayCouncilReport(dir, consensus, longScore, shortScore, support, oppose, sup.map { it.bot.displayName }, dis.map { it.bot.displayName }, owner, outcome)

        if (held.isEmpty()) return DayCouncilOutcome(null, report(0, 0, 0.0, 0.0, emptyList(), emptyList(), null, "no bot holds a credible view ($MIN_SUPPORT_CONVICTION+ conviction)"))
        if (Math.abs(longScore - shortScore) < EPS) {
            return DayCouncilOutcome(null, report(0, 0, 0.0, 0.0, emptyList(), emptyList(), null,
                "no side has an edge (long ${f(longScore)} / short ${f(shortScore)})"))
        }
        val dir = if (longScore > shortScore) 1 else -1
        val side = if (dir > 0) "LONG" else "SHORT"
        val supporters = views.filter { it.direction == dir && it.conviction >= MIN_SUPPORT_CONVICTION }
        val dissenters = views.filter { it.direction == -dir && it.conviction >= MIN_SUPPORT_CONVICTION }
        val supportWeight = supporters.sumOf { weight(it.bot) }
        val opposeWeight = dissenters.sumOf { weight(it.bot) }
        val heldWeight = held.sumOf { weight(it.bot) }
        val win = if (dir > 0) longScore else shortScore
        val lose = if (dir > 0) shortScore else longScore
        val confluent = confluence(supporters)
        val consensus = ((win - lose) / heldWeight + (if (confluent) CONFLUENCE_BONUS else 0)).roundToInt().coerceIn(0, 100)
        fun no(why: String) = DayCouncilOutcome(null, report(dir, consensus, supportWeight, opposeWeight, supporters, dissenters, null,
            "$side candidate, consensus $consensus/100: $why"))

        val corroborated = supporters.size >= MIN_SUPPORTERS && supportWeight + EPS >= MIN_SUPPORT_WEIGHT
        val dedicated = supporters.any { it.trigger && it.setup != null }
        if (supporters.none { it.trigger } && !EntryPolicy.bypass("Day council trigger")) return no("the supporters offer bias and context but no entry-grade trigger")
        if (!corroborated && !dedicated && !EntryPolicy.bypass("Day council corroboration")) {
            return no("${supporters.size} bot(s) support it (weight ${f(supportWeight)}); generic evidence needs $MIN_SUPPORTERS supporters with weight ${f(MIN_SUPPORT_WEIGHT)}, " +
                "or a bot's own confirmed setup")
        }
        val opposeLimit = if (corroborated) MAX_OPPOSE_WEIGHT else LONE_SETUP_MAX_OPPOSE
        if (opposeWeight >= opposeLimit - EPS && !EntryPolicy.bypass("Day council dissent")) return no("contested: ${dissenters.joinToString { it.bot.displayName }} dissent with weight ${f(opposeWeight)}")
        if (consensus < MIN_CONSENSUS && !EntryPolicy.bypass("Day council consensus")) return no("consensus is below $MIN_CONSENSUS")

        val capable = supporters.filter { EntryPolicy.open || it.trigger && (corroborated || it.setup != null) }.sortedWith(
            compareByDescending<DayBotView> { weight(it.bot) * it.conviction }.thenByDescending { it.conviction }
        )
        val refusals = ArrayList<String>()
        var owner: DayBotView? = null
        for (v in capable) {
            val refusal = when {
                v.geometry == null -> "${v.bot.displayName} has no valid stop and target"
                v.riskRefusal() != null -> v.riskRefusal()
                consensus < v.bot.minScore && !EntryPolicy.open -> "${v.bot.displayName} needs a department score of ${v.bot.minScore}, the council has $consensus"
                else -> null
            }
            if (refusal == null) { owner = v; break }
            refusals += refusal
        }
        if (owner == null) return no(refusals.joinToString("; "))
        val geometry = owner.geometry!!
        val tags = (supporters.flatMap { it.tags } + "day_council" + (if (confluent) listOf("institutional_15m", "liquidity_fvg_confluence") else emptyList())).distinct()
        val reasons = ArrayList<String>()
        reasons += "Day Trading council: $side consensus $consensus/100 (support ${f(supportWeight)}w from ${supporters.joinToString { it.bot.displayName }}; dissent ${f(opposeWeight)}w)"
        supporters.forEach { reasons += "${it.bot.displayName} ${it.conviction}/100: ${it.evidence.joinToString("; ")}" }
        dissenters.forEach { reasons += "${it.bot.displayName} dissents (${it.side} ${it.conviction}/100): ${it.evidence.joinToString("; ")}" }
        owner.setup?.let { reasons += it.reasons }
        reasons += geometry.basis
        reasons += "Bot: ${owner.bot.displayName} — ${owner.bot.strategy}; bot risk policy: stop ≤ ${f(owner.bot.maxStopPct)}%, reward/risk ≥ ${f(owner.bot.minRewardRisk)}R"
        val signal = DeptSignal(
            TradingDept.DAY, dir, consensus, geometry.tpPercent, geometry.slPercent, barT, tags, reasons,
            botId = owner.bot.botId, botName = owner.bot.displayName
        )
        return DayCouncilOutcome(signal, report(dir, consensus, supportWeight, opposeWeight, supporters, dissenters, owner.bot.displayName,
            "$side by ${owner.bot.displayName}, consensus $consensus/100"))
    }

    private fun confluence(supporters: List<DayBotView>): Boolean {
        val tags = supporters.flatMap { it.tags }.toSet()
        return ("bos" in tags || "choch" in tags) && ("htf_liquidity_sweep" in tags || "session_sweep" in tags) &&
            ("fvg_retest" in tags || "order_block" in tags) && "institutional_15m" in tags
    }

    /** Each bot's status comes from its own view and risk policy. The status never depends on another bot's verdict. */
    fun assessments(views: List<DayBotView>, candidate: Int): List<DayBotAssessment> = views.map { v ->
        val w = weight(v.bot)
        fun summary() = "${v.side} ${v.conviction}/100 (weight ${f(w)})" + (if (v.trigger) " with an entry-grade trigger" else "")
        fun detail(head: String) = head + (if (v.evidence.isNotEmpty()) " • evidence: ${v.evidence.joinToString("; ")}" else "") +
            (if (v.concerns.isNotEmpty()) " • concerns: ${v.concerns.joinToString("; ")}" else "")
        val status: String
        val text: String
        when {
            v.direction == 0 -> { status = "WAITING"; text = "no view: ${v.waitingFor.ifBlank { "no evidence yet" }}" + (if (v.concerns.isNotEmpty()) " • notes: ${v.concerns.joinToString("; ")}" else "") }
            v.conviction < MIN_SUPPORT_CONVICTION -> { status = "WAITING"; text = detail("${summary()} is below the $MIN_SUPPORT_CONVICTION support threshold") }
            candidate != 0 && v.direction == -candidate -> { status = "REJECTED"; text = detail("dissents with ${summary()}") }
            v.riskRefusal() != null -> { status = "RISK_BLOCKED"; text = detail("${v.riskRefusal()} • ${summary()}") }
            else -> { status = "QUALIFIED"; text = detail("supports ${summary()}; shared risk, exposure and execution gates still decide whether an order is sent") }
        }
        DayBotAssessment(v.bot.botId, v.bot.displayName, status, text, v.direction, v.conviction, w, v.evidence, v.concerns)
    }
}
