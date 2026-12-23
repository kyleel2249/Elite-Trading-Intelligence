package com.sigmael.bot.domain

enum class AnalysisStatus { READY, INSUFFICIENT_DATA, STALE_DATA, TIMEFRAME_MISMATCH, SYMBOL_MISMATCH, PROVIDER_MISMATCH }

data class MultiTimeframeDecision(
    val status: AnalysisStatus,
    val symbol: String,
    val direction: StrategySignal,
    val higherTimeframe: StrategyDecision?,
    val middleTimeframe: StrategyDecision?,
    val entryTimeframe: StrategyDecision?,
    val rationale: String,
    val evaluatedAtMillis: Long,
    val executionEligible: Boolean = false
)

/**
 * Read-only three-timeframe confirmation. Higher timeframe sets bias,
 * middle timeframe confirms alignment, and lower timeframe provides timing.
 * All snapshots must be fresh, same-symbol, same-provider, and ordered HTF->MTF->LTF.
 */
object MultiTimeframeEngine {
    fun evaluate(
        higher: MarketSnapshot,
        middle: MarketSnapshot,
        entry: MarketSnapshot,
        nowMillis: Long,
        parameters: StrategyParameters = StrategyParameters()
    ): MultiTimeframeDecision {
        fun result(status: AnalysisStatus, reason: String) = MultiTimeframeDecision(
            status, higher.symbol, StrategySignal.FLAT, null, null, null, reason, nowMillis
        )
        val snapshots = listOf(higher, middle, entry)
        if (snapshots.any { !it.isFresh(nowMillis) }) return result(AnalysisStatus.STALE_DATA, "One or more timeframe snapshots are stale or have invalid timestamps.")
        if (snapshots.any { it.symbol != higher.symbol }) return result(AnalysisStatus.SYMBOL_MISMATCH, "Timeframe snapshots must refer to the same instrument.")
        if (snapshots.any { it.provider != higher.provider }) return result(AnalysisStatus.PROVIDER_MISMATCH, "Timeframe snapshots must come from the same market-data provider.")
        if (snapshots.map { it.timeframe } != listOf("4h", "1h", "5m")) return result(AnalysisStatus.TIMEFRAME_MISMATCH, "Expected ordered H4, H1 and M5 snapshots.")
        if (snapshots.any { it.bars.size < parameters.slowEmaPeriod + 1 }) return result(AnalysisStatus.INSUFFICIENT_DATA, "Insufficient completed candles in at least one timeframe.")
        val h = StrategyEngine.evaluate(higher.bars, parameters)
        val m = StrategyEngine.evaluate(middle.bars, parameters)
        val l = StrategyEngine.evaluate(entry.bars, parameters)
        val direction = when {
            h.signal == StrategySignal.LONG && m.signal == StrategySignal.LONG && l.signal == StrategySignal.LONG -> StrategySignal.LONG
            h.signal == StrategySignal.SHORT && m.signal == StrategySignal.SHORT && l.signal == StrategySignal.SHORT -> StrategySignal.SHORT
            else -> StrategySignal.FLAT
        }
        val reason = when (direction) {
            StrategySignal.LONG -> "H4 bullish bias, H1 confirmation and M5 entry alignment."
            StrategySignal.SHORT -> "H4 bearish bias, H1 confirmation and M5 entry alignment."
            StrategySignal.FLAT -> "Timeframes are not fully aligned; no directional setup."
        }
        return MultiTimeframeDecision(AnalysisStatus.READY, higher.symbol, direction, h, m, l, reason, nowMillis)
    }
}
