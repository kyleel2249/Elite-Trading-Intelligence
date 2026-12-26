package com.sigmael.bot.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.scalper.bot.ui.screens.AgentsScreen
import com.scalper.bot.ui.screens.AssetsScreen
import com.scalper.bot.ui.screens.ExecutionStatusBar
import com.scalper.bot.ui.screens.SessionReportPopup
import com.scalper.bot.ui.screens.TradingFloor
import com.scalper.bot.ui.theme.ScalperBotTheme

/** The JP SIGMA FX Agents tab: route status, live floor, then the agents page. */
@Composable
fun SigmaAgentsPage(modifier: Modifier = Modifier) {
    var floor by rememberSaveable { mutableStateOf(true) }
    ScalperBotTheme {
        Column(modifier) {
            ExecutionStatusBar(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            TradingFloor(expanded = floor, onToggle = { floor = !floor }, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) { AgentsScreen() }
        }
        SessionReportPopup()
    }
}

/** The JP SIGMA FX Assets tab, including its API vault. */
@Composable
fun SigmaAssetsPage(updateLabel: String, onUpdate: () -> Unit, onOpenTrade: () -> Unit, onVaultClosed: () -> Unit, modifier: Modifier = Modifier) {
    ScalperBotTheme {
        Column(modifier) {
            ExecutionStatusBar(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AssetsScreen(onOpenTradeTab = onOpenTrade, updateLabel = updateLabel, onUpdate = onUpdate, onVaultClosed = onVaultClosed)
            }
        }
    }
}
