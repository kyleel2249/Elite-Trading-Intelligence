package com.scalper.bot.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.engine.*
import com.scalper.bot.ui.theme.*

@Composable
fun AlphaAgentSquadSection(
    selectedAgent: AlphaAgentPersona,
    decision: AlphaAgentDecision,
    eventContext: EconomicEventContext,
    riskContext: PositionRiskContext,
    onSelectAgent: (AlphaAgentPersona) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Structure, Regime & Risk Agents", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(AlphaAgentPersona.entries) { agent ->
                val isSelected = agent == selectedAgent
                val accent = Color(agent.accentHex)
                Surface(
                    color = if (isSelected) SurfacePill else CardDark,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.clickable { onSelectAgent(agent) }
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(
                            text = agent.agentName.uppercase(),
                            color = if (isSelected) accent else TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = agent.preferredTimeframe,
                            color = TextSecondary,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }

        Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${selectedAgent.agentName} Agent",
                        color = Color(selectedAgent.accentHex),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Surface(
                        color = if (decision.executionApproved) BullCyan.copy(alpha = 0.18f) else BearRed.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = if (decision.executionApproved) "APPROVED (${decision.confidence}%)" else "GUARD ACTIVE",
                            color = if (decision.executionApproved) BullCyan else BearRed,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(selectedAgent.specialization, color = TextSecondary, fontSize = 12.sp)
                Text(decision.reason, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)

                HorizontalDivider(color = SurfacePill)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    AgentMetric("Regime", decision.regime.name.substringBefore("_"))
                    AgentMetric("Next Event", "${eventContext.minutesToNextHighImpactEvent}m")
                    AgentMetric("Risk/Trade", "${riskContext.proposedRiskPerTradePct}%")
                    AgentMetric("TP / SL", "${selectedAgent.defaultTpPipsOrPct} / ${selectedAgent.defaultSlPipsOrPct}")
                }
            }
        }
    }
}

@Composable
private fun AgentMetric(label: String, value: String) {
    Column {
        Text(label, color = TextSecondary, fontSize = 10.sp)
        Text(value, color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
