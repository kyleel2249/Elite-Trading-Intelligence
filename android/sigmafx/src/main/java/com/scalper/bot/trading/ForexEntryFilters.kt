package com.scalper.bot.trading

import com.scalper.bot.strategy.Series
import com.scalper.bot.data.ForexMarketUniverse
import java.util.Locale

/**
 * Extra refusal-only checks for the Forex H4/H1/M5 break-and-retest strategy. Pure Kotlin, closed candles only.
 * They can only block an entry; they never create one.
 */
object ForexEntryFilters {
    /** An entry further than this many H1 ATR from the broken zone is a chase, not a retest. */
    const val MAX_CHASE_ATR = 0.8
    /** An H1 close this far back inside the zone after the break cancels the breakout. */
    const val FAILED_BREAK_ATR = 0.1
    const val MAX_SPREAD_BPS = 8.0
    const val MAX_SAME_USD_DIRECTION = 2

    /** Bitget perpetual contracts remain tradable over weekends; retained for compatibility. */
    @Deprecated("GBPUSDUSDT is a perpetual contract")
    fun marketClosed(nowMs: Long): Boolean = false

    /** True when an H1 candle after [breakout] closed back inside [zone] (direction [dir]) by more than the tolerance. */
    fun failedBreak(h1: Series, breakout: Int, zone: Double, dir: Int, h1Atr: Double): Boolean =
        (breakout + 1 until h1.size).any { (h1.c[it] - zone) * dir < -h1Atr * FAILED_BREAK_ATR }

    fun chasing(price: Double, zone: Double, dir: Int, h1Atr: Double): Boolean = (price - zone) * dir > h1Atr * MAX_CHASE_ATR

    /** Why a setup must be skipped, or null. [lastM5Open] is the open time of the confirmation candle. */
    fun structureRefusal(h1: Series, breakout: Int, zone: Double, dir: Int, h1Atr: Double, price: Double, lastM5Open: Long): String? = when {
        failedBreak(h1, breakout, zone, dir, h1Atr) -> "the H1 breakout failed: a later H1 candle closed back inside the zone"
        chasing(price, zone, dir, h1Atr) -> "price is more than $MAX_CHASE_ATR H1 ATR beyond the broken zone; not chasing"
        else -> null
    }

    /** The two currencies of a pair name, contract or CFD symbol ("GBPUSDT", "GBPUSDUSDT", "GBPUSD.s" give GBP and USD). */
    fun currencies(symbol: String): Set<String> {
        var s = symbol.trim().uppercase(Locale.US).substringBefore('.')
        if (s.endsWith("USDT")) s = s.removeSuffix("USDT")
        return when {
            s.length == 6 -> setOf(s.substring(0, 3), s.substring(3))
            s.length == 3 && s != "USD" -> setOf(s, "USD")
            else -> emptySet()
        }
    }

    /** +1 long the US dollar, -1 short it, 0 for a cross without the dollar. */
    fun usdDirection(symbol: String, side: String): Int {
        val c = currencies(symbol)
        if ("USD" !in c) return 0
        // Resolve legacy aliases first: BRLUSDT is mapped to Bitget's USDBRLUSDT, so its
        // long/short USD exposure must follow the exchange contract's actual base/quote order.
        val s = ForexMarketUniverse.canonicalForexPair(symbol).substringBefore('.').removeSuffix("USDT")
        val d = if (side.equals("SHORT", true) || side.equals("SELL", true)) -1 else 1
        return if (s.startsWith("USD") && s.length == 6) d else -d
    }

    /** Refuses a third position that points the same way against the US dollar. [open] holds (symbol, side) pairs. */
    fun usdExposureRefusal(open: List<Pair<String, String>>, symbol: String, side: String): String? {
        val d = usdDirection(symbol, side)
        if (d == 0) return null
        val same = open.count { usdDirection(it.first, it.second) == d }
        return if (same >= MAX_SAME_USD_DIRECTION) "$same open positions are already ${if (d > 0) "long" else "short"} the US dollar" else null
    }

    fun spreadRefusal(bid: Double?, ask: Double?): String? {
        if (bid == null || ask == null || !(bid > 0.0) || !(ask >= bid)) return "spread could not be measured"
        val bps = (ask - bid) / ((ask + bid) / 2.0) * 10_000.0
        return if (bps > MAX_SPREAD_BPS) String.format(Locale.US, "spread %.1f bps exceeds %.0f bps", bps, MAX_SPREAD_BPS) else null
    }

}
