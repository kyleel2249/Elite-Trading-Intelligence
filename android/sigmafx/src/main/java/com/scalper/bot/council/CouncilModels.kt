package com.scalper.bot.council

import com.scalper.bot.trading.TradingDept

/** The seats of the council. Each member judges only its own evidence. */
enum class CouncilMember(val title: String, val responsibility: String) {
    TRADE_AUDITOR("Trade Auditor", "Grades every closed trade and flags broken process"),
    DECISION_AUDITOR("Decision Auditor", "Reviews approvals, disapprovals and recurring blockers"),
    FORWARD_TESTER("Forward Tester", "Judges results on live candles"),
    LIVE_AUDITOR("Live Auditor", "Judges real-money results"),
    BACKTESTER("Backtester", "Replays each department pair on recent closed candles"),
    RISK_OFFICER("Risk Officer", "Watches drawdown and losing streaks"),
    EXECUTION_OFFICER("Execution Officer", "Watches rejected and unconfirmed orders"),
    CHAIR("Chair", "Reconciles the votes into one ruling per strategy")
}

enum class Vote { SUPPORT, OPPOSE, ABSTAIN }

/** What the chair allows in Live. Rulings only ever tighten the existing gates. */
enum class Ruling(val label: String, val liveSizeFactor: Double) {
    APPROVED("Approved", 1.0),
    OBSERVE("Observe: not enough evidence", 1.0),
    PROBATION("Probation", 1.0),
    BENCHED("Benched", 1.0)
}

data class MemberVote(val member: CouncilMember, val vote: Vote, val evidence: String)

data class StrategyRuling(
    val subject: String,
    val ruling: Ruling,
    val previous: Ruling?,
    val reason: String,
    val votes: List<MemberVote>,
    /** When the current bench started; only trades after it can earn the way back. */
    val benchedAtMs: Long? = null
) {
    val changed: Boolean get() = previous != ruling
    val disputed: Boolean get() = votes.any { it.vote == Vote.SUPPORT } && votes.any { it.vote == Vote.OPPOSE }
}

/** One closed trade as the council sees it, whichever book recorded it. */
data class CouncilTrade(
    val atMs: Long,
    val subject: String,
    val symbol: String,
    val live: Boolean,
    val netPct: Double,
    val session: String,
    /** Process faults found on the record, empty when the trade followed the rules. */
    val faults: List<String> = emptyList(),
    /** Analyst name to stance (SUPPORT, OPPOSE, ABSTAIN) at entry. */
    val panel: Map<String, String> = emptyMap()
)

enum class DecisionKind { APPROVED, REJECTED, UNRESOLVED }

data class CouncilDecision(val atMs: Long, val symbol: String, val kind: DecisionKind, val reason: String, val live: Boolean)

data class CouncilBacktest(val subject: String, val netPcts: List<Double>)

data class ActionItem(val key: String, val owner: CouncilMember, val text: String, val sessionsOpen: Int)

data class SessionScore(val endMs: Long, val liveNetPct: Double, val liveTrades: Int)

data class CouncilState(
    val rulings: Map<String, StrategyRuling> = emptyMap(),
    val actions: List<ActionItem> = emptyList(),
    val scores: List<SessionScore> = emptyList(),
    /** End of the last scheduled review, so no trade is skipped or reviewed twice. */
    val reviewedToMs: Long = 0L
)

data class CouncilInput(
    val title: String,
    val fromMs: Long,
    val toMs: Long,
    /** Whole history up to [toMs]; the session slice is taken from it. */
    val trades: List<CouncilTrade>,
    val decisions: List<CouncilDecision>,
    val backtests: List<CouncilBacktest>,
    val notes: List<String> = emptyList()
)

data class CouncilMinutes(val title: String, val atMs: Long, val lines: List<String>, val rulings: List<StrategyRuling>)

object CouncilSubjects {
    fun department(dept: TradingDept, symbol: String) = "DEPT:${dept.name}:$symbol"
    fun strategy(strategyId: String, symbol: String) = "STRAT:$strategyId:$symbol"

    /** The subject an order belongs to, from the strategy id it carries. */
    fun of(strategyId: String, symbol: String): String =
        if (strategyId.startsWith("DEPT:")) TradingDept.values().firstOrNull { strategyId.startsWith("DEPT:${it.name}:") }
            ?.let { department(it, symbol) } ?: strategy(strategyId, symbol)
        else strategy(strategyId, symbol)
}
