package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.scalper.bot.council.CouncilMember
import com.scalper.bot.council.CouncilStore
import com.scalper.bot.council.Ruling
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.SurfacePill
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary

private val Gold = Color(0xFFF0B90B)

@Composable
private fun Button(text: String, onClick: () -> Unit) {
    Surface(color = SurfacePill, shape = RoundedCornerShape(6.dp), modifier = Modifier.clickable(role = Role.Button) { onClick() }) {
        Text(text, color = BullCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
    }
}

/** The session council: its rulings, who objected, open action items and the full minutes. */
@Composable
fun CouncilCard() {
    var open by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<String?>(null) }
    val state = CouncilStore.state
    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("TRADE COUNCIL", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            val counts = state.rulings.values.groupingBy { it.ruling }.eachCount()
            Text(
                if (state.rulings.isEmpty()) "Sits after every trading session. No rulings yet."
                else "${counts[Ruling.APPROVED] ?: 0} approved • ${counts[Ruling.OBSERVE] ?: 0} observing • ${counts[Ruling.PROBATION] ?: 0} probation • ${counts[Ruling.BENCHED] ?: 0} benched • ${state.actions.size} action(s)",
                color = TextPrimary, fontSize = 11.sp
            )
            if (CouncilStore.status.isNotEmpty()) Text(CouncilStore.status, color = Gold, fontSize = 11.sp)
            Button(if (open) "Hide council" else "Show rulings and actions") { open = !open }
            if (!open) return@Column
            Button(if (CouncilStore.enforce) "Rulings control Live orders: ON (tap to make advisory)" else "Rulings are advisory only (tap to enforce in Live)") {
                CouncilStore.enforce = !CouncilStore.enforce
            }
            Button("Convene now (last 24 hours)") { CouncilStore.conveneNow() }
            state.rulings.values.sortedByDescending { it.ruling.ordinal }.forEach { r ->
                val color = when (r.ruling) {
                    Ruling.APPROVED -> BullCyan
                    Ruling.PROBATION -> Gold
                    Ruling.BENCHED -> BearRed
                    Ruling.OBSERVE -> TextSecondary
                }
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { detail = if (detail == r.subject) null else r.subject }.padding(vertical = 6.dp)) {
                    Text("${r.subject.removePrefix("DEPT:").removePrefix("STRAT:")} • ${r.ruling.label}", color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(r.reason, color = TextSecondary, fontSize = 10.sp)
                    if (detail == r.subject) r.votes.forEach { Text("${it.member.title}: ${it.vote} — ${it.evidence}", color = TextPrimary, fontSize = 10.sp) }
                }
                if (detail == r.subject && (r.ruling == Ruling.BENCHED || r.ruling == Ruling.PROBATION)) {
                    Button("Lift this ruling") { CouncilStore.lift(r.subject); detail = null }
                }
            }
            if (state.actions.isNotEmpty()) {
                Text("ACTION ITEMS", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                state.actions.forEach { Text("${it.owner.title} (${it.sessionsOpen}): ${it.text}", color = TextPrimary, fontSize = 11.sp) }
            }
            Text("SEATS", color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            CouncilMember.values().forEach { Text("${it.title}: ${it.responsibility}", color = TextSecondary, fontSize = 10.sp) }
            if (CouncilStore.latest.isNotEmpty()) {
                Button(if (minutes) "Hide latest minutes" else "Read latest minutes") { minutes = !minutes }
                if (minutes) {
                    CouncilStore.latest.take(300).forEach { Text(it, color = TextPrimary, fontSize = 10.sp) }
                    if (CouncilStore.latest.size > 300) Text("The full minutes are in the session PDF.", color = TextSecondary, fontSize = 10.sp)
                }
            }
        }
    }
}
