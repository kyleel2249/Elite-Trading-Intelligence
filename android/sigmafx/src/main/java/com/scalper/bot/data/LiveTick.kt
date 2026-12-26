package com.scalper.bot.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pure helpers that keep the live chart in step with the quote and report honest feed health. */
object LiveTick {
    /**
     * Folds the latest traded price into the forming (last) candle: close follows the quote and the high/low extend when the
     * quote breaks them. Earlier candles are never touched. A price that is missing, non-finite, non-positive or further than
     * [maxDeviation] (fraction) from the last close is ignored, so a stale or wrong-symbol quote cannot distort the chart.
     */
    fun merge(klines: List<Kline>, lastPrice: Double?, maxDeviation: Double = 0.2): List<Kline> {
        if (klines.isEmpty() || lastPrice == null || !lastPrice.isFinite() || lastPrice <= 0.0) return klines
        val current = klines.last()
        if (current.c <= 0.0 || abs(lastPrice / current.c - 1.0) > maxDeviation) return klines
        if (lastPrice == current.c && lastPrice <= current.h && lastPrice >= current.l) return klines
        val merged = current.copy(h = max(current.h, lastPrice), l = min(current.l, lastPrice), c = lastPrice)
        return klines.subList(0, klines.size - 1) + merged
    }

    /** Feed status after a refresh that returned no candles: OFFLINE with nothing to show, STALE once data is older than [staleAfterMs]. */
    fun statusAfterMiss(hasData: Boolean, lastGoodMs: Long, nowMs: Long, staleAfterMs: Long = 10_000L): String = when {
        !hasData -> "OFFLINE"
        nowMs - lastGoodMs > staleAfterMs -> "STALE"
        else -> "LIVE"
    }
}
