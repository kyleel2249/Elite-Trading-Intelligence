package com.scalper.bot.trading

import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers which pairs the agent cycle already turned down on the current candle, so the scanner moves on to the next
 * pair instead of analysing and rejecting the same top-ranked one on every pass. Pure Kotlin.
 */
class CandleRotation(private val barMs: Long = 15 * 60_000L) {
    private val judgedBar = ConcurrentHashMap<String, Long>()

    fun judged(key: String, nowMs: Long) { judgedBar[key] = nowMs / barMs }

    fun due(key: String, nowMs: Long): Boolean = judgedBar[key] != nowMs / barMs

    fun clear() = judgedBar.clear()

    /** How many pairs of [mode] (keys are "mode:symbol") are waiting for the candle to close. */
    fun waiting(mode: String, nowMs: Long): Int = judgedBar.count { it.key.startsWith("$mode:") && it.value == nowMs / barMs }
}
