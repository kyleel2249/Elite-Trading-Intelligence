package com.scalper.bot.trading

import com.scalper.bot.history.DecisionAudit
import com.scalper.bot.history.AuditOutcome
import com.scalper.bot.history.AuditCondition
import com.scalper.bot.history.AuditRecord
import com.scalper.bot.history.AuditStage
import android.content.Context
import com.scalper.bot.AppGraph
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.agents.SessionRuntime
import com.scalper.bot.data.AuthRepository
import com.scalper.bot.data.ApiClient
import com.scalper.bot.data.BackendConfig
import com.scalper.bot.data.DirectMarketData
import com.scalper.bot.data.InstrumentRepository
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.data.OrderResult
import com.scalper.bot.data.TradingModeStore
import com.scalper.bot.data.VaultFormat
import com.scalper.bot.data.VenueCredentials
import com.scalper.bot.risk.OrderIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** How one attempt to send an order through the backend ended. */
/** Refresh exchange positions before a new Live entry when the periodic reconciliation is aging out. */
internal fun shouldReconcileBeforeLiveEntry(openPositions: Int, lastReconcileAt: Long?, nowMs: Long, maxAgeMs: Long = 45_000L): Boolean =
    openPositions > 0 && (lastReconcileAt == null || nowMs < lastReconcileAt || nowMs - lastReconcileAt > maxAgeMs)

data class RouteStatus(
    val lastRoute: String = "none",
    val lastDetail: String = "No live orders yet",
    val lastAt: Long? = null,
    val directReady: Boolean = false,
    val reconcileAgeMs: Long? = null,
    val unresolved: Int = 0,
    val openLive: Int = 0,
    val directOrders: Int = 0,
    val unsyncedDirect: Int = 0
)

/**
 * Submits only decisions emitted by GBPUSD Multi-Timeframe Strategy. This layer does not re-evaluate market direction,
 * strategy quality, Critic votes, department approvals or evidence-family ballots. It handles exchange readiness,
 * idempotency, order submission and reconciliation only.
 */
