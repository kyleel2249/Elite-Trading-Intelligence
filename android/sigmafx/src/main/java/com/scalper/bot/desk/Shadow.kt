package com.scalper.bot.desk

import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.Indicators
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.ProfitLockExit
import com.scalper.bot.trading.TakeProfitLadder

/** One open forward forward trade of one desk agent. Closed by later candles only; nothing here touches an exchange. */
data class ShadowPosition(
    val agentId: String,
    val symbol: String,
    val side: Int,
    val entry: Double,
    /** Structural stop-loss price. */
    val sl: Double,
    val tp: Double,
    val maxBars: Int,
    val openedAtMs: Long,
    /** Open time of the candle this trade entered at (the first candle that can stop it out). */
    val entryBarT: Long,
    val regime: MarketRegime,
    val barsHeld: Int = 0,
    /** Open time of the last candle already applied to this trade. */
    val lastBarT: Long = entryBarT - 1,
    /** Profit-lock trailing stop; NaN until it arms (see [ProfitLockExit]). */
    val trailStop: Double = Double.NaN,
    /** Best close since entry, used to trail the stop. */
    val bestClose: Double = entry,
    /** Slippage in percent charged on entry and exit, from the live book at open time; negative means the backtester default. */
    val slipPct: Double = -1.0,
    /** Funding in percent charged per candle held (positive: longs pay). Zero when the trade was opened without a quote. */
    val fundingPctPerBar: Double = 0.0
)

/**
 * Forward forward trading on live candles. Agents that passed the lab (PROBATION and ACTIVE) trade a simulated book with the same
 * conventions and costs as the backtester, so they earn verified shadow results without any order reaching an exchange.
 * Entry is at the open of the candle after the signal candle. Exits follow live execution ([ProfitLockExit]): structural stop-loss
 * at entry; a trade ends on its profit-lock trailing stop, target, holding limit or a simulated liquidation. Pure Kotlin; single-threaded use by the desk loop.
 */
class ShadowBook(private val cfg: BacktestConfig = BacktestConfig()) {
    /** Taker fee charged per side on forward trades; the runtime sets the exchange's quoted rate. */
    var feePctPerSide: Double = cfg.feePctPerSide

    private val positions = LinkedHashMap<String, ShadowPosition>()
    private val lastSignalBar = HashMap<String, Long>()

    private fun key(agentId: String, symbol: String) = "$agentId|$symbol"

    fun openPositions(): List<ShadowPosition> = positions.values.toList()
    fun openCount(symbol: String? = null): Int = if (symbol == null) positions.size else positions.values.count { it.symbol == symbol }

    /** Applies newly closed candles to every open trade on [symbol] and returns the trades that ended. */
    fun resolve(symbol: String, closed: Series): List<Outcome> {
        val done = ArrayList<Outcome>()
        val atr = Indicators.atr(closed.h, closed.l, closed.c, 14)
        for (pos in positions.values.filter { it.symbol == symbol }) {
            val slip = (if (pos.slipPct >= 0.0) pos.slipPct else cfg.slippagePct) / 100.0
            val trade = ProfitLockExit.Trade(pos.side, pos.entry, kotlin.math.abs(pos.entry - pos.sl), pos.tp, cfg.leverage,
                stop = pos.trailStop, best = pos.bestClose)
            var held = pos.barsHeld
            var lastT = pos.lastBarT
            var exit = Double.NaN
            var reason = ""
            var exitT = 0L
            for (j in 0 until closed.size) {
                val t = closed.t[j]
                if (t <= pos.lastBarT || t < pos.entryBarT) continue
                held++
                lastT = t
                val hit = trade.check(closed.o[j], closed.h[j], closed.l[j])
                if (hit != null) { exit = hit.price; reason = hit.reason; exitT = t; break }
                if (held >= pos.maxBars && pos.side * (closed.c[j] / pos.entry - 1.0) * 100.0 > TakeProfitLadder.ROUND_TRIP_PCT) { exit = closed.c[j]; reason = ProfitLockExit.REASON_TIME; exitT = t; break }
                trade.advance(closed.c[j], atr[j])
            }
            val k = key(pos.agentId, pos.symbol)
            if (reason.isEmpty()) {
                positions[k] = pos.copy(barsHeld = held, lastBarT = lastT, trailStop = trade.stop, bestClose = trade.best)
            } else {
                val exitAdj = exit * (1 - pos.side * slip)
                val funding = pos.side * pos.fundingPctPerBar * held
                val pct = pos.side * (exitAdj / pos.entry - 1.0) * 100.0 - 2 * feePctPerSide - funding
                positions.remove(k)
                done += Outcome(pos.agentId, exitT, pct, reason, pos.regime, OutcomeSource.SHADOW)
            }
        }
        return done
    }

