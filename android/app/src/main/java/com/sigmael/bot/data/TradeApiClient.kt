package com.sigmael.bot.data

import com.sigmael.bot.BuildConfig
import com.sigmael.bot.domain.DeskMode
import com.sigmael.bot.domain.DeskStyle
import com.sigmael.bot.domain.OrderTicket
import com.sigmael.bot.domain.TradeRules
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

open class TradeException(message: String) : Exception(message)

/** Neither the Worker nor Bitget could be reached, so a symbol could not be checked either way. */
class UnreachableException : TradeException("Network unavailable.")

private const val BITGET = "https://api.bitget.com/api/v2/mix/market/"

data class AgentStatus(val text: String, val enabled: Boolean, val live: Boolean)

/**
 * Orders and agent control sent from the phone. Exchange keys stay on the Worker.
 * The execution token is passed in per call and is never stored; the demo session cookie lives in memory only.
 */
class TradeApiClient(baseUrl: String = BuildConfig.WEB_APP_URL) {
    private val base = baseUrl.trimEnd('/')
    private val origin = URL(base).let { it.protocol + "://" + it.authority }
    private val random = SecureRandom()
    @Volatile private var paperCookie: String? = null

    init {
        require(base.startsWith("https://")) { "Trading requires HTTPS" }
    }

    private class Reply(val code: Int, val json: JSONObject, val body: String, val cookies: List<String>) {
        val ok get() = code in 200..299
        fun error(): String = json.optString("message").ifBlank { json.optString("error") }.ifBlank { "HTTP $code" }
    }

    private fun request(path: String, body: JSONObject? = null, token: String? = null, cookie: String? = null, readTimeoutMs: Int = 20_000): Reply {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.instanceFollowRedirects = false // never forward the token elsewhere
            connection.connectTimeout = 10_000
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Origin", origin)
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            cookie?.let { connection.setRequestProperty("Cookie", it) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText().take(1_000_000) }.orEmpty()
            val cookies = connection.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            return Reply(code, json, text, cookies)
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun <T> io(failure: String, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: TradeException) {
            throw e
        } catch (e: IOException) {
            throw TradeException(failure)
        }
    }

    private fun query(symbol: String) = "venue=bitget&market=futures&category=USDT-FUTURES&symbol=$symbol"

    /** Bitget public market data, fetched by the phone itself. No credentials are sent. */
    private fun bitget(path: String): JSONArray {
        val connection = URL(BITGET + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val json = runCatching { JSONObject(stream?.bufferedReader()?.use { it.readText().take(4_000_000) }.orEmpty()) }.getOrNull()
            if (json == null || json.optString("code") != "00000") {
                if (code == 400 || code == 404) throw TradeException("Bitget does not list that futures pair.")
                throw IOException("Bitget HTTP $code")
            }
            return json.optJSONArray("data") ?: JSONArray()
        } finally {
            connection.disconnect()
        }
    }

    private fun workerPrice(symbol: String): Double? = runCatching {
        val reply = request("/api/market/ticker?" + query(symbol), readTimeoutMs = 10_000)
        reply.json.optDouble("lastPrice", Double.NaN).takeIf { reply.ok && it.isFinite() && it > 0 }
    }.getOrNull()

    /** The Worker first, then Bitget directly if the Worker cannot reach it. */
    private fun tickerNow(symbol: String): Double {
        workerPrice(symbol)?.let { return it }
        val row = bitget("ticker?productType=usdt-futures&symbol=$symbol").optJSONObject(0)
        return row?.optDouble("lastPr", Double.NaN)?.takeIf { it.isFinite() && it > 0 }
            ?: throw TradeException("No verified price for $symbol.")
    }

    suspend fun price(symbol: String): Double = withContext(Dispatchers.IO) {
        try {
            tickerNow(symbol)
        } catch (e: IOException) {
            throw UnreachableException()
        }
    }

