package com.scalper.bot.engine

enum class EngineSuite(val displayName: String, val tag: String) {
    LIQUIDITY_FVG("Liquidity + FVG", "LIQ-FVG"),
    SMC_PRO("Smart Money Concepts", "SMC"),
    GAINZ_V2("GainzAlgo V2", "GAINZ-V2"),
    GAINZ_ALPHA("GainzAlgo V2 Alpha", "ALPHA-PRO"),
    LIQ_INTEL("Liquidity Market Intelligence", "LMI-HUD")
}

enum class StrategyCategory(val title: String) {
    SMC_STRUCTURE("SMC & Market Structure (1–8)"),
    QUANT_FLOW("Confluence, OrderFlow & Cross-Exchange (9–15)"),
    TREND_MOMENTUM("Trend, Momentum & Volatility (16–23)"),
    LEVELS_SESSIONS("Levels, Sessions & Correlation (24–28)")
}

enum class StrategyModule(
    val id: Int,
    val title: String,
    val category: StrategyCategory,
    val isOverlay: Boolean
) {
    // 1–8: SMC & Structure
    SMC_CORE(1, "Smart Money Concepts (SMC)", StrategyCategory.SMC_STRUCTURE, true),
    FVG(2, "Fair Value Gap (FVG)", StrategyCategory.SMC_STRUCTURE, true),
    LIQUIDITY_SWEEP(3, "Liquidity Sweep", StrategyCategory.SMC_STRUCTURE, true),
    BOS(4, "Break of Structure (BOS)", StrategyCategory.SMC_STRUCTURE, true),
    CHOCH(5, "Change of Character (CHoCH)", StrategyCategory.SMC_STRUCTURE, true),
    MSS(6, "Market Structure Shift (MSS)", StrategyCategory.SMC_STRUCTURE, true),
    ORDER_BLOCK(7, "Order Block (OB)", StrategyCategory.SMC_STRUCTURE, true),
    FVG_LIQ_CONFLUENCE(8, "FVG + Liquidity Confluence", StrategyCategory.SMC_STRUCTURE, true),

    // 9–15: Confluence, OrderFlow & Cross-Exchange
    MTF_CONFLUENCE(9, "Multi-Timeframe Confluence", StrategyCategory.QUANT_FLOW, false),
    SMT_DIVERGENCE(10, "SMT Divergence", StrategyCategory.QUANT_FLOW, false),
    MOMENTUM_TRADING(11, "Momentum Trading", StrategyCategory.QUANT_FLOW, false),
    RELATIVE_VOLUME(12, "Relative Volume (RVOL)", StrategyCategory.QUANT_FLOW, false),
    ORDERBOOK_IMBALANCE(13, "Order-Book Imbalance", StrategyCategory.QUANT_FLOW, false),
    FUNDING_RATE(14, "Funding-Rate Analysis", StrategyCategory.QUANT_FLOW, false),
    CROSS_EXCHANGE_PRESSURE(15, "Perpetual Basis Pressure", StrategyCategory.QUANT_FLOW, false),

    // 16–23: Trend, Momentum & Volatility
    VWAP(16, "VWAP Analysis", StrategyCategory.TREND_MOMENTUM, true),
    EMA_20_50(17, "EMA Trend (20 & 50)", StrategyCategory.TREND_MOMENTUM, true),
    BOLLINGER_BANDS(18, "Bollinger Band Analysis", StrategyCategory.TREND_MOMENTUM, true),
    RSI(19, "RSI (14) Analysis", StrategyCategory.TREND_MOMENTUM, false),
    STOCH_RSI(20, "Stochastic RSI", StrategyCategory.TREND_MOMENTUM, false),
    MACD(21, "MACD Analysis", StrategyCategory.TREND_MOMENTUM, false),
    OBV(22, "OBV Analysis", StrategyCategory.TREND_MOMENTUM, false),
    ATR(23, "ATR Volatility", StrategyCategory.TREND_MOMENTUM, false),

    // 24–28: Levels, Sessions & Correlation
    SUPPORT_RESISTANCE(24, "Support & Resistance", StrategyCategory.LEVELS_SESSIONS, true),
    TRENDLINE(25, "Two-Point Trendline", StrategyCategory.LEVELS_SESSIONS, true),
    ROLLING_24H_HL(26, "Rolling 24h High/Low", StrategyCategory.LEVELS_SESSIONS, true),
    SESSION_HL_FORECAST(27, "Session High/Low Forecast", StrategyCategory.LEVELS_SESSIONS, true),
    CORRELATED_MARKET(28, "Correlated-Market Analysis", StrategyCategory.LEVELS_SESSIONS, false)
}

enum class TradeSignalType { NONE, BUY, SELL, ALPHA_BUY, ALPHA_SELL, LIQ_SWEEP_LONG, LIQ_SWEEP_SHORT }

data class ChartZone(
    val startIndex: Int,
    val endIndex: Int,
    val topPrice: Float,
    val bottomPrice: Float,
    val label: String,
    val isBullish: Boolean,
    val isFvg: Boolean
)

data class StructureLine(
    val startIndex: Int,
    val endIndex: Int,
    val price: Float,
    val tag: String,
    val isBullish: Boolean
)

data class CandleAnalysis(
    val time: String,
    val open: Float,
    val high: Float,
    val low: Float,
    val close: Float,
    val volume: Float,
    val ema20: Float,
    val ema50: Float,
    val vwap: Float,
    val bbUpper: Float,
    val bbLower: Float,
    val rsi: Float,
    val stochRsiK: Float,
    val macdHist: Float,
    val obv: Float,
    val atr: Float,
    val rvol: Float,
    val signal: TradeSignalType = TradeSignalType.NONE,
    val confidenceScore: Int = 0,
    /** Per-candle evidence produced by enabled indicators and strategy engines. */
    val strategyTags: List<String> = emptyList(),
    val bullishScore: Int = 0,
    val bearishScore: Int = 0
)

data class LiquidityIntelSnapshot(
    val orderBookImbalancePct: Float,
    val fundingRatePct: Float,
    val crossExchangeDelta: String,
    val smtDivergenceStatus: String,
    val mtfAlignment: String,
    val sessionBandForecast: String,
    val correlationScore: Float
)
