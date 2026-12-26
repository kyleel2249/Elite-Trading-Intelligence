package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.trading.EntryPolicy
import com.scalper.bot.trading.EntryPolicyMode
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.delay

/** Switches between the Open and Strict entry policies and shows which checks Open has let through. */
@Composable
fun EntryPolicyCard() {
    var open by remember { mutableStateOf(EntryPolicy.open) }
    var passed by remember { mutableStateOf(EntryPolicy.passedThrough()) }
    LaunchedEffect(Unit) {
        while (true) {
            open = EntryPolicy.open
            passed = EntryPolicy.passedThrough()
            delay(3000)
        }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (open) "Entry policy: OPEN" else "Entry policy: STRICT", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Switch(checked = open, onCheckedChange = {
                    EntryPolicy.select(if (it) EntryPolicyMode.OPEN else EntryPolicyMode.STRICT)
                    open = it
                })
            }
            Text(
                if (open) "Strategy verdicts are recorded but do not refuse trades, in Live. Unproven strategies can use real money in Live. Session, news, position and exposure limits still apply."
                else "Every strategy check must pass before a trade is sent.",
                color = TextSecondary, fontSize = 11.sp
            )
            if (passed.isNotEmpty()) {
                Text("Let through since the app started (Strict would have refused):", color = TextSecondary, fontSize = 11.sp)
                passed.take(6).forEach { (gate, n) -> Text("$gate: $n", color = TextPrimary, fontSize = 11.sp) }
            }
        }
    }
}
