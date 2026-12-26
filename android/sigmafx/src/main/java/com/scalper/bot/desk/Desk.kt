package com.scalper.bot.desk

import com.scalper.bot.desk.intel.DepthGate
import com.scalper.bot.desk.intel.DepthReading
import com.scalper.bot.strategy.Series

data class DeskAgent(
    val id: String,
    val style: AgentStyle,
    val params: StyleParams? = null,
    val status: AgentStatus = AgentStatus.UNPROVEN,
    /** When the agent entered its current status; later outcomes are the ones judged. */
    val sinceMs: Long = 0L,
    val suspensions: Int = 0,
    val note: String = "New agent: awaiting research",
    /** Parameters tuned for one market regime that held up out of sample; used in that regime instead of [params]. */
    val regimeParams: Map<MarketRegime, StyleParams> = emptyMap(),
    /** Ensemble agents act only when this partner style has confirmed the direction (see [AgentSignals]). */
    val partner: AgentStyle? = null,
    val partnerParams: StyleParams? = null,
    /** Parameter variants tried over all research rounds; drives the multiple-testing bar. */
    val trials: Int = 0
)

data class DeskEvent(val atMs: Long, val agentId: String, val kind: String, val detail: String)

enum class SignalMode { LIVE_ELIGIBLE, FORWARD_ONLY }

data class AgentSignal(
    val agentId: String,
    val style: AgentStyle,
    val department: Department,
    val direction: Int,
    val confidence: Int,
    val weight: Double,
    val mode: SignalMode,
    val regime: MarketRegime,
    /** The parameters this signal was produced with (regime-specific when available). */
    val params: StyleParams? = null,
    /** 1.0 when no other voter echoes this agent; lower when correlated agents vote the same way. */
    val independence: Double = 1.0
)

/** What the agents have told each other about a symbol; every agent can read the board. */
data class Insight(val atMs: Long, val symbol: String, val regime: MarketRegime, val agentId: String, val direction: Int)

data class Consensus(val direction: Int, val agreement: Double, val voters: Int)

data class DeskScan(
    val symbol: String,
    val regime: RegimeReading,
    val signals: List<AgentSignal>,
    val muted: List<String>,
    val overall: Consensus,
    val byDepartment: Map<Department, Consensus>
)

fun defaultAgents(): List<DeskAgent> = AgentStyle.values().map { DeskAgent("${it.department.name.lowercase()}_${it.name.lowercase()}", it) }

/**
 * The desk. Research is independent per agent; intelligence (regime readings and signals) is shared on a board; agents compete
 * on verified Live results; deteriorating agents are suspended, investigated, and must re-qualify before trading live again.
 * Thread-safe. Not yet connected to order execution: it produces signals, scores and lifecycle events for the caller to act on.
 */
