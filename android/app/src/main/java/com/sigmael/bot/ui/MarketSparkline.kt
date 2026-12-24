package com.sigmael.bot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sigmael.bot.data.NativeCandle
import kotlin.math.max
import kotlin.math.roundToInt

private fun indexAt(x: Float, width: Int, count: Int): Int =
    if (width <= 0) 0 else (x / width * (count - 1)).roundToInt().coerceIn(0, count - 1)

/** Native OHLC candlestick chart. The market view intentionally has no line/area mode. */
@Composable
fun MarketSparkline(candles: List<NativeCandle>, modifier: Modifier = Modifier) {
    val sample = candles.takeLast(48)
    if (sample.size < 2) return
    var pickedAt by remember { mutableStateOf<Long?>(null) }
    val picked = sample.indexOfFirst { it.openedAt == pickedAt }
    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier.fillMaxWidth().height(132.dp)
                .semantics { contentDescription = "Candlestick chart, last open " + sample.last().open + ", high " + sample.last().high + ", low " + sample.last().low + ", close " + sample.last().close }
                .pointerInput(sample) {
                    detectTapGestures { pickedAt = sample[indexAt(it.x, size.width, sample.size)].openedAt }
                }
                .pointerInput(sample) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        pickedAt = sample[indexAt(change.position.x, size.width, sample.size)].openedAt
                    }
                }
        ) {
            val min = sample.minOf { it.low }
            val maxPrice = sample.maxOf { it.high }
            val span = (maxPrice - min).takeIf { it > 0.0 } ?: return@Canvas
            val pad = 5.dp.toPx()
            val chartHeight = size.height - pad * 2
            fun y(price: Double) = pad + (1f - ((price - min) / span).toFloat()) * chartHeight
            val slot = size.width / sample.size
            val bodyWidth = max(2.dp.toPx(), slot * .62f)
            sample.forEachIndexed { index, candle ->
                val x = slot * (index + .5f)
                val up = candle.close >= candle.open
                val color = if (up) Color(0xFF0ECB81) else Color(0xFFF6465D)
                drawLine(color, Offset(x, y(candle.high)), Offset(x, y(candle.low)), strokeWidth = 1.3.dp.toPx())
                val top = y(max(candle.open, candle.close))
                val bottom = y(minOf(candle.open, candle.close))
                drawRect(color, topLeft = Offset(x - bodyWidth / 2f, top), size = Size(bodyWidth, max(1.5.dp.toPx(), bottom - top)))
            }
            if (picked >= 0) {
                val x = slot * (picked + .5f)
                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        val shown = sample.getOrNull(picked)
        Text(
            shown?.let {
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                    .format(java.util.Date(it.openedAt)) + " · O " + it.open + " H " + it.high + " L " + it.low + " C " + it.close
            } ?: "Candlesticks · tap or drag to inspect OHLC.",
            fontSize = 11.sp, color = Color(0xFF8B94A3)
        )
    }
}
