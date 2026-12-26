package com.sigmael.bot.domain

import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** Phone-direct Bitget USDT-futures trading. Orders are signed on the phone; no transfer or withdrawal path exists. */

class BitgetKeys(val key: String, val secret: String, val passphrase: String) {
    val complete get() = key.isNotBlank() && secret.isNotBlank() && passphrase.isNotBlank()
    override fun toString() = "BitgetKeys(hidden)"
}

class HttpReply(val code: Int, val body: String)

fun interface BitgetTransport {
    fun send(method: String, url: String, headers: Map<String, String>, body: String?): HttpReply
}

val HttpsTransport = BitgetTransport { method, url, headers, body ->
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false // signed headers never follow a redirect
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        HttpReply(code, stream?.bufferedReader()?.use { it.readText().take(2_000_000) }.orEmpty())
    } finally {
        connection.disconnect()
    }
}

/** [definite] false means a write may have reached Bitget: never resend it, check the account instead. */
class BitgetDirectException(message: String, val definite: Boolean = true, val code: String = "") : Exception(message)

data class ContractRules(
    val volumePlace: Int, val sizeStep: BigDecimal, val minSize: BigDecimal, val minUsdt: BigDecimal,
    val pricePlace: Int, val priceStep: BigDecimal, val minLever: Int, val maxLever: Int
) {
    /** Always rounds size down, so an order is never larger than asked. */
    fun size(quantity: Double): BigDecimal =
        BigDecimal.valueOf(quantity).divide(sizeStep, 0, RoundingMode.FLOOR).multiply(sizeStep).setScale(volumePlace, RoundingMode.DOWN)

    fun price(value: Double, up: Boolean = false): BigDecimal =
        BigDecimal.valueOf(value).divide(priceStep, 0, if (up) RoundingMode.CEILING else RoundingMode.FLOOR).multiply(priceStep).setScale(pricePlace, RoundingMode.HALF_UP)

    companion object {
        fun parse(row: JSONObject): ContractRules {
            val volumePlace = row.getString("volumePlace").toInt()
            val pricePlace = row.getString("pricePlace").toInt()
            val endStep = row.optString("priceEndStep").toBigDecimalOrNull() ?: BigDecimal.ONE
            return ContractRules(
                volumePlace,
                row.optString("sizeMultiplier").toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: BigDecimal.ONE.movePointLeft(volumePlace),
                row.optString("minTradeNum").toBigDecimalOrNull() ?: BigDecimal.ZERO,
                row.optString("minTradeUSDT").toBigDecimalOrNull() ?: BigDecimal.ZERO,
                pricePlace, endStep.movePointLeft(pricePlace),
                row.optString("minLever").toIntOrNull() ?: 1, row.optString("maxLever").toIntOrNull() ?: 1
            )
        }
    }
}

data class DirectOrder(
    val symbol: String, val buy: Boolean, val limitPrice: Double?, val quantity: Double, val takeProfit: Double?,
    val leverage: Int, val marginMode: String, val clientOid: String
)

data class DirectPosition(val symbol: String, val long: Boolean, val size: Double, val entry: Double, val mark: Double, val pnl: Double, val hedge: Boolean, val marginCoin: String, val marginMode: String = "crossed", val liquidationPrice: Double? = null)

/** The Worker's TPSL rules (trailing profit stop only), with its default callback, cost and minimum profit. */
object Tpsl {
    const val CALLBACK_PCT = 0.5
    const val COST_PCT = 0.25
    const val MIN_PROFIT_PCT = 0.1

    fun floor(entry: Double, long: Boolean) = entry * (1 + (if (long) 1 else -1) * (COST_PCT + MIN_PROFIT_PCT) / 100)
    fun activation(entry: Double, long: Boolean) = floor(entry, long) / (1 - (if (long) 1 else -1) * CALLBACK_PCT / 100)
    fun beyondFloor(price: Double, entry: Double, long: Boolean) = (price - floor(entry, long)) * (if (long) 1 else -1) >= 0

