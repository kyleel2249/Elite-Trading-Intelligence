package com.scalper.bot.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.scalper.bot.ui.theme.*

/** App ID used only by releases 1.1.1017 and 1.1.1018. Android treats it as a different app from this one. */
private const val LEGACY_APP_ID = "com.jpsigmafx.app"

private fun legacyInstalled(context: Context): Boolean =
    runCatching { context.packageManager.getPackageInfo(LEGACY_APP_ID, 0) }.isSuccess

@Composable
fun LegacyAppNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var present by remember { mutableStateOf(legacyInstalled(context)) }
    // Re-check on return from Android's uninstall dialog.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) present = legacyInstalled(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (!present) return

    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("A second Sigmael Auto Trade is installed", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(
                "It can keep auto-trading on the same account and place duplicate orders. Stop it, then uninstall it.",
                color = TextSecondary,
                fontSize = 12.sp
            )
            Button(
                onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$LEGACY_APP_ID"))) }
                },
                colors = ButtonDefaults.buttonColors(containerColor = BullCyan, contentColor = BgBlack),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Uninstall the other copy", fontWeight = FontWeight.Bold) }
        }
    }
}
