package com.scalper.bot.trading

import com.scalper.bot.data.HttpResult
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/**
 * The eight-stage check for orders sent from this phone, advanced only from Bitget's own answers. Mirrors
 * backend/functions/_lib/execution-verification.js, which cannot do this while Bitget refuses the server.
 * [read] performs one signed Bitget GET in the Classic shape; it never places, changes or cancels anything.
 */
object PhoneVerifier {
    const val PASSED = "PASSED"
    const val FAILED = "FAILED"
    const val PENDING = "PENDING"
    const val NOT_REACHED = "NOT_REACHED"
    const val NOT_OBSERVED = "NOT_OBSERVED"
    val STAGES = listOf("MARKET_DATA", "SIGNAL", "STRATEGY_VALIDATION", "ORDER_SUBMISSION",
        "EXCHANGE_CONFIRMATION", "POSITION_MANAGEMENT", "TRADE_CLOSURE", "RECONCILIATION")

    private const val MINUTE = 60_000L
    private const val MAX_AGE_MS = 30 * 86_400_000L
    private val NOT_FOUND = Regex("not\\s*exist|not\\s*found", RegexOption.IGNORE_CASE)

    fun newRun(clientOrderId: String, symbol: String, side: String, now: Long): JSONObject {
        val stages = JSONObject()
        STAGES.forEach { stages.put(it, JSONObject().put("status", PENDING).put("at", now)) }
        return JSONObject().put("clientOrderId", clientOrderId).put("symbol", symbol).put("side", side)
            .put("createdAt", now).put("open", true).put("stages", stages)
    }

    fun status(run: JSONObject, stage: String): String = run.getJSONObject("stages").getJSONObject(stage).optString("status")

    /** PASSED is final. The timestamp moves only when the status or the reason changes. */
    fun set(run: JSONObject, stage: String, status: String, reason: String?, now: Long) {
        val current = run.getJSONObject("stages").getJSONObject(stage)
        val why = reason?.take(300).orEmpty()
        if (current.optString("status") == PASSED) return
        if (current.optString("status") == status && current.optString("reason") == why) return
        run.getJSONObject("stages").put(stage, JSONObject().put("status", status).put("at", now).put("reason", why))
    }

    fun stopAfter(run: JSONObject, stage: String, now: Long) {
        STAGES.drop(STAGES.indexOf(stage) + 1).forEach { if (status(run, it) == PENDING) set(run, it, NOT_REACHED, "stopped at $stage", now) }
        run.put("open", false)
    }

    fun outcome(run: JSONObject): String {
        val all = STAGES.map { status(run, it) }
        return when {
            all.all { it == PASSED } -> "VERIFIED"
            run.optBoolean("open") -> "IN_PROGRESS"
            FAILED in all -> "FAILED"
            else -> "INCOMPLETE"
        }
    }

    private class Answer(val ok: Boolean, val data: Any?, val msg: String, val failure: String)

