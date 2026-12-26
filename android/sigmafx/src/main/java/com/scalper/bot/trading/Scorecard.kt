package com.scalper.bot.trading

import java.util.Locale

/** One closed department trade. [netPct] is the price move in the trade's favour after estimated costs. */
data class DeptTrade(
    val atMs: Long,
    val dept: TradingDept,
    val symbol: String,
    val live: Boolean,
    val netPct: Double,
    val tags: List<String>,
    val session: String
)

data class TradeStats(val trades: Int, val wins: Int, val netPct: Double, val grossWin: Double, val grossLoss: Double, val maxDrawdownPct: Double) {
    val winRatePct: Double get() = if (trades == 0) 0.0 else wins * 100.0 / trades
    /** Null until there is a losing trade. */
    val profitFactor: Double? get() = if (grossLoss > 0.0) grossWin / grossLoss else null
    val averagePct: Double get() = if (trades == 0) 0.0 else netPct / trades

    fun describe(): String = if (trades == 0) "no trades" else String.format(
        Locale.US, "%d tr | WR %.0f%% | PF %s | net %+.2f%% | DD %.2f%%", trades, winRatePct,
        profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-", netPct, maxDrawdownPct
    )

    companion object {
        fun of(netPcts: List<Double>): TradeStats {
            var wins = 0; var net = 0.0; var gw = 0.0; var gl = 0.0; var peak = 0.0; var dd = 0.0
            for (v in netPcts) {
                if (v > 0.0) { wins++; gw += v } else gl -= v
                net += v
                peak = maxOf(peak, net)
                dd = maxOf(dd, peak - net)
            }
            return TradeStats(netPcts.size, wins, net, gw, gl, dd)
        }
    }
}

data class GateVerdict(val promoted: Boolean, val reason: String)

/** Decides whether a pair has earned real-money trading in a department. Pure Kotlin. */
object PromotionGate {
    const val MIN_FORWARD_TRADES = 20
    const val MIN_PROFIT_FACTOR = 1.2
    const val MAX_DRAWDOWN_PCT = 8.0
    const val RECENT = 10
    const val LIVE_RECENT = 8

    fun judge(trades: List<DeptTrade>, dept: TradingDept, symbol: String): GateVerdict {
        val mine = trades.filter { it.dept == dept && it.symbol == symbol }.sortedBy { it.atMs }
        val liveTrades = mine.filter { it.live }
        if (liveTrades.size >= LIVE_RECENT && liveTrades.takeLast(LIVE_RECENT).sumOf { it.netPct } < 0.0) {
            // Demotion lasts until enough new trades prove the pair again.
            val since = liveTrades.last().atMs
            val fresh = mine.filter { it.atMs > since }
            if (fresh.size < MIN_FORWARD_TRADES) return GateVerdict(false, "demoted: last $LIVE_RECENT Live trades lost money (${fresh.size}/$MIN_FORWARD_TRADES new trades)")
            return judgeForward(fresh)
        }
        return judgeForward(mine)
    }

    /** Why [symbol] may not place Live orders in [dept], or null when it may. */
    @Suppress("UNUSED_PARAMETER")
    fun liveRefusal(trades: List<DeptTrade>, dept: TradingDept, symbol: String, requirePromotion: Boolean = true): String? {
        // One standard for every department and pair: [requirePromotion] is kept for old callers and no longer relaxes it.
        RejectedRegistry.blocked(RejectedRegistry.pairKey(dept, symbol), live = true)?.let { return "rejected: ${it.reason}; release it on the Trade screen to re-review" }
        val verdict = judge(trades, dept, symbol)
        if (!verdict.promoted) return verdict.reason
        // Repeatable profit means more than luck: history, unseen data, ordinary modeled costs, market regimes and forward results must agree.
        return ValidationRegistry.refusal(trades, dept, symbol, System.currentTimeMillis())
    }

