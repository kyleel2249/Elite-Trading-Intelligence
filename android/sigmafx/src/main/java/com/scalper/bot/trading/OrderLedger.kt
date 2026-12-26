package com.scalper.bot.trading

import android.content.Context
import com.scalper.bot.data.TradingModeStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class OrderState { PENDING, SENT, CONFIRMED, REJECTED, AMBIGUOUS, CLOSED }

data class LedgerEntry(
    val clientOrderId: String,
    val symbol: String,
    val exchange: String,
    val side: String,
    val capitalUsd: Double,
    val leverage: Int,
    val tpPercent: Double,
    val slPercent: Double,
    val mode: String,
    val route: String,
    val state: OrderState,
    val exchangeOrderId: String?,
    val entryPrice: Double?,
    val notionalUsd: Double,
    val createdAt: Long,
    val updatedAt: Long,
    val note: String,
    val protectionVerified: Boolean,
    val botName: String,
    val strategyId: String?,
    val synced: Boolean,
    val trailingBestPrice: Double? = null,
    val trailingStopPrice: Double? = null,
    val trailingActivated: Boolean = false,
    val trailingBreakEvenLocked: Boolean = false,
    val entrySession: String? = null,
    val strategyVersion: String? = null,
    /** Null, "pending" (outcome unknown, never re-sent), "stop" (half closed, stop still to move), "done" or "failed". */
    val partialState: String? = null,
    /** Take-profit levels already taken, the position size before the first one, and failed stop placements. */
    val tpLevel: Int = 0,
    val initialSize: Double? = null,
    val stopFailures: Int = 0,
    /** A closed 15m candle beyond this price ends the trade (the setup is no longer valid). */
    val invalidationPrice: Double? = null,
    /** The user's own take-profit and stop, and the take-profit the exchange last accepted from the app. */
    val wantedTpPrice: Double? = null,
    val wantedStopPrice: Double? = null,
    val tpPrice: Double? = null
) {
    /** In flight, filled and open, or of unknown outcome. Several active orders may exist on one symbol. */
    val active: Boolean get() = state == OrderState.PENDING || state == OrderState.SENT || state == OrderState.CONFIRMED || state == OrderState.AMBIGUOUS
    /** Order whose outcome on the exchange is not yet known. */
    val unresolved: Boolean get() = state == OrderState.PENDING || state == OrderState.SENT || state == OrderState.AMBIGUOUS
}

sealed interface BeginResult {
    data class Allowed(val entry: LedgerEntry) : BeginResult
    data class Duplicate(val reason: String) : BeginResult
}

/**
 * Durable record of every live order intent. Its job is duplicate prevention: a short cooldown against retry storms, and a
 * single idempotency key (clientOrderId) that stays the same across the backend attempt and any direct-exchange fallback,
 * so the exchange itself rejects a second submission. There is no application limit on how many positions or orders may be
 * active on a symbol at once.
 */
object OrderLedger {
    private const val COOLDOWN_MS = 20_000L
    private const val MAX_ENTRIES = 400
    private const val KEEP_FINISHED_MS = 7L * 24 * 3600 * 1000

    private val entries = ArrayList<LedgerEntry>()
    /** Told about every new or changed order (old is null for a new one); feeds the decision audit. */
    @Volatile var observer: ((LedgerEntry?, LedgerEntry) -> Unit)? = null

    private fun observe(old: LedgerEntry?, next: LedgerEntry) {
        try { observer?.invoke(old, next) } catch (_: Exception) { /* auditing must never affect an order */ }
    }
    @Volatile private var file: File? = null

    fun init(context: Context) = initDir(context.applicationContext.filesDir)

    @Synchronized
    fun initDir(dir: File) {
        if (file != null) return
        file = File(dir, "order_ledger.json")
        entries.clear()
        try {
            val f = file
            if (f != null && f.isFile) {
                val arr = JSONArray(f.readText())
                var removedLegacyEntries = false
                for (i in 0 until arr.length()) {
                    val entry = fromJson(arr.getJSONObject(i)) ?: continue
                    if (entry.mode == TradingModeStore.LIVE) entries += entry else removedLegacyEntries = true
                }
                if (removedLegacyEntries) persist()
            }
        } catch (_: Exception) { /* unreadable ledger starts empty; exchange reconciliation re-discovers positions */ }
    }

