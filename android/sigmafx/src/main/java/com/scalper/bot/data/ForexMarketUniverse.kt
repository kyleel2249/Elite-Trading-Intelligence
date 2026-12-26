package com.scalper.bot.data

/** Instrument boundaries for the dedicated Forex Day Trading strategy. */
object ForexMarketUniverse {
    /** Single GBP/USD reference-price feed. Spot is context only and never a trading instrument. */
    val SPOT_PAIRS = setOf("GBPUSD")

    /** Fiat currency identifiers retained for contextual macro/correlation calculations only. */
    val FIAT_BASE_CURRENCIES = setOf(
        "USD", "EUR", "GBP", "JPY", "CHF", "CAD", "AUD", "NZD",
        "SGD", "HKD", "CNH", "CNY", "TRY", "MXN", "ZAR", "BRL",
        "PLN", "SEK", "NOK", "DKK", "HUF", "CZK", "RON", "THB"
    )

    /** Legacy constant retained for persisted strategy configuration compatibility. */
    const val GBP_USDT_CONTRACT = "GBPUSDT"
    /** The contract Bitget actually lists for GBP/USD. */
    const val GBP_PERPETUAL = "GBPUSDUSDT"
    val STRATEGY_PAIRS = setOf(GBP_PERPETUAL)

    fun isBitgetForexPerpetual(symbol: String): Boolean {
        return symbol.trim().uppercase() == GBP_PERPETUAL
    }

    /** Only the dedicated GBPUSDUSDT perpetual is tradable; GBPUSD is retained as a market identity for context. */
    fun displayPair(symbol: String): String {
        val head = canonicalForexPair(symbol)
        return if (head.length == 6 && (isBitgetForexPerpetual(symbol) || isBitgetForexCfd(symbol) || head in SPOT_PAIRS)) {
            head.take(3) + "/" + head.takeLast(3)
        } else symbol
    }

    /**
     * Names a venue may use for the same market, configured name first: "GBPUSDT" also tries "GBPUSDUSDT" and the reverse.
     * Callers use the first one the exchange actually serves, so a naming difference cannot silently empty a scan.
     */
    fun contractCandidates(symbol: String): List<String> {
        val s = symbol.trim().uppercase()
        if (s == GBP_PERPETUAL) return listOf(GBP_PERPETUAL)
        return if (s == "GBPUSD") listOf("GBPUSD") else emptyList()
    }

    /** Base/quote legs for contextual FX data; this function does not imply trading eligibility. */
    fun legs(symbol: String): Pair<String, String>? {
        val pair = canonicalForexPair(symbol)
        if (pair.length != 6) return null
        val base = pair.take(3)
        val quote = pair.takeLast(3)
        return if (base != quote && base in CFD_CURRENCIES && quote in CFD_CURRENCIES) base to quote else null
    }

    private val MAJORS = setOf("GBPUSD")

    /** GBPUSD reference market and its two contract spellings; CFD suffixes are not executable instruments. */
    fun isMajor(symbol: String): Boolean {
        val raw = symbol.trim().uppercase()
        return raw == GBP_PERPETUAL
    }

    /** Currency identifiers retained for old CFD records and context parsing; CFD execution is disabled. */
    val CFD_CURRENCIES: Set<String> = (
        "AED AFN ALL AMD ANG AOA ARS AUD AWG AZN BAM BBD BDT BGN BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD " +
        "CAD CDF CHF CLP CNH CNY COP CRC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB EUR FJD FKP GBP GEL GHS GIP GMD GNF GTQ GYD " +
        "HKD HNL HTG HUF IDR ILS INR IQD IRR ISK JMD JOD JPY KES KGS KHR KMF KPW KRW KWD KYD KZT LAK LBP LKR LRD LSL LYD " +
        "MAD MDL MGA MKD MMK MNT MOP MRU MUR MVR MWK MXN MYR MZN NAD NGN NIO NOK NPR NZD OMR PAB PEN PGK PHP PKR PLN PYG QAR " +
        "RON RSD RUB RWF SAR SBD SCR SDG SEK SGD SHP SLE SOS SRD SSP STN SVC SYP SZL THB TJS TMT TND TOP TRY TTD TWD TZS " +
        "UAH UGX USD UYU UZS VES VND VUV WST XAF XCD XOF XPF YER ZAR ZMW ZWG ZWL"
    ).split(' ').toSet()

    /** Bitget CFD account-mode suffix: .s (zero-fee), .pro, none (ECN), or another short suffix Bitget may add. */
    val CFD_SYMBOL = Regex("^[A-Z]{6}(?:\\.[a-z0-9]{1,6})?$")

    /** Bitget CFD symbols retain the account's mode suffix (.s / .pro); they are not crypto futures. */
    /** Preserve Bitget's case-sensitive account suffix while normalising the ISO currency codes. */
    fun normaliseBitgetForexCfdSymbol(symbol: String): String {
        val raw = symbol.trim()
        val base = raw.substringBefore('.').uppercase()
        val suffix = raw.substringAfter('.', "").lowercase()
        return when {
            suffix.isEmpty() -> base
            suffix.matches(Regex("^[a-z0-9]{1,6}$")) -> "$base.$suffix"
            else -> raw
        }
    }

    /** All CFD instruments are retired; the dedicated system trades the USDT perpetual only. */
    fun isBitgetForexCfd(@Suppress("UNUSED_PARAMETER") symbol: String): Boolean = false

    fun canonicalForexPair(symbol: String): String {
        val raw = symbol.trim().uppercase().substringBefore('.')
        val head = normaliseBitgetForexCfdSymbol(symbol).substringBefore('.').removeSuffix("USDT")
        return if (head.length == 3 && head != "USD") head + "USD" else head
    }

    /** GBP/USD market identity for context; not a tradability decision. */
    fun isForexCurrencyPair(symbol: String): Boolean {
        val raw = symbol.trim().uppercase()
        return raw == "GBPUSD" || raw == GBP_PERPETUAL
    }

    fun isForexStrategyPair(symbol: String): Boolean = symbol.trim().uppercase() == GBP_PERPETUAL

    /** Returns only the active dedicated contract from the exchange-synced catalogue. */
    fun activeBitgetForexPerpetuals(instruments: List<Instrument>): List<String> =
        instruments.asSequence()
            .filter { it.exchange.equals("bitget", ignoreCase = true) && it.quote == "USDT" }
            .map { it.symbol.uppercase() }
            .filter { it == GBP_PERPETUAL }
            .distinct().sorted().toList()
}