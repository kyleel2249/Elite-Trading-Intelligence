package com.scalper.bot.accounting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File

/** The four Bitget reads the importer needs. The transport (device-signed or via the backend) is supplied by the caller. */
enum class HistoryKind(val bitgetPath: String) {
    FILLS("/api/v2/mix/order/fill-history"),
    BILLS("/api/v2/mix/account/bill"),
    ACCOUNT("/api/v2/mix/account/accounts"),
    POSITIONS("/api/v2/mix/position/all-position")
}

data class HistoryResponse(val code: Int, val body: String)

fun interface HistoryHttp {
    /** [query] has no leading "?". Returns the exchange's JSON body unchanged. */
    suspend fun get(kind: HistoryKind, query: String): HistoryResponse
}

/** What the importer remembers between runs. Cursors only advance after a stream was read completely. */
data class ImportState(
    val coverageStartMs: Long = 0L,
    val fillsSyncedToMs: Long = 0L,
    val billsSyncedToMs: Long = 0L,
    val anchorAtMs: Long? = null,
    val anchorWalletUsd: Double? = null,
    val lastSyncAtMs: Long = 0L,
    /** Unreadable rows and changed records seen in the most recent sync. */
    val skippedRows: Int = 0,
    val conflicts: Int = 0
) {
    val anchor: Anchor? get() = if (anchorAtMs != null && anchorWalletUsd != null) Anchor(anchorAtMs, anchorWalletUsd) else null

    fun toJson(): JSONObject = JSONObject().put("coverageStart", coverageStartMs).put("fillsTo", fillsSyncedToMs).put("billsTo", billsSyncedToMs)
        .put("anchorAt", anchorAtMs ?: JSONObject.NULL).put("anchorWallet", anchorWalletUsd ?: JSONObject.NULL)
        .put("lastSync", lastSyncAtMs).put("skipped", skippedRows).put("conflicts", conflicts)

    companion object {
        fun fromJson(o: JSONObject) = ImportState(
            o.optLong("coverageStart"), o.optLong("fillsTo"), o.optLong("billsTo"),
            if (o.isNull("anchorAt")) null else o.optLong("anchorAt"),
            if (o.isNull("anchorWallet")) null else o.optDouble("anchorWallet").takeIf { it.isFinite() },
            o.optLong("lastSync"), o.optInt("skipped"), o.optInt("conflicts")
        )
    }
}

/** Atomic file store for [ImportState]. */
class ImportStateStore(private val file: File) {
    @Synchronized
    fun load(): ImportState = try { if (file.isFile) ImportState.fromJson(JSONObject(file.readText())) else ImportState() } catch (_: Exception) { ImportState() }

    @Synchronized
    fun save(state: ImportState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(state.toJson().toString())
        if (!tmp.renameTo(file)) { file.writeText(state.toJson().toString()); tmp.delete() }
    }
}

data class SyncResult(
    val state: ImportState,
    val fillsFetched: Int,
    val billsFetched: Int,
    val added: AddResult,
    val skipped: Int,
    val account: AccountFigures?,
    val positions: List<OpenPositionFigure>?,
    val errors: List<String>
)

/**
 * Imports Bitget's closed-trade history into the [LedgerStore]. Fills are keyed by the exchange's trade id and bills by
 * bill id, so overlapping windows, retries and restarts only ever add what is new. A stream is considered synced only
 * when every page of it was read; a failure leaves its cursor where it was and the next run re-reads the same span.
 */
