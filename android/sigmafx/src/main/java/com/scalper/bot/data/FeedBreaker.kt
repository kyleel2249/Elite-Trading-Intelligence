package com.scalper.bot.data

/**
 * Failure cooldowns and log suppression, so a dead feed causes one clear report and a bounded number of retries instead of
 * thousands of identical failures. Pure Kotlin; callers pass the clock.
 */
object FeedBreaker {
    const val BASE_MS = 30_000L
    const val MAX_MS = 600_000L
    const val REPORT_EVERY_MS = 900_000L

    private class State(var failures: Int = 0, var until: Long = 0L, var reason: String = "", var suppressed: Int = 0, var lastReportAt: Long = 0L)
    private val states = HashMap<String, State>()

    /** Milliseconds the caller must wait before asking again; 0 when a request may be made. */
    @Synchronized fun waitMs(key: String, nowMs: Long): Long {
        val s = states[key] ?: return 0L
        return if (nowMs < s.until) s.until - nowMs else 0L
    }

    @Synchronized fun reason(key: String): String? = states[key]?.reason

    @Synchronized fun failure(key: String, reason: String, nowMs: Long) {
        val s = states.getOrPut(key) { State() }
        s.failures += 1
        s.reason = reason
        s.until = nowMs + minOf(BASE_MS shl minOf(s.failures - 1, 20), MAX_MS)
    }

    @Synchronized fun success(key: String) { states.remove(key) }

    /**
     * True for the first failure of a streak and then at most once per [REPORT_EVERY_MS]. The second value is how many
     * repeats the next report stands for.
     */
    @Synchronized fun shouldReport(key: String, nowMs: Long): Pair<Boolean, Int> {
        val s = states[key] ?: return false to 0
        if (s.lastReportAt == 0L || nowMs - s.lastReportAt >= REPORT_EVERY_MS) {
            val repeats = s.suppressed
            s.lastReportAt = nowMs
            s.suppressed = 0
            return true to repeats
        }
        s.suppressed += 1
        return false to s.suppressed
    }

    @Synchronized fun reset() { states.clear() }
}
