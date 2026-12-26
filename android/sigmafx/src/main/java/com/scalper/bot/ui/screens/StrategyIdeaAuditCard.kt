package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.data.ApiClient
import com.scalper.bot.ui.theme.BearRed
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private data class StrategyIdeaRow(
    val mode: String, val symbol: String, val agent: String, val direction: String,
    val classification: String, val reason: String, val filters: String
)

/** Owner-only view of the backend's persisted reasons for ideas rejected by scheduler validation. */
@Composable
fun StrategyIdeaAuditCard() {
    var rows by remember { mutableStateOf<List<StrategyIdeaRow>>(emptyList()) }
    var summary by remember { mutableStateOf("Not loaded") }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun refresh() {
        loading = true
        error = ""
        try {
            // The production backend uses the configured operator identity; this read-only audit
            // endpoint does not use a client bearer token. Sending the app's placeholder token
            // caused older deployments to reject the request as an expired login.
            val response = ApiClient.get("/api/strategy/ideas?limit=50")
            if (response.code !in 200..299) {
                    error = when (response.code) {
                        401 -> "The backend is running an outdated authentication version. Deploy the latest Cloudflare Pages Functions, then refresh this audit."
                        403 -> "This audit is restricted to the configured owner account."
                        503 -> "Audit storage is not ready yet. The production D1 migration may still be pending."
                        else -> "Audit request failed (${response.code})."
                    }
            } else {
                    val root = JSONObject(response.body)
                    val items = root.optJSONArray("items") ?: JSONArray()
                    rows = (0 until items.length()).mapNotNull { i ->
                        val item = items.optJSONObject(i) ?: return@mapNotNull null
                        val filters = item.optJSONArray("filters") ?: JSONArray()
                        StrategyIdeaRow(
                            mode = item.optString("mode", "unknown"), symbol = item.optString("symbol"),
                            agent = item.optString("agent"), direction = item.optString("direction"),
                            classification = item.optString("classification"), reason = item.optString("reason"),
                            filters = (0 until filters.length()).joinToString(", ") { filters.optString(it) }
                        )
                    }
                    val rejected = root.optJSONArray("rejectedStrategies") ?: JSONArray()
                    val strategyRows = (0 until rejected.length()).mapNotNull { i ->
                        val item = rejected.optJSONObject(i) ?: return@mapNotNull null
                        StrategyIdeaRow(
                            mode = "strategy rejection", symbol = item.optString("strategyId"),
                            agent = "v${item.optString("version")}", direction = item.optString("session"),
                            classification = item.optString("classification"), reason = item.optString("reason"),
                            filters = "Recorded Critic rejection evidence"
                        )
                    }
                    rows = rows + strategyRows
                    val s = root.optJSONObject("summary") ?: JSONObject()
                    val dominant = s.optJSONArray("dominantFilters") ?: JSONArray()
                    summary = buildString {
                        append("Last ").append(s.optInt("sampleSize")).append(" server scheduler rejections (separate from the on-device Hypothesis Ledger)")
                        if (dominant.length() > 0) {
                            append(" • top blockers: ")
                            append((0 until minOf(3, dominant.length())).joinToString { dominant.optJSONObject(it)?.optString("filter").orEmpty() })
                        }
                        append(". Co-failure diagnostics are review-only; no gates are automatically relaxed.")
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            error = "Could not load audit: ${t.message ?: "network error"}"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }
    Surface(color = CardDark, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("STRATEGY IDEA AUDIT", color = TextPrimary, fontSize = 12.sp)
            Text("Persisted Live scheduler discard reasons and observed validation filters.", color = TextSecondary, fontSize = 10.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { refresh() } }, enabled = !loading) { Text("Refresh", fontSize = 11.sp) }
                if (loading) CircularProgressIndicator()
            }
            if (summary != "Not loaded") Text(summary, color = TextSecondary, fontSize = 10.sp)
            if (error.isNotBlank()) Text(error, color = BearRed, fontSize = 10.sp)
            if (rows.isEmpty() && error.isEmpty() && !loading) Text("No audited discarded ideas returned for this page.", color = TextSecondary, fontSize = 10.sp)
            rows.take(20).forEach { item ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${item.mode.uppercase()} • ${item.symbol} ${item.direction} • ${item.agent}", color = TextPrimary, fontSize = 10.sp)
                    Text("${item.classification}: ${item.reason}", color = if (item.classification == "technical_failure") BearRed else BullCyan, fontSize = 9.sp)
                    if (item.filters.isNotBlank()) Text("Failed filters: ${item.filters}", color = TextSecondary, fontSize = 9.sp)
                }
            }
        }
    }
}