    private suspend fun ask(read: suspend (String) -> HttpResult, path: String): Answer = try {
        val r = read(path)
        val j = runCatching { JSONObject(r.body) }.getOrNull()
        val code = j?.optString("code")?.takeIf { it.isNotEmpty() } ?: "none"
        val msg = j?.optString("msg").orEmpty().take(120)
        Answer(r.code == 200 && code == "00000", j?.opt("data"), msg, "Bitget HTTP ${r.code} code $code${if (msg.isEmpty()) "" else ": $msg"}")
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        Answer(false, null, "", "Bitget unreachable from this phone: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun JSONObject.num(key: String): Double? = if (isNull(key)) null else optString(key).toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun rows(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    suspend fun advance(run: JSONObject, now: Long, read: suspend (String) -> HttpResult) {
        if (!run.optBoolean("open")) return
        if (status(run, "EXCHANGE_CONFIRMATION") != PASSED) confirm(run, now, read)
        if (run.optBoolean("open") && status(run, "EXCHANGE_CONFIRMATION") == PASSED) position(run, now, read)
        if (run.optBoolean("open") && now - run.optLong("createdAt") > MAX_AGE_MS) run.put("open", false)
    }

    private suspend fun confirm(run: JSONObject, now: Long, read: suspend (String) -> HttpResult) {
        val id = run.getString("clientOrderId")
        val ids = listOf(id, id + "m")
        var found: JSONObject? = null
        var failure: String? = null
        var missing = 0
        for (oid in ids) {
            val a = ask(read, "/api/v2/mix/order/detail?symbol=${run.getString("symbol")}&productType=USDT-FUTURES&clientOid=$oid")
            val d = a.data as? JSONObject
            if (a.ok && d != null && d.optString("orderId").isNotEmpty()) {
                found = d
                // A cancelled post-only attempt is not the answer when its market fallback exists.
                if (!d.optString("state").startsWith("cancel") || (d.num("baseVolume") ?: 0.0) > 0.0) break
            } else if (NOT_FOUND.containsMatchIn(a.msg)) missing++ else failure = a.failure
        }
        val d = found
        if (d != null) {
            val state = d.optString("state").lowercase()
            val filled = d.num("baseVolume") ?: 0.0
            run.put("orderId", d.optString("orderId"))
            set(run, "ORDER_SUBMISSION", PASSED, null, now)
            if (filled > 0.0 && (state == "filled" || state == "partially_filled" || state.startsWith("cancel"))) {
                run.put("filledSize", filled)
                run.put("filledAt", (d.num("uTime") ?: d.num("updatedTime") ?: d.num("cTime") ?: d.num("createdTime"))?.toLong() ?: now)
                set(run, "EXCHANGE_CONFIRMATION", PASSED, null, now)
            } else if (state.startsWith("cancel") || state == "rejected") {
                set(run, "EXCHANGE_CONFIRMATION", FAILED, "Bitget reports $state with nothing filled", now)
                stopAfter(run, "EXCHANGE_CONFIRMATION", now)
            } else set(run, "EXCHANGE_CONFIRMATION", PENDING, "Bitget order state is ${state.ifEmpty { "unknown" }}; not filled yet", now)
        } else if (missing == ids.size && now - run.optLong("createdAt") > 2 * MINUTE) {
            set(run, "ORDER_SUBMISSION", FAILED, "Bitget has no record of this order", now)
            set(run, "EXCHANGE_CONFIRMATION", FAILED, "Bitget has no record of this order", now)
            stopAfter(run, "EXCHANGE_CONFIRMATION", now)
        } else set(run, "EXCHANGE_CONFIRMATION", PENDING, failure ?: "order not visible on Bitget yet", now)
    }

    private suspend fun position(run: JSONObject, now: Long, read: suspend (String) -> HttpResult) {
        val symbol = run.getString("symbol")
        val created = run.optLong("createdAt")
        val since = run.optLong("filledAt", created)
        val hold = if (run.getString("side") == "LONG") "long" else "short"
        // History first: a position that already closed must not be mistaken for a later one on the same side.
        val history = ask(read, "/api/v2/mix/position/history-position?productType=USDT-FUTURES&symbol=$symbol&limit=20&startTime=${created - MINUTE}")
        if (!history.ok) return set(run, "TRADE_CLOSURE", PENDING, history.failure, now)
        val row = rows((history.data as? JSONObject)?.optJSONArray("list"))
            .filter { it.optString("symbol") == symbol && it.optString("holdSide") == hold && (it.num("ctime") ?: Double.MAX_VALUE) <= since + MINUTE && (it.num("utime") ?: 0.0) >= since - 5_000 }
            .minByOrNull { it.num("utime") ?: 0.0 }

        if (row == null) {
            val open = ask(read, "/api/v2/mix/position/all-position?productType=USDT-FUTURES&marginCoin=USDT")
            if (!open.ok) return set(run, "POSITION_MANAGEMENT", PENDING, open.failure, now)
            val p = rows(open.data as? JSONArray).firstOrNull { it.optString("symbol") == symbol && it.optString("holdSide") == hold && (it.num("total") ?: 0.0) > 0.0 }
            if (p == null) {
                val late = now - since > 10 * MINUTE
                set(run, "TRADE_CLOSURE", if (late) FAILED else PENDING, "position is in neither the open nor the closed list on Bitget", now)
                if (late) stopAfter(run, "TRADE_CLOSURE", now)
                return
            }
            val missing = listOfNotNull(
                "take-profit".takeIf { (p.num("takeProfit") ?: 0.0) <= 0.0 },
                "stop-loss".takeIf { EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY && (p.num("stopLoss") ?: 0.0) <= 0.0 }
            )
            set(run, "POSITION_MANAGEMENT", if (missing.isEmpty()) PASSED else FAILED,
                if (missing.isEmpty()) null else "open on Bitget without an exchange-attached ${missing.joinToString(" or ")}", now)
            set(run, "TRADE_CLOSURE", PENDING, "position is still open", now)
            return
        }

        if (status(run, "POSITION_MANAGEMENT") != FAILED) set(run, "POSITION_MANAGEMENT", NOT_OBSERVED, "the position closed before it was observed open", now)
        set(run, "TRADE_CLOSURE", PASSED, null, now)
        val closedAt = row.num("utime")?.toLong() ?: now
        val start = minOf(row.num("ctime")?.toLong() ?: created, created) - 5_000
        val fills = ask(read, "/api/v2/mix/order/fill-history?productType=USDT-FUTURES&symbol=$symbol&startTime=$start&endTime=${closedAt + 5_000}&limit=100")
        if (!fills.ok) return set(run, "RECONCILIATION", PENDING, fills.failure, now)
        val list = rows((fills.data as? JSONObject)?.optJSONArray("fillList"))
        val mismatches = if (list.size >= 100) listOf("fill history has 100 or more rows; totals cannot be proven from one page") else reconcile(run, row, list)
        if (mismatches.isEmpty()) set(run, "RECONCILIATION", PASSED, null, now)
        else set(run, "RECONCILIATION", if (now - closedAt < 5 * MINUTE) PENDING else FAILED, mismatches.joinToString("; "), now)
        if (status(run, "RECONCILIATION") != PENDING) run.put("open", false)
    }

    /** Compares Bitget's fills with Bitget's closed-position record. Empty means they agree. */
    fun reconcile(run: JSONObject, row: JSONObject, fills: List<JSONObject>): List<String> {
        val long = run.getString("side") == "LONG"
        val mine = fills.filter { it.optString("symbol").isEmpty() || it.optString("symbol") == run.getString("symbol") }
        fun closing(f: JSONObject): Boolean {
            val trade = f.optString("tradeSide").lowercase()
            val side = f.optString("side").lowercase()
            val hedgeClassic = f.optString("posMode") == "hedge_mode"
            return when {
                trade.contains("close") -> side == (if (long == hedgeClassic) "buy" else "sell")
                trade == "open" -> false
                else -> side != (if (long) "buy" else "sell")
            }
        }
        val filled = run.optDouble("filledSize", 0.0)
        val entry = mine.filter { it.optString("orderId") == run.optString("orderId") }.sumOf { it.num("baseVolume") ?: 0.0 }
        val closes = mine.filter { closing(it) }
        val closedSize = closes.sumOf { it.num("baseVolume") ?: 0.0 }
        val fillPnl = closes.sumOf { it.num("profit") ?: 0.0 }
        val positionClosed = row.num("closeTotalPos")
        val gross = row.num("pnl")
        return listOfNotNull(
            "entry fills $entry != order filled $filled".takeIf { abs(entry - filled) > 1e-8 },
            "closing fills $closedSize != position closed $positionClosed".takeIf { positionClosed == null || abs(closedSize - positionClosed) > 1e-8 },
            "fill P&L $fillPnl != position P&L $gross".takeIf { gross == null || abs(fillPnl - gross) > max(0.01, abs(gross) * 0.01) }
        )
    }

    fun view(run: JSONObject) = VerificationRun(
        run.getString("clientOrderId"), run.getString("symbol"), run.getString("side"), outcome(run), run.optLong("createdAt"),
        STAGES.map { name ->
            val s = run.getJSONObject("stages").getJSONObject(name)
            VerificationStage(name, s.optString("status"), s.optLong("at"), s.optString("reason").takeIf { it.isNotEmpty() })
        }
    )
}
