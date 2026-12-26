package com.scalper.bot.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgBlack = Color(0xFF0D0E10)
val CardDark = Color(0xFF1A1B1E)
val SurfacePill = Color(0xFF25272C)
val BullCyan = Color(0xFF00C087)
val BearRed = Color(0xFFF6465D)
val TextPrimary = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFF848E9C)

private val ScalperDarkColors = darkColorScheme(
    background = BgBlack,
    surface = CardDark,
    primary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary
)

@Composable
fun ScalperBotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ScalperDarkColors,
        content = content
    )
}