    /** True when a trailing order cannot close the position below breakeven plus charges. */
    fun compliant(order: JSONObject, entry: Double, long: Boolean): Boolean {
        val trigger = order.optString("triggerPrice").toDoubleOrNull() ?: return false
        val callback = order.optString("callbackRatio").ifBlank { order.optString("rangeRate") }.toDoubleOrNull() ?: return false
        if (order.optString("planType") != "moving_plan" || trigger <= 0 || callback <= 0) return false
        val d = if (long) 1 else -1
        return (trigger * (1 - d * callback / 100) - floor(entry, long)) * d >= -entry * 1e-5
    }
}

class BitgetDirect(
    private val keys: BitgetKeys,
    private val transport: BitgetTransport = HttpsTransport,
    /** Unified Trading Account: the Classic /api/v2 account endpoints refuse its key. */
    private val uta: Boolean = true,
    private val now: () -> Long = System::currentTimeMillis
) {
    @Volatile private var clockOffset: Long? = null

    companion object {
        private const val BASE = "https://api.bitget.com"
        private const val PRODUCT = "USDT-FUTURES"
        private val FEED_PATH = Regex("^/api/(v3/market/(candles|tickers|orderbook|fills)|v2/(mix|spot)/market/(candles|history-candles|ticker|tickers|merge-depth|orderbook|fills))\\?[A-Za-z0-9=&_.%-]{1,300}$")

        fun sign(secret: String, timestamp: String, method: String, pathAndQuery: String, body: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
            return java.util.Base64.getEncoder().encodeToString(mac.doFinal((timestamp + method + pathAndQuery + body).toByteArray()))
        }
    }

    /** A public market read requested by the Worker's planner. Sends no credentials; other paths are refused. */
    fun publicRead(pathAndQuery: String): String {
        if (!FEED_PATH.matches(pathAndQuery)) throw BitgetDirectException("Refused an unexpected market path.")
        return transport.send("GET", BASE + pathAndQuery, mapOf("Accept" to "application/json"), null).body
    }

    private fun parse(reply: HttpReply, write: Boolean): Any? {
        val json = runCatching { JSONObject(reply.body) }.getOrNull()
        if (json == null) {
            val blocked = reply.code == 403 || reply.code == 451
            throw BitgetDirectException(if (blocked) "Bitget refuses this network (HTTP ${reply.code})." else "Bitget sent an unreadable reply (HTTP ${reply.code}).", definite = !write || blocked)
        }
        val code = json.optString("code")
        if (code != "00000") throw BitgetDirectException("Bitget $code: " + json.optString("msg").take(200), definite = !write || code != "40010", code = code)
        return json.opt("data")
    }

    private fun serverTime(): Long {
        clockOffset?.let { return now() + it }
        val data = parse(transport.send("GET", "$BASE/api/v2/public/time", emptyMap(), null), false) as? JSONObject
        val server = data?.optString("serverTime")?.toLongOrNull() ?: throw BitgetDirectException("Bitget time unavailable.")
        clockOffset = server - now()
        return server
    }

    private fun signed(method: String, path: String, query: String = "", body: JSONObject? = null): Any? {
        if (!keys.complete) throw BitgetDirectException("Add your Bitget API key, secret and passphrase first.")
        val write = method == "POST"
        val full = if (query.isEmpty()) path else "$path?$query"
        val text = body?.toString()
        val timestamp = serverTime().toString()
        val headers = mapOf(
            "ACCESS-KEY" to keys.key, "ACCESS-SIGN" to sign(keys.secret, timestamp, method, full, text.orEmpty()),
            "ACCESS-TIMESTAMP" to timestamp, "ACCESS-PASSPHRASE" to keys.passphrase,
            "Content-Type" to "application/json", "locale" to "en-US"
        )
        val reply = try {
            transport.send(method, BASE + full, headers, text)
        } catch (e: IOException) {
            throw BitgetDirectException(if (write) "No reply from Bitget. The order may or may not exist: check Bitget before retrying." else "Network unavailable.", definite = !write)
        }
        return try {
            parse(reply, write)
        } catch (e: BitgetDirectException) {
            if (e.code in setOf("40004", "40005", "40008")) clockOffset = null // resync on the next call
            throw e
        }
    }

    private fun rows(data: Any?): JSONArray = when (data) {
        is JSONArray -> data
        is JSONObject -> data.optJSONArray("entrustedList") ?: data.optJSONArray("list") ?: JSONArray()
        else -> JSONArray()
    }

    private fun objects(array: JSONArray) = (0 until array.length()).mapNotNull { array.optJSONObject(it) }

    private fun settingsV3(): JSONObject =
        signed("GET", "/api/v3/account/settings") as? JSONObject ?: throw BitgetDirectException("Bitget account settings unavailable; no order was placed.")

    fun assets(): JSONArray {
        if (!uta) return rows(signed("GET", "/api/v2/mix/account/accounts", "productType=$PRODUCT"))
        val data = signed("GET", "/api/v3/account/assets") as? JSONObject ?: return JSONArray()
        val usdt = objects(data.optJSONArray("assets") ?: JSONArray()).firstOrNull { it.optString("coin") == "USDT" }
        return JSONArray().put(
            JSONObject().put("marginCoin", "USDT").put("accountEquity", data.optString("usdtEquity"))
                .put("usdtEquity", data.optString("usdtEquity")).put("available", usdt?.optString("available") ?: "0")
                .put("unrealizedPL", data.optString("usdtUnrealisedPnl"))
        )
    }

    /** Rows carry the Classic field names, whichever account type answered. */
    fun rawPositions(): JSONArray {
        if (!uta) return rows(signed("GET", "/api/v2/mix/position/all-position", "marginCoin=USDT&productType=$PRODUCT"))
        val list = rows(signed("GET", "/api/v3/position/current-position", "category=$PRODUCT"))
        objects(list).forEach {
            it.put("holdSide", it.optString("posSide")).put("openPriceAvg", it.optString("avgPrice"))
                .put("unrealizedPL", it.optString("unrealisedPnl")).put("posMode", it.optString("holdMode"))
        }
        return list
    }

    fun pendingOrders(): JSONArray {
        if (!uta) return rows(signed("GET", "/api/v2/mix/order/orders-pending", "limit=100&productType=$PRODUCT"))
        val list = rows(signed("GET", "/api/v3/trade/unfilled-orders", "category=$PRODUCT&limit=100"))
        objects(list).forEach { it.put("size", it.optString("qty")).put("status", it.optString("orderStatus")) }
        return list
    }

    fun positions(): List<DirectPosition> = objects(rawPositions()).mapNotNull { p ->
        val size = p.optString("total").toDoubleOrNull() ?: 0.0
        if (size <= 0) null else DirectPosition(
            p.optString("symbol"), !p.optString("holdSide").equals("short", true), size,
            p.optString("openPriceAvg").toDoubleOrNull() ?: 0.0, p.optString("markPrice").toDoubleOrNull() ?: 0.0,
            p.optString("unrealizedPL").toDoubleOrNull() ?: 0.0, p.optString("posMode") == "hedge_mode", p.optString("marginCoin", "USDT"), p.optString("marginMode", "crossed"),
            p.optString("liquidationPrice", p.optString("liqPrice")).toDoubleOrNull()?.takeIf { it > 0 }
        )
    }

    /** Everything the Assets page shows. Read-only: each section fails on its own with Bitget's reason. */
    fun overview(): AccountOverview {
        fun <T> section(read: () -> T): Section<T> = try {
            Section(read(), null)
        } catch (e: BitgetDirectException) {
            Section(null, e.message)
        } catch (e: IOException) {
            Section(null, "Network unavailable.")
        }
        return AccountOverview(
            section { AccountParsers.futures(assets()) },
            section { spotHoldings() },
            section { fundingHoldings() },
            section { AccountParsers.holdings(rows(signed("GET", "/api/v2/earn/account/assets"))) },
            section { positions() },
            section { closedPositions() }
        )
    }

    private fun spotHoldings(): List<CoinHolding> {
        if (!uta) return AccountParsers.holdings(rows(signed("GET", "/api/v2/spot/account/assets")))
        val data = signed("GET", "/api/v3/account/assets") as? JSONObject
        return AccountParsers.holdings(data?.optJSONArray("assets"))
    }

    /** Coins held outside the trading account. A Classic account has no separate funding read here. */
    private fun fundingHoldings(): List<CoinHolding> =
        if (!uta) emptyList() else AccountParsers.holdings(rows(signed("GET", "/api/v3/account/funding-assets")))

    /** Positions closed in the last 30 days, newest first, following Bitget's cursor for up to five pages. */
    fun closedPositions(): List<ClosedPosition> {
        val all = JSONArray()
        var cursor = ""
        for (page in 0 until 5) {
            val next = if (cursor.isEmpty()) "" else (if (uta) "&cursor=" else "&idLessThan=") + cursor
            val data = signed(
                "GET", if (uta) "/api/v3/position/history-position" else "/api/v2/mix/position/history-position",
                (if (uta) "category=$PRODUCT" else "productType=$PRODUCT") + "&limit=100" + next
            ) as? JSONObject ?: break
            val list = data.optJSONArray("list") ?: break
            for (i in 0 until list.length()) all.put(list.get(i))
            cursor = data.optString("cursor", data.optString("endId"))
            if (list.length() < 100 || cursor.isBlank() || cursor == "null") break
        }
        return AccountParsers.closed(all)
    }

    private fun publicRow(path: String): JSONObject {
        val data = parse(transport.send("GET", BASE + path, mapOf("Accept" to "application/json"), null), false) as? JSONArray
        return data?.optJSONObject(0) ?: throw BitgetDirectException("Bitget contract data unavailable.")
    }

    fun rules(symbol: String) = ContractRules.parse(publicRow("/api/v2/mix/market/contracts?productType=usdt-futures&symbol=$symbol"))

    fun lastPrice(symbol: String): Double =
        publicRow("/api/v2/mix/market/ticker?productType=usdt-futures&symbol=$symbol").optString("lastPr").toDoubleOrNull()
            ?: throw BitgetDirectException("No verified price for $symbol.")

    /** Places one order after size, notional and account checks. Returns Bitget's order ID. Never resends. */
    fun place(order: DirectOrder, maxNotionalUsdt: Double): String {
        if (!TradeRules.isAllowedPortfolioSymbol(order.symbol)) throw BitgetDirectException("Only Gold, GBP and EUR portfolios are enabled.")
        if (order.marginMode != "isolated" && order.marginMode != "crossed") throw BitgetDirectException("Unknown margin mode.")
        val rules = rules(order.symbol)
        val reference = order.limitPrice ?: lastPrice(order.symbol)
        val size = rules.size(order.quantity)
        if (size.signum() <= 0 || size < rules.minSize) throw BitgetDirectException("Quantity is below Bitget's minimum of ${rules.minSize.toPlainString()}.")
        val notional = size.toDouble() * reference
        if (notional < rules.minUsdt.toDouble()) throw BitgetDirectException("Order value is below Bitget's minimum of ${rules.minUsdt.toPlainString()} USDT.")
        if (notional > maxNotionalUsdt) throw BitgetDirectException("Order value %.2f USDT is above your phone limit of %.2f USDT.".format(notional, maxNotionalUsdt))
        if (order.leverage < rules.minLever || order.leverage > rules.maxLever) throw BitgetDirectException("Leverage must be ${rules.minLever}x to ${rules.maxLever}x.")

        order.takeProfit?.let {
            if ((if (order.buy) it <= reference else it >= reference)) throw BitgetDirectException("Take profit is on the wrong side of the price.")
        }
        // A fixed take profit is attached only past breakeven plus charges, as the Worker does.
        val target = order.takeProfit?.takeIf { Tpsl.beyondFloor(it, reference, order.buy) }?.let { rules.price(it, up = order.buy).toPlainString() }
        if (uta) return placeUta(order, rules, size, target)

        val account = signed("GET", "/api/v2/mix/account/account", "marginCoin=USDT&productType=$PRODUCT&symbol=${order.symbol}") as? JSONObject
            ?: throw BitgetDirectException("Bitget account settings unavailable; no order was placed.")
        fun settings() = JSONObject().put("symbol", order.symbol).put("productType", PRODUCT).put("marginCoin", "USDT")
        if (!account.optString("marginMode").equals(order.marginMode, true)) {
            signed("POST", "/api/v2/mix/account/set-margin-mode", body = settings().put("marginMode", order.marginMode))
        }
        val lever = order.leverage.toString()
        val leverage = if (order.marginMode == "isolated" && account.optString("posMode") == "hedge_mode")
            settings().put("longLeverage", lever).put("shortLeverage", lever) else settings().put("leverage", lever)
        signed("POST", "/api/v2/mix/account/set-leverage", body = leverage)

        val payload = settings().put("marginMode", order.marginMode).put("size", size.toPlainString())
            .put("side", if (order.buy) "buy" else "sell").put("tradeSide", "open")
            .put("orderType", if (order.limitPrice != null) "limit" else "market").put("clientOid", order.clientOid).put("reduceOnly", "NO")
        order.limitPrice?.let { payload.put("price", rules.price(it).toPlainString()).put("force", "gtc") }
        target?.let { payload.put("presetStopSurplusPrice", it) }
        val placed = signed("POST", "/api/v2/mix/order/place-order", body = payload) as? JSONObject
        return orderId(placed)
    }

    private fun orderId(placed: JSONObject?): String =
        placed?.optString("orderId")?.takeIf { it.isNotBlank() } ?: throw BitgetDirectException("Bitget gave no order ID: check Bitget before retrying.", definite = false)

    /** UTA sets the margin mode on the order itself and names the position with posSide in hedge mode. */
    private fun placeUta(order: DirectOrder, rules: ContractRules, size: BigDecimal, target: String?): String {
        val mode = settingsV3().optString("holdMode")
        if (mode != "hedge_mode" && mode != "one_way_mode") throw BitgetDirectException("Bitget position mode unknown; no order was placed.")
        val side = if (order.buy) "long" else "short"
        val leverage = JSONObject().put("category", PRODUCT).put("symbol", order.symbol).put("marginMode", order.marginMode)
        val lever = order.leverage.toString()
        if (order.marginMode == "isolated" && mode == "hedge_mode") leverage.put("longLeverage", lever).put("shortLeverage", lever)
        else leverage.put("leverage", lever)
        if (order.marginMode == "isolated" && mode == "one_way_mode") leverage.put("posSide", side)
        signed("POST", "/api/v3/account/set-leverage", body = leverage)

        val payload = JSONObject().put("category", PRODUCT).put("symbol", order.symbol).put("qty", size.toPlainString())
            .put("side", if (order.buy) "buy" else "sell").put("orderType", if (order.limitPrice != null) "limit" else "market")
            .put("marginMode", order.marginMode).put("clientOid", order.clientOid)
        if (mode == "hedge_mode") payload.put("posSide", side)
        order.limitPrice?.let { payload.put("price", rules.price(it).toPlainString()).put("timeInForce", "gtc") }
        target?.let { payload.put("takeProfit", it) }
        return orderId(signed("POST", "/api/v3/trade/place-order", body = payload) as? JSONObject)
    }

    fun close(position: DirectPosition) {
        if (uta) {
            val body = JSONObject().put("category", PRODUCT).put("symbol", position.symbol)
            if (position.hedge) body.put("posSide", if (position.long) "long" else "short")
            val result = signed("POST", "/api/v3/trade/close-positions", body = body)
            objects(rows(result)).firstOrNull { it.optString("code") !in setOf("", "00000") }
                ?.let { throw BitgetDirectException("Bitget did not close ${position.symbol}: " + it.optString("msg").take(200)) }
            return
        }
        val body = JSONObject().put("symbol", position.symbol).put("productType", PRODUCT)
        if (position.hedge) body.put("holdSide", if (position.long) "long" else "short")
        signed("POST", "/api/v2/mix/order/close-positions", body = body)
    }

    fun cancel(symbol: String, orderId: String) {
        if (uta) {
            signed("POST", "/api/v3/trade/cancel-order", body = JSONObject().put("category", PRODUCT).put("orderId", orderId))
            return
        }
        signed("POST", "/api/v2/mix/order/cancel-order", body = JSONObject().put("symbol", symbol).put("productType", PRODUCT).put("marginCoin", "USDT").put("orderId", orderId))
    }

    /** Gives every open position a trailing profit stop. It never cancels a stop you set yourself. */
    fun enforceTpsl(): List<String> {
        val held = positions()
        if (held.isEmpty()) return emptyList()
        if (uta) return enforceTpslUta(held)
        val plans = objects(rows(signed("GET", "/api/v2/mix/order/orders-plan-pending", "planType=profit_loss&productType=$PRODUCT")))
        return held.filter { it.entry > 0 && it.mark > 0 }.mapNotNull { p ->
            val side = if (p.long) "long" else "short"
            val covered = plans.filter { it.optString("symbol") == p.symbol && it.optString("posSide") in setOf("", "net", side) && Tpsl.compliant(it, p.entry, p.long) }
                .sumOf { it.optString("size").toDoubleOrNull() ?: 0.0 }
            if (covered >= p.size * 0.999) return@mapNotNull null
            try {
                val rules = rules(p.symbol)
                val activation = Tpsl.activation(p.entry, p.long)
                val trigger = rules.price(if (p.long) maxOf(activation, p.mark * 1.0005) else minOf(activation, p.mark * 0.9995), up = p.long).toPlainString()
                signed("POST", "/api/v2/mix/order/place-tpsl-order", body = JSONObject()
                    .put("symbol", p.symbol).put("productType", "usdt-futures").put("marginCoin", p.marginCoin)
                    .put("planType", "moving_plan").put("triggerPrice", trigger).put("triggerType", "mark_price")
                    .put("holdSide", if (p.hedge) side else if (p.long) "buy" else "sell")
                    .put("size", BigDecimal.valueOf(p.size).stripTrailingZeros().toPlainString())
                    .put("rangeRate", "%.2f".format(java.util.Locale.US, Tpsl.CALLBACK_PCT))
                    .put("clientOid", "etitpsl" + java.lang.Long.toHexString(now()) + p.symbol.take(3).lowercase()))
                "TPSL set on ${p.symbol}: arms at $trigger"
            } catch (e: BitgetDirectException) {
                "TPSL NOT set on ${p.symbol}: ${e.message}"
            }
        }
    }

    /** UTA: a position stop past breakeven plus charges, only ever moved further into profit. */
    private fun enforceTpslUta(held: List<DirectPosition>): List<String> {
        val stops = objects(rows(signed("GET", "/api/v3/trade/unfilled-strategy-orders", "category=$PRODUCT&type=tpsl")))
        return held.filter { it.entry > 0 && it.mark > 0 }.mapNotNull { p ->
            val side = if (p.long) "long" else "short"
            val direction = if (p.long) 1 else -1
            if ((p.mark - Tpsl.activation(p.entry, p.long)) * direction < 0) return@mapNotNull null
            val current = stops.firstOrNull { o ->
                val stop = o.optString("stopLoss").toDoubleOrNull()
                o.optString("symbol") == p.symbol && o.optString("posSide") == side && stop != null && Tpsl.beyondFloor(stop, p.entry, p.long)
            }
            try {
                val rules = rules(p.symbol)
                val stop = rules.price(p.mark * (1 - direction * Tpsl.CALLBACK_PCT / 100), up = p.long)
                if (current != null && (stop.toDouble() - current.getString("stopLoss").toDouble()) * direction <= 0) return@mapNotNull null
                val body = JSONObject().put("stopLoss", stop.toPlainString()).put("slTriggerBy", "mark").put("slOrderType", "market")
                if (current != null) {
                    body.put("orderId", current.getString("orderId")).put("qty", BigDecimal.valueOf(p.size).stripTrailingZeros().toPlainString())
                    signed("POST", "/api/v3/trade/modify-strategy-order", body = body)
                } else {
                    body.put("category", PRODUCT).put("symbol", p.symbol).put("type", "tpsl").put("tpslMode", "full")
                        .put("posSide", side).put("marginMode", p.marginMode)
                        .put("clientOid", "etitpsl" + java.lang.Long.toHexString(now()) + p.symbol.take(3).lowercase())
                    signed("POST", "/api/v3/trade/place-strategy-order", body = body)
                }
                "TPSL set on ${p.symbol}: profit stop at ${stop.toPlainString()}"
            } catch (e: BitgetDirectException) {
                "TPSL NOT set on ${p.symbol}: ${e.message}"
            }
        }
    }
}