    @Synchronized
    fun begin(
        symbol: String, exchange: String, side: String, capitalUsd: Double, leverage: Int, tpPercent: Double, slPercent: Double,
        mode: String, botName: String, strategyId: String?, now: Long = System.currentTimeMillis(),
        entrySession: String? = null, strategyVersion: String? = null,
        clientOrderId: String = UUID.randomUUID().toString()
    ): BeginResult {
        require(mode == TradingModeStore.LIVE) { "Only Live exchange orders can be recorded." }
        val ex = exchange.lowercase()
        // The per-symbol "one active order" block is removed: positions are not capped by the application. Only an
        // identical submission seconds after the last one (a retry storm) is refused.
        val recent = entries.firstOrNull { it.mode == mode && it.exchange == ex && it.symbol == symbol && it.side == side && now - it.createdAt < COOLDOWN_MS && it.state != OrderState.REJECTED }
        if (recent != null) return BeginResult.Duplicate("Duplicate prevented: $symbol $side was submitted ${(now - recent.createdAt) / 1000}s ago.")
        val entry = LedgerEntry(
            clientOrderId, symbol, ex, side, capitalUsd, leverage, tpPercent, slPercent, mode, "pending", OrderState.PENDING,
            null, null, capitalUsd * leverage, now, now, "", false, botName, strategyId, false,
            entrySession = entrySession, strategyVersion = strategyVersion
        )
        entries += entry
        prune(now)
        persist()
        observe(null, entry)
        return BeginResult.Allowed(entry)
    }

    @Synchronized
    fun update(id: String, change: (LedgerEntry) -> LedgerEntry): LedgerEntry? {
        val i = entries.indexOfFirst { it.clientOrderId == id }
        if (i < 0) return null
        val old = entries[i]
        val next = change(old).copy(updatedAt = System.currentTimeMillis())
        entries[i] = next
        persist()
        observe(old, next)
        return next
    }

    @Synchronized fun get(id: String): LedgerEntry? = entries.firstOrNull { it.clientOrderId == id }
    @Synchronized fun all(): List<LedgerEntry> = entries.toList()
    @Synchronized fun unresolved(): List<LedgerEntry> = entries.filter { it.unresolved }
    @Synchronized fun openLive(): List<LedgerEntry> = entries.filter { it.mode == "live" && it.state == OrderState.CONFIRMED }
    @Synchronized fun unsynced(): List<LedgerEntry> = entries.filter { it.mode == "live" && !it.synced && it.route.startsWith("direct") && (it.state == OrderState.CONFIRMED || it.state == OrderState.CLOSED) }

    /** User confirmed in the broker terminal that these unknown orders are resolved. */
    @Synchronized
    fun acknowledgeUnresolved(): Int {
        var n = 0
        for (i in entries.indices) {
            val e = entries[i]
            if (e.state == OrderState.AMBIGUOUS || e.state == OrderState.PENDING || e.state == OrderState.SENT) {
                entries[i] = e.copy(state = OrderState.REJECTED, note = "Acknowledged by user after broker check", updatedAt = System.currentTimeMillis())
                observe(e, entries[i])
                n++
            }
        }
        if (n > 0) persist()
        return n
    }

    private fun prune(now: Long) {
        // An order leaves the working ledger only after it has been written to the permanent history.
        entries.removeAll { !it.active && now - it.updatedAt > KEEP_FINISHED_MS && archive(it) }
        while (entries.size > MAX_ENTRIES) {
            val idx = entries.indexOfFirst { !it.active }
            if (idx < 0 || !archive(entries[idx])) break
            entries.removeAt(idx)
        }
    }

    private fun historyFile(): File? = file?.let { File(it.parentFile, "order_history.jsonl") }

    private fun archive(e: LedgerEntry): Boolean {
        val f = historyFile() ?: return true // no storage attached: nothing could be persisted anyway
        return try { f.appendText(toJson(e).toString() + "\n"); true } catch (_: Exception) { false }
    }

    /** Every order ever recorded: archived ones followed by the working ledger, one entry per client order id. */
    @Synchronized
    fun history(): List<LedgerEntry> {
        val archived = historyFile()?.takeIf { it.isFile }?.readLines()
            ?.mapNotNull { try { fromJson(JSONObject(it)) } catch (_: Exception) { null } } ?: emptyList()
        return (archived + entries).associateBy { it.clientOrderId }.values.sortedBy { it.createdAt }
    }

