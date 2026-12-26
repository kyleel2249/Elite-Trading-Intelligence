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

data class TradeNote(val id: String, val at: Long, val title: String, val body: String)

data class AgentStatus(val text: String, val enabled: Boolean, val live: Boolean, val manual: Boolean = false, val leverage: Int = 1, val marginMode: String = "isolated")

/** Bitget's own leverage range for one contract. */
data class LeverageRange(val min: Int, val max: Int)

/**
 * Orders and agent control sent from the phone. Exchange keys stay on the Worker.
 * No sign-in or token is needed; the paper session cookie lives in memory only.
 */
class TradeApiClient(baseUrl: String = BuildConfig.WEB_APP_URL) {
    private val base = baseUrl.trimEnd('/')
    private val origin = URL(base).let { it.protocol + "://" + it.authority }
    private val random = SecureRandom()
    @Volatile private var paperCookie: String? = null
    @Volatile private var paperSessionCreatedAt: Long = 0L
    @Volatile var leverage = 1
    @Volatile var marginMode = "isolated"
    /** Set when this phone holds its own Bitget keys; returns null while phone-direct is off. */
    @Volatile var direct: (suspend (OrderTicket) -> String?)? = null

    init {
        require(base.startsWith("https://")) { "Trading requires HTTPS" }
    }

    private class Reply(val code: Int, val json: JSONObject, val body: String, val cookies: List<String>) {
        val ok get() = code in 200..299
        fun error(): String = json.optString("message").ifBlank { json.optString("error") }.ifBlank { "HTTP $code" }
    }

