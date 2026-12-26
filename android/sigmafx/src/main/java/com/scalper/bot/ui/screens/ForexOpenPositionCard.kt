package com.scalper.bot.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.ExchangePosition
import com.scalper.bot.trading.LedgerEntry
import com.scalper.bot.trading.LiquidationRisk
import com.scalper.bot.trading.NetProfitTpsl
import com.scalper.bot.trading.OpenPnl
import com.scalper.bot.trading.OpenPositionPnl
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.util.Locale

/** A confirmed Live position. Size and entry come from the exchange; the current price is the pair's latest quote. */
@Composable
internal fun LivePositionFeeCard(
    entry: LedgerEntry, position: ExchangePosition? = null, markPrice: Double? = null,
    sharedOrders: Int = 1, closing: Boolean = false, closeNote: String? = null, onEditTpsl: () -> Unit, onClose: () -> Unit
) {
    val entryPrice = position?.entryPrice?.takeIf { it > 0.0 } ?: entry.entryPrice
    val now = if (position != null && entryPrice != null && markPrice != null)
        OpenPositionPnl.live(entry.side, position.size, entryPrice, markPrice) else null
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            PositionHeader("${entry.symbol} ${entry.side}", now)
            Text("LIVE • ${entry.exchange.uppercase(Locale.US)} • ${entry.leverage}x • Entry ${entryPrice?.let { price(it) } ?: "—"} • Current ${markPrice?.let { price(it) } ?: "—"}",
                color = TextSecondary, fontSize = 10.sp)
            if (now != null) {
                PnlLines(now)
                Text("Net on the size Bitget reports as still open, after estimated fees. Funding actually charged is settled in the closed-trade ledger.",
                    color = TextSecondary, fontSize = 9.sp)
            } else {
                Text(if (position == null) "Waiting for Bitget to report this position's size; no figure is guessed from the order amount."
                    else "Waiting for a current quote.", color = BearRed, fontSize = 9.sp)
            }
            if (entryPrice != null) LiquidationLines(entry.side, entryPrice, markPrice, entry.leverage, position?.liquidationPrice, entry.trailingStopPrice ?: position?.stopLoss)
            if (entryPrice != null) {
                TpslLines(entry.side, entryPrice, position?.takeProfit ?: entry.tpPrice, entry.trailingStopPrice ?: position?.stopLoss, entry.wantedStopPrice) {
                    position?.let { held -> OpenPositionPnl.live(entry.side, held.size, entryPrice, it)?.netUsd }
                }
                Text("The app places and moves the stop while it is running; Bitget then holds it. A fast market can fill worse than the stop.",
                    color = TextSecondary, fontSize = 9.sp)
            }
            if (sharedOrders > 1) Text("Bitget holds $sharedOrders orders as one ${entry.symbol} ${entry.side} position; the figures and Close trade cover all of it.",
                color = TextSecondary, fontSize = 9.sp)
            TradeActions("${entry.symbol} ${entry.side} Live", closing, closeNote, onEditTpsl, onClose)
        }
    }
}

/** Liquidation price, its distance from the current price, and a warning when the stop would never get the chance to act. */
@Composable
private fun LiquidationLines(side: String, entry: Double, mark: Double?, leverage: Int, reported: Double?, stop: Double?) {
    val view = LiquidationRisk.view(side, entry, mark, leverage, reported)
    if (view == null) {
        Line("Liquidation price", "none at ${leverage}x")
        return
    }
    val color = when (view.level) {
        LiquidationRisk.Level.DANGER -> BearRed
        LiquidationRisk.Level.WARN -> androidx.compose.ui.graphics.Color(0xFFF0B90B)
        LiquidationRisk.Level.SAFE -> TextPrimary
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Liquidation price", color = TextSecondary, fontSize = 10.sp)
        Text(LiquidationRisk.describe(view), color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
    if (view.level != LiquidationRisk.Level.SAFE) {
        Text("${(view.usedShare * 100).coerceAtMost(100.0).toInt()}% of the way to liquidation. Consider reducing or closing.", color = color, fontSize = 9.sp)
    }
    if (LiquidationRisk.stopBeyondLiquidation(side, stop, view.price)) {
        Text("Warning: the stop is beyond the liquidation price, so liquidation would come first.", color = BearRed, fontSize = 9.sp)
    }
}

/** The take-profit and stop of one position, each with the estimated net result if it fills there. */
@Composable
private fun TpslLines(side: String, entry: Double, tp: Double?, stop: Double?, chosen: Double?, netAt: (Double) -> Double?) {
    fun described(at: Double) = price(at) + (netAt(at)?.let { " (net ${signed(it)})" } ?: "")
    Line("Take-profit", tp?.let { described(it) } ?: "not reported yet")
    Line("Stop", when {
        stop != null -> described(stop)
        else -> "waiting: price must reach ${price(NetProfitTpsl.armPrice(side, entry, chosen))}"
    })
    if (chosen != null && (stop == null || !NetProfitTpsl.near(stop, chosen))) {
        Line("Your stop, not placed yet", described(chosen))
    }
    if (stop == null) Text("No stop until the price is in net profit; the trade can still lose.", color = BearRed, fontSize = 9.sp)
}

@Composable
private fun TradeActions(what: String, closing: Boolean, note: String?, onEditTpsl: () -> Unit, onClose: () -> Unit) {
    if (note != null) Text(note, color = TextPrimary, fontSize = 10.sp,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onEditTpsl,
            enabled = !closing,
            border = BorderStroke(1.dp, BullCyan),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BullCyan),
            modifier = Modifier.weight(1f).semantics { contentDescription = "Edit take-profit and stop for $what" }
        ) {
            Text("TP/SL", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onClose,
            enabled = !closing,
            border = BorderStroke(1.dp, BearRed),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BearRed),
            modifier = Modifier.weight(1f).semantics { contentDescription = "Close trade $what" }
        ) {
            Text(if (closing) "Working…" else "Close trade", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PositionHeader(title: String, now: OpenPnl?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(now?.let { "Net ${signed(it.netUsd)}" } ?: "Net —",
            color = if (now == null) TextSecondary else if (now.netUsd >= 0.0) BullCyan else BearRed,
            fontWeight = FontWeight.Bold, fontSize = 12.sp)
    }
}

@Composable
private fun PnlLines(now: OpenPnl) {
    Line("Gross at current price", signed(now.grossUsd))
    Line("Est. fees + execution/funding costs", signed(-now.costsUsd))
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = TextSecondary, fontSize = 10.sp)
        Text(value, color = TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun price(v: Double) = String.format(Locale.US, "%.5f", v)
private fun signed(v: Double) = String.format(Locale.US, "%+.4f USD", v)
