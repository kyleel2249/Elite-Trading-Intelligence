package com.scalper.bot.trading

import com.scalper.bot.data.ForexMarketUniverse

/** What Oracle and Meridian may look at: backend market data for one contract. Pure Kotlin so the server runner can share it. */
data class ContextInputs(val symbol: String, val oracleOk: Boolean, val eventBlocked: Boolean, val markets: Map<String, Double>)

/** The pair as the market-data provider names it: "GBPUSDUSDT" is "GBP/USD". Null for anything that is not FX. */
fun fxPairName(symbol: String): String? = ForexMarketUniverse.legs(symbol)?.let { "${it.first}/${it.second}" }

/** The shared thresholds behind Oracle's and Meridian's leanings, used by both the analyst panel and the strategy vote. */
object ContextLean {
    /** Base-minus-quote currency strength, in percent, needed for Oracle to lean. */
    const val STRENGTH_GAP_PCT = 0.20
    /** The pair's own daily move, in percent, needed for Meridian to lean. */
    const val PAIR_MOVE_PCT = 0.30

    /** +1 long, -1 short, 0 when currency strength is missing or flat, or a release is near. */
    fun oracle(i: ContextInputs): Int {
        if (!i.oracleOk || i.eventBlocked) return 0
        val (base, quote) = ForexMarketUniverse.legs(i.symbol) ?: return 0
        val gap = CurrencyStrength.bias(i.markets, base, quote) ?: return 0
        return when { gap >= STRENGTH_GAP_PCT -> 1; gap <= -STRENGTH_GAP_PCT -> -1; else -> 0 }
    }

    /** The traded pair's own daily move. */
    fun meridian(i: ContextInputs): Int {
        if (i.eventBlocked) return 0
        val change = i.markets["${fxPairName(i.symbol) ?: return 0}_CHANGE_PCT"] ?: return 0
        return when { change >= PAIR_MOVE_PCT -> 1; change <= -PAIR_MOVE_PCT -> -1; else -> 0 }
    }
}