    /** Forex perpetuals Bitget currently lists as tradable. */
    suspend fun forexPairs(): List<String> = io("Network unavailable.") {
        val rows = bitget("contracts?productType=usdt-futures")
        (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optString("symbolStatus") == "normal" }
            .map { it.optString("symbol") }
            .filter(TradeRules::isForex)
    }

    private fun parseCandles(rows: JSONArray): List<NativeCandle> = (0 until rows.length()).mapNotNull { i ->
        val r = rows.optJSONArray(i) ?: return@mapNotNull null
        NativeCandle(r.optLong(0), r.optDouble(1), r.optDouble(2), r.optDouble(3), r.optDouble(4), r.optDouble(5))
            .takeIf { it.close.isFinite() && it.high.isFinite() && it.low.isFinite() }
    }.sortedBy { it.openedAt }

    suspend fun candles(symbol: String, interval: String): List<NativeCandle> = io("Network unavailable.") {
        val fromWorker = runCatching {
            val reply = request("/api/market/klines?" + query(symbol) + "&interval=$interval&limit=96")
            if (reply.ok) parseCandles(JSONArray(reply.body)) else emptyList()
        }.getOrDefault(emptyList())
        fromWorker.ifEmpty { parseCandles(bitget("candles?productType=usdt-futures&symbol=$symbol&granularity=$interval&limit=96")) }
    }

    private fun session(): String {
        paperCookie?.let { return it }
        val reply = request("/api/auth/session", JSONObject().put("environment", "paper"))
        val cookie = reply.cookies.joinToString("; ") { it.substringBefore(';') }
        if (!reply.ok || cookie.isEmpty()) throw TradeException("Demo session refused: " + reply.error())
        paperCookie = cookie
        return cookie
    }

    private fun orderBody(ticket: OrderTicket): JSONObject {
        val body = JSONObject()
            .put("symbol", ticket.symbol)
            .put("side", ticket.side)
            .put("type", ticket.type)
            .put("quantity", ticket.quantity)
            .put("clientOrderId", TradeRules.clientOrderId(ByteArray(12).also(random::nextBytes)))
            .put("riskConfirmed", true)
            .put("executionSource", JSONObject().put("actorType", "manual_user").put("actorId", "android-trade-desk").put("sourceName", "Android app"))
        if (ticket.limit) body.put("limitPrice", ticket.limitPrice)
        return body
    }

    /** Places a user-confirmed order and returns a plain-language result. Never retries an order that may have reached a venue. */
    suspend fun placeOrder(ticket: OrderTicket, token: String): String {
        TradeRules.problem(ticket)?.let { throw TradeException(it) }
        return if (ticket.mode == DeskMode.DEMO) placeDemo(ticket) else placeLive(ticket, token)
    }

    private suspend fun placeDemo(ticket: OrderTicket): String =
        io("No reply from the server. Check demo history before retrying.") {
            val body = orderBody(ticket).put("broker", "eti_paper")
            if (ticket.buy && (ticket.stopLoss != null || ticket.takeProfit != null)) {
                val plan = JSONObject()
                ticket.stopLoss?.let { plan.put("stop", it) }
                ticket.takeProfit?.let { plan.put("tp1", it) }
                body.put("plan", plan)
            }
            var reply = request("/api/orders", body, cookie = session())
            if (reply.code == 401) { // refused before processing, so one resend with a fresh session is safe
                paperCookie = null
                reply = request("/api/orders", body, cookie = session())
            }
            if (!reply.ok) throw TradeException(reply.error())
            val fill = reply.json.optJSONObject("fill")
            if (fill != null) "Demo order filled at " + fill.optDouble("price")
            else "Demo order " + (reply.json.optJSONObject("order")?.optString("status") ?: "resting")
        }