class TradingDesk(
    initialAgents: List<DeskAgent> = defaultAgents(),
    val policy: RetirementPolicy = RetirementPolicy(),
    labConfig: LabConfig = LabConfig(),
    initialOutcomes: List<Outcome> = emptyList(),
    initialEvents: List<DeskEvent> = emptyList()
) {
    private companion object {
        const val MAX_OUTCOMES = 3000
        const val MAX_EVENTS = 500
        const val HISTORY = 300
    }

    /** Replaced before each research round so the lab charges the costs currently quoted. */
    @Volatile var labConfig: LabConfig = labConfig

    private val lock = Any()
    private val agents = LinkedHashMap<String, DeskAgent>().apply { initialAgents.forEach { put(it.id, it) } }
    private val outcomes = ArrayList<Outcome>(initialOutcomes)
    private val events = ArrayList<DeskEvent>(initialEvents)
    private val board = ArrayList<Insight>()
    private val regimes = LinkedHashMap<String, RegimeReading>()
    private val investigations = LinkedHashMap<String, FailureInvestigation>()

    fun agents(): List<DeskAgent> = synchronized(lock) { agents.values.toList() }
    fun outcomes(): List<Outcome> = synchronized(lock) { outcomes.toList() }
    fun events(): List<DeskEvent> = synchronized(lock) { events.toList() }
    /** Records a note on the desk timeline (for example that the lab ran). */
    fun logResearch(atMs: Long, detail: String) = synchronized(lock) {
        events += DeskEvent(atMs, "DESK", "RESEARCH", detail)
        while (events.size > MAX_EVENTS) events.removeAt(0)
    }

    fun investigation(agentId: String): FailureInvestigation? = synchronized(lock) { investigations[agentId] }
    fun regimeOf(symbol: String): RegimeReading? = synchronized(lock) { regimes[symbol] }
    fun leaderboard(minTrades: Int = 20): List<RankedAgent> = synchronized(lock) { Performance.leaderboard(agents.values.toList(), outcomes, minTrades) }
    fun departments(): List<DepartmentPerformance> = synchronized(lock) { Performance.departments(agents.values.toList(), outcomes) }

    /** Recent insights other agents posted for a symbol. */
    fun intelligence(symbol: String, nowMs: Long, maxAgeMs: Long = 15 * 60_000L): List<Insight> = synchronized(lock) {
        board.filter { it.symbol == symbol && nowMs - it.atMs <= maxAgeMs }
    }

    /**
     * Runs the lab for every UNPROVEN agent and every SUSPENDED agent (its re-qualification attempt). A promoted agent moves to
     * PROBATION, never straight to ACTIVE: a backtest alone is not live evidence.
     */
    fun research(s: Series, nowMs: Long, seed: Long = nowMs, confirm: List<Series> = emptyList()): List<ResearchResult> = synchronized(lock) {
        val results = ArrayList<ResearchResult>()
        for (agent in agents.values.toList()) {
            if (agent.status != AgentStatus.UNPROVEN && agent.status != AgentStatus.SUSPENDED) continue
            val rseed = seed + agent.suspensions
            val result = if (agent.partner != null) {
                AgentLab.researchEnsemble(agent.id, agent.style, agent.partner, s, rseed, labConfig, agent.trials, confirm)
            } else {
                AgentLab.research(agent.id, agent.style, s, rseed, labConfig, agent.trials, confirm)
            }
            results += result
            val trials = result.trials
            if (result.promoted && result.chosen != null) {
                agents[agent.id] = agent.copy(
                    params = result.chosen, partnerParams = result.partnerParams ?: agent.partnerParams, regimeParams = emptyMap(),
                    status = AgentStatus.PROBATION, sinceMs = nowMs, note = result.verdict, trials = trials
                )
                events += DeskEvent(nowMs, agent.id, if (agent.status == AgentStatus.SUSPENDED) "REQUALIFIED" else "PROMOTED", result.verdict)
            } else {
                agents[agent.id] = agent.copy(note = result.verdict, trials = trials)
            }
        }
        trimEvents()
        results
    }

    /**
     * Regime-conditional research: for every regime an agent is suited to, searches parameters on that regime's bars only and
     * keeps them only if they pass the same sealed test (with the multiple-testing bar). Runs for agents that already passed the lab.
     */
    fun researchRegimes(s: Series, nowMs: Long, seed: Long = nowMs, confirm: List<Series> = emptyList()): List<ResearchResult> = synchronized(lock) {
        val results = ArrayList<ResearchResult>()
        for (agent in agents.values.toList()) {
            if ((agent.status != AgentStatus.PROBATION && agent.status != AgentStatus.ACTIVE) || agent.params == null) continue
            var current = agent
            val found = LinkedHashMap(agent.regimeParams)
            for (regime in agent.style.suited) {
                val r = AgentLab.researchRegime(agent.id, agent.style, agent.partner, agent.partnerParams, regime, s, seed + agent.suspensions, labConfig, current.trials, confirm)
                results += r
                current = current.copy(trials = r.trials)
                if (r.promoted && r.chosen != null) {
                    found[regime] = r.chosen
                    events += DeskEvent(nowMs, agent.id, "REGIME_PARAMS", r.verdict)
                }
            }
            agents[agent.id] = current.copy(regimeParams = found)
        }
        trimEvents()
        results
    }

    /**
     * Ensembles: for agents that failed the lab on their own, tries pairing the style with a confirming partner style. At most
     * [maxExisting] ensembles exist at once and [maxTries] pairings are tried per call. A passing pair joins as a PROBATION agent.
     */
    fun researchEnsembles(
        s: Series, nowMs: Long, seed: Long = nowMs, confirm: List<Series> = emptyList(), maxTries: Int = 2, maxExisting: Int = 4
    ): List<ResearchResult> = synchronized(lock) {
        val results = ArrayList<ResearchResult>()
        if (agents.values.count { it.partner != null } >= maxExisting) return@synchronized results
        val failed = agents.values.filter { it.partner == null && it.status == AgentStatus.UNPROVEN && it.trials > 0 }
        if (failed.isEmpty()) return@synchronized results
        val styles = AgentStyle.values().toList()
        var tries = 0
        val random = java.util.Random(seed)
        for (base in failed.shuffled(random)) {
            for (partner in styles.filter { it.department == base.style.department && it != base.style }.shuffled(random)) {
                if (tries >= maxTries) break
                val id = "ensemble_${base.style.name.lowercase()}_${partner.name.lowercase()}"
                if (agents.containsKey(id)) continue
                tries++
                val r = AgentLab.researchEnsemble(id, base.style, partner, s, seed, labConfig, 0, confirm)
                results += r
                if (r.promoted && r.chosen != null) {
                    agents[id] = DeskAgent(id, base.style, r.chosen, AgentStatus.PROBATION, nowMs, 0, r.verdict, partner = partner, partnerParams = r.partnerParams, trials = r.trials)
                    events += DeskEvent(nowMs, id, "PROMOTED", "Ensemble of ${base.style.label} confirmed by ${partner.label}. ${r.verdict}")
                }
            }
        }
        trimEvents()
        results
    }

    /**
     * Walk-forward re-validation: ACTIVE agents whose frozen rules lose money on fresh folds go back to PROBATION (no
     * live weight) until they re-earn ACTIVE on verified trades. Returns the events raised.
     */
    fun revalidate(s: Series, nowMs: Long): List<DeskEvent> = synchronized(lock) {
        val raised = ArrayList<DeskEvent>()
        for (agent in agents.values.toList()) {
            val params = agent.params
            if (agent.status != AgentStatus.ACTIVE || params == null) continue
            val r = WalkForward.check(agent, params, s, costs = labConfig.costs)
            if (r.decayed) {
                val detail = "Walk-forward check failed: ${r.summary}. Back to probation."
                agents[agent.id] = agent.copy(status = AgentStatus.PROBATION, sinceMs = nowMs, note = detail)
                raised += DeskEvent(nowMs, agent.id, "DEMOTED", detail).also { events += it }
            }
        }
        trimEvents()
        raised
    }

    /** Capital weight per agent for live sizing (see [Allocation]). */
    fun allocations(): Map<String, Double> = synchronized(lock) {
        val verified = outcomes.filter { it.source.verified }
        agents.values.associate { it.id to Allocation.weight(it, Performance.of(it.id, verified)) }
    }

    private fun trimEvents() {
        while (events.size > MAX_EVENTS) events.removeAt(0)
    }

    /**
     * Reads the regime, mutes agents that are not eligible or not suited to it, collects the signals of the rest at the latest
     * candle, posts them to the shared board and returns department and overall consensus. Only ACTIVE agents vote.
     * A live [depth] reading vetoes scalper signals through a wide spread or an opposing book, and nudges every agent's confidence
     * (supporting confirmation for day traders). Without it nothing changes: depth cannot be backtested.
     */
    fun scan(symbol: String, s: Series, nowMs: Long, depth: DepthReading? = null, post: Boolean = true): DeskScan = synchronized(lock) {
        val reading = RegimeDetector.detect(s)
        if (post) regimes[symbol] = reading
        val last = s.size - 1
        val signals = ArrayList<AgentSignal>()
        val builders = HashMap<String, (Int) -> Int>()
        val muted = ArrayList<String>()
        val verified = outcomes.filter { it.source.verified }
        for (agent in agents.values) {
            val params = AgentSignals.paramsFor(agent, reading.regime)
            when {
                agent.status == AgentStatus.UNPROVEN || agent.status == AgentStatus.SUSPENDED || params == null ->
                    muted += "${agent.id}: ${agent.status.name.lowercase()}"
                reading.regime !in agent.style.suited ->
                    muted += "${agent.id}: not suited to ${reading.regime.name.lowercase()}"
                else -> {
                    val build = AgentSignals.build(agent, s, params)
                    val direction = if (last >= 0) build(last) else 0
                    if (direction != 0) {
                        val gate = if (depth != null) DepthGate.judge(direction, depth, agent.style.department == Department.SCALPING) else null
                        if (gate != null && !gate.allowed) {
                            muted += "${agent.id}: depth gate: ${gate.reason}"
                        } else {
                            val t = Performance.of(agent.id, verified).tStat.coerceIn(0.0, 3.0)
                            val mode = if (agent.status == AgentStatus.ACTIVE) SignalMode.LIVE_ELIGIBLE else SignalMode.FORWARD_ONLY
                            val confidence = ((50 + 10 * t).toInt() + (gate?.confidenceDelta ?: 0)).coerceIn(1, 100)
                            signals += AgentSignal(agent.id, agent.style, agent.style.department, direction, confidence, 0.5 + t, mode, reading.regime, params)
                            builders[agent.id] = build
                            if (post) board += Insight(nowMs, symbol, reading.regime, agent.id, direction)
                        }
                    }
                }
            }
        }
        while (board.size > 300) board.removeAt(0)
        // Several agents firing on the same move are not independent votes: down-weight echoes of each other.
        val histories = builders.mapValues { (_, build) -> IntArray(HISTORY) { k -> val i = last - HISTORY + 1 + k; if (i >= 0) build(i) else 0 } }
        val independence = Correlation.independence(histories)
        val adjusted = signals.map { it.copy(weight = it.weight * (independence[it.agentId] ?: 1.0), independence = independence[it.agentId] ?: 1.0) }
        val voting = adjusted.filter { it.mode == SignalMode.LIVE_ELIGIBLE }
        DeskScan(
            symbol, reading, adjusted, muted, consensus(voting),
            Department.values().associateWith { dept -> consensus(voting.filter { it.department == dept }) }
        )
    }

    /** Weighted vote: needs 2+ voters and 60% of the weight on one side. */
    private fun consensus(votes: List<AgentSignal>): Consensus {
        if (votes.isEmpty()) return Consensus(0, 0.0, 0)
        val longWeight = votes.filter { it.direction > 0 }.sumOf { it.weight }
        val shortWeight = votes.filter { it.direction < 0 }.sumOf { it.weight }
        val total = longWeight + shortWeight
        if (total <= 0.0) return Consensus(0, 0.0, votes.size)
        val side = if (longWeight >= shortWeight) 1 else -1
        val agreement = maxOf(longWeight, shortWeight) / total
        val direction = if (votes.size >= 2 && agreement >= 0.6) side else 0
        return Consensus(direction, agreement, votes.size)
    }

    /**
     * Records one closed trade. Verified outcomes are then judged: an ACTIVE agent that has deteriorated is suspended and
     * investigated; a PROBATION agent is promoted or suspended once its probation is decided. Returns the event, if any.
     */
    fun record(outcome: Outcome, nowMs: Long): DeskEvent? = synchronized(lock) {
        outcomes += outcome
        while (outcomes.size > MAX_OUTCOMES) outcomes.removeAt(0)
        val agent = agents[outcome.agentId] ?: return@synchronized null
        if (!outcome.source.verified) return@synchronized null
        val verified = outcomes.filter { it.source.verified }
        when (agent.status) {
            AgentStatus.ACTIVE -> {
                val reason = Lifecycle.review(agent, verified, policy)
                if (reason != null) suspend(agent, reason, nowMs) else null
            }
            AgentStatus.PROBATION -> when (Lifecycle.probation(agent, verified, policy)) {
                ProbationVerdict.PASS -> {
                    agents[agent.id] = agent.copy(status = AgentStatus.ACTIVE, sinceMs = nowMs, note = "Passed probation on verified trades")
                    DeskEvent(nowMs, agent.id, "ACTIVATED", "Passed probation on verified trades").also { events += it }
                }
                ProbationVerdict.FAIL -> suspend(agent, "Failed probation on verified trades", nowMs)
                ProbationVerdict.PENDING -> null
            }
            else -> null
        }
    }

    private fun suspend(agent: DeskAgent, reason: String, nowMs: Long): DeskEvent {
        val mine = outcomes.filter { it.agentId == agent.id && it.source.verified && it.atMs >= agent.sinceMs }
        val investigation = Lifecycle.investigate(agent, mine, policy)
        investigations[agent.id] = investigation
        val detail = "$reason. ${investigation.hypothesis}. Next: ${investigation.recommendation}"
        agents[agent.id] = agent.copy(status = AgentStatus.SUSPENDED, sinceMs = nowMs, suspensions = agent.suspensions + 1, note = detail)
        return DeskEvent(nowMs, agent.id, "SUSPENDED", detail).also {
            events += it
            while (events.size > MAX_EVENTS) events.removeAt(0)
        }
    }
}

