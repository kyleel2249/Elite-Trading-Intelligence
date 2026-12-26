package com.scalper.bot.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scalper.bot.history.ExportFormat
import com.scalper.bot.history.ExportItem
import com.scalper.bot.history.ExportKind
import com.scalper.bot.history.ExportRange
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.CardDark
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val PAGE = 20

private const val DOC = "doc"
private const val ITEMS = "items"
private const val EVERYTHING = "everything"
private const val COMBINED = "combined"

/** Logs, trade journal, Hypothesis Ledger, desk journal and session reports, split by period, singly or in batch. */
@Composable
fun TradeHistoryCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var range by rememberSaveable { mutableStateOf(ExportRange.TODAY) }
    var open by rememberSaveable { mutableStateOf<ExportKind?>(null) }
    var status by remember { mutableStateOf("") }

    // request: type, range, kind, format, then selected ids (none = every record)
    val save = rememberSaver({ status = it }) { out, request ->
        val period = ExportRange.valueOf(request[1])
        when (request[0]) {
            DOC -> TradeHistory.export(out, ExportKind.valueOf(request[2]), ExportFormat.valueOf(request[3]), period, appExportData())
            ITEMS -> {
                val kind = ExportKind.valueOf(request[2])
                val format = ExportFormat.valueOf(request[3])
                val ids = request.drop(5).toSet()
                if (request[4] == "single") {
                    val item = TradeHistory.items(kind, period, appExportData()).firstOrNull { it.id in ids } ?: error("That record is no longer available")
                    TradeHistory.writeDocument(out, format, "Sigmael Auto Trade ${item.title}", item.lines())
                } else writeZip(out, itemParts(kind, format, period, ids.ifEmpty { null }, appExportData()))
            }
            COMBINED -> writeCombinedPdf(out, period, appExportData())
            else -> writeZip(out, everythingParts(period, appExportData()))
        }
    }

    Surface(color = CardDark, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("History and downloads", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(String.format(Locale.US, "Logs are kept on this phone (%.2f MB so far).", TradeHistory.sizeBytes() / 1_048_576.0), color = TextSecondary, fontSize = 10.sp)
            PeriodChips(range) { range = it; status = "" }
            Text("Everything in one PDF: trade logs, trade journal, Hypothesis Ledger, desk journal, decision audit and every session report.", color = TextSecondary, fontSize = 10.sp)
            Row {
                LinkButton("Download ONE PDF") { save(combinedPdfName(range), ExportFormat.PDF.mime, listOf(COMBINED, range.name)) }
                LinkButton("Share ONE PDF") {
                    status = "Preparing..."
                    val period = range
                    scope.launch {
                        status = shareBuilt(context, combinedPdfName(period), ExportFormat.PDF.mime, "Sigmael Auto Trade complete history") {
                            writeCombinedPdf(it, period, appExportData())
                        }
                    }
                }
            }
            Row {
                LinkButton("Download all (ZIP)") { save("sigmael-all-${range.name.lowercase(Locale.US)}.zip", ZIP_MIME, listOf(EVERYTHING, range.name)) }
                LinkButton("Share all") {
                    status = "Preparing..."
                    val period = range
                    scope.launch {
                        status = shareBuilt(context, "sigmael-all-${period.name.lowercase(Locale.US)}.zip", ZIP_MIME, "Sigmael Auto Trade history") {
                            writeZip(it, everythingParts(period, appExportData()))
                        }
                    }
                }
            }
            ExportKind.values().forEach { kind ->
                Text(kind.label, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ExportFormat.values().forEach { format ->
                        LinkButton(format.extension.uppercase(Locale.US)) {
                            save(documentName(kind, format, range), format.mime, listOf(DOC, range.name, kind.name, format.name))
                        }
                    }
                    LinkButton("Share PDF") {
                        status = "Preparing..."
                        val period = range
                        scope.launch {
                            status = shareBuilt(context, documentName(kind, ExportFormat.PDF, period), ExportFormat.PDF.mime, kind.label) {
                                TradeHistory.export(it, kind, ExportFormat.PDF, period, appExportData())
                            }
                        }
                    }
                    LinkButton(if (open == kind) "Hide" else "Browse") { open = if (open == kind) null else kind }
                }
                if (open == kind) RecordBrowser(kind, range, save) { status = it }
            }
            if (status.isNotBlank()) Text(status, color = TextSecondary, fontSize = 10.sp)
            SessionReportList(range)
        }
    }
}

@Composable
private fun LinkButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label, color = BullCyan, fontSize = 11.sp) }
}

/** The individual records of one kind in the chosen period, with single and batch downloads. */
@Composable
private fun RecordBrowser(
    kind: ExportKind,
    range: ExportRange,
    save: (String, String, List<String>) -> Unit,
    report: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember(kind, range) { mutableStateOf<List<ExportItem>?>(null) }
    var selected by remember(kind, range) { mutableStateOf(emptySet<String>()) }
    var shown by remember(kind, range) { mutableStateOf(PAGE) }
    var format by rememberSaveable { mutableStateOf(ExportFormat.PDF) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(kind, range, reload) {
        items = withContext(Dispatchers.IO) {
            runCatching { TradeHistory.items(kind, range, appExportData()) }.getOrElse { report("Could not read history: ${it.message}"); emptyList() }
        }
    }
    val list = items
    if (list == null) {
        Text("Loading...", color = TextSecondary, fontSize = 10.sp)
        return
    }
    if (list.isEmpty()) {
        Text("No records for ${range.label.lowercase(Locale.US)}.", color = TextSecondary, fontSize = 10.sp)
        LinkButton("Refresh") { reload++ }
        return
    }
    val batchName = "sigmael-${kind.slug}-${range.name.lowercase(Locale.US)}.zip"
    val batch = if (selected.isEmpty()) "all ${list.size}" else "${selected.size} selected"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${list.size} records", color = TextSecondary, fontSize = 10.sp)
        ExportFormat.values().forEach { f ->
            TextButton(onClick = { format = f }) { Text(f.extension.uppercase(Locale.US), color = if (f == format) BullCyan else TextSecondary, fontSize = 11.sp) }
        }
        LinkButton("Refresh") { reload++ }
    }
    Row {
        LinkButton(if (selected.size == list.size) "Clear" else "Select all") {
            selected = if (selected.size == list.size) emptySet() else list.mapTo(HashSet()) { it.id }
        }
        LinkButton("ZIP ($batch)") {
            // An empty id list means everything, which keeps the saved request small when all are chosen.
            val ids = if (selected.size == list.size) emptyList() else selected.toList()
            save(batchName, ZIP_MIME, listOf(ITEMS, range.name, kind.name, format.name, "batch") + ids)
        }
        LinkButton("Share ZIP") {
            report("Preparing...")
            val ids = selected.ifEmpty { null }
            val chosen = format
            scope.launch {
                report(shareBuilt(context, batchName, ZIP_MIME, kind.label) { writeZip(it, itemParts(kind, chosen, range, ids, appExportData())) })
            }
        }
    }
    list.take(shown).forEach { item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = item.id in selected, onCheckedChange = { on -> selected = if (on) selected + item.id else selected - item.id })
            Text(item.title, color = TextSecondary, fontSize = 10.sp, modifier = Modifier.weight(1f))
            LinkButton("Save") {
                save("sigmael-${item.fileStem}.${format.extension}", format.mime, listOf(ITEMS, range.name, kind.name, format.name, "single", item.id))
            }
        }
    }
    if (list.size > shown) LinkButton("Show more (${list.size - shown})") { shown += PAGE }
}
