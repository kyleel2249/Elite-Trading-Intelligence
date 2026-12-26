package com.scalper.bot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.scalper.bot.data.BitgetStream
import com.scalper.bot.trading.BacktestData
import com.scalper.bot.trading.BacktestEvidence
import com.scalper.bot.trading.DeptTrade
import com.scalper.bot.trading.Heatmap
import com.scalper.bot.trading.RemoteCommands
import com.scalper.bot.trading.TelegramBridge
import com.scalper.bot.trading.TradingSettings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.AutoTradeController
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.trading.DepartmentStore
import com.scalper.bot.trading.DeptRecords
import com.scalper.bot.trading.NewsBlackout
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.PromotionGate
import com.scalper.bot.trading.TagScorecard
import com.scalper.bot.trading.TradeStats
import com.scalper.bot.trading.TradingDept
import com.scalper.bot.trading.ValidationRegistry
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.util.Locale

@Composable
private fun Action(text: String, onClick: () -> Unit) {
    Surface(color = SurfacePill, shape = RoundedCornerShape(6.dp), modifier = Modifier.clickable(role = Role.Button) { onClick() }) {
        Text(text, color = BullCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
    }
}

@Composable
private fun Heading(text: String) = Text(text, color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)

@Composable
private fun EquityCurve(values: List<Double>) {
    if (values.size < 2) return
    val points = values.runningFold(0.0) { a, b -> a + b }
    val low = points.minOrNull() ?: 0.0
    val span = ((points.maxOrNull() ?: 0.0) - low).takeIf { it > 0.0 } ?: 1.0
    val color = if (points.last() >= 0.0) BullCyan else BearRed
    val label = String.format(Locale.US, "Equity curve, net %+.2f percent", points.last())
    Canvas(Modifier.fillMaxWidth().height(56.dp).semantics { contentDescription = label }) {
        val step = size.width / (points.size - 1)
        for (i in 1 until points.size) {
            drawLine(color,
                Offset((i - 1) * step, size.height - ((points[i - 1] - low) / span).toFloat() * size.height),
                Offset(i * step, size.height - ((points[i] - low) / span).toFloat() * size.height), strokeWidth = 3f)
        }
    }
}

/** Pair rows by session columns; the sign and number carry the meaning, colour only reinforces it. */
@Composable
private fun HeatGrid(trades: List<DeptTrade>) {
    val cells = Heatmap.cells(trades)
    if (cells.isEmpty()) {
        Text("No closed department trades yet.", color = TextSecondary, fontSize = 10.sp)
        return
    }
    val sessions = cells.keys.map { it.second }.distinct().sorted()
    Row(Modifier.fillMaxWidth()) {
        Text("", modifier = Modifier.weight(1f))
        sessions.forEach { Text(it, color = TextSecondary, fontSize = 9.sp, maxLines = 1, modifier = Modifier.weight(1f)) }
    }
    cells.keys.map { it.first }.distinct().sorted().forEach { symbol ->
        Row(Modifier.fillMaxWidth()) {
            Text(symbol.removeSuffix("USDT"), color = TextPrimary, fontSize = 10.sp, modifier = Modifier.weight(1f))
            sessions.forEach { session ->
                val cell = cells[symbol to session]
                val shade = if (cell == null) Color.Transparent
                    else (if (cell.averagePct >= 0) BullCyan else BearRed).copy(alpha = (0.12f + kotlin.math.abs(cell.averagePct).toFloat() * 0.6f).coerceAtMost(0.5f))
                Text(if (cell == null) "–" else String.format(Locale.US, "%+.2f (%d)", cell.averagePct, cell.trades),
                    color = TextPrimary, fontSize = 9.sp, modifier = Modifier.weight(1f).background(shade).padding(2.dp))
            }
        }
    }
}

/** Results, promotion status, signal inputs, sessions, open risk, backtests and news pauses. */
@Composable
fun DeptDashboard() {
    var open by remember { mutableStateOf(false) }
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("DEPARTMENT DASHBOARD", color = Color(0xFFF0B90B), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Action(if (open) "Hide" else "Show results, live execution, alerts and backtests") { open = !open }
            if (!open) return@Column
            val trades = DeptRecords.trades.filter { it.live }
            val positions = OrderLedger.openLive()
            val longs = positions.filter { it.side == "LONG" }.sumOf { it.notionalUsd }
            val shorts = positions.filter { it.side == "SHORT" }.sumOf { it.notionalUsd }
            Text(String.format(Locale.US, "Open Live notional: long %.0f USDT • short %.0f USDT", longs, shorts), color = TextPrimary, fontSize = 11.sp)

            val settings = DepartmentStore.config
            Action(if (settings.dayRequiresPromotion) "Day squad Live: promotion required (tap to relax)" else "Day squad Live: trades now, disabled if losing (tap to require promotion)") {
                DepartmentStore.update(settings.copy(dayRequiresPromotion = !settings.dayRequiresPromotion))
            }

            TradingDept.values().forEach { dept ->
                val mine = DeptRecords.journal(dept).filter { it.live }
                Heading(dept.label.uppercase(Locale.US))
                Text("Live: " + TradeStats.of(mine.filter { it.live }.map { it.netPct }).describe(), color = TextPrimary, fontSize = 11.sp)
                EquityCurve(mine.map { it.netPct })
                dept.pairs.forEach { symbol ->
                    val verdict = PromotionGate.judge(trades, dept, symbol)
                    Text("${symbol.removeSuffix("USDT")}: ${if (EntryPolicy.open || PromotionGate.liveRefusal(trades, dept, symbol, dept == TradingDept.SCALPING || DepartmentStore.config.dayRequiresPromotion) == null) "LIVE" else "Live (below promotion record)"} • ${verdict.reason}",
                        color = if (verdict.promoted) BullCyan else TextSecondary, fontSize = 10.sp)
                    Text(ValidationRegistry.describe(trades, dept, symbol), color = TextSecondary, fontSize = 9.sp)
                }
                mine.groupBy { it.session }.forEach { (session, list) ->
                    Text("$session: " + TradeStats.of(list.map { it.netPct }).describe(), color = TextSecondary, fontSize = 10.sp)
                }
                val paused = TagScorecard.paused(trades, dept, System.currentTimeMillis())
                TagScorecard.stats(trades, dept).forEach { (tag, s) ->
                    Text("${tag.replace('_', ' ')}${if (tag in paused) " (paused)" else ""}: ${s.describe()}", color = if (tag in paused) BearRed else TextSecondary, fontSize = 10.sp)
                }
            }

            Heading("PAIR BY SESSION (average net %)")
            HeatGrid(trades)

            Heading("LIVE EXECUTION")
            Text(BitgetStream.status(), color = TextSecondary, fontSize = 10.sp)
            var maker by remember { mutableStateOf(TradingSettings.makerFirst) }
            var partials by remember { mutableStateOf(TradingSettings.livePartials) }
            Action(if (maker) "Maker-first entries: ON (direct route)" else "Maker-first entries: OFF") { maker = !maker; TradingSettings.makerFirst = maker }
            Action(if (partials) "Take-profit ladder: ON" else "Take-profit ladder: OFF") { partials = !partials; TradingSettings.livePartials = partials }
            var tpLevels by remember { mutableStateOf(TradingSettings.takeProfitLevels) }
            Action("Take-profit levels: TP1 to TP$tpLevels") { tpLevels = if (tpLevels >= com.scalper.bot.trading.TakeProfitLadder.MAX_LEVELS) 2 else tpLevels + 1; TradingSettings.takeProfitLevels = tpLevels }

            Heading("TELEGRAM ALERTS AND REMOTE STOP")
            var botToken by remember { mutableStateOf("") }
            var chat by remember { mutableStateOf("") }
            Text(TelegramBridge.status, color = TextSecondary, fontSize = 10.sp)
            OutlinedTextField(value = botToken, onValueChange = { botToken = it }, label = { Text("Bot token") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = chat, onValueChange = { chat = it }, label = { Text("Chat id") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Save and test") { TelegramBridge.configure(botToken, chat); botToken = "" }
                Action("Remove") { TelegramBridge.clear() }
            }
            Text(RemoteCommands.HELP, color = TextSecondary, fontSize = 9.sp)

            Heading("BACKTEST")
            Action("Run backtest on department pairs") { DeptRecords.runBacktests() }
            if (DeptRecords.backtestStatus.isNotEmpty()) Text(DeptRecords.backtestStatus, color = TextSecondary, fontSize = 10.sp)
            DeptRecords.backtests.forEach { r ->
                Text("${r.dept.label} ${r.symbol.removeSuffix("USDT")} (${r.bars} bars): ${r.stats.describe()}",
                    color = if (r.stats.netPct > 0) BullCyan else TextSecondary, fontSize = 10.sp)
            }
            // Computed once per result set: the ranges are resampled and too costly to redo on every redraw.
            val evidence = remember(DeptRecords.backtests) {
                BacktestEvidence.pooled(DeptRecords.backtests) + DeptRecords.backtests.flatMap { r ->
                    BacktestEvidence.lines(r).map { "${r.symbol.removeSuffix("USDT")} • $it" }
                }
            }
            evidence.forEach { Text(it, color = TextSecondary, fontSize = 9.sp) }
            Text("Up to ${BacktestData.SCALPING_BARS} 1m or ${BacktestData.DAY_BARS} 15m candles per pair; the first run downloads them and takes several minutes. Scalping replays have no order book or tape history. Backtests do not promote pairs.", color = TextSecondary, fontSize = 9.sp)
            Action("Run Forex multi-timeframe backtest") { DeptRecords.runForexBacktests() }
            if (DeptRecords.forexBacktestStatus.isNotEmpty()) Text(DeptRecords.forexBacktestStatus, color = TextSecondary, fontSize = 10.sp)
            DeptRecords.forexBacktests.forEach { r ->
                Text(if (r.status == "DATA_UNAVAILABLE") "${r.symbol}: no current candles"
                    else String.format(java.util.Locale.US, "%s: %d trades | WR %.0f%% | per trade %+.3f%% net, %+.3f%% before costs | %s (%d 5m candles)",
                        r.symbol, r.trades.size, r.winRatePct, r.expectancyPct, r.grossExpectancyPct, r.status.lowercase().replace('_', ' '), r.m5Bars),
                    color = if (r.expectancyPct > 0) BullCyan else TextSecondary, fontSize = 10.sp)
            }

            Action("Run Forex forward test") { DeptRecords.runForexForwardTest() }
            if (DeptRecords.forexForwardStatus.isNotEmpty()) Text(DeptRecords.forexForwardStatus, color = TextSecondary, fontSize = 10.sp)
            DeptRecords.forexForward.forEach { r ->
                Text("${r.symbol}: ${r.status.lowercase().replace('_', ' ')}. ${r.note}", color = TextSecondary, fontSize = 9.sp)
            }

            Heading("NEWS PAUSE")
            Action(if (DeptRecords.calendarEnabled) "Economic calendar: ON" else "Economic calendar: OFF") { DeptRecords.setCalendar(!DeptRecords.calendarEnabled) }
            if (DeptRecords.calendarEnabled) {
                Text(DeptRecords.calendarStatus, color = TextSecondary, fontSize = 10.sp)
                Action("Reload calendar") { DeptRecords.refreshCalendar(force = true) }
                DeptRecords.upcoming(System.currentTimeMillis()).take(4).forEach {
                    Text("${java.time.Instant.ofEpochMilli(it.atMs)} ${it.label}", color = TextSecondary, fontSize = 10.sp)
                }
            }
            val blackout = DeptRecords.blackout(System.currentTimeMillis())
            Text(blackout ?: "No blackout active (economic events do not block entries)", color = if (blackout != null) BearRed else TextSecondary, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Pause 30 min") { DeptRecords.pauseFor(30 * 60_000L) }
                Action("Pause 2 h") { DeptRecords.pauseFor(2 * 60 * 60_000L) }
                Action("Resume") { DeptRecords.pauseFor(0L) }
            }
            OutlinedTextField(
                value = DeptRecords.newsText, onValueChange = { DeptRecords.setNews(it) },
                label = { Text("Scheduled releases (UTC)") }, placeholder = { Text("2026-12-10 13:30 US CPI") },
                modifier = Modifier.fillMaxWidth(), minLines = 2
            )
            Text("${NewsBlackout.parse(DeptRecords.newsText).size} event(s) read. Shown as context; they do not block entries.", color = TextSecondary, fontSize = 10.sp)
        }
    }
}
