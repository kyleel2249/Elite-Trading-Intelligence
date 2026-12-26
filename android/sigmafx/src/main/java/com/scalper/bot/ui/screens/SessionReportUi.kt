package com.scalper.bot.ui.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.scalper.bot.history.ExportRange
import com.scalper.bot.trading.SessionReportCenter
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.TextPrimary
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Returns a function that asks where to save a stored report and copies it there. */
@Composable
private fun rememberReportSaver(onResult: (name: String, ok: Boolean, message: String) -> Unit): (String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wanted by rememberSaveable { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val name = wanted
        if (uri != null && name.isNotEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val source = SessionReportCenter.file(name) ?: error("The report is no longer on this phone")
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("The chosen location cannot be written")
                    out.use { o -> source.inputStream().use { it.copyTo(o) } }
                }
                onResult(name, true, "Report saved.")
            } catch (e: Exception) { onResult(name, false, "Download failed: ${e.message ?: e.javaClass.simpleName}") }
        }
    }
    return { name ->
        wanted = name
        try { launcher.launch(name) } catch (e: Exception) { onResult(name, false, "No file picker available; use Share instead.") }
    }
}

private fun shareReport(context: Context, name: String): String = try {
    val file = SessionReportCenter.file(name) ?: error("The report is no longer on this phone")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Session report"))
    ""
} catch (e: Exception) { "Share failed: ${e.message ?: e.javaClass.simpleName}" }

/** Pop-up shown over any screen while a new session report is waiting. */
@Composable
fun SessionReportPopup() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("") }
    val save = rememberReportSaver { name, ok, message ->
        status = if (ok) "" else message
        if (ok) SessionReportCenter.dismiss(name)
    }
    val name = SessionReportCenter.pending.firstOrNull() ?: return
    AlertDialog(
        onDismissRequest = { SessionReportCenter.dismiss(name) },
        title = { Text("Session report ready") },
        text = {
            Column {
                Text(SessionReportCenter.title(name))
                Text("Full PDF: results, every trade and its strategies, Critic rewrites, discarded and new ideas.", fontSize = 12.sp)
                if (SessionReportCenter.pending.size > 1) Text("${SessionReportCenter.pending.size - 1} more waiting.", fontSize = 12.sp)
                if (status.isNotEmpty()) Text(status, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { save(name) }) { Text("Download PDF") } },
        dismissButton = {
            Row {
                TextButton(onClick = { status = shareReport(context, name) }) { Text("Share") }
                TextButton(onClick = { SessionReportCenter.dismiss(name) }) { Text("Later") }
            }
        }
    )
}

/** Stored session reports by period: download or share one, or any number as a ZIP. */
@Composable
fun SessionReportList(period: ExportRange? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var own by rememberSaveable { mutableStateOf(ExportRange.TODAY) }
    val range = period ?: own
    var selected by remember(range) { mutableStateOf(emptySet<String>()) }
    var shown by remember(range) { mutableStateOf(10) }
    val save = rememberReportSaver { name, ok, message ->
        status = message
        if (ok) SessionReportCenter.dismiss(name)
    }
    val saveZip = rememberSaver({ status = it }) { out, names -> writeZip(out, sessionReportParts(names)) }
    val names = SessionReportCenter.reportsIn(range)
    val batch = names.filter { selected.isEmpty() || it in selected }
    val zipName = "sigmael-session-reports-${range.name.lowercase(Locale.US)}.zip"

    Column {
        Text("Session reports (PDF)", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        if (period == null) PeriodChips(own) { own = it; status = "" }
        if (names.isEmpty()) {
            Text(
                if (SessionReportCenter.reports.isEmpty()) "The first report appears when a session ends."
                else "No session reports for ${range.label.lowercase(Locale.US)}.",
                color = TextSecondary, fontSize = 10.sp
            )
        } else {
            Row {
                TextButton(onClick = { selected = if (selected.size == names.size) emptySet() else names.toSet() }) {
                    Text(if (selected.size == names.size) "Clear" else "Select all", color = BullCyan, fontSize = 11.sp)
                }
                TextButton(onClick = { saveZip(zipName, ZIP_MIME, batch) }) {
                    Text("ZIP (${if (selected.isEmpty()) "all ${names.size}" else "${batch.size} selected"})", color = BullCyan, fontSize = 11.sp)
                }
                TextButton(onClick = {
                    val chosen = batch
                    scope.launch { status = shareBuilt(context, zipName, ZIP_MIME, "Session reports") { writeZip(it, sessionReportParts(chosen)) } }
                }) { Text("Share ZIP", color = BullCyan, fontSize = 11.sp) }
            }
        }
        names.take(shown).forEach { name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = name in selected, onCheckedChange = { on -> selected = if (on) selected + name else selected - name })
                Text(SessionReportCenter.title(name), color = TextSecondary, fontSize = 10.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { save(name) }) { Text("Save", color = BullCyan, fontSize = 11.sp) }
                TextButton(onClick = { status = shareReport(context, name) }) { Text("Share", color = BullCyan, fontSize = 11.sp) }
            }
        }
        if (names.size > shown) TextButton(onClick = { shown += 10 }) { Text("Show more (${names.size - shown})", color = BullCyan, fontSize = 11.sp) }
        if (status.isNotBlank()) Text(status, color = TextSecondary, fontSize = 10.sp)
    }
}
