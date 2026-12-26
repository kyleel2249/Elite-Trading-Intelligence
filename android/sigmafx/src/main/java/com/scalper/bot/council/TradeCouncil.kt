package com.scalper.bot.council

import com.scalper.bot.trading.TradeStats
import java.util.Locale

/**
 * The session council. Pure Kotlin and deterministic: every vote is computed from recorded trades, decisions and
 * backtests, so the same evidence always produces the same ruling and nothing is invented.
 */
object TradeCouncil {
    const val MIN_FORWARD = 12
    const val MIN_LIVE = 5
    const val LIVE_WINDOW = 8
    const val FORWARD_WINDOW = 40
    const val MIN_BACKTEST = 10
    const val RISK_WINDOW = 20
    const val RISK_DRAWDOWN_PCT = 6.0
    const val RISK_CALM_PCT = 3.0
    const val RISK_STREAK = 4
    const val EXECUTION_FAILURES = 3
    const val RECURRING_BLOCK = 5
    private const val KEEP_SCORES = 60

    private fun num(v: Double) = String.format(Locale.US, "%+.2f", v)
    private fun stats(list: List<CouncilTrade>) = TradeStats.of(list.sortedBy { it.atMs }.map { it.netPct })

    private fun judgePerformance(member: CouncilMember, s: TradeStats, minimum: Int, supportPf: Double, opposePf: Double): MemberVote {
        if (s.trades < minimum) return MemberVote(member, Vote.ABSTAIN, "${s.trades}/$minimum trades")
        val pf = s.profitFactor ?: Double.POSITIVE_INFINITY
        val vote = when {
            s.netPct > 0.0 && pf >= supportPf -> Vote.SUPPORT
            s.netPct < 0.0 && pf < opposePf -> Vote.OPPOSE
            else -> Vote.ABSTAIN
        }
        return MemberVote(member, vote, s.describe())
    }

    fun forwardVote(trades: List<CouncilTrade>, sinceMs: Long?): MemberVote = judgePerformance(
        CouncilMember.FORWARD_TESTER,
        stats(trades.filter { (sinceMs == null || it.atMs > sinceMs) }.sortedBy { it.atMs }.takeLast(FORWARD_WINDOW)),
        MIN_FORWARD, 1.2, 0.9
    )

    fun liveVote(trades: List<CouncilTrade>, sinceMs: Long?): MemberVote = judgePerformance(
        CouncilMember.LIVE_AUDITOR,
        stats(trades.filter { it.live && (sinceMs == null || it.atMs > sinceMs) }.sortedBy { it.atMs }.takeLast(LIVE_WINDOW)),
        MIN_LIVE, 1.1, 0.8
    )

    fun backtestVote(report: CouncilBacktest?): MemberVote =
        if (report == null) MemberVote(CouncilMember.BACKTESTER, Vote.ABSTAIN, "no backtest available")
        else judgePerformance(CouncilMember.BACKTESTER, TradeStats.of(report.netPcts), MIN_BACKTEST, 1.1, 0.9)

    fun riskVote(trades: List<CouncilTrade>, sinceMs: Long?): MemberVote {
        val recent = trades.filter { sinceMs == null || it.atMs > sinceMs }.sortedBy { it.atMs }
        val window = recent.takeLast(RISK_WINDOW)
        val dd = stats(window).maxDrawdownPct
        val streak = recent.filter { it.live }.asReversed().takeWhile { it.netPct < 0.0 }.size
        val text = String.format(Locale.US, "drawdown %.2f%% over %d trades, %d Live losses in a row", dd, window.size, streak)
        val vote = when {
            dd > RISK_DRAWDOWN_PCT || streak >= RISK_STREAK -> Vote.OPPOSE
            window.size >= MIN_FORWARD && dd < RISK_CALM_PCT -> Vote.SUPPORT
            else -> Vote.ABSTAIN
        }
        return MemberVote(CouncilMember.RISK_OFFICER, vote, text)
    }

    fun executionVote(symbol: String, decisions: List<CouncilDecision>): MemberVote {
        val live = decisions.filter { it.live && it.symbol == symbol }
        val bad = live.count { it.kind != DecisionKind.APPROVED }
        val text = "$bad of ${live.size} Live order(s) rejected or unconfirmed"
        return MemberVote(CouncilMember.EXECUTION_OFFICER, if (bad >= EXECUTION_FAILURES) Vote.OPPOSE else Vote.ABSTAIN, text)
    }