object ExecutionRouter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val MAKER_WAIT_MS = 4_000L
    private val direct = DirectExchange(makerWaitMs = { if (TradingSettings.makerFirst) MAKER_WAIT_MS else 0L })
    private val maintenance = Mutex()
    @Volatile private var lastPhoneCheck = 0L
    private val closeSentAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val _status = MutableStateFlow(RouteStatus())
    val status: StateFlow<RouteStatus> = _status.asStateFlow()
    private val _livePositions = MutableStateFlow<Map<String, ExchangePosition>>(emptyMap())
    /** The exchange's own size and entry price for each open Live order, by client order id. Refreshed on reconciliation. */
    val livePositions: StateFlow<Map<String, ExchangePosition>> = _livePositions.asStateFlow()

    @Volatile private var started = false
    @Volatile private var lastReconcileAt: Long? = null
    @Volatile private var lastReconcileTry = 0L
    @Volatile private var orderFailures = 0
    @Volatile private var anyDirectReady = false
    @Volatile private var lastRoute = "none"
    @Volatile private var lastDetail = "No live orders yet"
    @Volatile private var lastAt: Long? = null

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        runCatching { DecisionAudit.init(File(app.filesDir, "decision_audit")) }
        TradingSettings.init(app)
        PairStore.init()
        OrderLedger.init(app)
        PhoneVerification.init(app)
        InstrumentRepository.init(app)
        SafetyGate.restore()
        BackendHealthMonitor.attachNetwork(app)
        BackendHealthMonitor.onReconnect = { scope.launch { tick(full = true) } }
        BackendHealthMonitor.start(scope)
        TelegramBridge.start(app)
        scope.launch {
            while (isActive) {
                try { tick(full = false) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* next tick retries */ }
                delay(10_000L)
            }
        }
    }

    private fun fail(message: String) = OrderResult(false, "none", message, null)

    /** How long the exchange is given to show the preset stop before it is placed separately. */
    private const val STOP_CONFIRM_MS = 8_000L
    private const val PROTECTION_GRACE_MS = 45_000L
    private const val MAX_STOP_FAILURES = 3

    private fun note(route: String, detail: String) {
        lastRoute = route; lastDetail = detail.take(160); lastAt = System.currentTimeMillis()
        publish()
    }

    private suspend fun credentialsFor(exchange: String): VenueCredentials? =
        withContext(Dispatchers.IO) { AppGraph.secureStore?.credentials(exchange) }

    private suspend fun directReady(exchange: String): Boolean =
        TradingSettings.directFallback && withContext(Dispatchers.IO) { AppGraph.secureStore?.has(exchange) == true }

    private fun context(intent: OrderIntent?, backendUsable: Boolean, directReady: Boolean): SafetyContext {
        val live = OrderLedger.openLive()
        val now = System.currentTimeMillis()
        return SafetyContext(
            intent = intent, mode = TradingModeStore.LIVE, config = TradingSettings.risk,
            openPositions = live.size, openNotionalUsd = live.sumOf { it.notionalUsd },
            symbolNotionalUsd = if (intent == null) 0.0 else live.filter { it.symbol == intent.symbol }.sumOf { it.notionalUsd },
            dataAgeMs = 0L, backendUsable = backendUsable, directReady = directReady,
            unresolvedOrders = OrderLedger.unresolved().size, // A fresh fill is given time to be confirmed by the exchange before it counts against the account.
            unprotectedPositions = live.count { !it.protectionVerified && now - it.createdAt > PROTECTION_GRACE_MS },
            reconcileAgeMs = lastReconcileAt?.let { now - it }, hasLivePositions = live.isNotEmpty(),
            consecutiveOrderFailures = orderFailures
        )
    }

    private fun resolve(entry: LedgerEntry, state: OrderState, route: String, id: String?, note: String, price: Double?) {
        OrderLedger.update(entry.clientOrderId) {
            it.copy(state = state, route = route, exchangeOrderId = id ?: it.exchangeOrderId, entryPrice = price ?: it.entryPrice, note = note.take(200), protectionVerified = false)
        }
        runCatching {
            val flowId = OrderFlowSniper.auditFlowId(entry.clientOrderId)
            val outcome = when (state) {
                OrderState.CONFIRMED -> AuditOutcome.EXECUTED
                OrderState.REJECTED -> AuditOutcome.REJECTED
                OrderState.AMBIGUOUS -> AuditOutcome.UNCONFIRMED
                else -> null
            }
            if (outcome != null) DecisionAudit.record(AuditRecord(
                atMs = System.currentTimeMillis(), mode = TradingModeStore.LIVE, symbol = entry.symbol,
                agent = "Execution Router", stage = AuditStage.EXCHANGE, outcome = outcome,
                reason = note, conditions = listOf(AuditCondition("route", null, route)),
                flowId = flowId
            ))
        }
        if (entry.state != state) {
            val stage = when (state) {
                OrderState.CONFIRMED -> "LIVE ORDER CONFIRMED"
                OrderState.REJECTED -> "LIVE ORDER REJECTED"
                OrderState.AMBIGUOUS -> "LIVE ORDER AMBIGUOUS"
                OrderState.CLOSED -> "LIVE ORDER CLOSED"
                OrderState.PENDING -> "LIVE ORDER PENDING"
                OrderState.SENT -> "LIVE ORDER SENT"
            }
            runCatching { AgentActivityBus.operation(entry.symbol, stage, "$stage via $route; $note", entry.side) }
            if (state == OrderState.CONFIRMED || state == OrderState.AMBIGUOUS || state == OrderState.CLOSED) {
                runCatching { TelegramBridge.alert("$stage: ${entry.symbol} ${entry.side} (${entry.leverage}x, ${"%.2f".format(entry.capitalUsd)} USDT) via $route") }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Order placement
    // ---------------------------------------------------------------------------------------------------------------

    suspend fun executeLive(
        requested: OrderIntent,
        requestedClientId: String? = null,
        botName: String = "",
        strategyId: String? = null,
        callerEvidence: JSONObject? = null
    ): OrderResult {
        val intent = requested
        val exchange = intent.broker.trim().lowercase()
        if (exchange != "bitget") return fail("Only Bitget execution is supported.")
        if (BackendConfig.isConfigured.not()) return fail("The Cloudflare live execution endpoint is not configured.")
        val token = AuthRepository.idToken() ?: return fail("Sign in to the authorised Sigmael Auto Trade account before live execution.")
        val session = callerEvidence?.optString("session")?.takeIf { it.isNotBlank() }

        val now = System.currentTimeMillis()
        if (shouldReconcileBeforeLiveEntry(OrderLedger.openLive().size, lastReconcileAt, now)) tick(full = true)
        val price = MarketRepository.lastPrice(intent.symbol, exchange)
        val health = BackendHealthMonitor.health.value
        val fromPhone = usesPhoneRoute(TradingSettings.deviceExecution, health.egressBlocked, health.backendMode)
        var phoneKeys: VenueCredentials? = null
        if (fromPhone) {
            // The server cannot see these orders, so its entry rules are applied here before anything is sent.
            phoneEntryRefusal(intent.symbol, intent.side, strategyId, session, now)?.let { return fail(it) }
            phoneKeys = credentialsFor(exchange) ?: return fail("No Bitget keys are saved on this phone (API vault), so the order was not sent.")
        }
        val verdict = SafetyGate.evaluate(context(intent, backendUsable = !fromPhone, directReady = fromPhone))
        if (!verdict.allowed) return fail("Exchange execution is not ready: ${verdict.reasons.joinToString("; ")}")

        val entry = when (val begin = OrderLedger.begin(
            intent.symbol, exchange, intent.side, intent.capitalUsd, intent.leverage, intent.tpPercent, intent.slPercent,
            TradingModeStore.LIVE, botName, strategyId,
            entrySession = session,
            strategyVersion = strategyId,
            clientOrderId = requestedClientId ?: java.util.UUID.randomUUID().toString()
        )) {
            is BeginResult.Allowed -> OrderLedger.update(begin.entry.clientOrderId) {
                it.copy(invalidationPrice = intent.invalidationPrice)
            } ?: begin.entry
            is BeginResult.Duplicate -> return fail(begin.reason)
        }

        // Advisory-only: a missing or failed sniper assessment must never interrupt MTF order routing.
        val sniperAssessment = runCatching {
            OrderFlowSniper.evaluate(intent.side, OrderFlowHub.snapshot(intent.symbol, now))
        }.getOrElse { OrderFlowSniper.unavailable(intent.side, now, "Assessment failed: ${it.javaClass.simpleName}.") }
        val evidence = callerEvidence?.let { JSONObject(it.toString()) } ?: JSONObject()
        evidence.put("orderFlowSniper", sniperAssessment.toJson())
        val sniperFlowId = OrderFlowSniper.auditFlowId(entry.clientOrderId)
        runCatching { DecisionAudit.record(AuditRecord(
            atMs = now, mode = TradingModeStore.LIVE, symbol = intent.symbol,
            agent = "Order Flow Sniper", stage = AuditStage.SIGNAL, outcome = AuditOutcome.PASSED,
            reason = sniperAssessment.summary,
            conditions = listOf(
                AuditCondition("flow_read", null, sniperAssessment.read.name),
                AuditCondition("alignment_score", null, sniperAssessment.alignmentScore.toString()),
                AuditCondition("footprint_score", null, sniperAssessment.footprintScore.toString()),
                AuditCondition("footprint_confidence", null, sniperAssessment.footprintConfidence),
                AuditCondition("feed_mode", null, sniperAssessment.feedMode),
                AuditCondition("execution_veto", null, "false"),
                AuditCondition("execution_delay", null, "false")
            ) + sniperAssessment.evidence.mapIndexed { index, detail -> AuditCondition("evidence_${index + 1}", null, detail) } +
                sniperAssessment.caveats.mapIndexed { index, detail -> AuditCondition("caveat_${index + 1}", null, detail) },
            flowId = sniperFlowId
        )) }
        evidence.put("sniperAuditFlowId", sniperFlowId)
        runCatching { AgentActivityBus.operation(intent.symbol, "ORDER FLOW SNIPER", sniperAssessment.summary, intent.side) }
        if (session != null) evidence.put("session", session)
        phoneKeys?.let { return runPhone(entry, intent, it, evidence) }
        val body = JSONObject()
            .put("clientOrderId", entry.clientOrderId)
            .put("requestedMode", TradingModeStore.LIVE)
            .put("symbol", intent.symbol)
            .put("exchange", exchange)
            .put("side", intent.side)
            .put("capitalUsd", intent.capitalUsd)
            .put("leverage", intent.leverage)
            .put("tpPercent", intent.tpPercent)
            .put("slPercent", intent.slPercent)
            .put("agentExecution", strategyId != null)
            .put("strategyId", strategyId ?: JSONObject.NULL)
            .put("strategyVersion", strategyId ?: JSONObject.NULL)
            .put("botId", callerEvidence?.optString("botId")?.ifBlank { botName } ?: botName)
            .put("session", session ?: JSONObject.NULL)
            .put("setupType", callerEvidence?.optString("setupType") ?: JSONObject.NULL)
            .put("sessionEvidence", evidence)

        OrderLedger.update(entry.clientOrderId) { it.copy(state = OrderState.SENT, route = "backend") }
        return try {
            val response = ApiClient.postJson("/api/orders", body.toString(), token)
            val payload = runCatching { JSONObject(response.body) }.getOrNull()
            val accepted = response.code in 200..299 && payload?.optBoolean("ok", false) == true
            if (accepted) {
                orderFailures = 0
                val exchangeOrderId = payload?.optString("exchangeOrderId")?.takeIf { !it.isNullOrBlank() }
                val message = payload?.optString("message")?.takeIf { !it.isNullOrBlank() } ?: "Bitget acknowledged the MTF strategy order."
                val confirmed = payload?.optBoolean("executionConfirmed", false) == true
                val dead = !confirmed && OrderConfirmation.classify(payload?.optString("exchangeState")) == OrderConfirmation.Verdict.DEAD
                if (confirmed) {
                    val executionPrice = payload?.optDouble("entryPrice")?.takeIf { it.isFinite() && it > 0.0 } ?: price
                    runCatching { resolve(entry, OrderState.CONFIRMED, "backend", exchangeOrderId, message, executionPrice) }
                    runCatching { OrderLedger.get(entry.clientOrderId)?.let { persistLifecycle(it, closed = false) } }
                    runCatching { note("backend", "${VaultFormat.displayName(exchange)} ${intent.symbol} ${intent.side} filled, confirmed by Bitget") }
                } else {
                    // Acknowledged is not executed: the order stays unresolved until Bitget reports a fill or its cancellation.
                    runCatching { resolve(entry, if (dead) OrderState.REJECTED else OrderState.SENT, "backend", exchangeOrderId, message, null) }
                    runCatching { note("backend", message) }
                }
                if (dead) fail(message) else OrderResult(true, TradingModeStore.LIVE, message, exchangeOrderId, confirmed = confirmed)
            } else if (response.code in 400..499 ||
                payload?.optString("error")?.startsWith("bitget_", ignoreCase = true) == true) {
                val message = payload?.optString("message")?.takeIf { !it.isNullOrBlank() }
                    ?: payload?.optString("error")?.takeIf { !it.isNullOrBlank() }
                    ?: "The MTF strategy order was rejected by the execution endpoint."
                runCatching { resolve(entry, OrderState.REJECTED, "backend", null, message, null) }
                runCatching { note("backend", "Rejected: $message") }
                fail(message)
            } else {
                orderFailures++
                val message = payload?.optString("message")?.takeIf { !it.isNullOrBlank() }
                    ?: "The backend response was ambiguous (HTTP ${response.code})."
                runCatching { resolve(entry, OrderState.AMBIGUOUS, "backend", null, message, price) }
                runCatching { note("backend", message) }
                fail("$message The order was not resubmitted; reconcile it by client order ID before any retry.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            orderFailures++
            val message = "Backend submission outcome is unknown: ${e.message ?: e.javaClass.simpleName}."
            runCatching { resolve(entry, OrderState.AMBIGUOUS, "backend", null, message, price) }
            runCatching { note("backend", message) }
            fail("$message No direct fallback or blind retry was attempted.")
        }
    }

    internal fun usesPhoneRoute(deviceExecution: Boolean, egressBlocked: Boolean, serverMode: String?): Boolean =
        deviceExecution && egressBlocked && serverMode == "live"

    /** The same entry rules the server enforces (strategy, contract, side, weekend), plus the trading session. */
    internal fun phoneEntryRefusal(symbol: String, side: String, strategyId: String?, session: String?, nowMs: Long): String? {
        if (side != "LONG" && side != "SHORT") return "Side must be LONG or SHORT."
        val day = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneOffset.UTC).dayOfWeek
        if (day == java.time.DayOfWeek.SATURDAY || day == java.time.DayOfWeek.SUNDAY) return "Live entries are closed at weekends (UTC)."
        return ForexAutoTradePolicy.refusal(symbol, strategyId, session, nowMs)
    }

    /** Sends one entry from this phone. It is never resubmitted, and only a Bitget fill marks it executed. */
    private suspend fun runPhone(entry: LedgerEntry, intent: OrderIntent, creds: VenueCredentials, evidence: JSONObject): OrderResult {
        val id = entry.clientOrderId
        val route = "direct-bitget"
        fun now() = System.currentTimeMillis()
        PhoneVerification.begin(PhoneVerifier.newRun(id, intent.symbol, intent.side, now()))
        fun stage(name: String, status: String, reason: String? = null) = PhoneVerification.update(id) { PhoneVerifier.set(it, name, status, reason, now()) }
        fun stop(name: String, reason: String): OrderResult {
            stage(name, PhoneVerifier.FAILED, reason)
            PhoneVerification.update(id) { PhoneVerifier.stopAfter(it, name, now()) }
            resolve(entry, OrderState.REJECTED, route, null, reason, null)
            note(route, reason)
            return fail(reason)
        }
        val missing = listOf("h1CloseBreakout", "m5Retest", "m5Rejection").filter { !evidence.optBoolean(it, false) }
        stage("SIGNAL", if (missing.isEmpty()) PhoneVerifier.PASSED else PhoneVerifier.FAILED,
            if (missing.isEmpty()) null else "the strategy did not report: ${missing.joinToString()}")
        stage("STRATEGY_VALIDATION", PhoneVerifier.PASSED)

        val price = try {
            val r = ApiClient.getUrl(DirectMarketData.tickersUrl("bitget")!!)
            if (r.code == 200) DirectMarketData.parseTickers("bitget", r.body).firstOrNull { it.symbol == intent.symbol }?.last?.takeIf { it > 0.0 } else null
        } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            ?: return stop("MARKET_DATA", "Bitget returned no ${intent.symbol} price to this phone; the order was not sent.")
        stage("MARKET_DATA", PhoneVerifier.PASSED)
        val inst = InstrumentRepository.resolve("bitget", intent.symbol)
            ?: return stop("ORDER_SUBMISSION", "${intent.symbol} contract rules are unavailable; the order was not sent.")

        OrderLedger.update(id) { it.copy(state = OrderState.SENT, route = route) }
        val order = DirectOrder(id, intent.symbol, intent.side, intent.capitalUsd, intent.leverage, intent.tpPercent, intent.slPercent)
        val out = try {
            direct.place("bitget", creds, order, inst, price)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            DirectOutcome(DirectStatus.AMBIGUOUS, null, "Order outcome unknown: ${e.message ?: e.javaClass.simpleName}.")
        }
        return when (out.status) {
            DirectStatus.ACCEPTED -> {
                orderFailures = 0
                stage("ORDER_SUBMISSION", PhoneVerifier.PASSED)
                PhoneVerification.advance()
                val found = direct.lookupOrder("bitget", creds, intent.symbol, id) as? OrderLookup.Found
                val verdict = OrderConfirmation.classify(found?.status)
                if (verdict == OrderConfirmation.Verdict.FILLED) {
                    resolve(entry, OrderState.CONFIRMED, route, out.exchangeOrderId, "Filled, confirmed by Bitget.", found?.avgPrice ?: price)
                    OrderLedger.get(id)?.let { persistLifecycle(it, closed = false) }
                    note(route, "${intent.symbol} ${intent.side} filled from this phone, confirmed by Bitget")
                    scope.launch { try { syncDirectOrders() } catch (c: CancellationException) { throw c } catch (_: Exception) { } }
                    OrderResult(true, TradingModeStore.LIVE, "Bitget confirmed the fill (sent from this phone).", out.exchangeOrderId, confirmed = true)
                } else if (verdict == OrderConfirmation.Verdict.DEAD) {
                    val message = "Bitget cancelled the order with nothing filled."
                    resolve(entry, OrderState.REJECTED, route, out.exchangeOrderId, message, null)
                    fail(message)
                } else {
                    val message = "Bitget acknowledged the order from this phone; no fill is confirmed yet."
                    resolve(entry, OrderState.SENT, route, out.exchangeOrderId, message, null)
                    note(route, message)
                    OrderResult(true, TradingModeStore.LIVE, message, out.exchangeOrderId)
                }
            }
            DirectStatus.AMBIGUOUS -> {
                orderFailures++
                stage("ORDER_SUBMISSION", PhoneVerifier.PENDING, out.message)
                resolve(entry, OrderState.AMBIGUOUS, route, null, out.message, price)
                note(route, out.message)
                fail("${out.message} The order was not resubmitted.")
            }
            DirectStatus.NOT_SENT, DirectStatus.REJECTED -> {
                orderFailures++
                stop("ORDER_SUBMISSION", out.message)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Maintenance: reconcile, sync, safety

    /** Persist one exchange order lifecycle under its original entry session, even when it closes in another session. */
    private suspend fun persistLifecycle(entry: LedgerEntry, closed: Boolean) {
        if (closed) runCatching {
            val flowId = OrderFlowSniper.auditFlowId(entry.clientOrderId)
            DecisionAudit.record(AuditRecord(
                atMs = System.currentTimeMillis(), mode = TradingModeStore.LIVE, symbol = entry.symbol,
                agent = "Order Flow Sniper Outcome", stage = AuditStage.EXIT, outcome = AuditOutcome.EXECUTED,
                reason = "Position closed on exchange; realised PnL is not available from this lifecycle snapshot.",
                conditions = listOf(AuditCondition("realised_pnl_available", null, "false")),
                flowId = flowId
            ))
        }
        val session = entry.entrySession ?: return
        if (session !in setOf("NEW_YORK", "LONDON", "ASIA") || entry.strategyId == null) return
        val token = AuthRepository.idToken() ?: return
        val trade = JSONObject()
            .put("tradeId", entry.clientOrderId)
            .put("entrySession", session)
            .put("entryTime", java.time.Instant.ofEpochMilli(entry.createdAt).toString())
            .put("exitSession", if (closed) SessionRuntime.current()?.name ?: "OUTSIDE_SESSION" else JSONObject.NULL)
            .put("exitTime", if (closed) java.time.Instant.now().toString() else JSONObject.NULL)
            .put("strategyId", entry.strategyId)
            .put("strategyVersion", entry.strategyVersion ?: entry.strategyId)
            .put("context", JSONObject().put("symbol", entry.symbol).put("exchange", entry.exchange)
                .put("side", entry.side).put("capitalUsd", entry.capitalUsd).put("leverage", entry.leverage)
                .put("entryPrice", entry.entryPrice ?: JSONObject.NULL).put("exchangeOrderId", entry.exchangeOrderId ?: JSONObject.NULL)
                .put("note", entry.note).put("exitPnl", "not_available_from_position_snapshot"))
        try {
            ApiClient.postJson("/api/critic", JSONObject().put("action", "lifecycle").put("session", session).put("trade", trade).toString(), token)
        } catch (c: CancellationException) { throw c } catch (_: Exception) { /* local order ledger remains available for retry/reconciliation */ }
    }

    // ---------------------------------------------------------------------------------------------------------------

    private suspend fun tick(full: Boolean) = maintenance.withLock {
        val now = System.currentTimeMillis()
        if (full || now - lastReconcileTry >= 10_000L) {
            lastReconcileTry = now
            reconcile()
            syncDirectOrders()
        }
        ExecutionVerification.advanceIfDue(now)
        if (now - lastPhoneCheck >= 60_000L) {
            lastPhoneCheck = now
            scope.launch { PhoneVerification.advance() }
        }
        anyDirectReady = directReady("bitget")
        val usable = BackendConfig.isConfigured && BackendHealthMonitor.health.value.usable
        SafetyGate.evaluate(context(null, usable, anyDirectReady))
        publish()
    }

    private fun publish() {
        val live = OrderLedger.all().filter { it.mode == TradingModeStore.LIVE }
        _status.value = RouteStatus(
            lastRoute, lastDetail, lastAt, anyDirectReady, lastReconcileAt?.let { System.currentTimeMillis() - it },
            live.count { it.unresolved }, live.count { it.state == OrderState.CONFIRMED },
            live.count { it.route.startsWith("direct") && it.active }, OrderLedger.unsynced().size
        )
    }

    private fun strOrNull(j: JSONObject, key: String): String? = if (j.isNull(key) || !j.has(key)) null else j.optString(key).takeIf { it.isNotEmpty() }

    private suspend fun backendLookup(ex: String, e: LedgerEntry, token: String): OrderLookup = try {
        val r = ApiClient.get("/api/orders/status?exchange=$ex&symbol=${e.symbol}&clientOrderId=${e.clientOrderId}", token)
        val j = if (r.code == 200) JSONObject(r.body) else null
        when {
            j == null || !j.optBoolean("ok", false) -> OrderLookup.Unknown
            j.optBoolean("found", false) -> OrderLookup.Found(j.optString("status"), strOrNull(j, "exchangeOrderId"), if (j.isNull("avgPrice")) null else j.optDouble("avgPrice").takeIf { it > 0.0 })
            else -> OrderLookup.NotFound
        }
    } catch (c: CancellationException) { throw c } catch (_: Exception) { OrderLookup.Unknown }

    private suspend fun fetchPositions(ex: String, isDirect: Boolean, creds: VenueCredentials?, token: String?): List<ExchangePosition>? = try {
        if (isDirect) direct.positions(ex, creds!!)
        else {
            val r = ApiClient.get("/api/positions?exchange=$ex", token)
            if (r.code == 200) ExchangePositions.fromBackend(r.body) else null
        }
    } catch (c: CancellationException) { throw c } catch (_: Exception) { null }

    /**
     * Brings the ledger in line with the exchange: resolves orders of unknown outcome by client id, confirms that open
     * positions still carry exchange-side SL/TP, and closes ledger entries whose position is gone. Each route is checked
     * against the account that route traded on (backend account vs the device's own keys).
     */
    private suspend fun reconcile() {
        val now = System.currentTimeMillis()
        // An intent that never left the device (process died between begin and send) cannot have opened anything.
        OrderLedger.all().filter { it.mode == TradingModeStore.LIVE && it.state == OrderState.PENDING && it.route == "pending" && now - it.createdAt > 60_000L }
            .forEach { OrderLedger.update(it.clientOrderId) { e -> e.copy(state = OrderState.REJECTED, note = "Never sent (app restarted before submission)") } }

        val active = OrderLedger.all().filter { it.mode == TradingModeStore.LIVE && it.active }
        _livePositions.value = _livePositions.value.filterKeys { id -> active.any { it.clientOrderId == id } }
        if (active.isEmpty()) { lastReconcileAt = now; return }
        var allOk = true
        for ((key, list) in active.groupBy { it.exchange to it.route.startsWith("direct") }) {
            val (ex, isDirect) = key
            val creds = if (isDirect) credentialsFor(ex) else null
            val token = if (!isDirect) AuthRepository.idToken() else null
            val reachable = if (isDirect) creds != null else (token != null && BackendConfig.isConfigured && BackendHealthMonitor.health.value.usable)
            if (!reachable) { allOk = false; continue }

            for (e in list.filter { it.unresolved && it.route != "pending" }) {
                val lookup = if (isDirect) direct.lookupOrder(ex, creds!!, e.symbol, e.clientOrderId) else backendLookup(ex, e, token!!)
                when (lookup) {
                    is OrderLookup.Found -> {
                        when (OrderConfirmation.classify(lookup.status)) {
                            OrderConfirmation.Verdict.DEAD -> resolve(e, OrderState.REJECTED, e.route, lookup.exchangeOrderId, "Exchange reports ${lookup.status}", null)
                            OrderConfirmation.Verdict.FILLED -> {
                                resolve(e, OrderState.CONFIRMED, e.route, lookup.exchangeOrderId, "Confirmed by reconciliation (${lookup.status})", lookup.avgPrice)
                                OrderLedger.get(e.clientOrderId)?.let { persistLifecycle(it, closed = false) }
                            }
                            // Resting on the book: still not an execution.
                            OrderConfirmation.Verdict.WAIT -> allOk = false
                        }
                    }
                    OrderLookup.NotFound ->
                        if (now - e.createdAt > 60_000L) resolve(e, OrderState.REJECTED, e.route, null, "Exchange has no record of this order", null)
                    OrderLookup.Unknown -> allOk = false
                }
            }

            val positions = fetchPositions(ex, isDirect, creds, token)
            if (positions == null) { allOk = false; continue }
            for (e in list.mapNotNull { OrderLedger.get(it.clientOrderId) }.filter { it.state == OrderState.CONFIRMED }) {
                val p = positions.firstOrNull { it.symbol == e.symbol && it.side == e.side }
                if (p != null) {
                    _livePositions.value = _livePositions.value + (e.clientOrderId to p)
                    LiquidationRisk.view(e.side, p.entryPrice.takeIf { it > 0.0 } ?: e.entryPrice ?: 0.0, p.notionalUsd / p.size.coerceAtLeast(1e-12), e.leverage, p.liquidationPrice)?.let { v ->
                        if (LiquidationRisk.shouldAlert(e.clientOrderId, v.level)) {
                            TelegramBridge.alert("LIQUIDATION RISK (Live): ${e.symbol} ${e.side} is ${(v.usedShare * 100).toInt()}% of the way to liquidation at ${LiquidationRisk.describe(v)}.")
                        }
                    }
                    managePositionOnExchange(e, p, now, isDirect, creds, token)
                } else if (now - e.createdAt > 15_000L) {
                    val closed = OrderLedger.update(e.clientOrderId) { it.copy(state = OrderState.CLOSED, note = "Position no longer open on the exchange (TP/SL or manual close). Realised PnL is not recorded here.") }
                    if (closed != null) persistLifecycle(closed, closed = true)
                    TelegramBridge.alert("LIVE POSITION CLOSED: ${e.symbol} ${e.side} is no longer open on the exchange.")
                    AgentActivityBus.operation(e.symbol, "LIVE POSITION CLOSED", "Exchange no longer reports this position; likely exchange TP/SL or manual close. Realized PnL is not inferred.", e.side)
                }
            }
        }
        if (allOk) lastReconcileAt = now
    }


    /**
     * One reconciliation pass over a confirmed Live position, in order: make sure the exchange holds a stop-loss, then
     * invalidation and maximum-holding-time exits, then the take-profit ladder, then the profit-only trailing stop.
     * Only a position whose stop the exchange has reported or accepted is marked protected.
     */
    private suspend fun managePositionOnExchange(e: LedgerEntry, p: ExchangePosition, now: Long, isDirect: Boolean, creds: VenueCredentials?, token: String?) {
        OrderLedger.update(e.clientOrderId) {
            it.copy(entryPrice = p.entryPrice.takeIf { px -> px > 0.0 } ?: it.entryPrice, initialSize = it.initialSize ?: p.size.takeIf { s -> s > 0.0 })
        }
        if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) {
            // Take-profit only by design: nothing to place or repair, and no position is closed for lacking a stop.
            if (!e.protectionVerified || e.stopFailures > 0) {
                OrderLedger.update(e.clientOrderId) { it.copy(protectionVerified = true, stopFailures = 0, note = "No loss-side stop by design; a net-profit stop follows once the price allows") }
            }
        } else if (p.stopLoss != null) {
            if (!e.protectionVerified || e.stopFailures > 0) {
                OrderLedger.update(e.clientOrderId) { it.copy(protectionVerified = true, stopFailures = 0, note = "Protected: exchange holds a stop-loss at ${p.stopLoss}") }
            }
        } else if (now - e.createdAt > STOP_CONFIRM_MS) {
            ensureStop(OrderLedger.get(e.clientOrderId) ?: e, p, isDirect, creds, token)
            return
        } else return
        val current = OrderLedger.get(e.clientOrderId) ?: return
        if (exitIfDue(current, p, now, isDirect, creds, token)) return
        if (p.entryPrice > 0.0 && !managePartial(current, p, isDirect, creds, token)) updateLiveTrailingStop(current, p, isDirect, creds, token)
        if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) manageProfitTpsl(OrderLedger.get(e.clientOrderId) ?: return, p, isDirect, creds, token)
    }

    /**
     * Keeps a net-profit take-profit on the exchange and, once the price is far enough, a net-profit stop. Returns what
     * could not be done, or null. Nothing is recorded as set unless the exchange accepted it.
     */
    private suspend fun manageProfitTpsl(entry: LedgerEntry, position: ExchangePosition, isDirect: Boolean, creds: VenueCredentials?, token: String?): String? {
        if (entry.exchange != "bitget" || entry.partialState == "closing") return null
        val entryPx = position.entryPrice.takeIf { it > 0.0 } ?: return "the entry price is not known"
        val instrument = InstrumentRepository.resolve(entry.exchange, entry.symbol) ?: return "instrument rules unavailable"
        val mark = MarketRepository.lastPrice(entry.symbol, entry.exchange) ?: return "no current price"
        val side = entry.side
        var failure: String? = null

        val target = NetProfitTpsl.takeProfitToPlace(side, entryPx, mark, position.takeProfit, entry.tpPrice, entry.wantedTpPrice, entry.tpPercent)
        if (target != null) {
            val rounded = OrderMath.roundToTick(target, instrument.tickSize)
            val (ok, detail) = sendTpsl(entry, "pos_profit", OrderMath.format(rounded, instrument.tickSize), isDirect, creds, token)
            if (ok) {
                OrderLedger.update(entry.clientOrderId) { it.copy(tpPrice = rounded) }
                AgentActivityBus.operation(entry.symbol, "TAKE-PROFIT SET", "Bitget accepted a take-profit at $rounded.", side)
            } else failure = "take-profit not set ($detail)"
        }

        // Automatic mode compares against the tighter of the two, so a stop tightened at Bitget is never loosened.
        val held = if (entry.wantedStopPrice != null) entry.trailingStopPrice ?: position.stopLoss
            else listOfNotNull(entry.trailingStopPrice, position.stopLoss).maxByOrNull { NetProfitTpsl.pct(side, entryPx, it) }
        val lock = if (entry.tpLevel > 0) TakeProfitLadder.lockStop(side, entryPx, entry.tpPercent, TradingSettings.takeProfitLevels, entry.tpLevel) else null
        val stop = NetProfitTpsl.stop(side, entryPx, mark, held, entry.wantedStopPrice, lock)
        if (stop != null && NetProfitTpsl.pct(side, entryPx, stop) > TakeProfitLadder.ROUND_TRIP_PCT) {
            val rounded = OrderMath.roundToTick(stop, instrument.tickSize)
            val behindMark = if (side == "SHORT") rounded > mark else rounded < mark
            if (behindMark && (held == null || !NetProfitTpsl.near(held, rounded))) {
                val (ok, detail) = sendTpsl(entry, "pos_loss", OrderMath.format(rounded, instrument.tickSize), isDirect, creds, token)
                if (ok) {
                    OrderLedger.update(entry.clientOrderId) { it.copy(trailingStopPrice = rounded, note = "Net-profit stop on Bitget at $rounded") }
                    AgentActivityBus.operation(entry.symbol, "PROFIT STOP SET", "Bitget accepted a stop at $rounded, on the net-profit side of the entry.", side)
                    TelegramBridge.alert("${entry.symbol} $side: net-profit stop set at $rounded.")
                } else failure = "stop not set ($detail)"
            }
        }
        failure?.let { why ->
            val note = "TP/SL: $why".take(200)
            if (OrderLedger.get(entry.clientOrderId)?.note != note) {
                OrderLedger.update(entry.clientOrderId) { it.copy(note = note) }
                AgentActivityBus.operation(entry.symbol, "TP/SL FAILED", why, side)
            }
        }
        return failure
    }

    private suspend fun sendTpsl(entry: LedgerEntry, planType: String, price: String, isDirect: Boolean, creds: VenueCredentials?, token: String?): Pair<Boolean, String> {
        if (isDirect) {
            if (creds == null) return false to "no device API keys"
            val r = direct.setPositionTpsl(creds, entry.symbol, entry.side, planType, price)
            return (r.status == DirectStatus.ACCEPTED) to r.message
        }
        if (token == null) return false to "not signed in"
        return try {
            val body = JSONObject().put("exchange", entry.exchange).put("symbol", entry.symbol).put("side", entry.side)
                .put("planType", planType).put("triggerPrice", price).toString()
            val r = ApiClient.postJson("/api/positions/set-tpsl", body, token)
            val j = try { JSONObject(r.body) } catch (_: Exception) { null }
            (r.code in 200..299 && j?.optBoolean("ok", false) == true) to j?.optString("error").orEmpty().ifEmpty { "HTTP ${r.code}" }
        } catch (c: CancellationException) { throw c } catch (e: Exception) { false to DirectExchange.describe(e) }
    }

    /**
     * The TP/SL editor for a Live position. Null [tp] keeps the take-profit; null [stop] makes the stop automatic.
     * The choice covers every order Bitget holds in the same position.
     */
    suspend fun setLiveTpsl(clientOrderId: String, tp: Double?, stop: Double?): ManualClose =
        scope.async { maintenance.withLock { setLiveTpslLocked(clientOrderId, tp, stop) } }.await()

    private suspend fun setLiveTpslLocked(clientOrderId: String, tp: Double?, stop: Double?): ManualClose {
        val entry = OrderLedger.get(clientOrderId)
        ManualClosePolicy.refusal(entry, null, System.currentTimeMillis())?.let { return ManualClose(false, it) }
        val open = entry!!
        val isDirect = open.route.startsWith("direct")
        val creds = if (isDirect) credentialsFor(open.exchange) else null
        val token = if (!isDirect) AuthRepository.idToken() else null
        val position = fetchPositions(open.exchange, isDirect, creds, token)
            ?.firstOrNull { it.symbol == open.symbol && it.side == open.side }
            ?: return ManualClose(false, "Bitget's position could not be read; nothing was changed.")
        val instrument = InstrumentRepository.resolve(open.exchange, open.symbol) ?: return ManualClose(false, "Instrument rules unavailable; nothing was changed.")
        val mark = MarketRepository.lastPrice(open.symbol, open.exchange) ?: return ManualClose(false, "No current price; nothing was changed.")
        val newTp = tp?.let { OrderMath.roundToTick(it, instrument.tickSize) }
        val newStop = stop?.let { OrderMath.roundToTick(it, instrument.tickSize) }
        NetProfitTpsl.refusal(open.side, position.entryPrice, mark, newTp, newStop, position.takeProfit ?: open.tpPrice)
            ?.let { return ManualClose(false, it) }
        val siblings = OrderLedger.openLive().filter {
            it.symbol == open.symbol && it.side == open.side && it.route.startsWith("direct") == isDirect
        }
        siblings.forEach { s ->
            OrderLedger.update(s.clientOrderId) {
                it.copy(
                    wantedTpPrice = newTp ?: it.wantedTpPrice, wantedStopPrice = newStop,
                    tpPercent = if (newTp == null) it.tpPercent else NetProfitTpsl.pct(open.side, position.entryPrice, newTp)
                )
            }
        }
        val failure = manageProfitTpsl(OrderLedger.get(clientOrderId) ?: open, position, isDirect, creds, token)
        val done = OrderLedger.get(clientOrderId) ?: open
        // The exchange holds one TP and one stop per position, so the other orders in it share what was accepted.
        siblings.filter { it.clientOrderId != clientOrderId }.forEach { s ->
            OrderLedger.update(s.clientOrderId) { it.copy(tpPrice = done.tpPrice, trailingStopPrice = done.trailingStopPrice) }
        }
        if (failure != null) return ManualClose(false, "Saved, but Bitget did not take it: $failure. The app will try again.")
        val waiting = newStop != null && done.trailingStopPrice?.let { NetProfitTpsl.near(it, newStop) } != true
        return ManualClose(true, if (waiting) "Saved. The stop goes to Bitget once the price passes it, while the app is running." else "TP/SL updated.")
    }

    /** Places the missing structural stop. If the exchange refuses it repeatedly, the unprotected position is closed. */
    private suspend fun ensureStop(entry: LedgerEntry, position: ExchangePosition, isDirect: Boolean, creds: VenueCredentials?, token: String?) {
        if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) return
        val instrument = InstrumentRepository.resolve(entry.exchange, entry.symbol) ?: return
        val entryPx = position.entryPrice.takeIf { it > 0.0 } ?: entry.entryPrice ?: return
        val raw = EntryStopPolicy.referenceStop(entry.side, entryPx, entry.slPercent) ?: return
        val stop = OrderMath.roundToTick(raw, instrument.tickSize)
        if (moveStop(entry, position, stop, isDirect, creds, token, protective = true)) {
            OrderLedger.update(entry.clientOrderId) { it.copy(protectionVerified = true, stopFailures = 0, note = "Protected: stop-loss placed at $stop") }
            AgentActivityBus.operation(entry.symbol, "STOP-LOSS PLACED", "Exchange accepted a protective stop at $stop.", entry.side)
            return
        }
        val failures = entry.stopFailures + 1
        OrderLedger.update(entry.clientOrderId) { it.copy(protectionVerified = false, stopFailures = failures, note = "NOT PROTECTED: stop-loss was not accepted ($failures)") }
        TelegramBridge.alert("UNPROTECTED POSITION: ${entry.symbol} ${entry.side} has no exchange stop-loss (attempt $failures).")
        if (failures >= MAX_STOP_FAILURES) closeAll(entry, position, "no stop-loss could be placed", isDirect, creds, token)
    }

    /** Invalidation (closed 15m candle back through the setup level) and maximum holding time (only when in profit). */
    private suspend fun exitIfDue(entry: LedgerEntry, position: ExchangePosition, now: Long, isDirect: Boolean, creds: VenueCredentials?, token: String?): Boolean {
        if (entry.partialState == "pending" || entry.partialState == "closing") return false
        // A close through the setup level is a discretionary stop-loss, so it is off together with the exchange stop.
        val level = if (EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) entry.invalidationPrice else null
        if (level != null) {
            val bar = MarketRepository.klines(entry.symbol, entry.exchange, "15m", 4)
                .lastOrNull { it.t + 15 * 60_000L <= now && it.t >= entry.createdAt }
            if (bar != null && TakeProfitLadder.invalidated(entry.side, bar.c, level)) {
                return closeAll(entry, position, "setup invalidated (15m close ${bar.c} through $level)", isDirect, creds, token)
            }
        }
        val maxHold = TakeProfitLadder.maxHoldMs(entry.strategyId) ?: return false
        val mark = MarketRepository.lastPrice(entry.symbol, entry.exchange) ?: return false
        val entryPx = position.entryPrice.takeIf { it > 0.0 } ?: return false
        val movePct = (if (entry.side == "SHORT") -1.0 else 1.0) * (mark / entryPx - 1.0) * 100.0
        if (!TakeProfitLadder.timeExitDue(entry.createdAt, now, maxHold, movePct)) return false
        return closeAll(entry, position, "maximum holding time reached in profit", isDirect, creds, token)
    }

    /**
     * The Close trade button: reads the size the exchange holds right now and market-closes it, reduce-only, on the
     * account that opened it. It is not blocked by the safety gate or the Auto switch, since it only reduces risk.
     * Runs in the router's own scope, so leaving the screen cannot cancel a close halfway.
     */
    suspend fun closeLiveManually(clientOrderId: String): ManualClose {
        val result = scope.async { maintenance.withLock { closeLiveLocked(clientOrderId) } }.await()
        if (result.accepted) scope.launch { delay(2_000L); tick(full = true) }
        return result
    }

    private suspend fun closeLiveLocked(clientOrderId: String): ManualClose {
        val entry = OrderLedger.get(clientOrderId)
        ManualClosePolicy.refusal(entry, closeSentAt[clientOrderId], System.currentTimeMillis())?.let { return ManualClose(false, it) }
        val open = entry!!
        // The position lives on the account that opened it, so the other route is never used as a fallback.
        val isDirect = open.route.startsWith("direct")
        val creds = if (isDirect) credentialsFor(open.exchange) else null
        val token = if (!isDirect) AuthRepository.idToken() else null
        if (isDirect && creds == null) return ManualClose(false, "Close not sent: this position was opened with the phone's Bitget keys and they are not available.")
        if (!isDirect && (token == null || !BackendConfig.isConfigured)) return ManualClose(false, "Close not sent: sign in so the server that opened this position can close it.")
        val positions = fetchPositions(open.exchange, isDirect, creds, token)
            ?: return ManualClose(false, "Close not sent: Bitget's open positions could not be read. Try again, or close it on Bitget.")
        val position = positions.firstOrNull { it.symbol == open.symbol && it.side == open.side }
        if (position == null) {
            scope.launch { tick(full = true) }
            return ManualClose(false, "Bitget no longer reports this position; nothing was sent.")
        }
        val (status, detail) = sendFullClose(open, position, "closed manually", isDirect, creds, token, retried = false)
        return when (status) {
            DirectStatus.ACCEPTED -> ManualClose(true, "Bitget accepted the close. The position leaves this page once Bitget no longer reports it.")
            DirectStatus.AMBIGUOUS -> ManualClose(false, "Close outcome unknown ($detail). Check the position on Bitget before trying again.")
            DirectStatus.REJECTED -> ManualClose(false, "Close refused ($detail). The position is still open.")
            DirectStatus.NOT_SENT -> ManualClose(false, "Close not sent ($detail). The position is still open.")
        }
    }

    /** Market-closes the whole remaining position. Sent at most once while its outcome is unknown. */
    private suspend fun closeAll(entry: LedgerEntry, position: ExchangePosition, why: String, isDirect: Boolean, creds: VenueCredentials?, token: String?): Boolean =
        sendFullClose(entry, position, why, isDirect, creds, token, retried = true).first != DirectStatus.NOT_SENT

    /** [retried] says whether reconciliation will try again by itself after a failure. */
    private suspend fun sendFullClose(
        entry: LedgerEntry, position: ExchangePosition, why: String, isDirect: Boolean, creds: VenueCredentials?, token: String?, retried: Boolean
    ): Pair<DirectStatus, String> {
        if (entry.exchange != "bitget") return DirectStatus.NOT_SENT to "only Bitget positions can be closed"
        val instrument = InstrumentRepository.resolve(entry.exchange, entry.symbol)
            ?: return DirectStatus.NOT_SENT to "instrument rules unavailable"
        val size = OrderMath.format(position.size, instrument.qtyStep)
        val before = entry.partialState
        OrderLedger.update(entry.clientOrderId) { it.copy(partialState = "closing") }
        val clientOid = "x${System.currentTimeMillis() % 100_000}-" + entry.clientOrderId.take(36)
        closeSentAt[entry.clientOrderId] = System.currentTimeMillis()
        val (status, detail) = sendClose(entry, size, clientOid, true, isDirect, creds, token)
        if (status == DirectStatus.REJECTED || status == DirectStatus.NOT_SENT) closeSentAt.remove(entry.clientOrderId)
        val note = when (status) {
            DirectStatus.ACCEPTED -> "Position closed: $why."
            DirectStatus.AMBIGUOUS -> "Close outcome unknown ($detail); check the position. Reason: $why."
            else -> "Close failed ($detail)" + (if (retried) "; will retry" else "; the position is still open") + ". Reason: $why."
        }
        if (status == DirectStatus.REJECTED || status == DirectStatus.NOT_SENT) OrderLedger.update(entry.clientOrderId) { it.copy(partialState = before) }
        OrderLedger.update(entry.clientOrderId) { it.copy(note = note.take(200)) }
        AgentActivityBus.operation(entry.symbol, "LIVE EXIT", note, entry.side)
        TelegramBridge.alert("${entry.symbol} ${entry.side}: $note")
        return status to detail
    }

    private suspend fun sendClose(
        entry: LedgerEntry, size: String, clientOid: String, full: Boolean, isDirect: Boolean, creds: VenueCredentials?, token: String?
    ): Pair<DirectStatus, String> {
        if (isDirect) {
            if (creds == null) return DirectStatus.NOT_SENT to "no device API keys"
            val r = direct.closePartial(creds, entry.symbol, entry.side, size, clientOid)
            return r.status to r.message
        }
        if (token == null) return DirectStatus.NOT_SENT to "not signed in"
        return try {
            val body = JSONObject().put("exchange", entry.exchange).put("symbol", entry.symbol).put("side", entry.side)
                .put("size", size).put("clientOrderId", clientOid).put("full", full).toString()
            val r = ApiClient.postJson("/api/positions/partial-close", body, token)
            val j = try { JSONObject(r.body) } catch (_: Exception) { null }
            val status = when {
                j != null && j.optBoolean("ok", false) -> DirectStatus.ACCEPTED
                j != null && r.code in 400..499 -> DirectStatus.REJECTED
                else -> DirectStatus.AMBIGUOUS
            }
            status to j?.optString("error").orEmpty().ifEmpty { "HTTP ${r.code}" }
        } catch (c: CancellationException) { throw c } catch (e: Exception) {
            (if (DirectExchange.definitelyNotSent(e)) DirectStatus.NOT_SENT else DirectStatus.AMBIGUOUS) to DirectExchange.describe(e)
        }
    }

    /**
     * Runs on the router's background reconciliation cadence for every confirmed live position.
     * High-water and tightened stop are persisted in OrderLedger; exchange remains the authoritative stop executor.
     */
    private suspend fun updateLiveTrailingStop(
        entry: LedgerEntry,
        position: ExchangePosition,
        isDirect: Boolean,
        creds: VenueCredentials?,
        token: String?
    ) {
        if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) return
        val mark = MarketRepository.lastPrice(entry.symbol, entry.exchange) ?: return
        val bars = MarketRepository.klines(entry.symbol, entry.exchange, "5m", 32)
            .map { MarketCandle(it.t, it.o, it.h, it.l, it.c, it.v) }
        if (bars.size < 16) return
        val ranges = bars.takeLast(15).zipWithNext().map { (a, b) ->
            maxOf(b.high - b.low, kotlin.math.abs(b.high - a.close), kotlin.math.abs(b.low - a.close))
        }.filter { it.isFinite() && it > 0.0 }
        val atr = ranges.average().takeIf { it.isFinite() && it > 0.0 } ?: return
        val initialRisk = (entry.entryPrice ?: position.entryPrice) * entry.slPercent / 100.0
        if (initialRisk <= 0.0) return
        val oldBest = entry.trailingBestPrice ?: mark
        val entryPx = entry.entryPrice ?: position.entryPrice
        // The entry stop is the trailing profit stop-loss: it starts at the structural distance and only ever tightens.
        val referenceStop = EntryStopPolicy.referenceStop(entry.side, entryPx, entry.slPercent) ?: return
        val oldStop = entry.trailingStopPrice ?: position.stopLoss ?: referenceStop
        val previous = TrailingStopState(
            stopPrice = oldStop,
            bestPrice = oldBest,
            activated = entry.trailingActivated,
            breakEvenLocked = entry.trailingBreakEvenLocked,
            stage = if (entry.trailingActivated) "ATR_STRUCTURE_TRAILING" else "INITIAL",
            favorableR = 0.0,
            initialRiskDistance = initialRisk
        )
        val next = IntelligentTrailingStop.update(
            TrailingStopInput(entry.side, entryPx, mark, position.stopLoss ?: oldStop, atr, bars),
            previous
        ) ?: return
        val long = entry.side == "LONG"
        val instrument = InstrumentRepository.resolve(entry.exchange, entry.symbol) ?: return
        val tickUnits = next.stopPrice / instrument.tickSize
        val roundedStop = (if (long) kotlin.math.ceil(tickUnits) else kotlin.math.floor(tickUnits)) * instrument.tickSize
        if (!roundedStop.isFinite() || roundedStop <= 0.0 || (long && roundedStop >= mark) || (!long && roundedStop <= mark)) return
        // Without an exchange stop the first one placed must already lock profit (the protective path restores a missing
        // structural stop separately); an existing stop may be tightened anywhere behind the mark.
        val placeable = position.stopLoss != null || entry.trailingStopPrice != null || EntryStopPolicy.isProfitLock(entry.side, entryPx, roundedStop)
        val effectiveExchangeStop = if (long) maxOf(position.stopLoss ?: 0.0, entry.trailingStopPrice ?: 0.0)
            else minOf(position.stopLoss ?: Double.POSITIVE_INFINITY, entry.trailingStopPrice ?: Double.POSITIVE_INFINITY)
        val tightensExchangeStop = if (long) roundedStop > effectiveExchangeStop else roundedStop < effectiveExchangeStop
        val bestImproved = if (long) next.bestPrice > oldBest else next.bestPrice < oldBest
        if (!tightensExchangeStop || !placeable) {
            if (bestImproved || next.breakEvenLocked != entry.trailingBreakEvenLocked || next.activated != entry.trailingActivated) {
                OrderLedger.update(entry.clientOrderId) { it.copy(trailingBestPrice = next.bestPrice, trailingStopPrice = entry.trailingStopPrice, trailingActivated = next.activated, trailingBreakEvenLocked = next.breakEvenLocked) }
            }
            return
        }
        val updated = moveStop(entry, position, roundedStop, isDirect, creds, token)
        if (updated) {
            OrderLedger.update(entry.clientOrderId) {
                it.copy(trailingBestPrice = next.bestPrice, trailingStopPrice = roundedStop, trailingActivated = next.activated, trailingBreakEvenLocked = next.breakEvenLocked,
                    note = (if (EntryStopPolicy.isProfitLock(entry.side, entryPx, roundedStop)) "Trailing profit SL locked profit at " else "Trailing SL tightened (risk reduced) to ") + roundedStop)
            }
            AgentActivityBus.operation(entry.symbol, "LIVE TRAILING STOP", next.stage + "; exchange-side stop tightened to " + next.stopPrice +
                "; favorable excursion=" + String.format(java.util.Locale.US, "%.2f", next.favorableR) + "R.", entry.side)
        } else {
            // Do not mark the stop as updated locally when the exchange rejected or could not confirm the amendment.
            AgentActivityBus.operation(entry.symbol, "TRAILING UPDATE FAILED", "Exchange-side stop amendment was not confirmed; previous exchange stop remains authoritative.", entry.side)
        }
    }

    /** Moves the exchange-side stop on whichever account carries the position. True only when the exchange confirmed it. */
    private suspend fun moveStop(
        entry: LedgerEntry, position: ExchangePosition, stopPrice: Double, isDirect: Boolean, creds: VenueCredentials?, token: String?,
        protective: Boolean = false
    ): Boolean {
        if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) return false
        if (isDirect) return creds != null && direct.amendStopLoss(entry.exchange, creds, position, stopPrice)
        if (token == null) return false
        return try {
            val body = JSONObject().put("exchange", entry.exchange).put("symbol", entry.symbol)
                .put("side", entry.side).put("stopLoss", stopPrice).put("protective", protective).toString()
            val response = ApiClient.postJson("/api/positions/trailing-stop", body, token)
            response.code in 200..299 && JSONObject(response.body).optBoolean("ok", false)
        } catch (c: CancellationException) { throw c } catch (_: Exception) { false }
    }

    private fun setPartial(entry: LedgerEntry, state: String?, note: String) {
        OrderLedger.update(entry.clientOrderId) { it.copy(partialState = state, note = note.take(200)) }
        AgentActivityBus.operation(entry.symbol, "LIVE PARTIAL EXIT", note, entry.side)
        TelegramBridge.alert("${entry.symbol} ${entry.side}: $note")
    }

    /**
     * Take-profit ladder: closes one equal share at each of TP1..TPn-1, then locks profit with the stop. The exchange
     * take-profit closes what is left at the last level. Each close is sent at most once.
     * Returns true when it acted, so the trailing stop waits for the next pass and a fresh position reading.
     */
    private suspend fun managePartial(entry: LedgerEntry, position: ExchangePosition, isDirect: Boolean, creds: VenueCredentials?, token: String?): Boolean {
        if (entry.exchange != "bitget") return false
        val instrument = InstrumentRepository.resolve(entry.exchange, entry.symbol) ?: return false
        val levels = TradingSettings.takeProfitLevels
        if (entry.partialState == "stop") {
            if (!EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY) {
                setPartial(entry, "done", "TP${entry.tpLevel}: take-profit level booked; no stop is placed (stop-losses are off).")
                return true
            }
            val raw = TakeProfitLadder.lockStop(entry.side, position.entryPrice, entry.tpPercent, levels.coerceAtLeast(2), entry.tpLevel)
            val stop = OrderMath.roundToTick(raw, instrument.tickSize)
            val held = position.stopLoss
            val already = held != null && if (entry.side == "LONG") held >= stop else held <= stop
            if (already || moveStop(entry, position, stop, isDirect, creds, token)) {
                setPartial(entry, "done", "TP${entry.tpLevel}: stop locked in profit at $stop.")
                return true
            }
            return false
        }
        if ((entry.partialState != null && entry.partialState != "done") || !TradingSettings.livePartials) return false
        val mark = MarketRepository.lastPrice(entry.symbol, entry.exchange) ?: return false
        val movePct = (if (entry.side == "SHORT") -1.0 else 1.0) * (mark / position.entryPrice - 1.0) * 100.0
        val level = TakeProfitLadder.due(movePct, entry.tpPercent, levels, entry.tpLevel) ?: return false
        val qty = TakeProfitLadder.quantity(entry.initialSize ?: position.size, position.size, levels, instrument.qtyStep, instrument.minQty) ?: return false
        val size = OrderMath.format(qty, instrument.qtyStep)
        val clientOid = "p$level-" + entry.clientOrderId.take(36)
        // Recorded before sending, so a crash or lost answer can never send a second close.
        OrderLedger.update(entry.clientOrderId) { it.copy(partialState = "pending") }
        val (outcome, detail) = sendClose(entry, size, clientOid, false, isDirect, creds, token)
        when (outcome) {
            DirectStatus.ACCEPTED -> {
                OrderLedger.update(entry.clientOrderId) { it.copy(tpLevel = level) }
                setPartial(entry, "stop", "TP$level of $levels: $size closed.")
            }
            DirectStatus.REJECTED -> setPartial(entry, "failed", "TP$level close refused ($detail); the rest keeps its stop and target.")
            DirectStatus.NOT_SENT -> OrderLedger.update(entry.clientOrderId) { it.copy(partialState = entry.partialState) }
            DirectStatus.AMBIGUOUS -> setPartial(entry, "pending", "TP$level close outcome unknown ($detail); it will not be re-sent. Check the position size.")
        }
        return outcome != DirectStatus.NOT_SENT
    }

    /** Reports orders executed directly (while the backend was down) to /api/ledger/sync so the audit trail stays complete. */
    private suspend fun syncDirectOrders() {
        val pending = OrderLedger.unsynced()
        if (pending.isEmpty() || !BackendConfig.isConfigured || !BackendHealthMonitor.health.value.usable) return
        val token = AuthRepository.idToken() ?: return
        for (chunk in pending.chunked(50)) {
            val arr = JSONArray()
            chunk.forEach { e ->
                arr.put(JSONObject().put("clientOrderId", e.clientOrderId).put("exchange", e.exchange).put("symbol", e.symbol).put("side", e.side)
                    .put("capitalUsd", e.capitalUsd).put("leverage", e.leverage).put("tpPercent", e.tpPercent).put("slPercent", e.slPercent)
                    .put("exchangeOrderId", e.exchangeOrderId ?: JSONObject.NULL).put("route", e.route).put("status", "accepted"))
            }
            try {
                val r = ApiClient.postJson("/api/ledger/sync", JSONObject().put("orders", arr).toString(), token)
                if (r.code in 200..299 && JSONObject(r.body).optBoolean("ok", false)) {
                    chunk.forEach { e -> OrderLedger.update(e.clientOrderId) { it.copy(synced = true) } }
                }
            } catch (c: CancellationException) { throw c } catch (_: Exception) { /* retried on the next tick */ }
        }
    }
}
