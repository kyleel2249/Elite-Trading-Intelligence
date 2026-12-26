package com.scalper.bot.accounting

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * One Bitget execution. [tradeId] is the exchange's own unique id for it and is the idempotency key for everything
 * downstream: a fill can enter the ledger once, however many times or in however many overlapping windows it is fetched.
 */
data class BitgetFill(
    val tradeId: String,
    val orderId: String,
    val symbol: String,
    /** "LONG" or "SHORT" position side. Null for one-way-mode fills, whose label does not say which side they act on. */
    val positionSide: String?,
    /** True when the fill reduces a position. Null for one-way-mode fills (resolved by netting in [TradeAssembler]). */
    val closes: Boolean?,
    /** "BUY" or "SELL". */
    val direction: String,
    val price: Double,
    val size: Double,
    /** Gross realised P&L of this fill, before fees. Zero on opening fills. */
    val profit: Double,
    /** Fee paid as a cost: positive when it cost money, negative for a rebate. */
    val fee: Double,
    val feeKnown: Boolean,
    val atMs: Long
)

/** What a Bitget account bill is, for the purpose of wallet accounting. */
enum class BillKind {
    /** Realised P&L and fee of a trade. Cross-checks the fills; never counted twice. */
    TRADE,
    /** Funding settlement. */
    FUNDING,
    /** Money moving in or out of the futures wallet (transfers, gifts). */
    TRANSFER,
    /** Margin moving between wallet and position. Does not change the wallet balance. */
    MARGIN,
    /** A business type this app does not recognise. Stored and reported, never silently counted. */
    OTHER;

    companion object {
        fun of(businessType: String): BillKind {
            val t = businessType.trim().lowercase(Locale.US)
            return when {
                t.isEmpty() -> OTHER
                t.contains("settle_fee") || t.contains("funding") -> FUNDING
                t.contains("margin") -> MARGIN
                t.startsWith("trans") || t.contains("transfer") || t.startsWith("cash_gift") || t.contains("coupon") -> TRANSFER
                t.startsWith("open_") || t.startsWith("close_") || t.startsWith("force_") || t.startsWith("burst") ||
                    t.contains("liquidat") || t.startsWith("adl") || t.startsWith("offset") || t.startsWith("reduce_close") ||
                    t.startsWith("delivery") || t.startsWith("dte_") -> TRADE
                else -> OTHER
            }
        }
    }
}

/** One account bill (a balance movement). [fee] keeps Bitget's sign: negative means a cost. */
data class BitgetBill(
    val billId: String,
    val symbol: String,
    val amount: Double,
    val fee: Double,
    val businessType: String,
    val coin: String,
    val atMs: Long
) {
    val kind: BillKind get() = BillKind.of(businessType)
    /** The wallet change of this bill. */
    val netChange: Double get() = amount + fee
}

/** The account figures Bitget reports. */
data class AccountFigures(
    val marginCoin: String,
    /** Account equity as Bitget reports it. */
    val accountEquity: Double,
    val unrealizedPl: Double,
    val available: Double?,
    val locked: Double?,
    /** Bitget's own clock for this answer when it gave one, otherwise the device clock. */
    val atMs: Long,
    val equityIncludesUnrealized: Boolean = true
) {
    /** Wallet balance (equity without open-position P&L). */
    val walletBalance: Double get() = if (equityIncludesUnrealized) accountEquity - unrealizedPl else accountEquity
}

/** An open position with the price and P&L Bitget reports for it. */
data class OpenPositionFigure(
    val symbol: String,
    val side: String,
    val size: Double,
    val entryPrice: Double,
    val markPrice: Double,
    val reportedUnrealized: Double?
) {
    /** Unrealised P&L recomputed from entry, mark and size (linear USDT contracts). */
    val computedUnrealized: Double get() = (markPrice - entryPrice) * size * (if (side == "SHORT") -1.0 else 1.0)
    val notional: Double get() = abs(markPrice * size)
}

/** One parsed page. [skipped] counts rows that could not be used, so nothing is lost without being counted. */
data class Page<T>(val items: List<T>, val endId: String?, val skipped: Int)

/** Pure parsing of Bitget v2 history payloads. Every parser returns null for an unusable envelope (never throws). */
object BitgetHistoryParsers {
    private fun text(o: JSONObject, key: String): String? =
        if (o.isNull(key)) null else o.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun dbl(o: JSONObject, key: String): Double? = text(o, key)?.toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun lng(o: JSONObject, key: String): Long? = text(o, key)?.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()

    private fun root(body: String): JSONObject? {
        val r = try { JSONObject(body) } catch (_: Exception) { return null }
        return if (r.optString("code") == "00000") r else null
    }

    /** "code: message" for a Bitget error envelope, or null when the body is not one. */
    fun errorOf(body: String): String? {
        val r = try { JSONObject(body) } catch (_: Exception) { return null }
        val code = r.optString("code").takeIf { it.isNotEmpty() && it != "00000" } ?: return null
        return "$code: ${r.optString("msg")}"
    }

