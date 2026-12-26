package com.scalper.bot.agents

import com.scalper.bot.strategy.AtrPct
import com.scalper.bot.strategy.BacktestConfig
import com.scalper.bot.strategy.Backtester
import com.scalper.bot.strategy.CompiledStrategy
import com.scalper.bot.strategy.Condition
import com.scalper.bot.strategy.Const
import com.scalper.bot.strategy.Ema
import com.scalper.bot.strategy.Operand
import com.scalper.bot.strategy.Roc
import com.scalper.bot.strategy.Rsi
import com.scalper.bot.strategy.Series
import com.scalper.bot.strategy.Sma
import com.scalper.bot.strategy.StrategySpec
import com.scalper.bot.strategy.StrategyValidator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class LosingTrade(val entryIdx: Int, val timeMs: Long, val side: String, val pct: Double, val exit: String)

data class CriticChange(
    val parentId: String,
    val newSpec: StrategySpec,
    val ruleDescription: String,
    val before: String,
    val after: String,
    val targeted: List<LosingTrade>,
    val avoidedLosers: Int,
    val pfBefore: Double,
    val pfAfter: Double,
    /** Actual losing trades (Live) the original rules signalled that the rewrite would not have taken. */
    val realLossesAvoided: Int = 0
)

/**
 * Critic: strategy research, failure diagnosis and independent validation.
 * Backtests use the live exit model (structural stop-loss, profit-lock trailing stop, TP, TIME in profit or liquidation).
 * Finds the exact losing trades on DESIGN data (in-sample slice only, so out-of-sample and sealed data stay clean),
 * then rewrites exactly ONE entry rule if that measurably avoids losers without giving up profit or safety.
 */
data class CriticHypothesis(val id: String, val title: String, val falsificationTest: String)

object Critic {
    /** Hard cap on candidate rewrites generated during one independent audit. */
    const val MAX_HYPOTHESIS_EXPERIMENTS = 3
    fun competingHypotheses(): List<CriticHypothesis> = listOf(
        CriticHypothesis("H1","False breakout / failed liquidity reclaim","Compare sweep depth, reclaim close and follow-through against matched winners."),
        CriticHypothesis("H2","Wrong market regime","Re-segment trend, range and volatility regimes without tuning indicators."),
        CriticHypothesis("H3","Countertrend or poor 15m timing","Compare aligned and counter-bias entries with identical costs."),
        CriticHypothesis("H4","Weak CVD/tape confirmation","Ablate CVD and tape aggression independently and jointly."),
        CriticHypothesis("H5","Execution friction / exit management","Replay spread and slippage; with the structural stop, check how often the trade never reached the 0.5R trailing-arm point and ended on TIME or liquidation.")
    )
    data class Slot(val long: Boolean, val index: Int)

    fun slots(spec: StrategySpec): List<Slot> =
        spec.longEntry.indices.map { Slot(true, it) } + spec.shortEntry.indices.map { Slot(false, it) }

    fun ruleOf(spec: StrategySpec, slot: Slot): Condition = if (slot.long) spec.longEntry[slot.index] else spec.shortEntry[slot.index]

    fun replace(spec: StrategySpec, slot: Slot, c: Condition, newId: String): StrategySpec =
        if (slot.long) spec.copy(id = newId, longEntry = spec.longEntry.toMutableList().also { it[slot.index] = c })
        else spec.copy(id = newId, shortEntry = spec.shortEntry.toMutableList().also { it[slot.index] = c })

    private fun scale(o: Operand, factor: Double): Operand? {
        fun n(v: Int) = (v * factor).roundToInt()
        return when (o) {
            is Ema -> Ema(n(o.n)).takeIf { it.n in 2..200 && it.n != o.n }
            is Sma -> Sma(n(o.n)).takeIf { it.n in 2..200 && it.n != o.n }
            is Rsi -> Rsi(n(o.n)).takeIf { it.n in 2..100 && it.n != o.n }
            is Roc -> Roc(n(o.n)).takeIf { it.n in 1..100 && it.n != o.n }
            is AtrPct -> AtrPct(n(o.n)).takeIf { it.n in 2..100 && it.n != o.n }
            else -> null
        }
    }

