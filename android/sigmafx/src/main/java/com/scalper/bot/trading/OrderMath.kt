package com.scalper.bot.trading

import com.scalper.bot.data.Instrument
import java.math.BigDecimal
import java.math.RoundingMode

data class SizedOrder(
    val qty: String,
    val qtyValue: Double,
    val takeProfit: String,
    val stopLoss: String,
    val tpValue: Double,
    val slValue: Double,
    val notionalUsd: Double
)

data class SizingResult(val order: SizedOrder?, val error: String?)

/** Pure order maths shared by every direct-exchange route; mirrors the backend's sizing so both paths agree. */
object OrderMath {
    fun decimalsOf(step: Double): Int {
        if (!(step > 0.0) || !step.isFinite()) return 0
        return maxOf(0, BigDecimal(step.toString()).stripTrailingZeros().scale())
    }

    /** Rounds DOWN to the exchange's quantity step. */
    fun floorToStep(value: Double, step: Double): Double {
        if (!(value > 0.0) || !(step > 0.0)) return 0.0
        val units = Math.floor(value / step + 1e-9)
        return BigDecimal(units * step).setScale(decimalsOf(step), RoundingMode.HALF_UP).toDouble()
    }

    /** Rounds to the nearest price tick. */
    fun roundToTick(value: Double, tick: Double): Double {
        if (!(value > 0.0) || !(tick > 0.0)) return 0.0
        val units = Math.round(value / tick)
        return BigDecimal(units * tick).setScale(decimalsOf(tick), RoundingMode.HALF_UP).toDouble()
    }

    fun format(value: Double, step: Double): String =
        BigDecimal(value).setScale(decimalsOf(step), RoundingMode.HALF_UP).toPlainString()

    fun size(inst: Instrument, side: String, capitalUsd: Double, leverage: Int, tpPercent: Double, slPercent: Double, price: Double): SizingResult {
        if (!(price > 0.0) || !price.isFinite()) return SizingResult(null, "No valid price to size the order.")
        if (side != "LONG" && side != "SHORT") return SizingResult(null, "Side must be LONG or SHORT.")
        if (inst.maxLeverage > 0.0 && leverage > inst.maxLeverage) return SizingResult(null, "${inst.symbol} allows at most ${inst.maxLeverage.toInt()}x leverage.")
        val desired = capitalUsd * leverage / price
        val required = maxOf(desired, inst.minQty, if (inst.minNotionalUsd > 0.0) inst.minNotionalUsd / price else 0.0)
        val qty = if (required > 0.0 && inst.qtyStep > 0.0) kotlin.math.ceil(required / inst.qtyStep - 1e-10) * inst.qtyStep else 0.0
        val notional = qty * price
        if (!(qty > 0.0)) return SizingResult(null, "Capital is too small for one ${inst.symbol} contract step.")
        if (inst.minQty > 0.0 && qty + 1e-9 < inst.minQty) return SizingResult(null, "Bitget minimum quantity could not be satisfied.")
        if (inst.maxMarketQty > 0.0 && qty > inst.maxMarketQty) return SizingResult(null, "Order size exceeds the ${inst.symbol} market-order maximum.")
        if (inst.minNotionalUsd > 0.0 && notional + 1e-8 < inst.minNotionalUsd) return SizingResult(null, "Bitget minimum notional could not be satisfied.")
        val long = side == "LONG"
        val tp = roundToTick(price * (1.0 + (if (long) 1 else -1) * tpPercent / 100.0), inst.tickSize)
        val sl = 0.0 // Take-profit only; no stop-loss sizing or attachment.
        // Both exits are attached to the entry on the exchange, so both must sit on the correct side of the price.
        val sane = if (long) tp > price else tp > 0.0 && tp < price
        if (!sane) return SizingResult(null, "Take-profit collapses onto the price at this tick size; widen it.")
        return SizingResult(SizedOrder(format(qty, inst.qtyStep), qty, format(tp, inst.tickSize), format(sl, inst.tickSize), tp, sl, notional), null)
    }
}