    private fun persist() {
        val f = file ?: return
        try {
            val arr = JSONArray()
            entries.forEach { arr.put(toJson(it)) }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.writeText(arr.toString()); tmp.delete() }
        } catch (_: Exception) { /* best effort: the in-memory ledger still protects this session */ }
    }

    private fun toJson(e: LedgerEntry): JSONObject = JSONObject()
        .put("id", e.clientOrderId).put("sym", e.symbol).put("ex", e.exchange).put("side", e.side)
        .put("cap", e.capitalUsd).put("lev", e.leverage).put("tp", e.tpPercent).put("sl", e.slPercent)
        .put("mode", e.mode).put("route", e.route).put("state", e.state.name)
        .put("xid", e.exchangeOrderId ?: JSONObject.NULL).put("entry", e.entryPrice ?: JSONObject.NULL)
        .put("notional", e.notionalUsd).put("created", e.createdAt).put("updated", e.updatedAt)
        .put("note", e.note).put("prot", e.protectionVerified).put("bot", e.botName)
        .put("strat", e.strategyId ?: JSONObject.NULL).put("synced", e.synced).put("trailBest", e.trailingBestPrice ?: JSONObject.NULL).put("trailStop", e.trailingStopPrice ?: JSONObject.NULL).put("trailActive", e.trailingActivated).put("trailBe", e.trailingBreakEvenLocked)
        .put("entrySession", e.entrySession ?: JSONObject.NULL).put("strategyVersion", e.strategyVersion ?: JSONObject.NULL).put("partial", e.partialState ?: JSONObject.NULL)
        .put("tpLevel", e.tpLevel).put("initSize", e.initialSize ?: JSONObject.NULL).put("stopFails", e.stopFailures).put("invalid", e.invalidationPrice ?: JSONObject.NULL)
        .put("wantTp", e.wantedTpPrice ?: JSONObject.NULL).put("wantStop", e.wantedStopPrice ?: JSONObject.NULL).put("tpPx", e.tpPrice ?: JSONObject.NULL)

    private fun fromJson(o: JSONObject): LedgerEntry? = try {
        LedgerEntry(
            o.getString("id"), o.getString("sym"), o.getString("ex"), o.getString("side"),
            o.getDouble("cap"), o.getInt("lev"), o.getDouble("tp"), o.getDouble("sl"),
            o.getString("mode"), o.optString("route", "pending"), OrderState.valueOf(o.getString("state")),
            if (o.isNull("xid")) null else o.optString("xid"), if (o.isNull("entry")) null else o.optDouble("entry"),
            o.optDouble("notional", 0.0), o.optLong("created"), o.optLong("updated"),
            o.optString("note"), o.optBoolean("prot"), o.optString("bot"),
            if (o.isNull("strat")) null else o.optString("strat"), o.optBoolean("synced"),
            if (o.isNull("trailBest")) null else o.optDouble("trailBest").takeIf { it.isFinite() && it > 0.0 },
            if (o.isNull("trailStop")) null else o.optDouble("trailStop").takeIf { it.isFinite() && it > 0.0 },
            o.optBoolean("trailActive"), o.optBoolean("trailBe"),
            if (o.isNull("entrySession")) null else o.optString("entrySession"),
            if (o.isNull("strategyVersion")) null else o.optString("strategyVersion"),
            if (o.isNull("partial")) null else o.optString("partial").takeIf { it.isNotEmpty() },
            // Orders saved before the ladder recorded one partial exit without a level.
            o.optInt("tpLevel", if (o.optString("partial") in setOf("stop", "done", "pending")) 1 else 0),
            if (o.isNull("initSize")) null else o.optDouble("initSize").takeIf { it.isFinite() && it > 0.0 },
            o.optInt("stopFails", 0),
            if (o.isNull("invalid")) null else o.optDouble("invalid").takeIf { it.isFinite() && it > 0.0 },
            if (o.isNull("wantTp")) null else o.optDouble("wantTp").takeIf { it.isFinite() && it > 0.0 },
            if (o.isNull("wantStop")) null else o.optDouble("wantStop").takeIf { it.isFinite() && it > 0.0 },
            if (o.isNull("tpPx")) null else o.optDouble("tpPx").takeIf { it.isFinite() && it > 0.0 }
        )
    } catch (_: Exception) { null }
}
