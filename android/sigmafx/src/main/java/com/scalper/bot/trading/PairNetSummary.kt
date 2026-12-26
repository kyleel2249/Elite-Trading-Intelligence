package com.scalper.bot.trading

/** One closed trade reduced to the numbers the per-pair summary needs. Null cost fields mean "not recorded". */
data class ClosedCost(
    val symbol: String,
    val mode: String,
    val gross: Double?,
    val fees: Double?,
    val funding: Double?,
    val net: Double,
    /** Live trade whose exchange fee detail is incomplete. */
    val provisional: Boolean = false
)

/** Totals for one pair in one account ledger (Live are never mixed). */
data class PairNet(
    val symbol: String,
    val mode: String,
    val trades: Int,
    val wins: Int,
    /** Gross, fees and funding cover only trades that recorded a cost breakdown. */
    val gross: Double,
    val fees: Double,
    val funding: Double,
    /** Net of every closed trade, including those without a breakdown. */
    val net: Double,
    /** Trades whose costs were not recorded when they closed; their net is included but cannot be itemised. */
    val unverified: Int,
    val provisional: Int
)

/** Net profit per pair after fees, charges and funding. Pure Kotlin. */
object PairNetSummary {
    fun summarize(rows: List<ClosedCost>): List<PairNet> =
        rows.groupBy { it.symbol.trim().uppercase() to it.mode.trim().uppercase() }
            .map { (key, list) ->
                val itemised = list.filter { it.gross != null && it.fees != null && it.funding != null }
                PairNet(
                    symbol = key.first,
                    mode = key.second,
                    trades = list.size,
                    wins = list.count { it.net > 0.0 },
                    gross = itemised.sumOf { it.gross!! },
                    fees = itemised.sumOf { it.fees!! },
                    funding = itemised.sumOf { it.funding!! },
                    net = list.sumOf { it.net },
                    unverified = list.size - itemised.size,
                    provisional = list.count { it.provisional }
                )
            }
            .sortedWith(compareBy({ it.mode }, { it.symbol }))

    fun forPair(summary: List<PairNet>, symbol: String, mode: String): PairNet? =
        summary.firstOrNull { it.symbol == symbol.trim().uppercase() && it.mode == mode.trim().uppercase() }
}
