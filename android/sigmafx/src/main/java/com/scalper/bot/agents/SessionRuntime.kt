package com.scalper.bot.agents

import com.scalper.bot.trading.SessionSchedule
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.TradingUniverse
import com.scalper.bot.trading.MarketCandle
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

enum class TradingSession { NEW_YORK, LONDON, ASIA }

data class SessionEvidence(
    val bias: String? = null, val sweep: Boolean = false, val reclaim: Boolean = false,
    val displacement: Boolean = false, val fvg: Boolean = false, val retest: Boolean = false,
    val rangeRegime: Boolean = false, val vwapMeanReversion: Boolean = false,
    val liquidityRejection: Boolean = false, val cvdConfirmed: Boolean = false,
    val tapeAggressionConfirmed: Boolean = false, val spreadBps: Double? = null,
    val expectedSlippageBps: Double? = null, val marketDataFresh: Boolean = false,
    val economicEventFeedAvailable: Boolean = false, // legacy; not a calendar feed
    val marketIntelligenceAvailable: Boolean = false,
    val bosConfirmed: Boolean = false,
    val vwapPrice: Double? = null,
    val vwapDistancePct: Double? = null,
    val fvgLower: Double? = null,
    val fvgUpper: Double? = null,
    /** "long" or "short": the side the sweep-led setup points to, or null when there is no sweep. */
    val setupDirection: String? = null,
    /** Order-flow confirmation read separately for each side. Null when the caller only measured one side. */
    val flowLong: Boolean? = null,
    val flowShort: Boolean? = null
) {
    /**
     * The same evidence with order flow read for [side]. A short is never confirmed by tape that confirms a long: this
     * matters for a reversal, where the side traded is the opposite of the 15m bias.
     */
    fun forSide(side: String?): SessionEvidence {
        val confirmed = when (side?.uppercase()) { "LONG" -> flowLong; "SHORT" -> flowShort; else -> null }
        // Without per-side readings the caller's confirmations already describe the side it asks about.
        return if (confirmed == null) this else copy(cvdConfirmed = confirmed, tapeAggressionConfirmed = confirmed)
    }
}
data class SessionGate(val allowed: Boolean, val session: TradingSession?, val executionMode: String, val agents: List<String>, val reasons: List<String>, val evidence: SessionEvidence?,
    /** Confirmations that were missing but did not block, under the OPEN entry policy. */
    val advisories: List<String> = emptyList())

