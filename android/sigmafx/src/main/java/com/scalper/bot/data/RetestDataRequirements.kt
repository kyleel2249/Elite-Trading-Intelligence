package com.scalper.bot.data

/**
 * What the break-and-retest strategy needs from a candle feed, in one place. The numbers mirror RETEST_DATA_REQUIREMENTS in
 * backend/functions/_lib/fx-break-retest.js, which is what the live scan and the backtests use, so an order is decided on
 * the same history the strategy was tested on. backend/test/data-requirements.test.js fails if the two files drift apart.
 * See docs/STRATEGY_DATA_REQUIREMENTS.md.
 */
object RetestDataRequirements {
    /** Closed 15m bars: the full 120-bar replay plus the 12-bar zone and 12-bar impulse look-back before its first bar. */
    const val MIN_BARS_15M = 145

    /** Closed 1H bars: the 200-period EMA must be warm at the first replayed 15m bar, plus margin. */
    const val MIN_BARS_1H = 232

    /** Window requested from the feed: what the backtest feeds the engine on every simulated bar. */
    const val FETCH_BARS_15M = 260
    const val FETCH_BARS_1H = 400

    /** A signal on a bar more than this many further closed bars old is stale: its entry price is the old bar's close. */
    const val MAX_SIGNAL_BAR_LAG = 1

    /**
     * [FeedValidator.validate] counts a feed as stale once its newest bar opened more than (maxStaleBars + 1) bars ago. The
     * signal fires on the newest 15m bar, so that feed may be one bar late (lag 1) before the signal itself is stale.
     */
    const val MAX_STALE_BARS_15M = MAX_SIGNAL_BAR_LAG + 1
}