    /** Alternatives for ONE rule: shifted thresholds and slower/faster periods. Everything else in the strategy is untouched. */
    fun rewrites(c: Condition): List<Condition> {
        val out = ArrayList<Condition>()
        val r = c.right
        if (r is Const) {
            val step = if (c.left is Rsi) 5.0 else max(0.05, abs(r.x) * 0.25)
            out += c.copy(right = Const(r.x + step))
            out += c.copy(right = Const(r.x - step))
        }
        for (f in listOf(1.5, 0.67)) {
            scale(c.left, f)?.let { out += c.copy(left = it) }
            scale(c.right, f)?.let { out += c.copy(right = it) }
        }
        return out.distinctBy { it.toString() }.take(3)
    }

    fun rewrite(
        design: Series,
        spec: StrategySpec,
        cfg: BacktestConfig,
        isEnd: Int,
        ledger: HypothesisLedger,
        symbol: String,
        regime: String,
        nowMs: Long,
        /** Entry times of actual losing trades on this pair. */
        realLossTimes: List<Long> = emptyList(),
        /** Receives every variant that was considered and thrown away, with the reason. */
        rejected: ((String) -> Unit)? = null
    ): CriticChange? {
        val base = Backtester.run(design, spec, cfg, 0, isEnd)
        val losers = base.records.filter { it.pct < 0 }.sortedBy { it.pct }.take(10)
        if (losers.isEmpty() || base.trades < 8) return null
        val loserEntries = losers.map { it.entryIdx }.toSet()
        // The last candle that had closed when each real trade was opened.
        val realBars = realLossTimes.mapNotNull { at -> design.t.indexOfLast { it < at }.takeIf { it > 0 && it < design.size - 1 } }.distinct()
        val original = CompiledStrategy(spec, design)
        val realSignalled = realBars.filter { original.signalAt(it) != 0 }
        var best: CriticChange? = null
        var bestScore = 0.0
        var experiments = 0
        slotLoop@ for (slot in slots(spec)) {
            val old = ruleOf(spec, slot)
            for (alt in rewrites(old)) {
                if (experiments >= MAX_HYPOTHESIS_EXPERIMENTS) break@slotLoop
                experiments++
                val id = "${spec.id}~${if (slot.long) "L" else "S"}${slot.index}:${alt.hashCode().toUInt().toString(16)}"
                val cand = replace(spec, slot, alt, id)
                if (StrategyValidator.validate(cand).isNotEmpty()) continue
                val label = "${if (slot.long) "long" else "short"} rule #${slot.index + 1}: $old -> $alt"
                if (ledger.isKnownBad(cand, symbol, regime, nowMs) != null) {
                    rejected?.invoke("$label | already in the Hypothesis Ledger")
                    continue
                }
                val r = Backtester.run(design, cand, cfg, 0, isEnd)
                val kept = r.records.map { it.entryIdx }.toSet()
                val avoided = loserEntries.count { it !in kept }
                val ok = r.trades >= max(8, (0.6 * base.trades).toInt()) &&
                    r.profitFactor > base.profitFactor * 1.05 &&
                    r.netPct >= base.netPct * 0.9 &&
                    r.maxDrawdownPct <= base.maxDrawdownPct &&
                    avoided >= 1
                if (!ok) {
                    rejected?.invoke("$label | trades ${r.trades} (was ${base.trades}), PF ${"%.2f".format(r.profitFactor)} (was ${"%.2f".format(base.profitFactor)}), " +
                        "net ${"%.2f".format(r.netPct)}% (was ${"%.2f".format(base.netPct)}%), drawdown ${"%.2f".format(r.maxDrawdownPct)}%, losers avoided $avoided")
                    continue
                }
                val compiled = CompiledStrategy(cand, design)
                val realAvoided = realSignalled.count { compiled.signalAt(it) == 0 }
                val score = (r.profitFactor - base.profitFactor) + 0.1 * avoided + 0.25 * realAvoided
                if (score > bestScore) {
                    bestScore = score
                    best = CriticChange(
                        parentId = spec.id, newSpec = cand,
                        ruleDescription = "${if (slot.long) "long" else "short"} rule #${slot.index + 1}",
                        before = old.toString(), after = alt.toString(),
                        targeted = losers.map { LosingTrade(it.entryIdx, design.t[it.entryIdx], if (it.side > 0) "LONG" else "SHORT", it.pct, it.exitReason) },
                        avoidedLosers = avoided, pfBefore = base.profitFactor, pfAfter = r.profitFactor, realLossesAvoided = realAvoided
                    )
                }
            }
        }
        return best
    }
}