object SessionRuntime {
    private val assignments = mapOf(
        TradingSession.ASIA to listOf("day_atlas","day_vega","bot_vega","bot_cipher","agent_atlas","agent_kestrel"),
        TradingSession.NEW_YORK to listOf("bot_vega","bot_cipher","bot_nyx","bot_pulse","agent_atlas","agent_kestrel"),
        TradingSession.LONDON to listOf("day_atlas","day_vega","bot_vega","bot_cipher","agent_lyra","agent_kestrel"),
    )
    fun agents(session: TradingSession?) = session?.let { assignments[it] }.orEmpty()
    /** Every bot and agent, in every session, is limited to the [TradingUniverse]. */
    fun allowedSymbol(agentId: String, symbol: String, session: TradingSession? = current()): Boolean =
        TradingUniverse.allows(symbol)
    fun current(now: ZonedDateTime = ZonedDateTime.now(ZoneId.of("UTC"))): TradingSession? {
        fun active(zone:String,start:LocalTime,end:LocalTime):Boolean {
            val local=now.withZoneSameInstant(ZoneId.of(zone))
            if(local.dayOfWeek==DayOfWeek.SATURDAY||local.dayOfWeek==DayOfWeek.SUNDAY) return false
            val t=local.toLocalTime()
            return !t.isBefore(start) && t.isBefore(end)
        }
        // New York and London take priority; every other hour of the FX week is Asia-Pacific.
        return when {
            active("America/New_York",LocalTime.of(8,0),LocalTime.of(17,0))->TradingSession.NEW_YORK
            active("Europe/London",LocalTime.of(8,0),LocalTime.of(17,0))->TradingSession.LONDON
            SessionSchedule.isOpen(com.scalper.bot.trading.TradingSession.ASIA, now.toInstant().toEpochMilli())->TradingSession.ASIA
            else->null
        }
    }
    private val FAMILIES = setOf("trend","momentum","meanrev")
    /** Every strategy family may trade in every session; only a closed market (no session) allows none. */
    fun allowedFamily(session:TradingSession?,family:String)=session != null && family in FAMILIES
    /** True when the newest candle opened recently enough to describe the market now; a stalled feed is not fresh. */
    fun candlesCurrent(candles: List<MarketCandle>, intervalMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
        candles.isNotEmpty() && nowMs - candles.last().openTime <= MAX_CANDLE_AGE_INTERVALS * intervalMs

    private const val MAX_CANDLE_AGE_INTERVALS = 3

    /** Closed candles in which a sweep, displacement, break of structure and retest may follow one another. */
    const val SETUP_WINDOW = 8
    private const val LOOKBACK = 20

    private data class Setup(
        val direction: String, val displacement: Boolean, val fvg: Boolean, val bos: Boolean, val retest: Boolean,
        val gapLower: Double?, val gapUpper: Double?, val sweptAt: Int
    ) {
        val steps: Int get() = listOf(displacement, fvg, bos, retest).count { it }
    }

    /**
     * The latest still-valid sweep-and-reclaim on one side and what followed it. These steps happen on successive
     * candles; asking one candle to show all of them meant the session gate refused almost every signal.
     */
    private fun setup(bars: List<MarketCandle>, long: Boolean): Setup? {
        val d = if (long) 1.0 else -1.0
        for (at in bars.lastIndex downTo maxOf(LOOKBACK, bars.size - SETUP_WINDOW)) {
            val prior = bars.subList(at - LOOKBACK, at)
            val level = if (long) prior.minOf { it.low } else prior.maxOf { it.high }
            val bar = bars[at]
            val swept = if (long) bar.low < level && bar.close > level else bar.high > level && bar.close < level
            if (!swept) continue
            val extreme = if (long) bar.low else bar.high
            // A later close beyond the sweep's extreme cancels the reclaim.
            if ((at + 1..bars.lastIndex).any { (bars[it].close - extreme) * d < 0 }) continue
            val avgBody = prior.map { abs(it.close - it.open) }.average().coerceAtLeast(1e-9)
            val structure = if (long) prior.takeLast(10).maxOf { it.high } else prior.takeLast(10).minOf { it.low }
            var displacedAt = -1
            var gap: Pair<Double, Double>? = null
            var gapAt = -1
            var bos = false
            for (k in at..bars.lastIndex) {
                val c = bars[k]
                if (displacedAt < 0 && (c.close - c.open) * d >= avgBody * 1.5) displacedAt = k
                if ((c.close - structure) * d > 0) bos = true
                // The gap must be left by the move itself: its third candle is after the sweep, at or after displacement.
                if (gap == null && displacedAt >= 0 && k >= at + 2) {
                    val a = bars[k - 2]
                    if (long && c.low > a.high) { gap = a.high to c.low; gapAt = k }
                    if (!long && c.high < a.low) { gap = c.high to a.low; gapAt = k }
                }
            }
            // Retest: a candle after the gap trades back into it and price still closes on the setup's side.
            val retest = gap != null && (gapAt + 1..bars.lastIndex).any {
                val c = bars[it]
                if (long) c.low <= gap.second && c.close >= gap.first else c.high >= gap.first && c.close <= gap.second
            }
            return Setup(if (long) "long" else "short", displacedAt >= 0, gap != null, bos, retest, gap?.first, gap?.second, at)
        }
        return null
    }

    /** Structural proxies only. No CVD, tape, spread or slippage is fabricated from OHLCV. */
    fun analyze(candles:List<MarketCandle>,fresh:Boolean):SessionEvidence {
        if(candles.size<25) return SessionEvidence()
        val bars=candles.dropLast(1); val last=bars.last()
        val recent=bars.takeLast(20); val rangeHigh=recent.maxOf{it.high}; val rangeLow=recent.minOf{it.low}
        val avgRange=recent.map{it.high-it.low}.average().coerceAtLeast(1e-9)
        val range=rangeHigh-rangeLow<=avgRange*4.0
        val v=recent.sumOf{it.volume}.coerceAtLeast(1e-9)
        val vwap=recent.sumOf{((it.high+it.low+it.close)/3.0)*it.volume}/v
        val meanRev=range && abs(last.close-vwap)>=avgRange*0.35 && abs(last.close-vwap)<=avgRange*1.5
        val bias=when { bars.takeLast(10).last().close>bars.takeLast(10).first().close->"long"; bars.takeLast(10).last().close<bars.takeLast(10).first().close->"short"; else->null }
        // The side that agrees with the bias wins, then the more complete and more recent sequence.
        val best=listOfNotNull(setup(bars,true),setup(bars,false)).maxWithOrNull(compareBy<Setup>({it.direction==bias},{it.steps},{it.sweptAt}))
        val swept=best!=null
        return SessionEvidence(bias,swept,swept,best?.displacement==true,best?.fvg==true,best?.retest==true,range,meanRev,swept,
            marketDataFresh=fresh,bosConfirmed=best?.bos==true,vwapPrice=vwap,vwapDistancePct=abs(last.close-vwap)/last.close*100.0,
            fvgLower=best?.gapLower,fvgUpper=best?.gapUpper,setupDirection=best?.direction)
    }
    fun evaluate(session:TradingSession?,evidence:SessionEvidence?,family:String,live:Boolean,eventBlocked:Boolean,direction:String?=null):SessionGate {
        val e=evidence?.forSide(direction)
        val reasons=mutableListOf<String>()
        if(session==null) reasons+="outside_configured_trading_sessions"
        if(e==null||!e.marketDataFresh) reasons+="fresh_15m_context_missing"
        val counterTrendReversalConfirmed = direction != null && e != null &&
            e.bias?.equals(direction, ignoreCase = true) == false &&
            e.setupDirection?.equals(direction, ignoreCase = true) == true &&
            e.sweep && e.reclaim && e.displacement && e.fvg && e.bosConfirmed && e.retest &&
            e.cvdConfirmed && e.tapeAggressionConfirmed
        if(session != null &&
            direction != null && e?.bias?.let { !it.equals(direction, ignoreCase = true) } == true &&
            !counterTrendReversalConfirmed) reasons+="15m_bias_conflicts_with_entry"
        if(!allowedFamily(session,family)) reasons+="strategy_family_not_allowed"
        if(direction != null && e?.setupDirection?.let { it != direction.lowercase() } == true) reasons+="sweep_setup_points_the_other_way"
        when(session) {
            TradingSession.NEW_YORK -> {
                if(e?.bias==null) reasons+="15m_bias_missing"
                if(e?.bosConfirmed!=true) reasons+="15m_break_of_structure_missing"
                if(e?.sweep!=true||e.reclaim!=true) reasons+="sweep_reclaim_missing"
                if(e?.displacement!=true||e.fvg!=true) reasons+="displacement_fvg_missing"
                if(e?.cvdConfirmed!=true||e.tapeAggressionConfirmed!=true) reasons+="verified_cvd_and_tape_required"
            }
            TradingSession.LONDON -> {
                if(e?.sweep!=true||e.displacement!=true||e.retest!=true) reasons+="sweep_displacement_retest_missing"
                if(e?.cvdConfirmed!=true||e.tapeAggressionConfirmed!=true) reasons+="verified_cvd_and_tape_required"
            }
            TradingSession.ASIA -> {
                // Mean reversion is judged on the range; trend and momentum need the same sequence as London.
                if(family=="meanrev") {
                    if(e?.rangeRegime!=true&&e?.liquidityRejection!=true) reasons+="range_or_liquidity_rejection_missing"
                    if(e?.vwapMeanReversion!=true&&e?.liquidityRejection!=true) reasons+="vwap_reversion_or_rejection_missing"
                } else if(e?.sweep!=true||e.displacement!=true||e.retest!=true) reasons+="sweep_displacement_retest_missing"
                if(e?.cvdConfirmed!=true||e.tapeAggressionConfirmed!=true) reasons+="verified_cvd_and_tape_required"
            }
            null -> Unit
        }
        if(e?.spreadBps==null||e.expectedSlippageBps==null) reasons+="spread_slippage_unavailable"
        if(e?.spreadBps?.let{it>if(session==TradingSession.ASIA)10.0 else 12.0}!=false) reasons+="spread_limit_failed"
        if(e?.expectedSlippageBps?.let{it>if(session==TradingSession.ASIA)6.0 else 8.0}!=false) reasons+="slippage_limit_failed"
        val advisories = if (EntryPolicy.open) reasons.filter { !isProtection(it, session, e) } else emptyList()
        advisories.forEach { EntryPolicy.bypass("Session: $it") }
        reasons.removeAll(advisories.toSet())
        return SessionGate(advisories=advisories,allowed=reasons.isEmpty(),session=session,executionMode="live",agents=agents(session),reasons=reasons,evidence=e)
    }

    /** Reasons that block in both entry policies: the trading window, news events and a measured spread or slippage that is too wide. */
    private fun isProtection(reason: String, session: TradingSession?, e: SessionEvidence?): Boolean = when (reason) {
        "outside_configured_trading_sessions", "high_impact_event_window",
        "fresh_15m_context_missing", "15m_bias_missing", "15m_bias_conflicts_with_entry",
        "sweep_setup_points_the_other_way", "spread_slippage_unavailable" -> true
        // Missing measurements are not a pass. OPEN may relax setup-quality checks, never execution observability.
        "spread_limit_failed" -> e?.spreadBps?.let { it > if (session == TradingSession.ASIA) 10.0 else 12.0 } != false
        "slippage_limit_failed" -> e?.expectedSlippageBps?.let { it > if (session == TradingSession.ASIA) 6.0 else 8.0 } != false
        else -> false
    }
}
