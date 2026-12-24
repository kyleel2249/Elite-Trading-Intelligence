package com.sigmael.bot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.sigmael.bot.data.NativeCandle

@Composable
fun MarketSparkline(candles: List<NativeCandle>, modifier: Modifier = Modifier) {
    val sample = candles.takeLast(48)
    Canvas(modifier.fillMaxWidth().height(104.dp)) {
        if (sample.size < 2) return@Canvas
        val min = sample.minOf { it.low }
        val max = sample.maxOf { it.high }
        val span = (max - min).takeIf { it > 0.0 } ?: return@Canvas
        val points = sample.mapIndexed { index, candle ->
            Offset(
                x = size.width * index / (sample.size - 1).toFloat(),
                y = size.height * (1f - ((candle.close - min) / span).toFloat())
            )
        }
        val rising = sample.last().close >= sample.first().close
        val lineColor = if (rising) androidx.compose.ui.graphics.Color(0xFF49D6A2) else androidx.compose.ui.graphics.Color(0xFFF6465D)
        for (i in 0 until points.lastIndex) {
            drawLine(lineColor, points[i], points[i + 1], strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        }
        val last = points.last()
        drawCircle(lineColor, radius = 4.dp.toPx(), center = last)
    }
}
