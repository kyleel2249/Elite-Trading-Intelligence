package com.scalper.bot.trading

import com.scalper.bot.data.HttpResult
import com.scalper.bot.data.VenueCredentials
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The single door for every signed Bitget call made from the phone.
 *
 * Bitget has two account types that do not share private endpoints: Classic keys use `/api/v2/mix`, Unified Trading
 * Account (UTA) keys use `/api/v3` and are refused on v2 with code 40085. Callers keep speaking the Classic shape; this
 * class finds out which account the key belongs to, translates to v3 when needed, and answers in the Classic shape.
 * It also repairs a wrong phone clock (code 40008) using Bitget's server time.
 *
 * Both repairs resend only after Bitget has refused the request outright, so an order can never be placed twice.
 * Mirrors backend/functions/_lib/bitget-uta-futures.js.
 */
class BitgetGateway(
    private val http: DirectHttp,
    private val credentials: VenueCredentials,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val HOST = "https://api.bitget.com"
        const val CLASSIC_REFUSED_UNIFIED_KEY = "40085"
        const val UNIFIED_REFUSED_CLASSIC_KEY = "40084"
        private const val TIMESTAMP_EXPIRED = "40008"
        private const val PREFIX = "/api/v2/mix/"
        private const val CATEGORY = "USDT-FUTURES"
        private const val DAY_MS = 86_400_000L
        private const val TRANSFER_CURSOR = "other:"

        private val unifiedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile private var clockOffsetMs = 0L

        fun isUnified(apiKey: String): Boolean = apiKey in unifiedKeys

        /** Forgets what was learned about keys and the clock (new keys saved, or between tests). */
        fun reset() {
            unifiedKeys.clear()
            clockOffsetMs = 0L
        }

        /** UTA client ids are limited to 32 characters. Longer ids map to a stable hash, so lookups still match. */
        fun unifiedClientOid(id: String): String {
            if (id.length <= 32) return id
            val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            return "h" + digest.joinToString("") { "%02x".format(it) }.take(31)
        }

        private fun codeOf(body: String): String = try { JSONObject(body).optString("code") } catch (_: Exception) { "" }
    }

    /** [path] starts with "/api/" and carries its query string. */
    suspend fun send(method: String, path: String, body: String = ""): HttpResult {
        if (!path.startsWith(PREFIX)) return signed(method, path, body)
        val key = credentials.apiKey
        if (!isUnified(key)) {
            val classic = signed(method, path, body)
            if (codeOf(classic.body) != CLASSIC_REFUSED_UNIFIED_KEY) return classic
            unifiedKeys.add(key)
            return translate(method, path, body)
        }
        val unified = translate(method, path, body)
        if (codeOf(unified.body) != UNIFIED_REFUSED_CLASSIC_KEY) return unified
        unifiedKeys.remove(key)
        return signed(method, path, body)
    }

    private suspend fun signed(method: String, path: String, body: String): HttpResult {
        val first = raw(method, path, body)
        if (codeOf(first.body) != TIMESTAMP_EXPIRED || !syncClock()) return first
        return raw(method, path, body)
    }

    private suspend fun raw(method: String, path: String, body: String): HttpResult = http.send(
        method, HOST + path,
        DirectSigner.bitgetHeaders(credentials.apiKey, credentials.secret, credentials.extra, method, path, body, clock() + clockOffsetMs),
        body.ifEmpty { null }
    )

    private suspend fun syncClock(): Boolean = try {
        val reply = http.send("GET", "$HOST/api/v2/public/time", emptyMap(), null)
        val server = JSONObject(reply.body).optJSONObject("data")?.optString("serverTime")?.toLongOrNull()
        if (server == null) false else { clockOffsetMs = server - clock(); true }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    // ---- Unified Trading Account translation ----

    private fun ok(data: Any): HttpResult =
        HttpResult(200, JSONObject().put("code", "00000").put("msg", "success").put("requestTime", clock() + clockOffsetMs).put("data", data).toString())

    private class Read(val reply: HttpResult, val root: JSONObject?) {
        val ok: Boolean get() = reply.code == 200 && root?.optString("code") == "00000"
        val data: JSONObject? get() = root?.optJSONObject("data")
        fun rows(): List<JSONObject> {
            val value = root?.opt("data")
            val array = when (value) {
                is JSONArray -> value
                is JSONObject -> value.optJSONArray("list")
                else -> null
            } ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }
    }

    private suspend fun read(method: String, path: String, body: String = ""): Read {
        val reply = signed(method, path, body)
        return Read(reply, try { JSONObject(reply.body) } catch (_: Exception) { null })
    }

    /**
     * A read needed before an order can be written. If it fails, nothing was sent, so the answer is a plain refusal
     * rather than an exception the caller would have to treat as an unknown outcome.
     */
    private suspend fun preRead(path: String): Read = try {
        read("GET", path)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val body = JSONObject().put("code", "not_sent").put("msg", "Nothing was sent: ${e.message ?: e.javaClass.simpleName}")
        Read(HttpResult(503, body.toString()), body)
    }

    private fun query(path: String): Map<String, String> = path.substringAfter('?', "").split('&')
        .filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

    private fun JSONObject.firstText(vararg keys: String): String = keys.map { text(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private suspend fun translate(method: String, path: String, body: String): HttpResult {
        val route = path.removePrefix(PREFIX).substringBefore('?')
        val q = query(path)
        val input = if (body.isEmpty()) JSONObject() else JSONObject(body)
        return when (route) {
            "account/accounts" -> accounts()
            "position/all-position" -> openPositions()
            "position/history-position" -> positionHistory(q)
            "order/fill-history" -> fills(q)
            "account/bill" -> bills(q)
            "account/set-leverage" -> signed("POST", "/api/v3/account/set-leverage",
                JSONObject().put("category", CATEGORY).put("symbol", input.text("symbol")).put("leverage", input.text("leverage")).toString())
            "order/place-order" -> placeOrder(input)
            "order/cancel-order" -> signed("POST", "/api/v3/trade/cancel-order",
                JSONObject().put("category", CATEGORY).put("symbol", input.text("symbol")).put("clientOid", unifiedClientOid(input.text("clientOid"))).toString())
            "order/detail" -> orderDetail(q["clientOid"].orEmpty())
            "order/place-tpsl-order" -> placeTpsl(input)
            // Anything without a translation goes through unchanged, so Bitget's own refusal is what the caller sees.
            else -> signed(method, path, body)
        }
    }

    private suspend fun accounts(): HttpResult {
        val assets = read("GET", "/api/v3/account/assets")
        val data = assets.data
        if (!assets.ok || data == null) return assets.reply
        val list = data.optJSONArray("assets") ?: JSONArray()
        val usdt = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.firstOrNull { it.text("coin").equals("USDT", true) }
        // An account holding no USDT is a real answer of zero, not a failed read.
        val row = JSONObject().put("marginCoin", "USDT")
            .put("accountEquity", usdt?.firstText("equity", "balance")?.ifEmpty { null } ?: "0")
            .put("available", usdt?.text("available")?.ifEmpty { null } ?: "0")
            .put("locked", usdt?.text("locked")?.ifEmpty { null } ?: "0")
            .put("unrealizedPL", data.firstText("usdtUnrealisedPnl", "unrealisedPnl").ifEmpty { "0" })
            .put("totalEquity", data.firstText("usdtEquity", "accountEquity"))
            .put("unified", true)
        return ok(JSONArray().put(row))
    }

    private suspend fun protection(): Read = read("GET", "/api/v3/trade/unfilled-strategy-orders?category=$CATEGORY&type=tpsl")

    private suspend fun openPositions(): HttpResult {
        val positions = read("GET", "/api/v3/position/current-position?category=$CATEGORY")
        if (!positions.ok) return positions.reply
        val open = positions.rows().filter { (it.firstText("total", "qty").toDoubleOrNull() ?: 0.0) > 0.0 }
        var stops: List<JSONObject> = emptyList()
        if (open.isNotEmpty()) {
            val strategies = protection()
            // Reporting a protected position as unprotected would be wrong, so a failed lookup fails the read.
            if (!strategies.ok) return strategies.reply
            stops = strategies.rows()
        }
        val out = JSONArray()
        for (p in open) {
            val mine = stops.filter { it.text("symbol") == p.text("symbol") && (it.text("posSide").isEmpty() || it.text("posSide") == p.text("posSide")) }
            fun trigger(key: String): String = mine.firstOrNull { (it.text(key).toDoubleOrNull() ?: 0.0) > 0.0 }?.text(key) ?: p.text(key)
            out.put(JSONObject(p.toString())
                .put("holdSide", p.text("posSide"))
                .put("total", p.firstText("total", "qty"))
                .put("openPriceAvg", p.firstText("avgPrice", "openPriceAvg"))
                .put("unrealizedPL", p.firstText("unrealisedPnl", "unrealizedPnl"))
                .put("takeProfit", trigger("takeProfit"))
                .put("stopLoss", trigger("stopLoss")))
        }
        return ok(out)
    }

    /** UTA history reaches back 90 days and one query may span at most 30 of them. */
    private fun clampStart(value: String?, maxAgeDays: Int): Long? =
        value?.toLongOrNull()?.takeIf { it > 0L }?.let { maxOf(it, clock() + clockOffsetMs - maxAgeDays * DAY_MS + 60_000L) }

    private suspend fun positionHistory(q: Map<String, String>): HttpResult {
        var path = "/api/v3/position/history-position?category=$CATEGORY&limit=${q["limit"] ?: "100"}"
        q["symbol"]?.let { path += "&symbol=$it" }
        clampStart(q["startTime"], 30)?.let { path += "&startTime=$it" }
        val history = read("GET", path)
        if (!history.ok) return history.reply
        val list = JSONArray()
        for (p in history.rows()) {
            list.put(JSONObject(p.toString())
                .put("holdSide", p.text("posSide"))
                .put("openAvgPrice", p.text("openPriceAvg"))
                .put("closeAvgPrice", p.text("closePriceAvg"))
                .put("pnl", p.firstText("cumRealisedPnl", "achievedProfits"))
                .put("ctime", p.text("createdTime"))
                .put("utime", p.text("updatedTime")))
        }
        return ok(JSONObject().put("list", list))
    }

    /** The window and paging part of a history query, or null when the window is entirely older than UTA keeps. */
    private fun window(q: Map<String, String>, cursor: String?): String? {
        val start = clampStart(q["startTime"], 90)
        val end = q["endTime"]?.toLongOrNull()
        if (start != null && end != null && start >= end) return null
        return buildString {
            start?.let { append("&startTime=").append(it) }
            end?.let { append("&endTime=").append(it) }
            append("&limit=").append(q["limit"] ?: "100")
            cursor?.takeIf { it.isNotEmpty() }?.let { append("&cursor=").append(it) }
        }
    }

    private suspend fun hedgeMode(): Pair<Read, Boolean> {
        val settings = preRead("/api/v3/account/settings")
        return settings to (settings.data?.text("holdMode") == "hedge_mode")
    }

    private suspend fun fills(q: Map<String, String>): HttpResult {
        val tail = window(q, q["idLessThan"]) ?: return ok(JSONObject().put("fillList", JSONArray()).put("endId", ""))
        val (settings, hedge) = hedgeMode()
        if (!settings.ok) return settings.reply
        val page = read("GET", "/api/v3/trade/fills?category=$CATEGORY$tail")
        if (!page.ok) return page.reply
        val out = JSONArray()
        for (f in page.rows()) {
            val tradeSide = f.text("tradeSide").lowercase()
            val row = JSONObject()
                .put("tradeId", f.text("execId"))
                .put("orderId", f.text("orderId"))
                .put("symbol", f.text("symbol"))
                .put("side", f.text("side"))
                .put("tradeSide", if (tradeSide == "open_long" || tradeSide == "open_short") "open" else tradeSide)
                .put("posMode", if (hedge) "hedge_mode" else "one_way_mode")
                .put("price", f.text("execPrice"))
                .put("baseVolume", f.text("execQty"))
                .put("profit", f.text("execPnl"))
                .put("cTime", f.text("createdTime"))
            val fees = f.optJSONArray("feeDetail")
            val entries = if (fees == null) emptyList() else (0 until fees.length()).mapNotNull { fees.optJSONObject(it) }
            // Fees paid in another coin cannot be added to a USDT ledger, so that fill's fee stays unknown.
            if (entries.isNotEmpty() && entries.all { it.text("feeCoin").equals("USDT", true) && it.text("fee").toDoubleOrNull() != null }) {
                // UTA: a positive fee is paid by the user. Classic: a charged fee is negative.
                row.put("feeDetail", JSONArray().put(JSONObject().put("totalFee", (-entries.sumOf { it.text("fee").toDouble() }).toString())))
            }
            out.put(row)
        }
        return ok(JSONObject().put("fillList", out).put("endId", page.data?.text("cursor").orEmpty()))
    }

    private fun billRow(b: JSONObject): JSONObject {
        val type = b.text("type").lowercase()
        var amount = b.text("amount").toDoubleOrNull() ?: 0.0
        if (type.endsWith("_out") && amount > 0.0) amount = -amount
        val fee = -kotlin.math.abs(b.text("fee").toDoubleOrNull() ?: 0.0)
        return JSONObject()
            .put("billId", b.text("id"))
            .put("symbol", b.text("symbol"))
            .put("amount", amount.toString())
            .put("fee", fee.toString())
            // One-way mode labels trades buy_deal/sell_deal; the ledger knows trades by their open_/close_ names.
            .put("businessType", if (type == "buy_deal" || type == "sell_deal") "open_$type" else type)
            .put("coin", b.text("coin"))
            .put("cTime", b.text("ts"))
    }

    /** Futures records first, then transfers between wallets, which UTA files under the OTHER category. */
    private suspend fun bills(q: Map<String, String>): HttpResult {
        fun empty() = ok(JSONObject().put("bills", JSONArray()).put("endId", ""))
        val cursor = q["idLessThan"].orEmpty()
        val coin = q["coin"]?.let { "&coin=$it" }.orEmpty()
        val out = JSONArray()
        var otherCursor = if (cursor.startsWith(TRANSFER_CURSOR)) cursor.removePrefix(TRANSFER_CURSOR) else null
        if (otherCursor == null) {
            val tail = window(q, cursor) ?: return empty()
            val page = read("GET", "/api/v3/account/financial-records?category=$CATEGORY$coin$tail")
            if (!page.ok) return page.reply
            val rows = page.rows()
            val next = page.data?.text("cursor").orEmpty()
            rows.forEach { out.put(billRow(it)) }
            if (rows.isNotEmpty() && next.isNotEmpty() && next != cursor) return ok(JSONObject().put("bills", out).put("endId", next))
            otherCursor = ""
        }
        val tail = window(q, otherCursor) ?: return empty()
        val page = read("GET", "/api/v3/account/financial-records?category=OTHER$coin$tail")
        if (!page.ok) return page.reply
        val rows = page.rows()
        rows.filter { it.text("type").contains("TRANSFER", true) }.forEach { out.put(billRow(it)) }
        val next = page.data?.text("cursor").orEmpty()
        var endId = if (rows.isNotEmpty() && next.isNotEmpty() && next != otherCursor) TRANSFER_CURSOR + next else ""
        // The importer stops on an empty page, so a page of non-transfers must not end the stream early.
        if (out.length() == 0 && endId.isNotEmpty()) return bills(q + ("idLessThan" to endId))
        if (out.length() == 0) endId = ""
        return ok(JSONObject().put("bills", out).put("endId", endId))
    }

    private suspend fun placeOrder(input: JSONObject): HttpResult {
        val (settings, hedge) = hedgeMode()
        if (!settings.ok) return settings.reply
        var side = input.text("side")
        var positionLong = side == "buy"
        var closing = false
        if (input.text("tradeSide") == "close") {
            // Classic hedge form: side names the position being closed.
            closing = true
            side = if (positionLong) "sell" else "buy"
        } else if (input.text("reduceOnly").equals("YES", true)) {
            closing = true
            positionLong = side == "sell"
        }
        val order = JSONObject().put("category", CATEGORY).put("symbol", input.text("symbol")).put("side", side)
            .put("qty", input.text("size")).put("orderType", input.text("orderType")).put("marginMode", "crossed")
            .put("clientOid", unifiedClientOid(input.text("clientOid")))
        if (input.text("price").isNotEmpty()) order.put("price", input.text("price"))
        if (input.text("force") == "post_only") order.put("timeInForce", "post_only")
        if (hedge) order.put("posSide", if (positionLong) "long" else "short")
        else if (closing) order.put("reduceOnly", "yes")
        if (input.text("presetStopSurplusPrice").isNotEmpty()) order.put("takeProfit", input.text("presetStopSurplusPrice")).put("tpTriggerBy", "mark")
        if (input.text("presetStopLossPrice").isNotEmpty()) order.put("stopLoss", input.text("presetStopLossPrice")).put("slTriggerBy", "mark")
        return signed("POST", "/api/v3/trade/place-order", order.toString())
    }

    private suspend fun orderDetail(clientOid: String): HttpResult {
        val found = read("GET", "/api/v3/trade/order-info?clientOid=${unifiedClientOid(clientOid)}")
        val data = found.data
        if (!found.ok || data == null) return found.reply
        return ok(JSONObject(data.toString()).put("clientOid", clientOid)
            .put("state", data.text("orderStatus")).put("baseVolume", data.text("cumExecQty")).put("priceAvg", data.text("avgPrice")))
    }

    private suspend fun placeTpsl(input: JSONObject): HttpResult {
        val (settings, hedge) = hedgeMode()
        if (!settings.ok) return settings.reply
        val long = input.text("holdSide").lowercase() in setOf("long", "buy")
        val posSide = if (long) "long" else "short"
        val stop = input.text("planType") == "pos_loss"
        val leg = if (stop) "stopLoss" else "takeProfit"
        val trigger = if (stop) "slTriggerBy" else "tpTriggerBy"
        val strategies = preRead("/api/v3/trade/unfilled-strategy-orders?category=$CATEGORY&type=tpsl")
        if (!strategies.ok) return strategies.reply
        val mine = strategies.rows().filter { it.text("symbol") == input.text("symbol") && (it.text("posSide").isEmpty() || it.text("posSide") == posSide) }
        val existing = mine.firstOrNull { (it.text(leg).toDoubleOrNull() ?: 0.0) > 0.0 } ?: mine.firstOrNull()
        if (existing != null) {
            val change = JSONObject().put("orderId", existing.text("orderId")).put(leg, input.text("triggerPrice")).put(trigger, "mark")
            if ((existing.text("qty").toDoubleOrNull() ?: 0.0) > 0.0) change.put("qty", existing.text("qty"))
            return signed("POST", "/api/v3/trade/modify-strategy-order", change.toString())
        }
        val order = JSONObject().put("category", CATEGORY).put("symbol", input.text("symbol")).put("type", "tpsl").put("tpslMode", "full")
            .put(leg, input.text("triggerPrice")).put(trigger, "mark")
        if (input.text("clientOid").isNotEmpty()) order.put("clientOid", unifiedClientOid(input.text("clientOid")))
        if (hedge) order.put("posSide", posSide) else order.put("side", if (long) "sell" else "buy").put("reduceOnly", "yes")
        return signed("POST", "/api/v3/trade/place-strategy-order", order.toString())
    }
}
