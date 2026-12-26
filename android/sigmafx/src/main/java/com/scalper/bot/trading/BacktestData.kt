package com.scalper.bot.trading

import com.scalper.bot.data.CandleHistory
import com.scalper.bot.data.CandlePageSource
import com.scalper.bot.data.Kline
import com.scalper.bot.data.MarketRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The candles every backtest runs on, so the Department backtest, Strategy Lab, Trade Council and validation all judge a
 * strategy on the same coverage. One download runs at a time and requests are spaced to leave room for live trading.
 * An empty answer means current candles could not be read: nothing is tested on an out-of-date copy alone.
 *
 * The strategy universe is fixed to GBPUSDUSDT. Legacy saved-pair selections cannot suppress its history requests.
 */
object BacktestData {
    const val SCALPING_BARS = 10_000
    const val DAY_BARS = 6_000
    const val RETEST_H1_BARS = 1_700
    const val FOREX_M5_BARS = 6_000
    const val FOREX_H1_BARS = 1_500

    private const val PERPETUAL_GAP_MS = 120L
    private val lock = Mutex()

    private val barMs = mapOf("1m" to 60_000L, "5m" to 300_000L, "15m" to 900_000L, "1h" to 3_600_000L, "4h" to 14_400_000L)

    fun target(dept: TradingDept): Int = if (dept == TradingDept.SCALPING) SCALPING_BARS else DAY_BARS

    suspend fun department(dept: TradingDept, symbol: String): List<Kline> = perpetual(symbol, dept.interval, target(dept))

    /** Bitget USDT perpetual history, for a selected pair only. */
    suspend fun perpetual(symbol: String, interval: String, target: Int): List<Kline> {
        if (!symbol.equals(TradingUniverse.ONLY_SYMBOL, ignoreCase = true)) return emptyList()
        return load("perp_${TradingUniverse.ONLY_SYMBOL}_$interval", interval, target, PERPETUAL_GAP_MS) { end ->
            if (end == null) MarketRepository.klines(symbol, ExchangePolicy.LABEL, interval, minOf(target, 1000))
            else MarketRepository.klinesBefore(symbol, ExchangePolicy.LABEL, interval, end)
        }
    }

    /** The sole GBPUSDUSDT strategy history source: Bitget USDT perpetual candles. */
    suspend fun forex(symbol: String, interval: String, target: Int): List<Kline> =
        if (symbol.equals(TradingUniverse.ONLY_SYMBOL, ignoreCase = true)) perpetual(TradingUniverse.ONLY_SYMBOL, interval, target)
        else emptyList()

    private suspend fun load(key: String, interval: String, target: Int, gapMs: Long, source: CandlePageSource): List<Kline> {
        val bar = barMs[interval] ?: return emptyList()
        return lock.withLock {
            val result = CandleHistory.load(key, target, bar, System.currentTimeMillis(), source) { delay(gapMs) }
            if (result.fresh) result.bars else emptyList()
        }
    }
}
