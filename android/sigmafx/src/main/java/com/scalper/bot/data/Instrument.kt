package com.scalper.bot.data

/** One tradable USDT-margined perpetual contract on a venue, with the rules needed to size an order for it. */
data class Instrument(
    val symbol: String,
    val exchange: String, // "bitget"
    val base: String,
    val quote: String,
    val tickSize: Double,
    val qtyStep: Double,
    val minQty: Double,
    val maxMarketQty: Double,
    val minNotionalUsd: Double,
    val maxLeverage: Double,
    val contractSize: Double
) {
    val key: String get() = "$exchange:$symbol"
    val brokerLabel: String get() = "Bitget"
}
