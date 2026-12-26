package com.sigmael.bot.domain

import org.json.JSONArray
import org.json.JSONObject

/** One coin in a wallet. [usdValue] is null when Bitget does not report a value for that wallet. */
data class CoinHolding(val coin: String, val total: Double, val available: Double?, val usdValue: Double?)

data class FuturesAccount(val equityUsdt: Double?, val availableUsdt: Double?, val unrealisedPnl: Double?)

/** One closed position exactly as Bitget reports it; [netProfit] already includes fees and funding. */
data class ClosedPosition(
    val symbol: String, val long: Boolean, val size: Double, val openPrice: Double, val closePrice: Double,
    val realised: Double, val fees: Double, val funding: Double, val netProfit: Double, val closedAtMillis: Long
)

data class PairResult(val symbol: String, val trades: Int, val wins: Int, val fees: Double, val funding: Double, val net: Double)

/** A section that could not be read carries Bitget's reason instead of looking empty. */
class Section<T>(val value: T?, val problem: String?)

data class AccountOverview(
    val futures: Section<FuturesAccount>,
    val spot: Section<List<CoinHolding>>,
    val funding: Section<List<CoinHolding>>,
    val earn: Section<List<CoinHolding>>,
    val positions: Section<List<DirectPosition>>,
    val closed: Section<List<ClosedPosition>>
)

object AccountParsers {
    private fun JSONObject.number(vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { optString(it).toDoubleOrNull()?.takeIf(Double::isFinite) }

    private fun objects(array: JSONArray?) = array?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    fun holdings(rows: JSONArray?): List<CoinHolding> = objects(rows).mapNotNull { o ->
        val coin = o.optString("coin").uppercase()
        val available = o.number("available")
        val total = o.number("equity", "balance", "amount")
            ?: available?.let { it + (o.number("locked", "frozen") ?: 0.0) }
        if (coin.isBlank() || total == null || total == 0.0) null else CoinHolding(coin, total, available, o.number("usdValue"))
    }.sortedByDescending { it.usdValue ?: it.total }

    fun futures(rows: JSONArray): FuturesAccount {
        val o = rows.optJSONObject(0) ?: JSONObject()
        return FuturesAccount(o.number("accountEquity", "usdtEquity"), o.number("available"), o.number("unrealizedPL"))
    }

    fun closed(rows: JSONArray): List<ClosedPosition> = objects(rows).mapNotNull { o ->
        val net = o.number("netProfit") ?: return@mapNotNull null
        ClosedPosition(
            o.optString("symbol"), !o.optString("posSide", o.optString("holdSide")).equals("short", true),
            o.number("closeTotalPos") ?: 0.0, o.number("openPriceAvg", "openAvgPrice") ?: 0.0, o.number("closePriceAvg", "closeAvgPrice") ?: 0.0,
            o.number("cumRealisedPnl", "pnl") ?: 0.0, (o.number("openFeeTotal", "openFee") ?: 0.0) + (o.number("closeFeeTotal", "closeFee") ?: 0.0),
            o.number("totalFunding") ?: 0.0, net, o.number("updatedTime", "utime", "uTime")?.toLong() ?: 0L
        )
    }.sortedByDescending { it.closedAtMillis }

    fun byPair(closed: List<ClosedPosition>): List<PairResult> = closed.groupBy { it.symbol.uppercase() }.map { (symbol, rows) ->
        PairResult(symbol, rows.size, rows.count { it.netProfit > 0 }, rows.sumOf { it.fees }, rows.sumOf { it.funding }, rows.sumOf { it.netProfit })
    }.sortedBy { it.symbol }
}
