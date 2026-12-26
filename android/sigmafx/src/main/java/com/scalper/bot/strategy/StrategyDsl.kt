package com.scalper.bot.strategy

/**
 * Strategies written by the agents are DATA in this small language, not executable code.
 * That keeps "agents write strategy logic that runs automatically" while making it impossible for
 * a generated strategy to touch keys, the network, the file system, or the risk guard.
 */
sealed interface Operand
object Close : Operand { override fun toString() = "Close" }
data class Ema(val n: Int) : Operand
data class Sma(val n: Int) : Operand
data class Rsi(val n: Int) : Operand
data class Roc(val n: Int) : Operand
data class AtrPct(val n: Int) : Operand
data class Const(val x: Double) : Operand

enum class Op { GT, LT, CROSS_ABOVE, CROSS_BELOW }

data class Condition(val left: Operand, val op: Op, val right: Operand)

data class StrategySpec(
    val id: String,
    val family: String,
    val longEntry: List<Condition>,   // all must hold (AND)
    val shortEntry: List<Condition>,
    val tpPct: Double,                // take-profit, % of entry price
    val slPct: Double,                // stop-loss, % of entry price (mandatory)
    val maxBars: Int                  // time stop
)

object StrategyValidator {
    const val MAX_CONDITIONS = 4

    fun validate(spec: StrategySpec, maxSlPct: Double = 2.0): List<String> {
        val e = mutableListOf<String>()
        if (spec.id.isBlank()) e += "id required"
        if (spec.longEntry.isEmpty() && spec.shortEntry.isEmpty()) e += "needs at least one entry rule"
        if (spec.longEntry.size > MAX_CONDITIONS || spec.shortEntry.size > MAX_CONDITIONS) e += "too many conditions"
        if (!(spec.slPct > 0.0 && spec.slPct <= maxSlPct)) e += "stop-loss must be in (0, $maxSlPct]%"
        if (!(spec.tpPct > 0.0)) e += "take-profit must be > 0"
        if (spec.slPct > 0.0 && spec.tpPct / spec.slPct < 1.0) e += "reward-to-risk must be >= 1"
        if (spec.maxBars !in 1..500) e += "maxBars must be 1..500"
        (spec.longEntry + spec.shortEntry).forEach { c ->
            listOf(c.left, c.right).forEach { o ->
                when (o) {
                    is Ema -> if (o.n !in 2..200) e += "EMA period out of range"
                    is Sma -> if (o.n !in 2..200) e += "SMA period out of range"
                    is Rsi -> if (o.n !in 2..100) e += "RSI period out of range"
                    is Roc -> if (o.n !in 1..100) e += "ROC period out of range"
                    is AtrPct -> if (o.n !in 2..100) e += "ATR period out of range"
                    is Const -> if (o.x.isNaN() || o.x.isInfinite()) e += "constant must be finite"
                    Close -> {}
                }
            }
        }
        return e
    }

    fun describe(spec: StrategySpec): String =
        "${spec.id} [TP ${fmt(spec.tpPct)}% / SL ${fmt(spec.slPct)}% / ${spec.maxBars} bars]"

    private fun fmt(d: Double) = String.format("%.2f", d)
}

/** Evaluates a spec against a series. A signal at bar i uses only data up to and including bar i. */
class CompiledStrategy(val spec: StrategySpec, private val s: Series) {
    private val cache = HashMap<Operand, DoubleArray>()

    private fun series(o: Operand): DoubleArray = cache.getOrPut(o) {
        when (o) {
            Close -> s.c
            is Ema -> Indicators.ema(s.c, o.n)
            is Sma -> Indicators.sma(s.c, o.n)
            is Rsi -> Indicators.rsi(s.c, o.n)
            is Roc -> Indicators.roc(s.c, o.n)
            is AtrPct -> {
                val a = Indicators.atr(s.h, s.l, s.c, o.n)
                DoubleArray(a.size) { i -> if (s.c[i] != 0.0) a[i] / s.c[i] * 100.0 else Double.NaN }
            }
            is Const -> DoubleArray(s.size) { o.x }
        }
    }

    private fun holds(c: Condition, i: Int): Boolean {
        val a = series(c.left)[i]
        val b = series(c.right)[i]
        if (a.isNaN() || b.isNaN()) return false
        return when (c.op) {
            Op.GT -> a > b
            Op.LT -> a < b
            Op.CROSS_ABOVE, Op.CROSS_BELOW -> {
                if (i < 1) return false
                val pa = series(c.left)[i - 1]
                val pb = series(c.right)[i - 1]
                if (pa.isNaN() || pb.isNaN()) return false
                if (c.op == Op.CROSS_ABOVE) pa <= pb && a > b else pa >= pb && a < b
            }
        }
    }

    /** +1 long, -1 short, 0 none (also 0 when both sides fire, which is ambiguous). */
    fun signalAt(i: Int): Int {
        if (i < 0 || i >= s.size) return 0
        val l = spec.longEntry.isNotEmpty() && spec.longEntry.all { holds(it, i) }
        val sh = spec.shortEntry.isNotEmpty() && spec.shortEntry.all { holds(it, i) }
        return if (l == sh) 0 else if (l) 1 else -1
    }
}
