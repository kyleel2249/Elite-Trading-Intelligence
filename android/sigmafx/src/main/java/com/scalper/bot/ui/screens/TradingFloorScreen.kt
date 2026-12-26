package com.scalper.bot.ui.screens

import android.provider.Settings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.AppGraph
import com.scalper.bot.agents.AgentActivityBus
import com.scalper.bot.agents.AgentRole
import com.scalper.bot.agents.CycleDecision
import com.scalper.bot.agents.FloorEvent
import com.scalper.bot.agents.FloorEventKind
import com.scalper.bot.agents.FloorPosition
import com.scalper.bot.data.MarketRepository
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

private val FloorNeutral = Color(0xFF7DD3FC)
private val FloorIdle = Color(0xFF30333A)
private val FloorDim = Color(0xFF8A93A3)
private val FloorCoreFill = Color(0xFF14161A)

private data class FloorPulse(val from: Int, val to: Int, val color: Color, val startNanos: Long, val durMs: Int)
private data class FloorBurst(val origin: Int, val color: Color, val startNanos: Long, val durMs: Int)

private fun floorShort(role: AgentRole): String = when (role) {
    AgentRole.RESEARCHER -> "Research"
    AgentRole.CODER -> "Coder"
    AgentRole.TESTER -> "Tester"
    AgentRole.CRITIC -> "Critic"
    AgentRole.PRICE -> "Price"
    AgentRole.FUNDAMENTALS -> "Fund."
    AgentRole.MACRO -> "Macro"
    AgentRole.ORACLE -> "Oracle"
    AgentRole.MERIDIAN -> "Meridian"
    AgentRole.SKEPTIC -> "Skeptic"
    AgentRole.TRADER -> "Exec"
    AgentRole.REVIEWER -> "Review"
    AgentRole.LEDGER -> "Ledger"
}

private fun floorSide(side: String?): Color = if (side == "SHORT") BearRed else BullCyan

private fun floorTint(ev: FloorEvent): Color = when {
    ev.text.contains("VETO") || ev.text.startsWith("OPPOSE") -> BearRed
    ev.text.startsWith("SUPPORT") -> BullCyan
    else -> FloorNeutral
}

private fun floorTapeColor(ev: FloorEvent): Color = when (ev.kind) {
    FloorEventKind.POSITION_CLOSED -> if ((ev.pnlUsd ?: 0.0) >= 0.0) BullCyan else BearRed
    FloorEventKind.POSITION_OPENED -> floorSide(ev.side)
    FloorEventKind.DECISION -> when (ev.decision) {
        CycleDecision.TRADE -> floorSide(ev.side)
        CycleDecision.BLOCKED -> BearRed
        else -> TextSecondary
    }
    FloorEventKind.PHASE -> floorTint(ev).let { if (it == FloorNeutral) TextSecondary else it }
    else -> TextSecondary
}

private fun floorMix(a: Offset, b: Offset, t: Float) = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
private fun floorEase(t: Float): Float = t * t * (3f - 2f * t)
private fun floorOut(t: Float): Float { val u = 1f - t; return 1f - u * u }
private fun floorPrice(d: Double): String =
    if (abs(d) >= 100.0) String.format(Locale.US, "%.2f", d) else String.format(Locale.US, "%.5f", d)

/**
 * Live view of the agent pipeline. Each node is a real agent role; a node lights up and a particle travels to it
 * when that agent actually logs a phase. Live order acceptance and exchange reconciliation are shown without local simulated positions.
 * Playback is paced so a cycle that computes in milliseconds is readable; every tape line shows its real time.
 */