    /** The chair's reconciliation of the votes with the standing ruling. */
    fun reconcile(subject: String, votes: List<MemberVote>, previous: StrategyRuling?, nowMs: Long): StrategyRuling {
        fun of(m: CouncilMember) = votes.firstOrNull { it.member == m }?.vote ?: Vote.ABSTAIN
        val forward = of(CouncilMember.FORWARD_TESTER)
        val live = of(CouncilMember.LIVE_AUDITOR)
        val backtest = of(CouncilMember.BACKTESTER)
        val opposing = votes.filter { it.vote == Vote.OPPOSE }.map { it.member }
        val performance = opposing.filter { it != CouncilMember.EXECUTION_OFFICER }
        val supports = votes.count { it.vote == Vote.SUPPORT }
        fun out(r: Ruling, why: String) = StrategyRuling(
            subject, r, previous?.ruling, why, votes,
            if (r == Ruling.BENCHED) previous?.takeIf { it.ruling == Ruling.BENCHED }?.benchedAtMs ?: nowMs else null
        )
        if (previous?.ruling == Ruling.BENCHED) {
            // Votes were taken only on evidence recorded since the bench, so old losses cannot be argued twice.
            return if (forward == Vote.SUPPORT && backtest != Vote.OPPOSE && live != Vote.OPPOSE)
                out(Ruling.PROBATION, "new evidence since the bench is profitable")
            else out(Ruling.BENCHED, "stays benched until $MIN_FORWARD new trades are profitable and the backtest does not object")
        }
        val provenByResults = CouncilMember.FORWARD_TESTER in performance || CouncilMember.LIVE_AUDITOR in performance
        if (provenByResults && performance.size >= 2) return out(Ruling.BENCHED, "opposed by ${performance.joinToString { it.title }}")
        if (opposing.isNotEmpty()) return out(Ruling.PROBATION, "objection from ${opposing.joinToString { it.title }}")
        if (forward == Vote.SUPPORT && supports >= 2) return out(Ruling.APPROVED, "profitable forward results with $supports supporting votes")
        if (previous?.ruling == Ruling.PROBATION) return out(Ruling.PROBATION, "not yet enough support to lift probation")
        if (previous?.ruling == Ruling.APPROVED) return out(Ruling.APPROVED, "no objection; approval stands")
        return out(Ruling.OBSERVE, "not enough evidence either way")
    }

    private fun rulingFor(subject: String, trades: List<CouncilTrade>, input: CouncilInput, previous: StrategyRuling?): StrategyRuling {
        val since = previous?.takeIf { it.ruling == Ruling.BENCHED }?.benchedAtMs
        val symbol = subject.substringAfterLast(':')
        val votes = listOf(
            forwardVote(trades, since),
            liveVote(trades, since),
            backtestVote(input.backtests.firstOrNull { it.subject == subject }),
            riskVote(trades, since),
            executionVote(symbol, input.decisions)
        )
        return reconcile(subject, votes, previous, input.toMs)
    }

    /** Stance accuracy per analyst: supporting a winner or opposing a loser counts as right. */
    fun analystScores(trades: List<CouncilTrade>): Map<String, Pair<Int, Int>> {
        val out = sortedMapOf<String, Pair<Int, Int>>()
        for (t in trades) for ((name, stance) in t.panel) {
            val right = when (stance) {
                "SUPPORT" -> t.netPct > 0.0
                "OPPOSE" -> t.netPct <= 0.0
                else -> continue
            }
            val (r, n) = out[name] ?: (0 to 0)
            out[name] = (r + if (right) 1 else 0) to (n + 1)
        }
        return out
    }

    /** Reason text with numbers removed, so repeats of one blocker group together. */
    fun blockerKey(reason: String): String = reason.replace(Regex("[0-9]+([.:][0-9]+)*"), "#").trim().take(90)

    private fun actionsFor(input: CouncilInput, session: List<CouncilTrade>, rulings: List<StrategyRuling>): List<ActionItem> {
        val out = ArrayList<ActionItem>()
        val unresolved = input.decisions.count { it.kind == DecisionKind.UNRESOLVED }
        if (unresolved > 0) out += ActionItem("unresolved", CouncilMember.EXECUTION_OFFICER, "Reconcile $unresolved order(s) with an unknown outcome on Bitget.", 1)
        input.decisions.filter { it.kind == DecisionKind.REJECTED }.groupBy { blockerKey(it.reason) }
            .filter { it.value.size >= RECURRING_BLOCK }.forEach { (key, list) ->
                out += ActionItem("blocker:$key", CouncilMember.DECISION_AUDITOR, "Resolve a recurring blocker (${list.size}x): ${list.last().reason.take(140)}", 1)
            }
        session.filter { it.live }.flatMap { it.faults }.groupBy { it }.forEach { (fault, list) ->
            out += ActionItem("fault:$fault", CouncilMember.TRADE_AUDITOR, "Stop a Live process fault (${list.size}x): $fault.", 1)
        }
        rulings.filter { it.ruling == Ruling.BENCHED }.forEach {
            out += ActionItem("bench:${it.subject}", CouncilMember.FORWARD_TESTER, "Rebuild forward evidence for ${it.subject}.", 1)
        }
        if (rulings.any { it.subject.startsWith("DEPT:") && it.votes.any { v -> v.member == CouncilMember.BACKTESTER && v.evidence == "no backtest available" } }) {
            out += ActionItem("backtest-missing", CouncilMember.BACKTESTER, "Re-run backtests that could not load candles.", 1)
        }
        return out
    }

