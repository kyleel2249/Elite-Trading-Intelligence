package com.scalper.bot.trading

import kotlin.math.abs
import kotlin.math.max

/**
 * Take-profit and stop prices that are both on the net-profit side: beyond the entry by more than the round-trip cost,
 * above it for a long and below it for a short. Shared by Live. Pure Kotlin.
 *
 * A stop on that side can only exist once the price has moved past it, so until then a position has no stop and can
 * still lose. This is separate from the loss-side stop-loss switch ([EntryStopPolicy.ATTACH_STOP_LOSS_AT_ENTRY]).
 */
object NetProfitTpsl {
    /** The lowest favourable move a stop may sit at: all costs plus a rounding margin. */
    const val MIN_STOP_PCT = TakeProfitLadder.BREAKEVEN_PCT
    /** Room between the price and an automatic stop, so ordinary noise does not trigger it the moment it is placed. */
    const val AUTO_GAP_PCT = 0.10
    /** The lowest take-profit, so that it always sits above the lowest stop. */
    const val MIN_TP_PCT = MIN_STOP_PCT + AUTO_GAP_PCT
    /** Smallest gap between the price and a stop the user chose. */
    const val CHOSEN_GAP_PCT = 0.02
    /** An automatic stop only moves when it improves by at least this much, to avoid constant amendments. */
    const val STEP_PCT = 0.02
    private const val EPS = 1e-7

    private fun dir(side: String) = if (side.equals("SHORT", true)) -1.0 else 1.0

    /** Favourable move of [price] from [entry], in percent. */
    fun pct(side: String, entry: Double, price: Double): Double = dir(side) * (price / entry - 1.0) * 100.0

    fun price(side: String, entry: Double, pct: Double): Double = entry * (1.0 + dir(side) * pct / 100.0)

    fun takeProfitPct(tpPercent: Double): Double = max(tpPercent, MIN_TP_PCT)

    /** The price the market must reach before a stop can be placed: the chosen one, or the automatic one. */
    fun armPrice(side: String, entry: Double, chosen: Double?): Double =
        price(side, entry, if (chosen != null) pct(side, entry, chosen) + CHOSEN_GAP_PCT else MIN_TP_PCT - EPS)

    /** True once the price has come back to an armed stop. */
    fun hit(side: String, mark: Double, stop: Double?): Boolean =
        stop != null && stop > 0.0 && if (side.equals("SHORT", true)) mark >= stop else mark <= stop

    /**
     * The stop that should be in force at [mark], given the one already in force. [chosen] is the user's own stop and is
     * used as it is once the price is past it. Without one, the stop starts at net break-even and then follows half of
     * the favourable move (or the take-profit ladder's lock, if higher), only ever tightening.
     */
    fun stop(side: String, entry: Double, mark: Double, current: Double?, chosen: Double?, ladderLock: Double? = null): Double? {
        if (!(entry > 0.0) || !(mark > 0.0)) return current
        val move = pct(side, entry, mark)
        if (chosen != null) return if (move >= pct(side, entry, chosen) + CHOSEN_GAP_PCT - EPS) chosen else current
        var wanted: Double? = if (move >= MIN_TP_PCT - EPS) max(MIN_STOP_PCT, move / 2.0) else null
        val lock = ladderLock?.let { pct(side, entry, it) }
        if (lock != null && lock >= MIN_STOP_PCT - EPS && move >= lock + CHOSEN_GAP_PCT) wanted = max(wanted ?: lock, lock)
        if (wanted == null) return current
        if (current != null && current > 0.0 && wanted - pct(side, entry, current) < STEP_PCT) return current
        return price(side, entry, wanted)
    }

    /**
     * The take-profit still to be sent to the exchange, or null when nothing needs sending. A held take-profit that is
     * already net-profitable is left alone unless the user chose another. [accepted] is what the app last had accepted.
     */
    fun takeProfitToPlace(side: String, entry: Double, mark: Double, held: Double?, accepted: Double?, chosen: Double?, tpPercent: Double): Double? {
        if (!(entry > 0.0) || !(mark > 0.0)) return null
        if (chosen != null && accepted != null && near(accepted, chosen)) return null
        if (chosen == null) {
            val existing = held ?: accepted
            if (existing != null && pct(side, entry, existing) >= MIN_STOP_PCT) return null
        }
        val target = chosen ?: price(side, entry, takeProfitPct(tpPercent))
        return target.takeIf { pct(side, entry, it) > pct(side, entry, mark) }
    }

    fun near(a: Double, b: Double): Boolean = abs(a - b) <= abs(b) * 1e-6

    /** Why these prices cannot be set, or null when they can. [heldTp] is the take-profit that stays if [tp] is null. */
    fun refusal(side: String, entry: Double, mark: Double?, tp: Double?, stop: Double?, heldTp: Double?): String? {
        if (!(entry > 0.0)) return "The entry price is not known yet."
        val above = if (side.equals("SHORT", true)) "below" else "above"
        val limit = { p: Double -> String.format(java.util.Locale.US, "%.5f", price(side, entry, p)) }
        if (tp != null) {
            if (!tp.isFinite() || tp <= 0.0 || pct(side, entry, tp) < MIN_TP_PCT - EPS) return "Take-profit must be at or $above ${limit(MIN_TP_PCT)}."
            if (mark != null && pct(side, entry, tp) <= pct(side, entry, mark)) return "The price is already past that take-profit; use Close trade instead."
        }
        if (stop != null) {
            if (!stop.isFinite() || stop <= 0.0 || pct(side, entry, stop) < MIN_STOP_PCT - EPS) return "The stop must be at or $above ${limit(MIN_STOP_PCT)} to keep a net profit."
            val target = tp ?: heldTp
            if (target != null && pct(side, entry, stop) >= pct(side, entry, target)) return "The stop must come before the take-profit."
        }
        return null
    }
}
