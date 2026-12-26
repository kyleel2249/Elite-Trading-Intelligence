package com.scalper.bot.agents

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.math.abs

enum class FloorEventKind { CYCLE_START, PHASE, DECISION, POSITION_OPENED, POSITION_CLOSED, SKIPPED, OPERATION }

/** One real thing an agent did. Nothing here is generated for show: every event comes from a cycle report or a trade open/close. */
data class FloorEvent(
    val id: Long,
    val atMs: Long,
    val kind: FloorEventKind,
    val role: AgentRole?,
    val symbol: String,
    val text: String,
    val side: String? = null,
    val pnlUsd: Double? = null,
    val decision: CycleDecision? = null
) {
    val title: String
        get() = role?.label ?: when (kind) {
            FloorEventKind.CYCLE_START -> "Cycle"
            FloorEventKind.DECISION -> "Decision"
            FloorEventKind.POSITION_OPENED -> "Opened"
            FloorEventKind.POSITION_CLOSED -> "Closed"
            FloorEventKind.SKIPPED -> "Skipped"
            FloorEventKind.PHASE -> "Agent"
            FloorEventKind.OPERATION -> "Activity"
        }
}

/** The currently open position, as the Trade loop actually opened it. */
data class FloorPosition(
    val id: String,
    val symbol: String,
    val broker: String,
    val side: String,
    val entry: Double,
    val tp: Double,
    val sl: Double,
    val capitalUsd: Double,
    val leverage: Int,
    val openedAtMs: Long
)

/**
 * Shared, Compose-observable activity feed for the Live Floor. Writers: [AgentsHub] (cycles, closes) and
 * AutonomousTradeEngine (opens). The UI only reads. Copy-on-write lists keep it safe across threads.
 */
object AgentActivityBus {
    private const val MAX_EVENTS = 200
    private const val INTENT_MAX_AGE_MS = 30_000L

    private class PendingIntent(val symbol: String, val side: String, val tpPct: Double, val slPct: Double, val atMs: Long)

    private val lock = Any()
    private var seq = 0L
    private var pendingIntent: PendingIntent? = null

    /** Receives every agent, scanner, risk and execution event for permanent session history. */
    @Volatile var sink: ((FloorEvent) -> Unit)? = null

    var events by mutableStateOf<List<FloorEvent>>(emptyList())
        private set
    var openPositions by mutableStateOf<List<FloorPosition>>(emptyList())
        private set
    /** The most recently opened position still open. */
    val openPosition: FloorPosition? get() = openPositions.lastOrNull()

    private fun emit(
        kind: FloorEventKind,
        role: AgentRole?,
        symbol: String,
        text: String,
        side: String? = null,
        pnlUsd: Double? = null,
        decision: CycleDecision? = null
    ) {
        synchronized(lock) {
            seq += 1
            val e = FloorEvent(seq, System.currentTimeMillis(), kind, role, symbol, text, side, pnlUsd, decision)
            val next = events + e
            events = if (next.size > MAX_EVENTS) next.takeLast(MAX_EVENTS) else next
            // Persist every event, including scanner/risk/execution operations, for the session PDF and replay feed.
            sink?.invoke(e)
        }
    }

    private fun price(d: Double): String = if (abs(d) >= 100.0) String.format(Locale.US, "%.2f", d) else String.format(Locale.US, "%.5f", d)

    fun cycleStarted(symbol: String, broker: String, dataLabel: String) {
        emit(FloorEventKind.CYCLE_START, null, symbol, "Cycle started on $symbol ($broker) with $dataLabel candles.")
    }

    /** Publishes a real scanner, strategy, risk, execution or recovery action to the visual activity timeline. */
    fun operation(symbol: String = "MARKET", stage: String, detail: String, side: String? = null, decision: CycleDecision? = null) {
        emit(FloorEventKind.OPERATION, AgentRole.TRADER, symbol, "[$stage] $detail", side, null, decision)
    }

    fun cycleSkipped(symbol: String, reason: String) {
        emit(FloorEventKind.SKIPPED, null, symbol, reason)
    }

    /** Emits every phase the agents actually logged, in order, then the final decision. */
    fun cycleFinished(symbol: String, report: CycleReport) {
        report.phases.forEach { emit(FloorEventKind.PHASE, it.role, symbol, it.text) }
        val summary = buildString {
            append(report.decision.name)
            report.side?.let { append(' ').append(it) }
            append(" \u2022 ").append(report.dataLabel)
        }
        emit(FloorEventKind.DECISION, AgentRole.TRADER, symbol, summary, report.side, null, report.decision)
        val intent = report.intent
        val side = report.side
        synchronized(lock) {
            pendingIntent = if (report.decision == CycleDecision.TRADE && intent != null && side != null) {
                PendingIntent(symbol, side, intent.tpPercent, intent.slPercent, System.currentTimeMillis())
            } else null
        }
    }

    /**
     * Called when a position is opened. If it follows a TRADE decision for the same symbol and side, the
     * strategy's own TP/SL percentages are used for the levels, because those are what the exit logic enforces.
     */
    fun positionOpened(
        id: String,
        symbol: String,
        broker: String,
        side: String,
        entry: Double,
        takeProfit: Double,
        stopLoss: Double,
        capitalUsd: Double,
        leverage: Int
    ) {
        val now = System.currentTimeMillis()
        var tp = takeProfit
        var sl = stopLoss
        synchronized(lock) {
            val p = pendingIntent
            pendingIntent = null
            if (p != null && p.symbol == symbol && p.side == side && now - p.atMs <= INTENT_MAX_AGE_MS && entry > 0.0) {
                val dir = if (side == "SHORT") -1.0 else 1.0
                tp = entry * (1.0 + dir * p.tpPct / 100.0)
                sl = entry * (1.0 - dir * p.slPct / 100.0)
            }
            openPositions = openPositions.filterNot { it.id == id } + FloorPosition(id, symbol, broker, side, entry, tp, sl, capitalUsd, leverage, now)
        }
        emit(
            FloorEventKind.POSITION_OPENED, AgentRole.TRADER, symbol,
            "$side $symbol opened at ${price(entry)} \u2022 TP ${price(tp)} \u2022 SL ${price(sl)}",
            side
        )
    }

    fun positionClosed(symbol: String, side: String, pnlUsd: Double, pnlPct: Double, reason: String, mode: String, id: String = "") {
        synchronized(lock) {
            val gone = openPositions.firstOrNull { it.id == id } ?: openPositions.lastOrNull { it.symbol == symbol && it.side == side }
            if (gone != null) openPositions = openPositions - gone
        }
        emit(
            FloorEventKind.POSITION_CLOSED, AgentRole.TRADER, symbol,
            "$symbol $side closed \u2022 $reason \u2022 $mode \u2022 PnL ${String.format(Locale.US, "%+.4f", pnlUsd)} USDT (${String.format(Locale.US, "%+.3f", pnlPct)}%)",
            side, pnlUsd
        )
    }

    internal fun resetForTest() {
        synchronized(lock) {
            seq = 0L
            pendingIntent = null
            events = emptyList()
            openPositions = emptyList()
        }
    }
}
