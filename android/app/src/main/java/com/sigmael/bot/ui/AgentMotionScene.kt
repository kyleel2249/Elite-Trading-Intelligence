package com.sigmael.bot.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight native 3D-style agent activity visualizer.
 * The orbital projection is calculated in 3D and perspective-projected to the
 * available canvas, so it scales to phone widths without a WebView or GL dependency.
 */
@Composable
fun AgentMotionScene(
    modifier: Modifier = Modifier,
    active: Boolean = true
) {
    val context = LocalContext.current
    val powerSaveMode = remember(context) { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true }
    val reducedMotion = !active || powerSaveMode
    val transition = rememberInfiniteTransition(label = "agent-orbit")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (reducedMotion) 0f else (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 9000 else 18000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.72f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1250), repeatMode = RepeatMode.Reverse),
        label = "pulse"
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(216.dp)
            .semantics { contentDescription = "Animated three dimensional agent network activity" }
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        if (reducedMotion) {
            // Low-power / disconnected fallback: a clean static 2D activity map.
            val flatRadius = minOf(size.width * 0.22f, size.height * 0.34f)
            drawCircle(Color(0xFF22D3EE).copy(alpha = 0.16f), flatRadius, Offset(cx, cy), style = Stroke(width = 1.dp.toPx()))
            repeat(8) { index ->
                val a = 2.0 * PI * index / 8.0
                val point = Offset(cx + (cos(a) * flatRadius).toFloat(), cy + (sin(a) * flatRadius * 0.72).toFloat())
                drawLine(Color(0xFF22D3EE).copy(alpha = 0.22f), Offset(cx, cy), point, strokeWidth = 1.dp.toPx())
                drawCircle(if (index % 3 == 0) Color(0xFF0ECB81) else Color(0xFF22D3EE), 4.dp.toPx(), point)
            }
            drawCircle(Color(0xFF22D3EE), 5.dp.toPx(), Offset(cx, cy))
            return@Canvas
        }
        val radius = minOf(size.width * 0.31f, size.height * 0.39f)
        val angle = phase.toDouble()
        val nodes = (0 until 14).map { index ->
            val ring = if (index % 3 == 0) 0.62 else 1.0
            val theta = 2.0 * PI * index / 14.0 + angle
            val phi = (index % 4 - 1.5) * 0.36
            val x = radius * ring * cos(theta) * cos(phi)
            val y = radius * ring * sin(phi)
            val z = radius * ring * sin(theta) * cos(phi)
            val perspective = 2.8 * radius / (2.8 * radius + z)
            Offset(cx + (x * perspective).toFloat(), cy + (y * perspective).toFloat())
        }

        // Three tilted orbital ellipses establish depth and motion.
        val orbitColor = Color(0xFF22D3EE).copy(alpha = 0.15f)
        drawOval(
            color = orbitColor,
            topLeft = Offset(cx - radius * 1.12f, cy - radius * 0.43f),
            size = androidx.compose.ui.geometry.Size(radius * 2.24f, radius * 0.86f),
            style = Stroke(width = 1.dp.toPx())
        )
        drawOval(
            color = Color(0xFF0ECB81).copy(alpha = 0.13f),
            topLeft = Offset(cx - radius * 0.48f, cy - radius * 1.0f),
            size = androidx.compose.ui.geometry.Size(radius * 0.96f, radius * 2.0f),
            style = Stroke(width = 1.dp.toPx())
        )

        // Dense inner links make the council look like a connected live system.
        for (i in nodes.indices) {
            val next = (i + 1) % nodes.size
            val skip = (i + 5) % nodes.size
            drawLine(orbitColor, nodes[i], nodes[next], strokeWidth = 1.dp.toPx())
            if (i % 2 == 0) {
                drawLine(Color(0xFF22D3EE).copy(alpha = 0.10f), nodes[i], nodes[skip], strokeWidth = 0.8.dp.toPx())
            }
        }

        drawCircle(Color(0xFF22D3EE).copy(alpha = 0.07f), radius = radius * 0.48f, center = Offset(cx, cy))
        nodes.forEachIndexed { index, point ->
            val depth = (index % 4 + 1) / 4f
            val nodeRadius = (3.0f + depth * 2.1f) * pulse
            val color = if (index % 3 == 0) Color(0xFF0ECB81) else Color(0xFF22D3EE)
            drawCircle(color.copy(alpha = 0.12f), nodeRadius * 3.0f, point)
            drawCircle(color.copy(alpha = 0.72f), nodeRadius, point)
            drawCircle(Color.White.copy(alpha = 0.8f), nodeRadius * 0.34f, point)
        }

        // Rotating telemetry particles orbit the node mesh.
        repeat(5) { index ->
            val a = angle * 1.35 + index * (2.0 * PI / 5.0)
            val r = radius * (0.82 + 0.12 * sin(angle * 2.0 + index))
            val p = Offset(cx + (cos(a) * r).toFloat(), cy + (sin(a) * r * 0.42).toFloat())
            drawCircle(Color(0xFF0ECB81).copy(alpha = 0.22f), 7.dp.toPx(), p)
            drawCircle(Color(0xFF0ECB81), 2.5.dp.toPx(), p)
        }
    }
}
