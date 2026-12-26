package com.scalper.bot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.data.AuthPhase
import com.scalper.bot.data.AuthRepository

/** Shows the live account state (anonymous or email, signing in, failed with the reason, or not configured). */
@Composable
fun AuthStatusRow(modifier: Modifier = Modifier) {
    val status by AuthRepository.status.collectAsState()
    val dot = when (status.phase) {
        AuthPhase.SIGNED_IN -> Color(0xFF00C087)
        AuthPhase.SIGNING_IN -> Color(0xFFF0B90B)
        AuthPhase.FAILED -> Color(0xFFF6465D)
        AuthPhase.NOT_CONFIGURED -> Color(0xFF8A8D93)
    }
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(status.summary(), color = Color(0xFFB0B3B8), fontSize = 11.sp, maxLines = 4, modifier = Modifier.weight(1f))
        if (status.phase == AuthPhase.FAILED) {
            TextButton(onClick = { AuthRepository.retryNow() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text("Retry", fontSize = 11.sp)
            }
        }
    }
}
