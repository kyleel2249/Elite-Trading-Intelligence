package com.scalper.bot.agents

import android.content.Context
import org.json.JSONObject

/**
 * Versioned skill assignment registry. Only the live-trading skill grants order permission; it never replaces
 * session, strategy, exchange or server-side execution checks.
 */
object SkillRegistry {
    const val VERSION = "1.3.0"
    private const val LIVE_ORDERS = "live-trading"
    /** Independent reviewers judge trades, so they never hold order permission. */
    private val reviewers = setOf("critic", "internal_audit")
    @Volatile private var applicationContext: Context? = null
    @Volatile private var cachedDocuments: Map<String, String>? = null

    /** Load the packaged skill corpus once; failure leaves the registry advisory-only and never changes order gates. */
    fun initialize(context: Context) {
        applicationContext = context.applicationContext
    }

    fun loadDocuments(skillIds: Collection<String>): Map<String, String> {
        val corpus = cachedDocuments ?: synchronized(this) {
            cachedDocuments ?: runCatching {
                val source = applicationContext?.assets?.open("skills/skill-packs.json")?.bufferedReader()?.use { it.readText() }
                    ?: return@synchronized emptyMap()
                val json = JSONObject(source)
                buildMap { json.keys().forEach { id -> put(id, json.optString(id)) } }
            }.getOrDefault(emptyMap()).also { cachedDocuments = it }
        }
        return skillIds.distinct().mapNotNull { id -> corpus[id]?.let { id to it } }.toMap()
    }
    val shared: List<String> = listOf(
        "jp-sigma-core", "agent-orchestration", "multi-agent-collaboration", "ict-fibonacci-confluence",
        "independent-decision-making", "agent-memory-and-learning", "market-data-intelligence",
        "market-regime-detection", "session-management", "risk-management", "audit-trail"
    )
    private val assignments: Map<String, List<String>> = mapOf(
        "day_atlas" to listOf("market-structure", "multi-timeframe-analysis", "ict-concepts", "ict-fibonacci-confluence", "liquidity-analysis", "predictive-market-analysis"),
        "day_vega" to listOf("liquidity-sweeps", "order-flow-analysis", "cvd-analysis", "volume-profile-analysis", "volatility-forecasting", "spread-and-slippage-analysis"),
        "day_vector" to listOf("breakout-and-retest", "multi-timeframe-analysis", "market-structure", "fair-value-gaps", "ict-fibonacci-confluence", "price-direction-prediction", "strategy-backtesting"),
        "day_lyra" to listOf("killzones-and-sessions", "session-management", "market-regime-detection", "pattern-recognition", "session-performance"),
        "day_sage" to listOf("regime-prediction", "macroeconomic-analysis", "economic-calendar-analysis", "predictive-model-validation", "strategy-qualification"),
        "bot_atlas" to listOf("market-structure", "ict-concepts", "ict-fibonacci-confluence", "liquidity-analysis", "multi-timeframe-analysis"),
        "bot_vega" to listOf("momentum-trading", "order-flow-analysis", "cvd-analysis", "tape-reading"),
        "bot_vector" to listOf("breakout-and-retest", "trend-following", "ict-fibonacci-confluence", "multi-timeframe-analysis"),
        "bot_lyra" to listOf("session-management", "pattern-recognition", "range-trading"),
        "bot_sage" to listOf("market-regime-detection", "mean-reversion", "strategy-qualification"),
        "bot_cipher" to listOf("order-flow-analysis", "cvd-analysis", "tape-reading", "anomaly-detection"),
        "bot_nyx" to listOf("liquidity-sweeps", "market-structure", "ict-fibonacci-confluence", "smart-money-concepts"),
        "bot_pulse" to listOf("momentum-trading", "volatility-forecasting", "ict-fibonacci-confluence", "order-flow-analysis"),
        "bot_wraith" to listOf("liquidity-analysis", "liquidity-intelligence", "ict-fibonacci-confluence", "range-trading"),
        "bot_shade" to listOf("mean-reversion", "range-trading", "market-regime-detection"),
        "bot_morpheus" to listOf("pattern-recognition", "predictive-market-analysis", "anomaly-detection"),
        "bot_razor" to listOf("execution-quality", "spread-and-slippage-analysis", "execution-risk"),
        "bot_titan" to listOf("market-regime-detection", "volatility-forecasting", "risk-management"),
        "bot_solstice" to listOf("risk-management", "capital-preservation", "risk-approval"),
        "agent_atlas" to listOf("market-structure", "multi-timeframe-analysis", "ict-concepts"),
        "agent_kestrel" to listOf("trend-following", "multi-timeframe-analysis", "market-regime-detection"),
        "agent_lyra" to listOf("killzones-and-sessions", "session-management", "pattern-recognition"),
        "oracle" to listOf("macroeconomic-analysis", "economic-calendar-analysis", "central-bank-analysis", "correlated-market-analysis"),
        "meridian" to listOf("correlated-market-analysis", "portfolio-intelligence", "exposure-management", "market-liquidity-conditions"),
        "critic" to listOf("critic-agent", "independent-evidence-assessment", "strategy-backtesting", "out-of-sample-testing", "overfitting-detection", "strategy-rejection"),
        "solstice" to listOf("risk-management", "capital-preservation", "drawdown-control", "execution-risk", "risk-approval"),
        "titan" to listOf("market-regime-detection", "volatility-forecasting", "risk-management"),
        "execution_agent" to listOf("order-management", "bitget-integration", "execution-quality", "trade-reconciliation", "live-trading"),
        "internal_audit" to listOf("internal-audit", "audit-trail", "anomaly-and-error-reporting"),
        "scalping_squad" to listOf("scalping", "liquidity-intelligence", "tape-reading", "cvd-analysis", "execution-quality"),
        "day_trading_squad" to listOf("day-trading", "market-structure", "predictive-market-analysis", "strategy-qualification")
    )
    fun specialist(agentId: String): List<String> = assignments[resolve(agentId)].orEmpty()

    /**
     * Maps a display name ("Cipher") or registry name ("InternalAudit") to its assignment id. A bare name
     * shared by several squads resolves to the one seated in [sessionAgents]. Unknown names are kept as is.
     */
    fun resolve(agentId: String, sessionAgents: Collection<String> = emptyList()): String {
        val name = normalize(agentId)
        if (name in assignments) return name
        val candidates = listOf("day_$name", "bot_$name", "agent_$name").filter { it in assignments }
        return sessionAgents.map(::normalize).firstOrNull { it in candidates }
            ?: candidates.firstOrNull()
            ?: assignments.keys.firstOrNull { it.replace("_", "") == name.replace("_", "") }
            ?: name
    }
    fun forAgent(agentId: String): List<String> {
        val orders = if (resolve(agentId) in reviewers) emptyList() else listOf(LIVE_ORDERS)
        return (shared + specialist(agentId) + orders).distinct()
    }
    fun canPlaceOrders(agentId: String, live: Boolean): Boolean =
        live && LIVE_ORDERS in forAgent(agentId)
    fun forCycle(leadAgent: String, sessionAgents: Collection<String>): Map<String, List<String>> {
        val ids = (sessionAgents + leadAgent).map { resolve(it, sessionAgents) }.distinct()
        return ids.associateWith(::forAgent)
    }
    fun knownAgentIds(): Set<String> = assignments.keys
    private fun normalize(value: String): String = value.trim().lowercase().replace('-', '_').replace(' ', '_')
}