    /**
     * Resolves a fill's position side and whether it closes. Hedge-mode labels say both. One-way-mode labels do not,
     * so they return (null, null) and the assembler nets them against the running position instead of guessing.
     */
    internal fun classify(direction: String, tradeSide: String, posMode: String): Pair<String?, Boolean?> {
        val ts = tradeSide.trim().lowercase(Locale.US)
        if (posMode.trim().lowercase(Locale.US).startsWith("one_way")) return null to null
        val sell = direction == "SELL"
        return when {
            ts == "open" -> (if (sell) "SHORT" else "LONG") to false
            ts.contains("close_long") -> "LONG" to true
            ts.contains("close_short") -> "SHORT" to true
            ts == "close" || ts.contains("reduce") || ts.contains("burst") || ts.contains("offset") ||
                ts.contains("delivery") || ts.contains("adl") || ts.contains("liquidat") ->
                when {
                    ts.contains("_long") -> "LONG" to true
                    ts.contains("_short") -> "SHORT" to true
                    ts.contains("single") -> null to null
                    else -> (if (sell) "LONG" else "SHORT") to true
                }
            else -> null to null
        }
    }

    /** Bitget v2 /api/v2/mix/order/fill-history. */
    fun parseFills(body: String): Page<BitgetFill>? {
        val r = root(body) ?: return null
        val data = r.optJSONObject("data") ?: return null
        val list = data.optJSONArray("fillList") ?: return null
        val out = ArrayList<BitgetFill>()
        var skipped = 0
        for (i in 0 until list.length()) {
            val f = list.optJSONObject(i)
            val tradeId = f?.let { text(it, "tradeId") }
            val symbol = f?.let { text(it, "symbol") }
            val direction = f?.let { text(it, "side") }?.uppercase(Locale.US)?.takeIf { it == "BUY" || it == "SELL" }
            val price = f?.let { dbl(it, "price") }?.takeIf { it > 0.0 }
            val size = f?.let { dbl(it, "baseVolume") }?.takeIf { it > 0.0 }
            val at = f?.let { lng(it, "cTime") }?.takeIf { it > 0L }
            if (f == null || tradeId == null || symbol == null || direction == null || price == null || size == null || at == null) { skipped++; continue }
            val (side, closes) = classify(direction, text(f, "tradeSide").orEmpty(), text(f, "posMode").orEmpty())
            var fee = 0.0
            var feeKnown = false
            val details = f.optJSONArray("feeDetail")
            if (details != null) for (k in 0 until details.length()) {
                val d = details.optJSONObject(k) ?: continue
                val total = dbl(d, "totalFee") ?: continue
                // Bitget reports a charged fee as a negative number; the ledger stores a cost as positive.
                fee -= total
                feeKnown = true
            }
            out += BitgetFill(tradeId, text(f, "orderId").orEmpty(), symbol, side, closes, direction, price, size, dbl(f, "profit") ?: 0.0, fee, feeKnown, at)
        }
        return Page(out, text(data, "endId"), skipped)
    }

    /** Bitget v2 /api/v2/mix/account/bill. */
    fun parseBills(body: String): Page<BitgetBill>? {
        val r = root(body) ?: return null
        val data = r.optJSONObject("data") ?: return null
        val list = data.optJSONArray("bills") ?: return null
        val out = ArrayList<BitgetBill>()
        var skipped = 0
        for (i in 0 until list.length()) {
            val b = list.optJSONObject(i)
            val id = b?.let { text(it, "billId") }
            val amount = b?.let { dbl(it, "amount") }
            val at = b?.let { lng(it, "cTime") }?.takeIf { it > 0L }
            val type = b?.let { text(it, "businessType") }
            if (b == null || id == null || amount == null || at == null || type == null) { skipped++; continue }
            out += BitgetBill(id, text(b, "symbol").orEmpty(), amount, dbl(b, "fee") ?: 0.0, type, text(b, "coin").orEmpty().uppercase(Locale.US), at)
        }
        return Page(out, text(data, "endId"), skipped)
    }

    /** Bitget v2 /api/v2/mix/account/accounts, the USDT row. [nowMs] is used when the answer carries no server time. */
    fun parseAccount(body: String, nowMs: Long): AccountFigures? {
        val r = root(body) ?: return null
        val list = r.optJSONArray("data") ?: return null
        for (i in 0 until list.length()) {
            val a = list.optJSONObject(i) ?: continue
            if (!text(a, "marginCoin").orEmpty().equals("USDT", ignoreCase = true)) continue
            val equity = dbl(a, "accountEquity") ?: dbl(a, "usdtEquity") ?: return null
            val unrealized = dbl(a, "unrealizedPL") ?: ((dbl(a, "crossedUnrealizedPL") ?: 0.0) + (dbl(a, "isolatedUnrealizedPL") ?: 0.0))
            return AccountFigures("USDT", equity, unrealized, dbl(a, "available"), dbl(a, "locked"), lng(r, "requestTime") ?: nowMs)
        }
        return null
    }

    /** Bitget v2 /api/v2/mix/position/all-position. An empty account is a valid, empty answer. */
    fun parseOpenPositions(body: String): List<OpenPositionFigure>? {
        val r = root(body) ?: return null
        val list = r.optJSONArray("data") ?: return null
        val out = ArrayList<OpenPositionFigure>()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val side = when (text(p, "holdSide")) { "long" -> "LONG"; "short" -> "SHORT"; else -> continue }
            val symbol = text(p, "symbol") ?: continue
            val size = dbl(p, "total")?.takeIf { it > 0.0 } ?: continue
            val entry = dbl(p, "openPriceAvg") ?: continue
            val mark = dbl(p, "markPrice") ?: continue
            out += OpenPositionFigure(symbol, side, size, entry, mark, dbl(p, "unrealizedPL"))
        }
        return out
    }
}