@Composable
fun TradingFloor(expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val hub = AppGraph.hub
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val animate = remember {
        try {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        } catch (e: Exception) {
            true
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val expandedNow by rememberUpdatedState(expanded)

    var nowNanos by remember { mutableLongStateOf(0L) }
    val pulses = remember { mutableStateListOf<FloorPulse>() }
    val bursts = remember { mutableStateListOf<FloorBurst>() }
    val tints = remember { mutableStateMapOf<AgentRole, Color>() }
    val played = remember { mutableStateListOf<FloorEvent>() }
    var activeRole by remember { mutableStateOf<AgentRole?>(null) }
    var activeSince by remember { mutableLongStateOf(0L) }
    var coreColor by remember { mutableStateOf(FloorDim) }
    var coreSymbol by remember { mutableStateOf("") }
    var toast by remember { mutableStateOf<Pair<String, Color>?>(null) }

    // Frame clock. Slows to ~12 fps when nothing is moving or the panel is collapsed.
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { t ->
                nowNanos = t
                pulses.removeAll { t - it.startNanos > it.durMs * 1_000_000L }
                bursts.removeAll { t - it.startNanos > it.durMs * 1_000_000L }
            }
            val busy = pulses.isNotEmpty() || bursts.isNotEmpty() || activeRole != null || OrderLedger.all().any { it.mode == "live" && it.active }
            if (!expandedNow || !busy || !animate) delay(80)
        }
    }

    // Paced playback of real events. Backlogs play faster; very old backlog is skipped.
    LaunchedEffect(Unit) {
        var lastId = AgentActivityBus.events.lastOrNull()?.id ?: 0L
        played.clear()
        played.addAll(AgentActivityBus.events.takeLast(4))
        var lastPlayedAt = 0L
        var prevIdx = -1
        delay(150)
        while (true) {
            var pending = AgentActivityBus.events.filter { it.id > lastId }
            if (pending.size > 14) pending = pending.takeLast(14)
            if (pending.isEmpty()) {
                if (activeRole != null && System.currentTimeMillis() - lastPlayedAt > 1800L) activeRole = null
                delay(120)
                continue
            }
            val ev = pending.first()
            lastId = ev.id
            lastPlayedAt = System.currentTimeMillis()
            val now = nowNanos
            when (ev.kind) {
                FloorEventKind.CYCLE_START -> {
                    tints.clear()
                    activeRole = null
                    coreSymbol = ev.symbol
                    coreColor = FloorNeutral
                    prevIdx = -1
                    if (animate) bursts += FloorBurst(-1, FloorNeutral, now, 700)
                }
                FloorEventKind.PHASE -> {
                    val role = ev.role
                    if (role != null) {
                        val idx = role.ordinal
                        val c = floorTint(ev)
                        tints[role] = c
                        activeRole = role
                        activeSince = now
                        if (animate) pulses += FloorPulse(prevIdx, idx, c, now, 650)
                        if (ev.text.contains("ledger", ignoreCase = true) && role != AgentRole.LEDGER) {
                            tints[AgentRole.LEDGER] = FloorDim
                            if (animate) pulses += FloorPulse(idx, AgentRole.LEDGER.ordinal, FloorDim, now, 900)
                        }
                        prevIdx = idx
                    }
                }
                FloorEventKind.DECISION -> {
                    val c = when (ev.decision) {
                        CycleDecision.TRADE -> floorSide(ev.side)
                        CycleDecision.BLOCKED -> BearRed
                        else -> FloorDim
                    }
                    tints[AgentRole.TRADER] = c
                    coreColor = c
                    activeRole = AgentRole.TRADER
                    activeSince = now
                    if (animate && (ev.decision == CycleDecision.TRADE || ev.decision == CycleDecision.BLOCKED)) {
                        bursts += FloorBurst(AgentRole.TRADER.ordinal, c, now, 900)
                    }
                }
                FloorEventKind.POSITION_OPENED -> {
                    val c = floorSide(ev.side)
                    coreColor = c
                    coreSymbol = ev.symbol
                    if (animate) bursts += FloorBurst(-1, c, now, 1000)
                    toast = "OPENED ${ev.side ?: ""} ${ev.symbol}" to c
                }
                FloorEventKind.POSITION_CLOSED -> {
                    val closedPnl = ev.pnlUsd ?: 0.0
                    val c = if (closedPnl >= 0.0) BullCyan else BearRed
                    coreColor = c
                    if (animate) bursts += FloorBurst(-1, c, now, 1200)
                    toast = String.format(Locale.US, "CLOSED %+.4f USDT", closedPnl) to c
                }
                FloorEventKind.SKIPPED -> {
                    coreColor = FloorDim
                    activeRole = null
                }
                FloorEventKind.OPERATION -> {
                    val blocked = ev.text.contains("VETO") || ev.text.contains("BLOCK") || ev.text.contains("REJECT")
                    val approved = ev.text.contains("APPROVED") || ev.text.contains("CONSENSUS") || ev.text.contains("ACCEPTED")
                    val c = when {
                        blocked -> BearRed
                        approved -> floorSide(ev.side)
                        else -> FloorNeutral
                    }
                    coreColor = c
                    coreSymbol = ev.symbol
                    activeRole = AgentRole.TRADER
                    activeSince = now
                    tints[AgentRole.TRADER] = c
                    if (animate) bursts += FloorBurst(AgentRole.TRADER.ordinal, c, now, 650)
                }
            }
            played.add(ev)
            while (played.size > 4) played.removeAt(0)
            delay(max(260L, 720L - 60L * pending.size))
        }
    }

    val liveOrder = OrderLedger.openLive().lastOrNull()
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(3500)
            toast = null
        }
    }

    val running = hub.running
    val status = when {
        running -> "Cycle running\u2026"
        liveOrder != null -> "LIVE ${liveOrder.state} • ${liveOrder.side} ${liveOrder.symbol}"
        played.isEmpty() -> "Agents idle"
        else -> "Standing by"
    }
    val dotColor = if (running || liveOrder != null) BullCyan else TextSecondary
    val coreTitle = (liveOrder?.symbol ?: coreSymbol.ifBlank { "AGENTS" }).take(9)
    val coreSubPair: Pair<String, Color> = when {
        liveOrder != null -> "${liveOrder.state} • ${liveOrder.side}" to floorSide(liveOrder.side)
        running -> "running" to FloorNeutral
        else -> "standby" to FloorDim
    }
    val coreSub = coreSubPair.first
    val coreSubColor = coreSubPair.second

    val inf = rememberInfiniteTransition(label = "floorDot")
    val pulseA by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "floorDotAlpha"
    )

    Surface(color = CardDark, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .graphicsLayer { alpha = if (animate && (running || liveOrder != null)) pulseA else 1f }
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(8.dp))
                Text("BOT ACTIVITY", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text(
                    status, color = dotColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Text(if (expanded) "Hide" else "Show", color = TextSecondary, fontSize = 11.sp)
            }

            if (expanded) {
                Spacer(Modifier.height(6.dp))
                val a11y = "Live agent trading floor. $status"
                Box {
                    Canvas(
                        modifier = Modifier.fillMaxWidth().height(230.dp).semantics { contentDescription = a11y }
                    ) {
                        drawFloorStage(
                            nowNanos, measurer, tints, activeRole, activeSince, pulses, bursts,
                            coreColor, coreTitle, coreSub.take(11), coreSubColor, animate
                        )
                    }
                    val t = toast
                    if (t != null) {
                        Text(
                            t.first, color = t.second, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.TopEnd)
                        )
                    }
                }
                if (liveOrder != null) Text("LIVE ${liveOrder.state} • ${liveOrder.botName} • exchange protection ${if (liveOrder.protectionVerified) "verified" else "pending verification"}", color = BullCyan, fontSize = 10.sp)
                Spacer(Modifier.height(6.dp))
                val tape = played.takeLast(4).asReversed()
                tape.forEach { FloorTapeRow(it) }
                if (tape.isEmpty()) {
                    Text(
                        "No agent activity yet. Turn on Auto in the Trade tab, or run a cycle now.",
                        color = TextSecondary, fontSize = 11.sp
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Data: ${hub.lastReport?.dataLabel ?: "none yet"} \u2022 Live exchange execution only",
                            color = TextSecondary, fontSize = 9.sp
                        )
                        Text("Playback is paced for readability; tape times are real.", color = TextSecondary, fontSize = 9.sp)
                    }
                    Surface(
                        color = if (running) SurfacePill else BullCyan,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.clickable(enabled = !running) {
                            scope.launch {
                                try {
                                    val selectedPair = com.scalper.bot.trading.TradingUniverse.symbols.firstOrNull()
                                    if (selectedPair == null) {
                                        hub.status = "No pair is selected, so nothing was analysed. Select a pair in Pairs to trade."
                                        return@launch
                                    }
                                    hub.runCycle(selectedPair, "Bitget", 10.0, 10, "Cipher")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    hub.status = "Cycle failed: ${e.message}"
                                }
                            }
                        }
                    ) {
                        Text(
                            if (running) "Running\u2026" else "Run a cycle",
                            color = if (running) TextPrimary else Color(0xFF0D0E10),
                            fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloorTapeRow(ev: FloorEvent) {
    val time = remember(ev.id) { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ev.atMs)) }
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(time, color = TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(6.dp))
        Text(ev.title, color = floorTapeColor(ev), fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Text(
            ev.text, color = TextPrimary, fontSize = 10.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
    }
}

private fun DrawScope.drawFloorStage(
    now: Long,
    measurer: TextMeasurer,
    tints: Map<AgentRole, Color>,
    activeRole: AgentRole?,
    activeSince: Long,
    pulses: List<FloorPulse>,
    bursts: List<FloorBurst>,
    coreColor: Color,
    coreTitle: String,
    coreSub: String,
    coreSubColor: Color,
    animate: Boolean
) {
    val roles = AgentRole.entries
    val n = roles.size
    val w = size.width
    val h = size.height
    val center = Offset(w / 2f, h / 2f)
    val rx = max(40f, w / 2f - 40.dp.toPx())
    val ry = max(40f, h / 2f - 26.dp.toPx())
    val nodeR = 9.dp.toPx()
    val coreR = 27.dp.toPx()
    val ts = now / 1_000_000_000f
    val deg = PI.toFloat() / 180f
    val angles = List(n) { i -> (-90f + i * (360f / n)) * deg }
    val pos = List(n) { i -> Offset(center.x + rx * cos(angles[i]), center.y + ry * sin(angles[i])) }

    // Pipeline chords (research -> ... -> ledger) and faint spokes to the market core.
    for (i in 0 until n - 1) drawLine(Color(0x26FFFFFF), pos[i], pos[i + 1], strokeWidth = 1.dp.toPx())
    for (i in 0 until n) drawLine(Color(0x12FFFFFF), center, pos[i], strokeWidth = 1.dp.toPx())

    // Market core.
    val breathe = if (animate) 0.5f + 0.5f * sin(ts * 2f) else 0.5f
    drawCircle(coreColor.copy(alpha = 0.10f + 0.06f * breathe), radius = coreR + 14.dp.toPx() * (0.6f + 0.4f * breathe), center = center)
    drawCircle(FloorCoreFill, radius = coreR, center = center)
    drawCircle(coreColor.copy(alpha = 0.55f + 0.35f * breathe), radius = coreR, center = center, style = Stroke(width = 2.dp.toPx()))
    val t1 = measurer.measure(coreTitle, TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold))
    val t2 = measurer.measure(coreSub, TextStyle(color = coreSubColor, fontSize = 9.sp, fontWeight = FontWeight.SemiBold))
    val totalH = (t1.size.height + t2.size.height).toFloat()
    drawText(t1, topLeft = Offset(center.x - t1.size.width / 2f, center.y - totalH / 2f))
    drawText(t2, topLeft = Offset(center.x - t2.size.width / 2f, center.y - totalH / 2f + t1.size.height))

    // Agent nodes.
    for (i in 0 until n) {
        val role = roles[i]
        val p = pos[i]
        val tint = tints[role]
        val active = role == activeRole
        val breath = if (animate) 0.5f + 0.5f * sin(ts * 1.6f + i * 0.7f) else 0.5f
        val r = nodeR + (if (active) 2.dp.toPx() else 0f) + breath * 0.8.dp.toPx()
        if (tint != null || active) {
            val c = tint ?: FloorNeutral
            drawCircle(c.copy(alpha = if (active) 0.28f else 0.14f), radius = r * 2f, center = p)
        }
        drawCircle(tint?.copy(alpha = 0.92f) ?: FloorIdle.copy(alpha = 0.7f + 0.3f * breath), radius = r, center = p)
        if (active) drawCircle(Color.White, radius = r, center = p, style = Stroke(width = 1.5.dp.toPx()))
        if (active && animate) {
            val ph = ((((now - activeSince) / 1_000_000L) % 900L).toFloat() / 900f).coerceIn(0f, 1f)
            drawCircle(
                (tint ?: FloorNeutral).copy(alpha = (1f - ph) * 0.6f),
                radius = r + ph * 16.dp.toPx(), center = p, style = Stroke(width = 1.5.dp.toPx())
            )
        }
        val lab = measurer.measure(
            floorShort(role),
            TextStyle(
                color = if (active) Color.White else (tint ?: FloorDim),
                fontSize = 9.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
            )
        )
        val below = sin(angles[i]) >= -0.01f
        val lx = (p.x - lab.size.width / 2f).coerceIn(2.dp.toPx(), max(2.dp.toPx(), w - lab.size.width - 2.dp.toPx()))
        val ly = if (below) p.y + r + 3.dp.toPx() else p.y - r - 3.dp.toPx() - lab.size.height
        drawText(lab, topLeft = Offset(lx, ly))
    }

    if (!animate) return

    // Particles travelling between the agents that handed work to each other.
    for (pu in pulses) {
        val t = (((now - pu.startNanos) / 1_000_000f) / pu.durMs).coerceIn(0f, 1f)
        val e = floorEase(t)
        val a = if (pu.from < 0) center else pos[pu.from]
        val b2 = if (pu.to < 0) center else pos[pu.to]
        val cur = floorMix(a, b2, e)
        drawLine(pu.color.copy(alpha = 0.35f * (1f - t)), a, cur, strokeWidth = 2.dp.toPx())
        for (k in 0..4) {
            val tt = (e - k * 0.045f).coerceAtLeast(0f)
            val q = floorMix(a, b2, tt)
            drawCircle(
                pu.color.copy(alpha = (1f - k * 0.2f) * (1f - t * 0.4f)),
                radius = (3.6f - k * 0.5f).dp.toPx(), center = q
            )
        }
    }

    // Bursts on entries, exits and decisions.
    for (bu in bursts) {
        val t = (((now - bu.startNanos) / 1_000_000f) / bu.durMs).coerceIn(0f, 1f)
        val o = if (bu.origin < 0) center else pos[bu.origin]
        val e = floorOut(t)
        drawCircle(
            bu.color.copy(alpha = (1f - t) * 0.5f),
            radius = coreR * 0.6f + 46.dp.toPx() * e, center = o, style = Stroke(width = 1.5.dp.toPx())
        )
        for (k in 0 until 14) {
            val ang = k * (2f * PI.toFloat() / 14f) + sin(k * 12.9898f) * 0.35f
            val dist = 8.dp.toPx() + 54.dp.toPx() * e * (0.65f + 0.35f * abs(sin(k * 4.1f)))
            val q = Offset(o.x + dist * cos(ang), o.y + dist * sin(ang))
            drawCircle(
                bu.color.copy(alpha = 1f - t),
                radius = (2.6f * (1f - 0.5f * t)).dp.toPx(), center = q
            )
        }
    }
}