/** Plain-text persistence (tab separated) so the desk survives restarts. Corrupt lines are skipped. */
object DeskCodec {
    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    fun encode(desk: TradingDesk): String = buildString {
        desk.agents().forEach { a ->
            append(listOf(
                "A", a.id, a.style.name, a.params?.encode() ?: "-", a.status.name, a.sinceMs, a.suspensions, clean(a.note),
                a.regimeParams.entries.joinToString(";") { "${it.key.name}:${it.value.encode()}" }.ifEmpty { "-" },
                a.partner?.name ?: "-", a.partnerParams?.encode() ?: "-", a.trials
            ).joinToString("\t")).append('\n')
        }
        desk.outcomes().forEach { o ->
            append(listOf("O", o.agentId, o.atMs, o.pct, clean(o.exitReason), o.regime.name, o.source.name).joinToString("\t")).append('\n')
        }
        desk.events().forEach { e ->
            append(listOf("E", e.atMs, e.agentId, e.kind, clean(e.detail)).joinToString("\t")).append('\n')
        }
    }

    private fun decodeRegimeParams(text: String?): Map<MarketRegime, StyleParams> {
        if (text.isNullOrBlank() || text == "-") return emptyMap()
        val out = LinkedHashMap<MarketRegime, StyleParams>()
        text.split(';').forEach { part ->
            try {
                val regime = MarketRegime.valueOf(part.substringBefore(':'))
                StyleParams.decode(part.substringAfter(':'))?.let { out[regime] = it }
            } catch (_: RuntimeException) {
                // skip a corrupt entry
            }
        }
        return out
    }

