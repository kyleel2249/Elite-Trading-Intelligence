package com.scalper.bot.trading

import java.util.Locale

/**
 * Liquidation price, distance and warnings for an open position. Pure Kotlin.
 *
 * Live positions use the price Bitget reports. A Live position Bitget has not priced yet uses the
 * rule that: an isolated position is liquidated once the adverse move has consumed the margin,
 * a move of 100 / leverage percent. Maintenance margin makes the real exchange level a little closer, which is why the
 * Live figure is always preferred when it is known.
 */
object LiquidationRisk {
    /** A stop closer to liquidation than this share of the entry-to-liquidation distance is refused for bot entries. */
    const val MAX_STOP_SHARE = 0.85
    const val WARN_SHARE = 0.50
    const val DANGER_SHARE = 0.80

    enum class Level { SAFE, WARN, DANGER }

    data class View(val price: Double, val reported: Boolean, val distancePct: Double, val usedShare: Double, val level: Level)

    /** Estimate. Null at 1x (the price would have to reach zero) or for an unusable entry. */
    fun estimate(side: String, entry: Double, leverage: Int): Double? {
        if (leverage <= 1 || !entry.isFinite() || entry <= 0.0) return null
        val move = 1.0 / leverage
        val price = if (isLong(side)) entry * (1.0 - move) else entry * (1.0 + move)
        return price.takeIf { it.isFinite() && it > 0.0 }
    }

    /**
     * The figures to show. [reported] is the exchange's own liquidation price when it has one.
     * Null when there is nothing to show (no reported price and no estimate).
     */
    fun view(side: String, entry: Double, mark: Double?, leverage: Int, reported: Double? = null): View? {
        val real = reported?.takeIf { it.isFinite() && it > 0.0 }
        val liq = real ?: estimate(side, entry, leverage) ?: return null
        val now = mark?.takeIf { it.isFinite() && it > 0.0 } ?: entry
        val long = isLong(side)
        val distance = if (long) (now - liq) / now * 100.0 else (liq - now) / now * 100.0
        val span = if (long) entry - liq else liq - entry
        val used = if (span > 0.0) (if (long) entry - now else now - entry) / span else 0.0
        val level = when {
            distance <= 0.0 || used >= DANGER_SHARE -> Level.DANGER
            used >= WARN_SHARE -> Level.WARN
            else -> Level.SAFE
        }
        return View(liq, real != null, distance, used.coerceAtLeast(0.0), level)
    }

    /** True when a stop at [stop] would only trigger after the position is already liquidated. */
    fun stopBeyondLiquidation(side: String, stop: Double?, liquidation: Double): Boolean {
        if (stop == null || !stop.isFinite() || stop <= 0.0) return false
        return if (isLong(side)) stop <= liquidation else stop >= liquidation
    }

    /** Why a bot may not open this trade: its stop sits too close to (or beyond) liquidation at this leverage. */
    fun entryRefusal(slPercent: Double, leverage: Int): String? {
        if (leverage <= 1 || !slPercent.isFinite() || slPercent <= 0.0) return null
        val liquidationPct = 100.0 / leverage
        if (slPercent < liquidationPct * MAX_STOP_SHARE) return null
        return String.format(Locale.US, "Stop %.2f%% is too close to liquidation (%.2f%% at %dx). Lower the leverage or tighten the stop.", slPercent, liquidationPct, leverage)
    }

    fun describe(v: View, decimals: Int = 5): String =
        String.format(Locale.US, "%.${decimals}f (%.2f%% away%s)", v.price, v.distancePct, if (v.reported) "" else ", estimate")

    private val alerted = HashSet<String>()

    /** True once when [id] enters the danger zone; true again only after it has left it. Thread-safe. */
    fun shouldAlert(id: String, level: Level): Boolean = synchronized(alerted) {
        if (level == Level.DANGER) alerted.add(id) else { if (level == Level.SAFE) alerted.remove(id); false }
    }

    fun forget(id: String) { synchronized(alerted) { alerted.remove(id) } }

    private fun isLong(side: String) = !side.equals("SHORT", true) && !side.equals("SELL", true)
}
