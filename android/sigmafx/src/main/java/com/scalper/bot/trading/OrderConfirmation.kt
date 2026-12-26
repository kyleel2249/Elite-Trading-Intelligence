package com.scalper.bot.trading

/** What Bitget's order state proves. An acknowledgement is never an execution: only a fill is. */
object OrderConfirmation {
    enum class Verdict { FILLED, DEAD, WAIT }

    fun classify(exchangeStatus: String?): Verdict {
        val s = exchangeStatus.orEmpty().trim().lowercase()
        return when {
            s == "filled" || s == "partially_filled" -> Verdict.FILLED
            s.startsWith("cancel") || s.startsWith("reject") || s == "deactivated" -> Verdict.DEAD
            else -> Verdict.WAIT
        }
    }
}
