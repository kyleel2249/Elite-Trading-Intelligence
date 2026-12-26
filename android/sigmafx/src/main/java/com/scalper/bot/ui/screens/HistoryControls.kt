package com.scalper.bot.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.scalper.bot.AppGraph
import com.scalper.bot.desk.DeskRuntime
import com.scalper.bot.desk.Outcome
import com.scalper.bot.history.BatchZip
import com.scalper.bot.history.DeskLine
import com.scalper.bot.history.ExportData
import com.scalper.bot.history.ExportFormat
import com.scalper.bot.history.ExportKind
import com.scalper.bot.history.ExportRange
import com.scalper.bot.history.PdfTextReader
import com.scalper.bot.history.SessionDoc
import com.scalper.bot.history.ReportFormat
import com.scalper.bot.history.TradeHistory
import com.scalper.bot.history.ZipPart
import com.scalper.bot.trading.OrderLedger
import com.scalper.bot.trading.SessionReportCenter
import com.scalper.bot.ui.theme.BullCyan
import com.scalper.bot.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal const val ZIP_MIME = "application/zip"

/** Yesterday / Today / 7 days / All selector shared by every history view. */
@Composable
internal fun PeriodChips(selected: ExportRange, onSelect: (ExportRange) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        ExportRange.values().forEach { r ->
            TextButton(onClick = { onSelect(r) }) {
                Text(r.label, color = if (r == selected) BullCyan else TextSecondary, fontSize = 11.sp, fontWeight = if (r == selected) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

internal fun deskLine(o: Outcome, zone: ZoneId): String = String.format(
    Locale.US, "%s  %s  %s  %+.2f%%  %s  %s", ReportFormat.time(o.atMs, zone), o.source.name, o.agentId, o.pct, o.exitReason, o.regime.name.lowercase(Locale.US)
)

internal fun appExportData(): ExportData {
    val zone = ZoneId.systemDefault()
    return ExportData(
        reports = { AppGraph.hub.fullJournal() },
        orders = {
            OrderLedger.history().map {
                it.createdAt to ("${ReportFormat.time(it.createdAt, zone)}  ${it.mode.uppercase(Locale.US)} ${it.exchange} ${it.symbol} ${it.side} " +
                    "capital=${it.capitalUsd} leverage=${it.leverage} state=${it.state} id=${it.exchangeOrderId ?: it.clientOrderId} ${it.note}")
            }
        },
        desk = { DeskRuntime.view.journal.map { DeskLine(it.atMs, deskLine(it, zone)) } }
    )
}

/** One document holding everything of a kind in a period. */
internal fun documentName(kind: ExportKind, format: ExportFormat, range: ExportRange) =
    "sigmael-${kind.slug}-${BatchZip.safeName(range.label.lowercase(Locale.US))}-${LocalDate.now()}.${format.extension}"

/** The chosen individual records of one kind; [ids] null means every record in the period. */
internal fun itemParts(kind: ExportKind, format: ExportFormat, range: ExportRange, ids: Set<String>?, data: ExportData): List<ZipPart> =
    TradeHistory.items(kind, range, data).filter { ids == null || it.id in ids }.map { item ->
        ZipPart("${kind.slug}/${item.fileStem}.${format.extension}") { out ->
            TradeHistory.writeDocument(out, format, "Sigmael Auto Trade ${item.title}", item.lines())
        }
    }

internal fun sessionReportParts(names: List<String>): List<ZipPart> = names.mapNotNull { name ->
    SessionReportCenter.file(name)?.let { file -> ZipPart("session-reports/$name") { out -> file.inputStream().use { it.copyTo(out) } } }
}

/** Every combined document, every individual record and every session report of a period. */
internal fun everythingParts(range: ExportRange, data: ExportData): List<ZipPart> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val combined = ExportKind.values().flatMap { kind ->
        ExportFormat.values().map { format -> ZipPart(documentName(kind, format, range)) { TradeHistory.export(it, kind, format, range, data) } }
    }
    val single = ExportKind.values().flatMap { itemParts(it, ExportFormat.TXT, range, null, data) }
    return combined + single + sessionReportParts(SessionReportCenter.reportsIn(range, zone, today))
}

/** The one file holding every log, journal, ledger, desk record and session report of a period. */
internal fun combinedPdfName(range: ExportRange) = "sigmael-complete-history-${BatchZip.safeName(range.label.lowercase(Locale.US))}-${LocalDate.now()}.pdf"

internal fun writeCombinedPdf(out: OutputStream, range: ExportRange, data: ExportData) {
    val zone = ZoneId.systemDefault()
    val sessions = SessionReportCenter.reportsIn(range, zone, LocalDate.now(zone)).reversed().map { name ->
        SessionDoc(SessionReportCenter.title(name)) {
            val file = SessionReportCenter.file(name)
            val text = try { file?.let { PdfTextReader.lines(it.readBytes()) } } catch (_: Exception) { null }
            (text ?: listOf("(this session report could not be read)")).asSequence()
        }
    }
    TradeHistory.exportCombinedPdf(out, range, data, sessions, zone)
}

internal fun writeZip(out: OutputStream, parts: List<ZipPart>) {
    check(parts.isNotEmpty()) { "Nothing to download in this period" }
    BatchZip.write(out, parts.asSequence())
}

/** Shares a file built on a background thread through the app's FileProvider. Returns an error text or "". */
internal suspend fun shareBuilt(context: Context, fileName: String, mime: String, subject: String, build: (OutputStream) -> Unit): String = try {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        File(dir, fileName).also { f -> f.outputStream().use(build) }
    }
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, subject))
    ""
} catch (e: Exception) { "Share failed: ${e.message ?: e.javaClass.simpleName}" }

/**
 * Asks where to save, then writes there. The request is a list of strings so it survives the activity being
 * recreated while the file picker is open; [write] turns it back into content.
 */
@Composable
internal fun rememberSaver(onStatus: (String) -> Unit, write: (OutputStream, List<String>) -> Unit): (fileName: String, mime: String, request: List<String>) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    val currentWrite by rememberUpdatedState(write)

    fun save(uri: Uri?) {
        val request = pending.toList()
        pending = ArrayList()
        if (uri == null || request.isEmpty()) return
        onStatus("Saving...")
        scope.launch {
            onStatus(try {
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("The chosen location cannot be written")
                    out.use { currentWrite(it, request) }
                }
                "Saved."
            } catch (e: Exception) { "Download failed: ${e.message ?: e.javaClass.simpleName}" })
        }
    }
    val txt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.TXT.mime)) { save(it) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.PDF.mime)) { save(it) }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ZIP_MIME)) { save(it) }

    return { fileName, mime, request ->
        pending = ArrayList(request)
        try {
            when (mime) {
                ExportFormat.PDF.mime -> pdf
                ZIP_MIME -> zip
                else -> txt
            }.launch(fileName)
        } catch (e: Exception) { pending = ArrayList(); onStatus("No file picker available; use Share instead.") }
    }
}
