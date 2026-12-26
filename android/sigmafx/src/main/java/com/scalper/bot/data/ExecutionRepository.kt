package com.scalper.bot.data

import com.scalper.bot.history.DecisionAudit
import com.scalper.bot.history.AuditStage
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.risk.OrderIntent
import com.scalper.bot.trading.AgentControls
import com.scalper.bot.trading.Audit
import com.scalper.bot.trading.ExecutionRouter
import com.scalper.bot.trading.ExecutionVerification
import com.scalper.bot.trading.TradingSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.UUID

/**
 * Live-only exchange execution facade. Every accepted result represents an exchange order;
 * this repository never fabricates fills, creates local trading positions, or mirrors orders.
 */
object ExecutionRepository {

    suspend fun placeOrder(
        intent: OrderIntent,
        clientOrderId: String = UUID.randomUUID().toString(),
        requestedMode: String = TradingModeStore.LIVE,
        botName: String = TradingSettings.botName,
        strategyId: String? = null,
        session: String? = null,
        sessionEvidence: JSONObject? = null,
        /** The automated trader asking. Null only for the owner's manual order. */
        agent: String? = null
    ): OrderResult {
        val flow = DecisionAudit.flowFor(intent.symbol) ?: DecisionAudit.newFlow(intent.symbol)
        DecisionAudit.bind(clientOrderId, flow)
        Audit.note(intent.symbol, strategyId ?: "Manual order", AuditOutcome.PASSED,
            "Live order requested: ${intent.side}, ${intent.capitalUsd} USDT x${intent.leverage}, TP ${intent.tpPercent}%",
            AuditStage.ORDER, requestedMode, flowId = flow)

        val blocked = when {
            requestedMode != TradingModeStore.LIVE -> "Live is the only supported execution mode."
            TradingModeStore.current() != TradingModeStore.LIVE -> "Live execution mode is unavailable."
            else -> null
        }

        val result = if (blocked != null) {
            OrderResult(false, "none", blocked, null)
        } else {
            dispatch(intent, clientOrderId, botName, strategyId, session, sessionEvidence, agent)
        }
        if (result.accepted && agent != null) AgentControls.opened(agent, TradingModeStore.LIVE, intent.symbol, intent.side)
        Audit.order(intent.symbol, TradingModeStore.LIVE, intent.side, strategyId, result.accepted, result.message, result.exchangeOrderId, flow, result.confirmed)
        // The server keeps its own record when it saw the order; this only fills the gap for orders stopped on the phone.
        if (!result.accepted) ExecutionVerification.reportBlocked(clientOrderId, intent.symbol, intent.side, strategyId, sessionEvidence, result.message)
        return result
    }

    /** Dedicated Bitget CFD route; only Live requests are accepted. */
    suspend fun placeForexCfdOrder(
        intent: OrderIntent,
        clientOrderId: String = UUID.randomUUID().toString(),
        requestedMode: String = TradingModeStore.LIVE,
        botName: String = TradingSettings.botName,
        botId: String? = null,
        strategyId: String,
        session: String,
        sessionEvidence: JSONObject,
        agent: String
    ): OrderResult = OrderResult(
        false, "none",
        "The legacy Forex CFD route is disabled. GBPUSDUSDT entries must originate from GBPUSD Multi-Timeframe Strategy.",
        null
    )

    internal fun accountMismatch(requestedMode: String, selected: String): String? =
        if (requestedMode != TradingModeStore.LIVE || selected != TradingModeStore.LIVE)
            "Order refused: Live is the only supported execution mode. Nothing was sent."
        else null

    private suspend fun dispatch(
        intent: OrderIntent,
        clientOrderId: String,
        botName: String,
        strategyId: String?,
        session: String?,
        sessionEvidence: JSONObject?,
        agent: String?
    ): OrderResult {
        val liveStrategy = strategyId
        val evidence = sessionEvidence?.let { JSONObject(it.toString()).put("session", session ?: JSONObject.NULL) }
            ?: session?.let { JSONObject().put("session", it) }
        return ExecutionRouter.executeLive(intent, clientOrderId, botName, liveStrategy, evidence)
    }

    @Volatile private var cachedMode: Pair<String, Long>? = null
    suspend fun backendMode(): String? {
        if (!BackendConfig.isConfigured) return null
        val now = System.currentTimeMillis()
        cachedMode?.let { if (now - it.second < 60_000) return it.first }
        return try {
            val response = ApiClient.get("/api/health")
            if (response.code != 200) null else JSONObject(response.body).optString("tradingMode")
                .takeIf { it.isNotEmpty() }?.also { cachedMode = it to now }
        } catch (_: Exception) {
            null
        }
    }
}