    private suspend fun placeLive(ticket: OrderTicket, token: String): String {
        if (token.isBlank()) throw TradeException("Enter the execution token.")
        return io("No reply from the server. The live order may or may not exist: check Bitget before retrying.") {
            val market = tickerNow(ticket.symbol)
            TradeRules.problem(ticket, market)?.let { throw TradeException(it) }
            val body = orderBody(ticket)
                .put("broker", "bitget")
                .put("bitgetMarket", "usdt-futures")
                .put("leverage", 1)
                .put("marginMode", "isolated")
                .put("tradeSide", "open")
                .put("referencePrice", market)
                .put("referencePriceTimestamp", System.currentTimeMillis())
                .put("plan", JSONObject().put("stop", ticket.stopLoss).put("tp1", ticket.takeProfit))
            val reply = request("/api/orders/live", body, token = token, readTimeoutMs = 60_000)
            if (!reply.ok) throw TradeException(reply.error())
            "Bitget accepted the live order (ID " + reply.json.optString("brokerOrderId", "unknown") + "). Confirm the fill in Bitget."
        }
    }

    suspend fun agentStatus(): AgentStatus = io("Agent status unavailable.") {
        val reply = request("/api/autotrade")
        if (!reply.ok) throw TradeException("Agent status unavailable: " + reply.error())
        val json = reply.json
        val enabled = json.optBoolean("enabled")
        val live = json.optString("mode") == "live"
        val control = json.optJSONObject("control")
        val blockers = json.optJSONArray("liveBlockers") ?: JSONArray()
        val text = buildString {
            append("Agents ").append(if (enabled) "ON" else "OFF").append(" · ").append(if (live) "LIVE" else "DEMO")
            if (json.optString("source") == "worker_defaults") append(" (server default, not yet set from a trade desk)")
            if (control != null) {
                val symbols = control.optJSONArray("symbols") ?: JSONArray()
                append("\nPairs: ").append((0 until symbols.length()).joinToString(", ") { symbols.optString(it) })
            }
            if (blockers.length() > 0) append("\nLive blocked: ").append((0 until blockers.length()).joinToString(", ") { blockers.optString(it) })
            json.optJSONObject("last")?.let { append("\nLast ").append(describe(it)) }
        }
        AgentStatus(text, enabled, live)
    }

    /** [action] is start, stop or run. Live start/run must already be confirmed by the user typing LIVE. */
    suspend fun autoTrade(action: String, mode: DeskMode, symbols: List<String>, styles: Collection<DeskStyle>, token: String): String {
        return io("No reply from the server. Refresh agent status before trying again.") {
            val body = JSONObject()
                .put("action", action)
                .put("mode", mode.wire)
                .put("symbols", JSONArray(symbols))
                .put("styles", JSONArray(styles.map { it.wire }))
            if (mode == DeskMode.LIVE && action != "stop") body.put("confirm", "LIVE")
            val reply = if (token.isBlank()) request("/api/autotrade", body, cookie = session(), readTimeoutMs = 90_000)
                else request("/api/autotrade", body, token = token, readTimeoutMs = 90_000)
            if (!reply.ok) throw TradeException(reply.error())
            when (action) {
                "start" -> "Auto-trade is ON. Agents run on the server's schedule, even with the app closed, and trade only when the council and risk checks approve."
                "stop" -> "Auto-trade stopped. Open positions and resting orders are not closed."
                else -> {
                    val results = reply.json.optJSONArray("results") ?: JSONArray()
                    (0 until results.length()).joinToString("\n") { describe(results.optJSONObject(it) ?: JSONObject()) }
                }
            }
        }
    }

    private fun describe(result: JSONObject): String {
        val head = result.optString("tradingStyle", "cycle") + ": " +
            result.optString("skipped").ifBlank { "${result.optInt("submitted")} order(s) from ${result.optInt("evaluated")} pair(s)" }
        val outcomes = result.optJSONArray("outcomes") ?: JSONArray()
        return head + (0 until outcomes.length()).joinToString("") { i ->
            val o = outcomes.optJSONObject(i) ?: JSONObject()
            "\n  " + o.optString("symbol") + " " + o.optString("status") + o.optString("reason").let { if (it.isBlank()) "" else " · $it" }
        }
    }
}
