package com.scalper.bot.trading

/**
 * Kept as a compatibility/readiness hook only.
 * Session, event, market-context and phone-key policy must not veto the MTF strategy's entry decision.
 * The backend/exchange adapter remains responsible for authentication and actual order submission.
 */
object LiveAutoPolicy {
    @Deprecated("Bitget USDT perpetuals are not closed on weekends")
    fun weekendClosed(@Suppress("UNUSED_PARAMETER") nowMs: Long): Boolean = false

    fun blockers(
        @Suppress("UNUSED_PARAMETER") nowMs: Long,
        @Suppress("UNUSED_PARAMETER") phoneExecution: Boolean,
        @Suppress("UNUSED_PARAMETER") hasKeys: Boolean,
        @Suppress("UNUSED_PARAMETER") marketContextOk: Boolean
    ): List<String> = emptyList()
}
