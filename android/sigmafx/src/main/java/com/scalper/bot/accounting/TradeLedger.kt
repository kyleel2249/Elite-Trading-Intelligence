package com.scalper.bot.accounting

import org.json.JSONObject
import java.io.File

/** What a ledger row records. Only [FILL], [FUNDING] and [TRANSFER] rows change the wallet and are ever counted. */
enum class RowKind {
    FILL, FUNDING, TRANSFER,
    /** Realised P&L and fee as an account bill reports them: kept to cross-check the fills, never counted. */
    BILL_TRADE,
    MARGIN, OTHER;

    val countedInWallet: Boolean get() = this == FILL || this == FUNDING || this == TRANSFER
}

/**
 * One immutable ledger line. [key] is unique per exchange record ("fill:<tradeId>" or "bill:<billId>"), which is what
 * makes importing idempotent. [fee] is a cost (positive = paid). [cash] is the signed wallet change of a non-fill row.
 */
data class LedgerRow(
    val key: String,
    val kind: RowKind,
    val symbol: String,
    val atMs: Long,
    val side: String? = null,
    val closes: Boolean? = null,
    val direction: String? = null,
    val price: Double = 0.0,
    val size: Double = 0.0,
    val orderId: String = "",
    val realized: Double = 0.0,
    val fee: Double = 0.0,
    val cash: Double = 0.0,
    val feeKnown: Boolean = true,
    val businessType: String = ""
) {
    /** The signed change this row makes to the wallet. Zero for rows that are not counted. */
    val walletDelta: Double
        get() = when (kind) {
            RowKind.FILL -> realized - fee
            RowKind.FUNDING, RowKind.TRANSFER -> cash
            else -> 0.0
        }

    fun toJson(): JSONObject = JSONObject().put("k", key).put("t", kind.name).put("s", symbol).put("at", atMs)
        .put("side", side ?: JSONObject.NULL).put("cl", closes ?: JSONObject.NULL).put("dir", direction ?: JSONObject.NULL)
        .put("px", price).put("sz", size).put("oid", orderId).put("pnl", realized).put("fee", fee).put("cash", cash)
        .put("fk", feeKnown).put("bt", businessType)

    companion object {
        fun fromJson(o: JSONObject): LedgerRow? {
            val key = o.optString("k").takeIf { it.isNotEmpty() } ?: return null
            val kind = try { RowKind.valueOf(o.optString("t")) } catch (_: Exception) { return null }
            val at = o.optLong("at", 0L).takeIf { it > 0L } ?: return null
            fun d(k: String): Double = o.optDouble(k, 0.0).takeIf { it.isFinite() } ?: 0.0
            return LedgerRow(
                key, kind, o.optString("s"), at,
                if (o.isNull("side")) null else o.optString("side"),
                if (o.isNull("cl")) null else o.optBoolean("cl"),
                if (o.isNull("dir")) null else o.optString("dir"),
                d("px"), d("sz"), o.optString("oid"), d("pnl"), d("fee"), d("cash"), o.optBoolean("fk", true), o.optString("bt")
            )
        }

        fun fromFill(f: BitgetFill) = LedgerRow(
            key = "fill:${f.tradeId}", kind = RowKind.FILL, symbol = f.symbol, atMs = f.atMs, side = f.positionSide, closes = f.closes,
            direction = f.direction, price = f.price, size = f.size, orderId = f.orderId, realized = f.profit, fee = f.fee, feeKnown = f.feeKnown
        )

        /** Null for bills in a currency other than USDT, which this USDT ledger does not hold. */
        fun fromBill(b: BitgetBill): LedgerRow? {
            if (b.coin.isNotEmpty() && b.coin != "USDT") return null
            val kind = when (b.kind) {
                BillKind.TRADE -> RowKind.BILL_TRADE
                BillKind.FUNDING -> RowKind.FUNDING
                BillKind.TRANSFER -> RowKind.TRANSFER
                BillKind.MARGIN -> RowKind.MARGIN
                BillKind.OTHER -> RowKind.OTHER
            }
            // For bills, [realized] holds the bill amount and [fee] the cost (sign flipped from Bitget's), so BILL_TRADE
            // rows compare like for like with FILL rows.
            return LedgerRow(
                key = "bill:${b.billId}", kind = kind, symbol = b.symbol, atMs = b.atMs, realized = if (kind == RowKind.BILL_TRADE) b.amount else 0.0,
                fee = if (kind == RowKind.BILL_TRADE) -b.fee else 0.0, cash = b.netChange, businessType = b.businessType
            )
        }
    }
}

data class AddResult(val inserted: Int, val duplicates: Int, val conflicts: Int) {
    operator fun plus(o: AddResult) = AddResult(inserted + o.inserted, duplicates + o.duplicates, conflicts + o.conflicts)
}

/**
 * Permanent append-only ledger (one JSON object per line). A key is stored once: a repeat is counted as a duplicate and
 * ignored, and a repeat whose content differs is counted as a conflict and ignored (the first record is kept and the
 * discrepancy is reported). Unreadable lines are skipped, never deleted.
 */
class LedgerStore(private val file: File) {
    private var rows: LinkedHashMap<String, LedgerRow>? = null

    private fun loaded(): LinkedHashMap<String, LedgerRow> = rows ?: LinkedHashMap<String, LedgerRow>().also { map ->
        if (file.isFile) file.readLines().forEach { line ->
            val row = try { LedgerRow.fromJson(JSONObject(line)) } catch (_: Exception) { null }
            if (row != null) map.putIfAbsent(row.key, row)
        }
        rows = map
    }

    @Synchronized
    fun addAll(incoming: List<LedgerRow>): AddResult {
        val map = loaded()
        var inserted = 0
        var duplicates = 0
        var conflicts = 0
        val fresh = ArrayList<LedgerRow>()
        for (row in incoming) {
            val existing = map[row.key]
            when {
                existing == null -> { map[row.key] = row; fresh += row; inserted++ }
                existing == row -> duplicates++
                else -> { duplicates++; conflicts++ }
            }
        }
        if (fresh.isNotEmpty()) {
            file.parentFile?.mkdirs()
            // A leading newline isolates a line left half written by a process kill.
            val torn = file.length() > 0L && !file.readText().endsWith("\n")
            file.appendText((if (torn) "\n" else "") + fresh.joinToString("") { it.toJson().toString() + "\n" })
        }
        return AddResult(inserted, duplicates, conflicts)
    }

    /** Every row, oldest first (ties broken by key so the order is stable). */
    @Synchronized
    fun all(): List<LedgerRow> = loaded().values.sortedWith(compareBy<LedgerRow> { it.atMs }.thenBy { it.key })

    @Synchronized
    fun size(): Int = loaded().size
}
