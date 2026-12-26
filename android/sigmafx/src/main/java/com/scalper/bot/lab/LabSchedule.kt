package com.scalper.bot.lab

/** When the Strategy Lab should test on its own. Pure, so it is unit-tested. */
internal object LabSchedule {
    const val BACKTEST_EVERY_MS = 6L * 3_600_000L
    const val BACKTEST_RETRY_MS = 30L * 60_000L

    /** True when the last result is stale and a failed attempt is not being retried too soon. */
    fun backtestDue(now: Long, lastSuccessMs: Long, lastAttemptMs: Long): Boolean =
        now - lastSuccessMs >= BACKTEST_EVERY_MS && now - lastAttemptMs >= BACKTEST_RETRY_MS
}