    private fun request(path: String, body: JSONObject? = null, cookie: String? = null, readTimeoutMs: Int = 20_000): Reply {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.instanceFollowRedirects = false // never follow redirects with a session
            connection.connectTimeout = 10_000
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Origin", origin)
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

    suspend fun price(symbol: String): Double {
        if (!TradeRules.isAllowedPortfolioSymbol(symbol)) throw TradeException("Only Gold, GBP and EUR portfolios are enabled.")
        return withContext(Dispatchers.IO) {
        try {
            tickerNow(symbol)
        } catch (e: IOException) {
            throw UnreachableException()
        }
    }
    }

    suspend fun leverageRange(symbol: String): LeverageRange {
        if (!TradeRules.isAllowedPortfolioSymbol(symbol)) throw TradeException("Only Gold, GBP and EUR portfolios are enabled.")
        return io("Network unavailable.") {
        val row = bitget("contracts?productType=usdt-futures&symbol=$symbol").optJSONObject(0)
        val max = row?.optString("maxLever")?.toIntOrNull() ?: throw TradeException("Bitget leverage range unavailable.")
        LeverageRange((row.optString("minLever").toIntOrNull() ?: 1).coerceAtLeast(1), max)
        }
    }

    /** Fixed forex portfolio instruments; never discover or add other contracts. */
    suspend fun forexPairs(): List<String> = TradeRules.FOREX_PERPETUALS

    private fun parseCandles(rows: JSONArray): List<NativeCandle> = (0 until rows.length()).mapNotNull { i ->
        val r = rows.optJSONArray(i) ?: return@mapNotNull null
        NativeCandle(r.optLong(0), r.optDouble(1), r.optDouble(2), r.optDouble(3), r.optDouble(4), r.optDouble(5))
            .takeIf { it.close.isFinite() && it.high.isFinite() && it.low.isFinite() }
    }.sortedBy { it.openedAt }

    /** Twelve Data spot candles for all three portfolios, served by the Worker, plus any per-symbol errors. */
    suspend fun spot(): Pair<Map<String, List<com.sigmael.bot.domain.Bar>>, String?> = io("Network unavailable.") {
        val reply = request("/api/analysts/spot")
        if (!reply.ok) throw TradeException(reply.error())
        val json = reply.json
        val rows = json.optJSONObject("bars") ?: JSONObject()
        val bars = rows.keys().asSequence().associateWith { symbol ->
            val list = rows.getJSONArray(symbol)
            (0 until list.length()).map { list.getJSONArray(it) }.map {
                com.sigmael.bot.domain.Bar(it.getLong(0), it.getDouble(1), it.getDouble(2), it.getDouble(3), it.getDouble(4), 0.0)
            }
        }
        val errors = json.optJSONObject("errors")
        bars to errors?.keys()?.asSequence()?.joinToString("; ") { "$it: ${errors.optString(it)}" }?.ifBlank { null }
    }

    /** Best bid and ask with their sizes, from Bitget's public ticker. */
    suspend fun quote(symbol: String): com.sigmael.bot.domain.Quote? = io("Network unavailable.") {
        bitget("ticker?productType=usdt-futures&symbol=$symbol").optJSONObject(0)?.let {
            com.sigmael.bot.domain.Quote(it.optDouble("bidPr", 0.0), it.optDouble("askPr", 0.0), it.optDouble("bidSz", 0.0), it.optDouble("askSz", 0.0))
        }
    }

    suspend fun candles(symbol: String, interval: String): List<NativeCandle> {
        if (!TradeRules.isAllowedPortfolioSymbol(symbol)) throw TradeException("Only Gold, GBP and EUR portfolios are enabled.")
        return io("Network unavailable.") {
        val fromWorker = runCatching {
            val reply = request("/api/market/klines?" + query(symbol) + "&interval=$interval&limit=96")
            if (reply.ok) parseCandles(JSONArray(reply.body)) else emptyList()
        }.getOrDefault(emptyList())
        fromWorker.ifEmpty { parseCandles(bitget("candles?productType=usdt-futures&symbol=$symbol&granularity=$interval&limit=96")) }
        }
    }

    private fun session(): String {
        val now = System.currentTimeMillis()
        paperCookie?.takeIf { now - paperSessionCreatedAt < 8 * 60_000L }?.let { return it }
        val reply = request("/api/auth/session", JSONObject().put("environment", "testnet"))
        val cookie = reply.cookies.joinToString("; ") { it.substringBefore(';') }
        if (!reply.ok || cookie.isEmpty()) throw TradeException("Bitget Demo session refused: " + reply.error())
        paperCookie = cookie
        paperSessionCreatedAt = now
        return cookie
    }

    private fun orderBody(ticket: OrderTicket): JSONObject {
        val strategy = TradeRules.strategyFor(ticket.symbol)
            ?: throw TradeException("Only the three assigned portfolios can trade.")
        val agentId = TradeRules.agentFor(ticket.symbol, ticket.buy)
            ?: throw TradeException("No assigned trading agent for this portfolio.")
        val interval = if (ticket.buy) "15m" else "1m"
        val source = JSONObject()
            .put("actorType", "manual_user")
            .put("actorId", agentId)
            .put("sourceName", "Android app · " + agentId)
            .put("strategyId", strategy)
        return JSONObject()
            .put("symbol", ticket.symbol)
            .put("side", ticket.side)
            .put("type", ticket.type)
            .put("quantity", ticket.quantity)
            .put("strategyId", strategy)
            .put("interval", interval)
            .put("clientOrderId", TradeRules.clientOrderId(ByteArray(12).also(random::nextBytes)))
            .put("riskConfirmed", true)
            .put("executionSource", source)
            .also { if (ticket.limit) it.put("limitPrice", ticket.limitPrice) }
    }

    /** Places a user-confirmed order and returns a plain-language result. Never retries an order that may have reached a venue. */
    suspend fun placeOrder(ticket: OrderTicket): String {
        TradeRules.problem(ticket)?.let { throw TradeException(it) }
        return if (ticket.mode == DeskMode.DEMO) placeDemo(ticket) else placeLive(ticket)
    }

    private suspend fun placeDemo(ticket: OrderTicket): String =
        io("No reply from the server. Check Bitget Demo order history before retrying.") {
            val market = tickerNow(ticket.symbol)
            TradeRules.problem(ticket, market)?.let { throw TradeException(it) }
            val body = orderBody(ticket).put("broker", "bitget_demo")
                .put("bitgetMarket", "usdt-futures").put("leverage", leverage)
                .put("marginMode", marginMode).put("tradeSide", "open")
                .put("referencePrice", market).put("referencePriceTimestamp", System.currentTimeMillis())
                .put("plan", JSONObject().put("tp1", ticket.takeProfit))
            val reply = request("/api/orders/live", body, cookie = session(), readTimeoutMs = 60_000)
            if (!reply.ok) throw TradeException(reply.error())
            "Bitget Demo accepted order (ID " + reply.json.optString("brokerOrderId", "unknown") + "). Confirm fill in Bitget Demo history."
        }

    /** The agents' decisions for phone-direct trading. Never places an order. */
    fun phonePlan(body: JSONObject): JSONObject {
        val reply = request("/api/agents/phone-plan", body, readTimeoutMs = 90_000)
        if (!reply.ok) throw TradeException("Agent plan failed: " + reply.error())
        return reply.json
    }

    private suspend fun placeLive(ticket: OrderTicket): String {
        direct?.invoke(ticket)?.let { return it }
        return io("No reply from the server. The live order may or may not exist: check Bitget before retrying.") {
            val market = tickerNow(ticket.symbol)
            TradeRules.problem(ticket, market)?.let { throw TradeException(it) }
            val body = orderBody(ticket)
                .put("broker", "bitget")
                .put("bitgetMarket", "usdt-futures")
                .put("leverage", leverage)
                .put("marginMode", marginMode)
                .put("tradeSide", "open")
                .put("referencePrice", market)
                .put("referencePriceTimestamp", System.currentTimeMillis())
                .put("plan", JSONObject().put("tp1", ticket.takeProfit))
            val reply = request("/api/orders/live", body, readTimeoutMs = 60_000)
            if (!reply.ok) throw TradeException(reply.error())
            "Bitget accepted the live order (ID " + reply.json.optString("brokerOrderId", "unknown") + "). Confirm the fill in Bitget."
        }
    }

    suspend fun notifications(mode: String): List<TradeNote> = io("Alerts unavailable.") {
        val reply = request("/api/trade-desk/notifications?mode=$mode", cookie = if (mode == "demo") session() else null)
        if (reply.code !in 200..299) throw TradeException(reply.error())
        val rows = reply.json.getJSONArray("items")
        (0 until rows.length()).map { rows.getJSONObject(it) }.map { TradeNote(it.getString("id"), it.getLong("at"), it.getString("title"), it.getString("body")) }
    }

    suspend fun agentStatus(): AgentStatus = io("Agent status unavailable.") {
        val reply = request("/api/autotrade")
        if (!reply.ok) throw TradeException("Agent status unavailable: " + reply.error())
        val json = reply.json
        val enabled = json.optBoolean("enabled")
        val live = json.optString("mode") == "live"
        val control = json.optJSONObject("control")
        val blockers = json.optJSONArray("liveBlockers") ?: JSONArray()
        val manual = json.optString("schedule") == "manual"
        val text = buildString {
            append("Agents ").append(if (enabled) "ON" else "OFF").append(" · ").append(if (live) "LIVE" else "BITGET DEMO")
            if (control != null) {
                val symbols = control.optJSONArray("symbols") ?: JSONArray()
                append("\nPortfolios: ").append((0 until symbols.length()).joinToString(", ") { symbols.optString(it) })
                append("\n").append(control.optInt("leverage", 1)).append("x ").append(control.optString("marginMode", "isolated"))
            } else append("\nFixed portfolios: Gold, GBP and EUR. Six agents trade these.")
            if (manual) append("\nThis phone runs the agents after you press Start, until you press Stop.")
            if (blockers.length() > 0) append("\nLive blocked: ").append((0 until blockers.length()).joinToString(", ") { blockers.optString(it) })
            json.optJSONObject("last")?.let { append("\nLast ").append(describe(it)) }
        }
        AgentStatus(text, enabled, live, manual, control?.optInt("leverage", 1) ?: 1, control?.optString("marginMode", "isolated") ?: "isolated")
    }

    private fun agentBody(action: String, symbols: List<String>, styles: Collection<DeskStyle>) = JSONObject()
        .put("action", action)
        .put("symbols", JSONArray(TradeRules.PORTFOLIO_SYMBOLS))
        .put("styles", JSONArray(DeskStyle.entries.map { it.wire }))
        .put("leverage", leverage)
        .put("marginMode", marginMode)

    /** One agent cycle for the styles that are due, using the settings saved at Start. */
    suspend fun runCycle(status: AgentStatus, styles: Collection<DeskStyle>) = io("Agent cycle got no reply.") {
        val body = JSONObject()
            .put("action", "run")
            .put("mode", if (status.live) DeskMode.LIVE.wire else DeskMode.DEMO.wire)
            .put("symbols", JSONArray(TradeRules.PORTFOLIO_SYMBOLS))
            .put("styles", JSONArray(styles.map { it.wire }))
            .put("leverage", status.leverage)
            .put("marginMode", status.marginMode)
        if (status.live) body.put("confirm", "LIVE")
        val reply = request("/api/autotrade", body, cookie = if (status.live) null else session(), readTimeoutMs = 90_000)
        if (!reply.ok) throw TradeException(reply.error())
    }

    /** Sends the current selection to running agents. Never starts them or changes paper/live. */
    suspend fun sync(symbols: List<String>, styles: Collection<DeskStyle>) = io("Agents were not updated: network unavailable.") {
        val reply = request("/api/autotrade", agentBody("sync", symbols, styles), cookie = session())
        if (!reply.ok) throw TradeException("Agents were not updated: " + reply.error())
    }

    /** [action] is start, stop or run. Live start/run must already be confirmed by the user typing LIVE. */
    suspend fun autoTrade(action: String, mode: DeskMode, symbols: List<String>, styles: Collection<DeskStyle>): String {
        return io("No reply from the server. Refresh agent status before trying again.") {
            val body = agentBody(action, symbols, styles).put("mode", mode.wire)
            if (mode == DeskMode.LIVE && action != "stop") body.put("confirm", "LIVE")
            val reply = request("/api/autotrade", body, cookie = if (mode == DeskMode.DEMO) session() else null, readTimeoutMs = 90_000)
            if (!reply.ok) throw TradeException(reply.error())
            when (action) {
                "start" -> "Auto-trade is ON. Keep this phone online: it runs the agents until you press Stop."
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
