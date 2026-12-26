package com.scalper.bot.trading

/** The result of a Close trade request on a Live position. [accepted] means the exchange took the order, not that it filled. */
data class ManualClose(val accepted: Boolean, val message: String)

/** Pure Kotlin. */
object ManualClosePolicy {
    /** A close that is still unconfirmed after this long may be sent again by the user. Closes are reduce-only. */
    const val RESEND_AFTER_MS = 30_000L

    fun refusal(entry: LedgerEntry?, lastCloseSentAt: Long?, now: Long): String? = when {
        entry == null || entry.mode != "live" || entry.state != OrderState.CONFIRMED -> "This position is no longer open; nothing was sent."
        entry.exchange != "bitget" -> "Closing from the app works on Bitget only; close this position on the exchange."
        lastCloseSentAt != null && now - lastCloseSentAt < RESEND_AFTER_MS ->
            "A close was sent a moment ago. Wait for Bitget to confirm before sending another."
        else -> null
    }
}