class BitgetHistoryImporter(
    private val http: HistoryHttp,
    private val store: LedgerStore,
    private val pageDelayMs: Long = 120L
) {
    companion object {
        const val BACKFILL_MS = 90L * 24 * 3600 * 1000
        const val WINDOW_MS = 30L * 24 * 3600 * 1000
        const val OVERLAP_MS = 10L * 60 * 1000
        const val PAGE = 100
        const val MAX_PAGES = 400
        const val PRODUCT = "productType=USDT-FUTURES"
    }

    private class Stream<T>(val items: List<T>, val skipped: Int, val error: String?)

    private suspend fun call(kind: HistoryKind, query: String): HistoryResponse =
        try { http.get(kind, query) } catch (e: CancellationException) { throw e } catch (e: Exception) { HistoryResponse(0, e.message ?: e.javaClass.simpleName) }

    private fun failure(kind: HistoryKind, r: HistoryResponse): String =
        BitgetHistoryParsers.errorOf(r.body) ?: if (r.code == 0) "${kind.name.lowercase()}: ${r.body.take(80)}" else "${kind.name.lowercase()}: HTTP ${r.code}"

    private suspend fun <T> readStream(
        kind: HistoryKind, extra: String, from: Long, to: Long, parse: (String) -> Page<T>?
    ): Stream<T> {
        val items = ArrayList<T>()
        var skipped = 0
        var start = from
        while (start < to) {
            val end = minOf(start + WINDOW_MS, to)
            var cursor: String? = null
            var pages = 0
            while (true) {
                if (++pages > MAX_PAGES) return Stream(items, skipped, "${kind.name.lowercase()}: more than $MAX_PAGES pages in one window")
                val q = "$PRODUCT$extra&startTime=$start&endTime=$end&limit=$PAGE" + (cursor?.let { "&idLessThan=$it" } ?: "")
                val r = call(kind, q)
                val page = if (r.code == 200) parse(r.body) else null
                if (page == null) return Stream(items, skipped, failure(kind, r))
                items += page.items
                skipped += page.skipped
                val raw = page.items.size + page.skipped
                val next = page.endId
                // Read until an empty page rather than trusting a short page to be the last: a silently short page would drop history.
                if (raw == 0 || next.isNullOrBlank() || next == cursor) break
                cursor = next
                if (pageDelayMs > 0) delay(pageDelayMs)
            }
            start = end
            if (start < to && pageDelayMs > 0) delay(pageDelayMs)
        }
        return Stream(items, skipped, null)
    }

    suspend fun sync(previous: ImportState, nowMs: Long): SyncResult {
        val errors = ArrayList<String>()
        var state = previous
        if (state.coverageStartMs <= 0L) state = state.copy(coverageStartMs = nowMs - BACKFILL_MS)

        // Account first: every row fetched afterwards is at least as new as these figures.
        var account: AccountFigures? = null
        val acc = call(HistoryKind.ACCOUNT, PRODUCT)
        if (acc.code == 200) account = BitgetHistoryParsers.parseAccount(acc.body, nowMs)
        if (account == null) errors += failure(HistoryKind.ACCOUNT, acc)
        var positions: List<OpenPositionFigure>? = null
        val pos = call(HistoryKind.POSITIONS, "$PRODUCT&marginCoin=USDT")
        if (pos.code == 200) positions = BitgetHistoryParsers.parseOpenPositions(pos.body)
        if (positions == null) errors += failure(HistoryKind.POSITIONS, pos)
        if (state.anchorAtMs == null && account != null) state = state.copy(anchorAtMs = account.atMs, anchorWalletUsd = account.walletBalance)

        fun resume(synced: Long) = if (synced <= 0L) state.coverageStartMs else maxOf(state.coverageStartMs, synced - OVERLAP_MS)

        val fills = readStream(HistoryKind.FILLS, "", resume(state.fillsSyncedToMs), nowMs, BitgetHistoryParsers::parseFills)
        fills.error?.let { errors += it }
        val bills = readStream(HistoryKind.BILLS, "&coin=USDT", resume(state.billsSyncedToMs), nowMs, BitgetHistoryParsers::parseBills)
        bills.error?.let { errors += it }

        // Rows read before a failure are still valid and are kept; only the cursor stays put.
        val rows = fills.items.map { LedgerRow.fromFill(it) } + bills.items.mapNotNull { LedgerRow.fromBill(it) }
        val added = store.addAll(rows)
        val skipped = fills.skipped + bills.skipped
        state = state.copy(
            fillsSyncedToMs = if (fills.error == null) nowMs else state.fillsSyncedToMs,
            billsSyncedToMs = if (bills.error == null) nowMs else state.billsSyncedToMs,
            lastSyncAtMs = nowMs,
            skippedRows = skipped,
            conflicts = added.conflicts
        )
        return SyncResult(state, fills.items.size, bills.items.size, added, skipped, account, positions, errors)
    }
}