    /**
     * Opens a forward trade for each agent signal on the latest closed candle, at the open of the forming candle. One trade per agent
     * per symbol at a time, and a signal candle is acted on once. Returns the trades opened.
     */
    fun open(
        symbol: String,
        signals: List<AgentSignal>,
        agents: Map<String, DeskAgent>,
        signalBarT: Long,
        nextOpen: Double,
        nextBarT: Long,
        nowMs: Long,
        fill: FillQuote? = null
    ): List<ShadowPosition> {
        if (!nextOpen.isFinite() || nextOpen <= 0.0) return emptyList()
        // A live quote can only make the fill worse than the backtester's default, never better.
        val slipPct = maxOf(cfg.slippagePct, fill?.slipPct ?: 0.0)
        val slip = slipPct / 100.0
        val barMs = (nextBarT - signalBarT).coerceAtLeast(1L)
        val fundingPerBar = if (fill == null) 0.0 else fill.fundingPctPer8h * barMs / (8 * 3_600_000.0)
        val opened = ArrayList<ShadowPosition>()
        for (s in signals) {
            if (s.direction == 0) continue
            val params = s.params ?: agents[s.agentId]?.params ?: continue
            val k = key(s.agentId, symbol)
            if (positions.containsKey(k) || lastSignalBar[k] == signalBarT) continue
            lastSignalBar[k] = signalBarT
            val entry = nextOpen * (1 + s.direction * slip)
            val pos = ShadowPosition(
                s.agentId, symbol, s.direction, entry,
                sl = entry * (1 - s.direction * params.slPct / 100.0),
                tp = entry * (1 + s.direction * params.tpPct / 100.0),
                maxBars = params.maxBars, openedAtMs = nowMs, entryBarT = nextBarT, regime = s.regime,
                slipPct = slipPct, fundingPctPerBar = fundingPerBar
            )
            positions[k] = pos
            opened += pos
        }
        return opened
    }

    /** Drops trades of agents that are no longer allowed to trade (suspended or unproven). */
    fun dropInactive(agents: Map<String, DeskAgent>) {
        positions.keys.removeAll { k ->
            val status = agents[k.substringBefore('|')]?.status
            status != AgentStatus.PROBATION && status != AgentStatus.ACTIVE
        }
    }

    fun encode(): String = buildString {
        positions.values.forEach {
            append(listOf("P", it.agentId, it.symbol, it.side, it.entry, it.sl, it.tp, it.maxBars, it.openedAtMs, it.entryBarT, it.regime.name, it.barsHeld, it.lastBarT, it.trailStop, it.bestClose, it.slipPct, it.fundingPctPerBar).joinToString("\t")).append('\n')
        }
        lastSignalBar.forEach { (k, t) -> append(listOf("L", k, t).joinToString("\t")).append('\n') }
    }

    companion object {
        fun decode(text: String?, cfg: BacktestConfig = BacktestConfig()): ShadowBook {
            val book = ShadowBook(cfg)
            if (text.isNullOrBlank()) return book
            text.split('\n').forEach { line ->
                val f = line.split('\t')
                try {
                    when (f[0]) {
                        "P" -> {
                            val p = ShadowPosition(
                                f[1], f[2], f[3].toInt(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble(), f[7].toInt(),
                                f[8].toLong(), f[9].toLong(), MarketRegime.valueOf(f[10]), f[11].toInt(), f[12].toLong(),
                                // Older saves have no trailing state: start unarmed at the entry.
                                trailStop = f.getOrNull(13)?.toDoubleOrNull() ?: Double.NaN,
                                bestClose = f.getOrNull(14)?.toDoubleOrNull() ?: f[4].toDouble(),
                                slipPct = f.getOrNull(15)?.toDoubleOrNull() ?: -1.0,
                                fundingPctPerBar = f.getOrNull(16)?.toDoubleOrNull() ?: 0.0
                            )
                            book.positions[book.key(p.agentId, p.symbol)] = p
                        }
                        "L" -> book.lastSignalBar[f[1]] = f[2].toLong()
                    }
                } catch (_: RuntimeException) {
                    // skip a corrupt line
                }
            }
            return book
        }
    }
}

data class CycleResult(
    val scan: DeskScan,
    val closed: List<Outcome>,
    val opened: List<ShadowPosition>,
    val events: List<DeskEvent>
)

/** One pass of the desk for one symbol: finish trades, judge agents, read the regime and signals, open new trades. */
object DeskCycle {
    /**
     * [candles] must include the still-forming last candle: it is used only for its open price. Signals are computed on the
     * closed candles before it, so a signal never uses a price that can still change.
     */
    fun step(
        desk: TradingDesk, book: ShadowBook, symbol: String, candles: Series, nowMs: Long,
        departments: Set<Department> = Department.values().toSet(), fill: FillQuote? = null
    ): CycleResult? {
        if (candles.size < 3) return null
        val closed = candles.slice(0, candles.size - 1)
        val events = ArrayList<DeskEvent>()
        val outcomes = book.resolve(symbol, closed)
        for (o in outcomes) desk.record(o, nowMs)?.let { events += it }
        val agents = desk.agents().associateBy { it.id }
        book.dropInactive(agents)
        val scan = desk.scan(symbol, closed, nowMs)
        val last = candles.size - 1
        val opened = book.open(symbol, scan.signals.filter { it.department in departments }, agents, closed.t[closed.size - 1], candles.o[last], candles.t[last], nowMs, fill)
        return CycleResult(scan, outcomes, opened, events)
    }
}