    fun convene(input: CouncilInput, state: CouncilState, scheduled: Boolean = true): Pair<CouncilState, CouncilMinutes> {
        val known = input.trades.filter { it.atMs <= input.toMs && it.netPct.isFinite() }
        val session = known.filter { it.atMs > input.fromMs }.sortedBy { it.atMs }
        val bySubject = known.groupBy { it.subject }
        val subjects = (bySubject.keys + input.backtests.map { it.subject } + state.rulings.keys).toSortedSet()
        val rulings = subjects.map { rulingFor(it, bySubject[it].orEmpty(), input, state.rulings[it]) }

        val found = actionsFor(input, session, rulings)
        val actions = found.map { a -> a.copy(sessionsOpen = 1 + (state.actions.firstOrNull { it.key == a.key }?.sessionsOpen ?: 0).let { if (scheduled) it else maxOf(0, it - 1) }) }
        val resolved = state.actions.filter { old -> found.none { it.key == old.key } }

        val live = session.filter { it.live }
        val score = SessionScore(input.toMs, live.sumOf { it.netPct }, live.size)
        val scores = if (scheduled) (state.scores + score).takeLast(KEEP_SCORES) else state.scores

        val lines = ArrayList<String>()
        lines += "TRADE COUNCIL - ${input.title}"
        lines += "Objective: consistent profitable trades. Results are evidence, not a promise of future profit."
        lines += ""
        lines += "OBJECTIVE SCOREBOARD"
        lines += "This review: ${live.size} trade(s) ${num(score.liveNetPct)}% (net price move after costs)"
        val recent = scores.takeLast(10)
        lines += "Last ${recent.size} session(s): profitable in ${recent.count { it.liveTrades > 0 && it.liveNetPct > 0 }}/${recent.count { it.liveTrades > 0 }} traded"
        lines += ""
        lines += "${CouncilMember.TRADE_AUDITOR.title.uppercase(Locale.US)} - EVERY TRADE (${session.size})"
        session.forEach { t ->
            val grade = when {
                t.faults.isNotEmpty() -> "PROCESS FAULT: ${t.faults.joinToString()}"
                t.netPct > 0.0 -> "win, process followed"
                else -> "loss within process"
            }
            lines += "LIVE ${t.subject} ${num(t.netPct)}% ${t.session} - $grade"
        }
        lines += ""
        lines += "${CouncilMember.DECISION_AUDITOR.title.uppercase(Locale.US)} - APPROVALS AND DISAPPROVALS"
        lines += "Approved ${input.decisions.count { it.kind == DecisionKind.APPROVED }}, disapproved ${input.decisions.count { it.kind == DecisionKind.REJECTED }}, unconfirmed ${input.decisions.count { it.kind == DecisionKind.UNRESOLVED }}"
        input.decisions.groupBy { it.kind to blockerKey(it.reason) }.values.sortedByDescending { it.size }.take(25).forEach { g ->
            lines += "${g.first().kind} x${g.size}: ${g.last().symbol} ${g.last().reason.take(160)}"
        }
        val analysts = analystScores(known)
        if (analysts.isNotEmpty()) {
            lines += "Analyst accuracy on closed trades:"
            analysts.forEach { (name, s) -> lines += "  $name ${s.first}/${s.second}" }
        }
        lines += ""
        lines += "RULINGS (${rulings.size})"
        rulings.forEach { r ->
            lines += "${r.subject}: ${r.ruling.label}${if (r.changed) " (was ${r.previous?.name ?: "new"})" else ""} - ${r.reason}${if (r.disputed) " [members disagreed]" else ""}"
            r.votes.forEach { lines += "    ${it.member.title}: ${it.vote} - ${it.evidence}" }
        }
        lines += ""
        lines += "ACTION ITEMS (${actions.size})"
        actions.forEach { lines += "${it.owner.title} (open ${it.sessionsOpen} session(s)): ${it.text}" }
        resolved.forEach { lines += "Resolved: ${it.text}" }
        if (input.notes.isNotEmpty()) {
            lines += ""
            lines += "NOTES"
            lines += input.notes
        }

        val next = CouncilState(rulings.associateBy { it.subject }, actions, scores, if (scheduled) input.toMs else state.reviewedToMs)
        return next to CouncilMinutes(input.title, input.toMs, lines, rulings)
    }

    /** Why a Live order of [subject] is refused, or null. */
    fun liveRefusal(state: CouncilState, subject: String): String? =
        state.rulings[subject]?.takeIf { it.ruling == Ruling.BENCHED }?.let { "The trade council benched $subject: ${it.reason}." }

    /** No position-size scaling: a ruling never changes the configured capital. */
    fun liveCapital(@Suppress("UNUSED_PARAMETER") state: CouncilState, @Suppress("UNUSED_PARAMETER") subject: String, capitalUsd: Double): Double = capitalUsd
}
