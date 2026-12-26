package com.scalper.bot.trading

/**
 * GBP/USD runs one strategy only: the GBPUSD Multi-Timeframe Strategy ([ForexStrategyAssignments.STRATEGY_ID], the
 * H4 bias/zones -> H1 close break -> M5 retest/rejection model in [ForexMultiTimeframeBreakRetest]).
 *
 * Every other strategy and every other instrument is disabled for this dedicated system: the 15m strategy cycle, the Day
 * and Scalping departments, the FX break-and-retest agents, the CFD retest engine and the Forex scalp runner cannot open
 * exposure. Retired strategy implementations may remain in source for migration compatibility but are not executable.
 *
 * GBPUSD spot may be used only as contextual price data. GBPUSDT is a legacy alias for the GBPUSDUSDT perpetual;
 * it is never a second trading instrument. All execution and backtest paths require the canonical perpetual.
 * The server applies the same instrument and strategy boundary in backend/functions/_lib/forex-policy.js.
 */
object GbpUsdStrategyLock {
    const val STRATEGY_ID = ForexStrategyAssignments.STRATEGY_ID
    const val STRATEGY_NAME = "GBPUSD Multi-Timeframe Strategy"
    /** The exact Bitget perpetual for GBP/USD; "GBPUSDT" is canonicalised to this before any exchange call. */
    const val PERPETUAL = "GBPUSDUSDT"

    private val MARKET_NAMES = setOf("GBPUSD", "GBPUSDT", "GBPUSDUSDT")

    /** True for GBPUSD, GBPUSDT, GBPUSDUSDT and Bitget CFD forms such as "GBPUSD.s" or "gbpusd.pro". */
    fun isGbpUsd(symbol: String?): Boolean =
        symbol != null && symbol.trim().uppercase().substringBefore('.') in MARKET_NAMES

    /** Only the canonical perpetual paired with the approved MTF strategy can create a new entry. */
    fun allows(symbol: String?, strategyId: String?): Boolean =
        symbol != null && canonicalSymbol(symbol).trim().uppercase() == PERPETUAL &&
            strategyId == STRATEGY_ID

    /** Every non-target symbol is outside this application's tradable universe. */
    fun disabledFor(symbol: String?): Boolean =
        symbol == null || canonicalSymbol(symbol).trim().uppercase() != PERPETUAL

    fun refusal(symbol: String?, strategyId: String?): String? =
        if (allows(symbol, strategyId)) null
        else "${symbol?.take(24) ?: "Unknown symbol"} is not eligible. Sigmael Auto Trade trades only $PERPETUAL using $STRATEGY_NAME."

    /** Automated orders must name the one allowed instrument and strategy. */
    fun automatedRefusal(symbol: String?, strategyId: String?, automated: Boolean): String? =
        if (!automated || allows(symbol, strategyId)) null
        else "${symbol?.take(24) ?: "Unknown symbol"} is not eligible. Automated entries require $PERPETUAL and $STRATEGY_NAME."

    /** The contract to use for exchange calls: the legacy "GBPUSDT" alias is the GBPUSDUSDT perpetual; everything else is unchanged. */
    fun canonicalSymbol(symbol: String): String =
        if (symbol.trim().uppercase() == "GBPUSDT") PERPETUAL else symbol
}