    private fun judgeForward(trades: List<DeptTrade>): GateVerdict {
        if (trades.size < MIN_FORWARD_TRADES) return GateVerdict(false, "${trades.size}/$MIN_FORWARD_TRADES trades")
        val window = trades.takeLast(60)
        val s = TradeStats.of(window.map { it.netPct })
        if (s.netPct <= 0.0) return GateVerdict(false, "results are not profitable")
        val pf = s.profitFactor
        if (pf != null && pf < MIN_PROFIT_FACTOR) return GateVerdict(false, "profit factor ${String.format(Locale.US, "%.2f", pf)} is below $MIN_PROFIT_FACTOR")
        if (s.maxDrawdownPct > MAX_DRAWDOWN_PCT) return GateVerdict(false, "drawdown ${String.format(Locale.US, "%.1f", s.maxDrawdownPct)}% is too deep")
        if (window.takeLast(RECENT).sumOf { it.netPct } <= 0.0) return GateVerdict(false, "the last $RECENT trades are not profitable")
        return GateVerdict(true, "promoted: ${s.describe()}")
    }
}

/** Which signal inputs help or hurt. An input is paused while the trades that used it keep losing. */
object TagScorecard {
    const val MIN_TRADES = 30
    const val PAUSE_AVERAGE_PCT = -0.05
    const val WINDOW = 80
    /** Context inputs that are required for a setup and therefore never paused. */
    private val PROTECTED = setOf("htf_bias", "liquidity_sweep", "bos", "choch", "htf_liquidity_sweep", "session_sweep", "fvg_retest", "order_block")

    fun stats(trades: List<DeptTrade>, dept: TradingDept): Map<String, TradeStats> {
        val mine = trades.filter { it.dept == dept }.sortedBy { it.atMs }
        return mine.flatMap { it.tags }.distinct().associateWith { tag ->
            TradeStats.of(mine.filter { tag in it.tags }.takeLast(WINDOW).map { it.netPct })
        }
    }

    /** Paused inputs stop adding score. Only trades from the last 30 days count, so a paused input gets another chance later. */
    fun paused(trades: List<DeptTrade>, dept: TradingDept, nowMs: Long): Set<String> =
        stats(trades.filter { nowMs - it.atMs <= 30L * 86_400_000L }, dept)
            .filter { (tag, s) -> tag !in PROTECTED && s.trades >= MIN_TRADES && s.averagePct <= PAUSE_AVERAGE_PCT }.keys
}

object DeptTradeCodec {
    fun encode(t: DeptTrade): String =
        listOf(t.atMs, t.dept.name, t.symbol, t.live, t.netPct, t.tags.joinToString("+"), t.session.replace('\t', ' ')).joinToString("\t")

    fun decode(line: String): DeptTrade? = try {
        val f = line.split('\t')
        DeptTrade(f[0].toLong(), TradingDept.valueOf(f[1]), f[2], f[3].toBooleanStrict(), f[4].toDouble(), f[5].split('+').filter { it.isNotEmpty() }, f[6])
    } catch (_: RuntimeException) {
        null
    }

    /** Strategy id carried on positions and Live ledger entries: "DEPT:DAY:botId:tag+tag". */
    fun strategyId(dept: TradingDept, botId: String, tags: List<String>): String = "DEPT:${dept.name}:$botId:${tags.joinToString("+")}"

    fun parseStrategyId(id: String?): Pair<TradingDept, List<String>>? {
        if (id == null) return null
        val plain = id.removePrefix(PureStrategyIds.PREFIX)
        fun tags(text: String) = text.split('+').filter { it.isNotEmpty() }
        if (plain.startsWith("DEPT:")) {
            val parts = plain.split(':')
            val dept = TradingDept.values().firstOrNull { it.name == parts.getOrNull(1) } ?: return null
            return dept to if (parts.size >= 4) tags(parts[3]) else emptyList()
        }
        // Pure Test ids: "<department>_<botId>_tag+tag".
        for (dept in TradingDept.values()) {
            val bots = if (dept == TradingDept.DAY) DayTradingBotPersona.values().map { it.botId } else listOf("scalping")
            for (bot in bots) {
                val prefix = "${dept.name.lowercase(Locale.US)}_${bot}_"
                if (plain.startsWith(prefix)) return dept to tags(plain.removePrefix(prefix))
            }
        }
        return null
    }
}

data class HeatCell(val trades: Int, val averagePct: Double)

/** Average net result for each pair in each session. */
object Heatmap {
    fun cells(trades: List<DeptTrade>): Map<Pair<String, String>, HeatCell> =
        trades.groupBy { it.symbol to it.session }.mapValues { (_, list) -> HeatCell(list.size, list.sumOf { it.netPct } / list.size) }
}

internal object PureStrategyIds { const val PREFIX = "PURE:" }
