package com.scalper.bot.trading

/** The two trading departments and the pairs each one is allowed to trade (Bitget USDT-margined perpetuals). */
enum class TradingDept(
    val label: String,
    val interval: String,
    val candles: Int,
    val scanEveryMs: Long,
    val maxHoldMs: Long,
    val focus: String,
    /** Common choices listed first in the pair picker. What is traded is the user's [TradingUniverse] selection. */
    val suggested: List<String>
) {
    SCALPING(
        "Scalping", "1m", 300, 5_000L, 20 * 60_000L,
        "Liquidity sweeps, bid/ask aggression, absorption, CVD, order-book imbalance, rapid execution",
        listOf("GBPUSDUSDT")
    ),
    DAY(
        "Day Trading", "15m", 600, 60_000L, 24 * 60 * 60_000L,
        "Higher-timeframe liquidity, session ranges, BOS/CHoCH, FVG, volume profile, VWAP",
        listOf("GBPUSDUSDT")
    );

    val pairs: List<String> get() = if (this == SCALPING) TradingUniverse.selection.scalping else TradingUniverse.selection.day

    /** Live Day entries on a pair outside the original core list must earn promotion first. */
    fun extraPair(symbol: String): Boolean = com.scalper.bot.data.ForexMarketUniverse.isBitgetForexPerpetual(symbol) && symbol !in CORE_PAIRS

    companion object {
        private val CORE_PAIRS = setOf("GBPUSDUSDT")
        val allPairs: List<String> get() = values().flatMap { it.pairs }.distinct()
    }
}

/** Which markets the auto-trader looks at. */
enum class PairUniverse { DEPARTMENTS, FULL_SCANNER }

data class DepartmentConfig(
    val universe: PairUniverse = PairUniverse.DEPARTMENTS,
    val scalpingEnabled: Boolean = true,
    val dayEnabled: Boolean = true,
    val maxScalping: Int = 3,
    val maxDay: Int = 9,
    /** Open-position ceiling for the full-universe scanner. */
    val maxScanner: Int = 5,
    /** Scalping department on Live. Each pair must also pass the [PromotionGate] before it places real orders. */
    val liveDepartmentStrategies: Boolean = true,
    /** The dedicated Day Trading squad is independently eligible for Live execution. */
    val liveDaySquadEnabled: Boolean = true,
    /** When on, Day squad pairs must also earn promotion first. Off keeps the squad trading; a losing Live run still demotes a pair. */
    val dayRequiresPromotion: Boolean = false
) {
    fun sanitized(): DepartmentConfig = copy(
        maxScalping = maxScalping.coerceIn(1, TradingUniverse.MAX_PER_DEPARTMENT),
        maxDay = maxDay.coerceIn(1, TradingUniverse.MAX_PER_DEPARTMENT),
        maxScanner = maxScanner.coerceIn(1, 20)
    )

    fun enabled(d: TradingDept): Boolean = if (d == TradingDept.SCALPING) scalpingEnabled else dayEnabled
    fun maxFor(d: TradingDept): Int = if (d == TradingDept.SCALPING) maxScalping else maxDay

    /** Pairs of the enabled departments. */
    fun activePairs(): Set<String> = TradingDept.values().filter { enabled(it) }.flatMap { it.pairs }.toSet()

    fun encode(): String = listOf(universe.name, scalpingEnabled, dayEnabled, maxScalping, maxDay, maxScanner, liveDepartmentStrategies, liveDaySquadEnabled, dayRequiresPromotion, VERSION).joinToString(",")

    companion object {
        private const val VERSION = 2

        fun decode(text: String?): DepartmentConfig {
            if (text.isNullOrBlank()) return DepartmentConfig()
            return try {
                val f = text.split(',')
                DepartmentConfig(
                    PairUniverse.valueOf(f[0]), f[1].toBooleanStrict(), f[2].toBooleanStrict(),
                    f[3].toInt(), f[4].toInt(), f[5].toInt(),
                    // A saved choice is always preserved; only new installs take the default.
                    f.getOrNull(6)?.toBooleanStrictOrNull() ?: true,
                    f.getOrNull(7)?.toBooleanStrictOrNull() ?: true,
                    f.size >= 10 && f[8].toBooleanStrict()
                ).sanitized()
            } catch (_: RuntimeException) {
                DepartmentConfig()
            }
        }
    }
}