    fun decode(text: String?, policy: RetirementPolicy = RetirementPolicy(), labConfig: LabConfig = LabConfig()): TradingDesk {
        if (text.isNullOrBlank()) return TradingDesk(policy = policy, labConfig = labConfig)
        val agents = ArrayList<DeskAgent>()
        val outcomes = ArrayList<Outcome>()
        val events = ArrayList<DeskEvent>()
        text.split('\n').forEach { line ->
            val f = line.split('\t')
            try {
                when (f[0]) {
                    "A" -> agents += DeskAgent(
                        f[1], AgentStyle.valueOf(f[2]), if (f[3] == "-") null else StyleParams.decode(f[3]),
                        AgentStatus.valueOf(f[4]), f[5].toLong(), f[6].toInt(), f[7],
                        decodeRegimeParams(f.getOrNull(8)),
                        f.getOrNull(9)?.takeIf { it != "-" }?.let { AgentStyle.valueOf(it) },
                        f.getOrNull(10)?.takeIf { it != "-" }?.let { StyleParams.decode(it) },
                        f.getOrNull(11)?.toIntOrNull() ?: 0
                    )
                    "O" -> outcomes += Outcome(f[1], f[2].toLong(), f[3].toDouble(), f[4], MarketRegime.valueOf(f[5]), (OutcomeSource.values().firstOrNull { it.name == f[6] } ?: OutcomeSource.SHADOW))
                    "E" -> events += DeskEvent(f[1].toLong(), f[2], f[3], f[4])
                }
            } catch (_: RuntimeException) {
                // skip a corrupt line
            }
        }
        // Any style missing from the stored data is added as a new unproven agent so upgrades never lose a department member.
        // Matched by style, not id: an agent stored under a custom id still covers its style and must not gain a duplicate.
        val knownStyles = agents.filter { it.partner == null }.map { it.style }.toSet()
        defaultAgents().filter { it.style !in knownStyles }.forEach { agents += it }
        return TradingDesk(agents, policy, labConfig, outcomes, events)
    }
}
