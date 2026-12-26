package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.AgentBallot
import com.scalper.bot.trading.AgentVoteStore
import com.scalper.bot.trading.VoteEnforcement
import com.scalper.bot.trading.VoteTrackRecord
import com.scalper.bot.trading.VoteWeighting
import com.scalper.bot.trading.VoteOutcome
import com.scalper.bot.trading.VoteScorecard
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val VoteGold = Color(0xFFF0B90B)

@Composable
private fun VoteButton(text: String, selected: Boolean = false, onClick: () -> Unit) {
    Surface(color = if (selected) BullCyan else SurfacePill, shape = RoundedCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onClick() }) {
        Text(text, color = if (selected) CardDark else BullCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
    }
}

private fun stance(b: AgentBallot) = b.gate?.let { if (it) "PASS" else "FAIL" }
    ?: when { b.direction > 0 -> "LONG"; b.direction < 0 -> "SHORT"; else -> "ABSTAIN" }

/** The independent agent vote: where it applies, recent votes with each agent's evidence, and how often each was right. */
@Composable
fun AgentVoteCard() {
    var open by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<String?>(null) }
    val records = AgentVoteStore.records
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("INDEPENDENT AGENT VOTE", color = VoteGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                if (records.isEmpty()) "Six agents judge every strategy order from market data alone. No votes yet."
                else "${records.size} recorded • ${records.count { it.outcome == VoteOutcome.APPROVED }} approved • " +
                    "${records.count { it.outcome == VoteOutcome.REJECTED }} rejected • ${records.count { it.outcome == VoteOutcome.NO_DATA }} without data • " +
                    "${records.count { it.stopped }} order(s) stopped",
                color = TextPrimary, fontSize = 11.sp
            )
            VoteButton(if (open) "Hide agent votes" else "Show agent votes") { open = !open }
            if (!open) return@Column
            Text("A FAILED VOTE SHOULD", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            VoteEnforcement.values().forEach { mode ->
                val selected = AgentVoteStore.enforcement == mode
                VoteButton(mode.label + if (selected) " (selected)" else "", selected) { AgentVoteStore.enforcement = mode }
            }
            Text("Failed votes can be recorded only or can stop a Live order, according to this setting.", color = TextSecondary, fontSize = 10.sp)

            Text("HOW VOTES ARE WEIGHED", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            VoteWeighting.values().forEach { w ->
                val chosen = AgentVoteStore.weighting == w
                VoteButton(w.label + if (chosen) " (selected)" else "", chosen) { AgentVoteStore.weighting = w }
            }
            Text("Track record never approves an order the count rule refused. It discounts agents proven wrong over " +
                "${VoteTrackRecord.MIN_SCORED}+ scored calls and requires weighted support to beat weighted opposition.",
                color = TextSecondary, fontSize = 10.sp)
            val book = VoteTrackRecord.records(records)
            if (book.isNotEmpty()) {
                Text("TRACK RECORD (moves over ${VoteTrackRecord.MIN_MOVE_PCT}% scored)", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                book.values.forEach { a ->
                    Text(String.format(java.util.Locale.US, "%s: %d/%d right, accuracy %.0f%% (90%% range %.0f-%.0f%%), %s, weight %.2f",
                        a.agent, a.right, a.scored, a.accuracy * 100, a.low * 100, a.high * 100, a.standing.label, a.weight),
                        color = TextPrimary, fontSize = 11.sp)
                }
            }
            val scores = VoteScorecard.accuracy(records)
            if (scores.isNotEmpty()) {
                Text("HOW OFTEN EACH AGENT WAS RIGHT (${VoteScorecard.HORIZON_BARS} candles later)", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                scores.forEach { (agent, s) -> Text("$agent: ${s.first}/${s.second}", color = TextPrimary, fontSize = 11.sp) }
            }

            val time = SimpleDateFormat("d MMM HH:mm", Locale.US)
            records.takeLast(20).asReversed().forEach { r ->
                val color = when (r.outcome) {
                    VoteOutcome.APPROVED -> BullCyan
                    VoteOutcome.REJECTED -> BearRed
                    VoteOutcome.NO_DATA -> VoteGold
                }
                val key = r.fingerprint
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { detail = if (detail == key) null else key }.padding(vertical = 6.dp)) {
                    Text("${time.format(Date(r.atMs))} • ${"LIVE"} ${r.symbol} ${if (r.side > 0) "LONG" else "SHORT"} • ${r.outcome}" +
                        if (r.stopped) " • stopped" else "", color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(r.reason, color = TextSecondary, fontSize = 10.sp)
                    if (detail == key) {
                        r.ballots.forEach { Text("${it.agent}: ${stance(it)} — ${it.evidence}", color = TextPrimary, fontSize = 10.sp) }
                        Text("${r.strategyId} • ${r.interval} candles • record ${key.take(12)}", color = TextSecondary, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}
