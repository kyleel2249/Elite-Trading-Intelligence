package com.scalper.bot.trading

/** Net result of a position that is still open, valued at the pair's current price. */
data class OpenPnl(
    val markPrice: Double,
    /** Price movement only, plus any take-profit slice already booked. */
    val grossUsd: Double,
    /** Estimated fees, spread, slippage and funding for the whole round trip. */
    val costsUsd: Double,
    val netUsd: Double
)

/** Pure Kotlin. */
object OpenPositionPnl {
    private fun direction(side: String) = if (side.equals("SHORT", ignoreCase = true)) -1.0 else 1.0

    /** A Live position from the exchange's own [size] (base units) and [entryPrice]. Costs are an estimate. */
    fun live(side: String, size: Double, entryPrice: Double, markPrice: Double): OpenPnl? {
        if (!markPrice.isFinite() || markPrice <= 0.0 || !(size > 0.0) || !(entryPrice > 0.0)) return null
        val gross = direction(side) * (markPrice - entryPrice) * size
        val costs = size * entryPrice * TakeProfitLadder.ROUND_TRIP_PCT / 100.0
        return OpenPnl(markPrice, gross, costs, gross - costs)
    }
}
