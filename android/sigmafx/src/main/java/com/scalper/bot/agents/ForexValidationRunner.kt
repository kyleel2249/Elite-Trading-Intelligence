package com.scalper.bot.agents

import com.scalper.bot.data.MarketRepository
import com.scalper.bot.strategy.Series
import com.scalper.bot.trading.BacktestData
import com.scalper.bot.trading.DayTradingSquad
import com.scalper.bot.trading.ForexBacktestReport
import com.scalper.bot.trading.ForexBacktester
import com.scalper.bot.trading.ForexRegimeCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ForexForwardTestReport(
    val symbol: String, val observedAt: Long, val session: String?,
    val status: String, val note: String, val botAssessments: List<com.scalper.bot.trading.DayBotAssessment>,
    val h1Bars: Int, val m5Bars: Int,
    val researchCandidate: ForexRegimeCandidate? = null
)

/** Runs each supported Forex pair independently. Missing feeds are reported, never replaced with synthetic history. */
object ForexValidationRunner {
    /** The dedicated contract is the only pair eligible for research and forward validation. */
    fun selectedForexPairs(): List<String> = listOf("GBPUSDUSDT")
    fun backtestPairs(): List<String> = selectedForexPairs()
    private fun stillSelected(pair: String): Boolean = pair == "GBPUSDUSDT"

    /** Replays the H4/H1/M5 strategy per pair on long history, open-market entries in every session, as it trades. */
    suspend fun backtestAll(onProgress: (String, List<ForexBacktestReport>) -> Unit = { _, _ -> }): List<ForexBacktestReport> {
        val out = ArrayList<ForexBacktestReport>()
        for (pair in backtestPairs()) {
            if (!stillSelected(pair)) continue
            onProgress(pair, out.toList())
            if (!stillSelected(pair)) continue
            val h1 = BacktestData.perpetual(pair, "1h", BacktestData.FOREX_H1_BARS)
            if (!stillSelected(pair)) continue
            val m5 = BacktestData.perpetual(pair, "5m", BacktestData.FOREX_M5_BARS)
            if (h1.isEmpty() || m5.isEmpty()) {
                val empty = ForexBacktestReport(pair, h1.size, m5.size, emptyList(), 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0,
                    h1.firstOrNull()?.t ?: 0L, m5.lastOrNull()?.t ?: 0L, "DATA_UNAVAILABLE")
                out += empty
            } else {
                out += withContext(Dispatchers.Default) { ForexBacktester.run(pair, h1, m5, sessionsOnly = true, roundTripCostPct = ForexBacktester.ROUND_TRIP_COST_PCT) }
            }
        }
        return out
    }

    suspend fun forwardTestAll(): List<ForexForwardTestReport> {
        val now = System.currentTimeMillis()
        val session = SessionRuntime.current()?.name
        val out = ArrayList<ForexForwardTestReport>()
        for (pair in selectedForexPairs()) {
            if (!stillSelected(pair)) continue
            val h1 = MarketRepository.klines(pair, com.scalper.bot.trading.ExchangePolicy.LABEL, "1h", 420)
            if (!stillSelected(pair)) continue
            val m5 = MarketRepository.klines(pair, com.scalper.bot.trading.ExchangePolicy.LABEL, "5m", 300)
            if (h1.isEmpty() || m5.isEmpty()) {
                out += ForexForwardTestReport(pair, now, session, "DATA_UNAVAILABLE",
                    "Validated live FX data unavailable; no synthetic candles used.", emptyList(), h1.size, m5.size)
                continue
            }
            val h1Series = Series.from(h1)
            val m5Series = Series.from(m5)
            val decision = DayTradingSquad.evaluateForex(pair, h1Series, m5Series)
            val researchCandidate: ForexRegimeCandidate? = null
            val status = when {
                decision.signal != null -> "SIGNAL_REQUIRES_SESSION_AND_SERVER_APPROVAL"
                else -> "WAITING"
            }
            val note = decision.note
            out += ForexForwardTestReport(pair, now, session, status, note, decision.botAssessments, h1.size, m5.size, researchCandidate)
        }
        return out
    }
}
