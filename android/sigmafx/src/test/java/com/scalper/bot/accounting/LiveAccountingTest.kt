package com.scalper.bot.accounting

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs

class LiveAccountingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_800_000_000_000L

    // ---- fixtures -----------------------------------------------------------------------------------------------

    private fun fillJson(id: String, order: String, side: String, tradeSide: String, price: Double, size: Double, profit: Double, fee: Double, at: Long, symbol: String = "BTCUSDT", posMode: String = "hedge_mode") =
        JSONObject().put("tradeId", id).put("orderId", order).put("symbol", symbol).put("side", side).put("tradeSide", tradeSide)
            .put("price", price.toString()).put("baseVolume", size.toString()).put("profit", profit.toString()).put("posMode", posMode)
            .put("feeDetail", JSONArray().put(JSONObject().put("feeCoin", "USDT").put("totalFee", (-fee).toString()))).put("cTime", at.toString())

    private fun fillsBody(vararg f: JSONObject, endId: String? = null) = JSONObject().put("code", "00000").put("msg", "success")
        .put("data", JSONObject().put("fillList", JSONArray().apply { f.forEach { put(it) } }).put("endId", endId ?: JSONObject.NULL)).toString()

    private fun billJson(id: String, type: String, amount: Double, fee: Double, at: Long, symbol: String = "BTCUSDT") =
        JSONObject().put("billId", id).put("symbol", symbol).put("amount", amount.toString()).put("fee", fee.toString())
            .put("businessType", type).put("coin", "USDT").put("cTime", at.toString())

    private fun billsBody(vararg b: JSONObject, endId: String? = null) = JSONObject().put("code", "00000")
        .put("data", JSONObject().put("bills", JSONArray().apply { b.forEach { put(it) } }).put("endId", endId ?: JSONObject.NULL)).toString()

    private fun accountBody(equity: Double, unrealized: Double, at: Long) = JSONObject().put("code", "00000").put("requestTime", at)
        .put("data", JSONArray().put(JSONObject().put("marginCoin", "USDT").put("accountEquity", equity.toString()).put("unrealizedPL", unrealized.toString())
            .put("available", "10").put("locked", "5"))).toString()

    private fun positionsBody(vararg p: JSONObject) = JSONObject().put("code", "00000").put("data", JSONArray().apply { p.forEach { put(it) } }).toString()

    private fun row(id: String, side: String?, closes: Boolean?, dir: String, price: Double, size: Double, profit: Double, fee: Double, at: Long, order: String = id, symbol: String = "BTCUSDT") =
        LedgerRow("fill:$id", RowKind.FILL, symbol, at, side, closes, dir, price, size, order, profit, fee)

    private fun near(a: Double, b: Double, eps: Double = 1e-9) = abs(a - b) <= eps

    // ---- parsing ------------------------------------------------------------------------------------------------

    @Test fun fillParsingKeepsTradeIdSignsFeeAsCostAndClassifiesHedgeFills() {
        val body = fillsBody(
            fillJson("11", "o1", "buy", "open", 100.0, 2.0, 0.0, 0.05, t0),
            fillJson("12", "o2", "sell", "close", 110.0, 2.0, 20.0, 0.06, t0 + 1000),
            fillJson("13", "o3", "buy", "close", 90.0, 1.0, 5.0, 0.01, t0 + 2000),
            endId = "11"
        )
        val page = BitgetHistoryParsers.parseFills(body)!!
        assertEquals(listOf("11", "12", "13"), page.items.map { it.tradeId })
        assertEquals("11", page.endId)
        assertTrue(near(0.05, page.items[0].fee))
        assertEquals("LONG" to false, page.items[0].positionSide to page.items[0].closes)
        assertEquals("LONG" to true, page.items[1].positionSide to page.items[1].closes)
        assertEquals("SHORT" to true, page.items[2].positionSide to page.items[2].closes)
        assertTrue(page.items.all { it.feeKnown })
    }

    @Test fun malformedFillsAreCountedNotSilentlyDropped() {
        val bad = JSONObject().put("tradeId", "9").put("symbol", "BTCUSDT").put("side", "buy").put("price", "0").put("baseVolume", "1").put("cTime", "5")
        val page = BitgetHistoryParsers.parseFills(fillsBody(bad, fillJson("1", "o", "buy", "open", 1.0, 1.0, 0.0, 0.0, t0)))!!
        assertEquals(1, page.items.size)
        assertEquals(1, page.skipped)
        assertNull(BitgetHistoryParsers.parseFills("{\"code\":\"40012\",\"msg\":\"bad key\"}"))
        assertEquals("40012: bad key", BitgetHistoryParsers.errorOf("{\"code\":\"40012\",\"msg\":\"bad key\"}"))
        assertNull(BitgetHistoryParsers.parseFills("not json"))
    }

    @Test fun oneWayFillsDoNotClaimASide() {
        val f = BitgetHistoryParsers.parseFills(fillsBody(fillJson("1", "o", "sell", "sell_single", 10.0, 1.0, 0.0, 0.0, t0, posMode = "one_way_mode")))!!.items.single()
        assertNull(f.positionSide); assertNull(f.closes)
    }

    @Test fun billKindsAreRecognisedAndUnknownOnesAreNotCounted() {
        assertEquals(BillKind.FUNDING, BillKind.of("contract_settle_fee"))
        assertEquals(BillKind.TRADE, BillKind.of("close_long"))
        assertEquals(BillKind.TRADE, BillKind.of("force_close_short"))
        assertEquals(BillKind.TRANSFER, BillKind.of("trans_from_exchange"))
        assertEquals(BillKind.MARGIN, BillKind.of("append_margin"))
        assertEquals(BillKind.OTHER, BillKind.of("something_new"))
        assertFalse(RowKind.OTHER.countedInWallet)
        assertFalse(RowKind.BILL_TRADE.countedInWallet)
        assertFalse(RowKind.MARGIN.countedInWallet)
    }

    @Test fun accountFiguresSeparateWalletFromUnrealised() {
        val a = BitgetHistoryParsers.parseAccount(accountBody(1050.0, 50.0, t0), 1L)!!
        assertTrue(near(1000.0, a.walletBalance))
        assertEquals(t0, a.atMs)
        assertNull(BitgetHistoryParsers.parseAccount("{\"code\":\"00000\",\"data\":[]}", 1L))
    }

    // ---- ledger idempotency -------------------------------------------------------------------------------------

    private fun sampleRows() = listOf(
        row("1", "LONG", false, "BUY", 100.0, 1.0, 0.0, 0.05, t0),
        row("2", "LONG", true, "SELL", 110.0, 1.0, 10.0, 0.055, t0 + 60_000),
        LedgerRow("bill:f1", RowKind.FUNDING, "BTCUSDT", t0 + 30_000, cash = -0.02)
    )

    @Test fun importingTheSameRowsRepeatedlyAppliesThemOnce() {
        val store = LedgerStore(tmp.newFile("l.jsonl"))
        val first = store.addAll(sampleRows())
        val again = store.addAll(sampleRows().reversed())
        assertEquals(3, first.inserted); assertEquals(0, again.inserted); assertEquals(3, again.duplicates)
        val totals = PortfolioAccounting.totals(store.all())
        assertTrue(near(10.0, totals.grossRealized)); assertTrue(near(0.105, totals.fees)); assertTrue(near(-0.02, totals.funding))
        assertTrue(near(10.0 - 0.105 - 0.02, totals.netRealized))
    }

    @Test fun ledgerSurvivesRestartAndATornLine() {
        val f = tmp.newFile("l.jsonl")
        LedgerStore(f).addAll(sampleRows())
        f.appendText("{\"k\":\"fill:99\",\"t\":\"FI")   // process killed mid-write
        val reopened = LedgerStore(f)
        assertEquals(3, reopened.size())
        assertEquals(0, reopened.addAll(sampleRows()).inserted)
        reopened.addAll(listOf(row("3", "LONG", false, "BUY", 1.0, 1.0, 0.0, 0.0, t0 + 5)))
        assertEquals(4, LedgerStore(f).size())
    }

    @Test fun aChangedRecordIsReportedAsAConflictAndTheFirstIsKept() {
        val store = LedgerStore(tmp.newFile("l.jsonl"))
        store.addAll(sampleRows())
        val changed = sampleRows()[1].copy(realized = 99.0)
        val r = store.addAll(listOf(changed))
        assertEquals(1, r.conflicts); assertEquals(0, r.inserted)
        assertTrue(near(10.0, PortfolioAccounting.totals(store.all()).grossRealized))
    }

    // ---- trade assembly -----------------------------------------------------------------------------------------

    private fun assertIdentity(rows: List<LedgerRow>, a: Assembly) {
        val expected = rows.filter { it.kind == RowKind.FILL || it.kind == RowKind.FUNDING }.sumOf { it.walletDelta }
        assertTrue("trades + open + unallocated = ledger", near(expected, a.tradesNet + a.openNet + a.unallocatedFunding, 1e-9))
    }

    @Test fun aRoundTripBecomesOneTradeWithOpeningAndClosingFeesAndFunding() {
        val rows = sampleRows()
        val a = TradeAssembler.assemble(rows, t0 + 3_600_000)
        val t = a.trades.single()
        assertEquals("bitget:BTCUSDT:LONG:1", t.id)
        assertTrue(near(100.0, t.entryAvg)); assertTrue(near(110.0, t.exitAvg)); assertFalse(t.entryDerived)
        assertTrue(near(10.0, t.grossPnl)); assertTrue(near(0.105, t.fees)); assertTrue(near(-0.02, t.funding))
        assertTrue(near(9.875, t.net))
        assertIdentity(rows, a)
    }

    @Test fun provisionalPositivePnlCannotIncreaseTheLiveRiskBudget() {
        assertEquals(0.0, LiveAccounting.realisedForRisk(125.0, feeIncomplete = true), 1e-9)
        assertEquals(-25.0, LiveAccounting.realisedForRisk(-25.0, feeIncomplete = true), 1e-9)
        assertEquals(125.0, LiveAccounting.realisedForRisk(125.0, feeIncomplete = false), 1e-9)
    }
    @Test fun closedTradeMarksMissingExchangeFeeDetailsAsProvisional() {
        val rows = listOf(
            row("1", "LONG", false, "BUY", 100.0, 1.0, 0.0, 0.05, t0).copy(feeKnown = false),
            row("2", "LONG", true, "SELL", 110.0, 1.0, 10.0, 0.055, t0 + 60_000)
        )
        val trade = TradeAssembler.assemble(rows, t0 + 3_600_000).trades.single()
        assertFalse(trade.feesKnown)
        assertTrue(near(9.895, trade.net))
    }

    @Test fun aCloseSplitAcrossSeveralFillsIsOneTradeAndAPartialCloseWaits() {
        val rows = listOf(
            row("1", "LONG", false, "BUY", 100.0, 2.0, 0.0, 0.1, t0, order = "a"),
            row("2", "LONG", true, "SELL", 105.0, 0.5, 2.5, 0.02, t0 + 1000, order = "b"),
            row("3", "LONG", true, "SELL", 106.0, 1.5, 9.0, 0.06, t0 + 2000, order = "b")
        )
        val partial = TradeAssembler.assemble(rows.take(2), t0 + 10_000_000)
        assertTrue(partial.trades.isEmpty())
        assertTrue(near(2.5 - 0.12, partial.openNet)); assertIdentity(rows.take(2), partial)
        val full = TradeAssembler.assemble(rows, t0 + 10_000_000)
        val t = full.trades.single()
        assertTrue(near(2.0, t.size)); assertTrue(near((105.0 * 0.5 + 106.0 * 1.5) / 2.0, t.exitAvg))
        assertIdentity(rows, full)
    }

    @Test fun assemblyIsIndependentOfInsertionOrder() {
        val rows = listOf(
            row("1", "LONG", false, "BUY", 100.0, 1.0, 0.0, 0.05, t0), row("2", "SHORT", false, "SELL", 100.0, 1.0, 0.0, 0.05, t0 + 1),
            row("3", "LONG", true, "SELL", 101.0, 1.0, 1.0, 0.05, t0 + 2000), row("4", "SHORT", true, "BUY", 101.0, 1.0, -1.0, 0.05, t0 + 3000)
        )
        val a = TradeAssembler.assemble(rows, t0 + 1_000_000)
        val b = TradeAssembler.assemble(rows.reversed(), t0 + 1_000_000)
        assertEquals(a.trades.map { it.id to it.net }, b.trades.map { it.id to it.net })
        assertEquals(2, a.trades.size)
        assertIdentity(rows, a)
    }

    @Test fun oneWayFlipIsSplitIntoACloseAndANewOpenWithoutLosingFees() {
        val rows = listOf(
            row("1", null, null, "BUY", 100.0, 1.0, 0.0, 0.1, t0),
            row("2", null, null, "SELL", 104.0, 3.0, 4.0, 0.3, t0 + 1000),   // closes the long and opens 2 short
            row("3", null, null, "BUY", 102.0, 2.0, 4.0, 0.2, t0 + 2000)     // closes the short
        )
        val a = TradeAssembler.assemble(rows, t0 + 1_000_000)
        assertEquals(2, a.trades.size)
        assertEquals(listOf("LONG", "SHORT"), a.trades.map { it.side })
        assertTrue(near(4.0, a.trades[0].grossPnl)); assertTrue(near(0.2, a.trades[0].fees))   // 0.1 open + 0.1 share of the flip fill
        assertTrue(near(4.0, a.trades[1].grossPnl)); assertTrue(near(0.4, a.trades[1].fees))
        assertIdentity(rows, a)
    }

    @Test fun aCloseWhoseOpeningPredatesTheLedgerDerivesItsEntryAndWaitsToSettle() {
        val rows = listOf(
            row("5", "LONG", true, "SELL", 110.0, 1.0, 10.0, 0.05, t0, order = "x"),
            row("6", "LONG", true, "SELL", 110.0, 1.0, 10.0, 0.05, t0 + 500, order = "x")
        )
        val fresh = TradeAssembler.assemble(rows, t0 + 1000)
        assertTrue(fresh.trades.isEmpty()); assertEquals(1, fresh.pendingOrphans); assertIdentity(rows, fresh)
        val settled = TradeAssembler.assemble(rows, t0 + 120_000)
        val t = settled.trades.single()
        assertTrue(t.entryDerived); assertTrue(near(100.0, t.entryAvg)); assertTrue(near(2.0, t.size)); assertEquals(1, settled.orphanTrades)
        assertIdentity(rows, settled)
    }

    @Test fun fundingOutsideAnyTradeStaysAccountLevel() {
        val rows = sampleRows() + LedgerRow("bill:f2", RowKind.FUNDING, "BTCUSDT", t0 + 9_000_000, cash = -0.5)
        val a = TradeAssembler.assemble(rows, t0 + 10_000_000)
        assertTrue(near(-0.5, a.unallocatedFunding)); assertTrue(near(-0.02, a.trades.single().funding)); assertIdentity(rows, a)
    }

    // ---- importer -----------------------------------------------------------------------------------------------

    private class FakeBitget(val fills: List<JSONObject>, val bills: List<JSONObject>, val equity: Double, val unrealized: Double, val now: Long, val page: Int = 100) : HistoryHttp {
        val calls = ArrayList<String>()
        var failFills = false
        private fun slice(all: List<JSONObject>, key: String, q: Map<String, String>): List<JSONObject> {
            val from = q["startTime"]!!.toLong(); val to = q["endTime"]!!.toLong()
            val before = q["idLessThan"]?.toLong() ?: Long.MAX_VALUE
            return all.filter { it.getString("cTime").toLong() in from..to && it.getString(key).toLong() < before }.sortedByDescending { it.getString(key).toLong() }
        }
        override suspend fun get(kind: HistoryKind, query: String): HistoryResponse {
            calls += "${kind.name}?$query"
            val q = query.split("&").associate { it.substringBefore("=") to it.substringAfter("=", "") }
            return when (kind) {
                HistoryKind.ACCOUNT -> HistoryResponse(200, JSONObject().put("code", "00000").put("requestTime", now).put("data", JSONArray().put(JSONObject()
                    .put("marginCoin", "USDT").put("accountEquity", equity.toString()).put("unrealizedPL", unrealized.toString()))).toString())
                HistoryKind.POSITIONS -> HistoryResponse(200, "{\"code\":\"00000\",\"data\":[]}")
                HistoryKind.FILLS -> if (failFills) HistoryResponse(500, "oops") else {
                    val rows = slice(fills, "tradeId", q); val pageRows = rows.take(page)
                    HistoryResponse(200, JSONObject().put("code", "00000").put("data", JSONObject().put("fillList", JSONArray(pageRows)).put("endId", pageRows.lastOrNull()?.getString("tradeId") ?: JSONObject.NULL)).toString())
                }
                HistoryKind.BILLS -> {
                    val rows = slice(bills, "billId", q); val pageRows = rows.take(page)
                    HistoryResponse(200, JSONObject().put("code", "00000").put("data", JSONObject().put("bills", JSONArray(pageRows)).put("endId", pageRows.lastOrNull()?.getString("billId") ?: JSONObject.NULL)).toString())
                }
            }
        }
    }

    private fun history(now: Long): Pair<List<JSONObject>, List<JSONObject>> {
        val fills = (1..7).map { i ->
            val opening = i % 2 == 1
            fillJson((1000 + i).toString(), "o$i", if (opening) "buy" else "sell", if (opening) "open" else "close", 100.0 + i, 1.0, if (opening) 0.0 else 1.5, 0.05, now - 3_600_000L * (10 - i))
        }
        val bills = fills.map { f ->
            val closing = f.getString("tradeSide") == "close"
            billJson((5000 + f.getString("tradeId").toInt()).toString(), if (closing) "close_long" else "open_long", f.getString("profit").toDouble(), -0.05, f.getString("cTime").toLong())
        } + billJson("5900", "contract_settle_fee", -0.01, 0.0, now - 3_000_000L)
        return fills to bills
    }

    @Test fun importerPagesThroughHistoryAndAReRunAddsNothing() = runBlocking {
        val now = t0 + 100_000_000L
        val (fills, bills) = history(now)
        val http = FakeBitget(fills, bills, 1000.0, 0.0, now, page = 3)
        val store = LedgerStore(tmp.newFile("l.jsonl"))
        val importer = BitgetHistoryImporter(http, store, pageDelayMs = 0)
        val first = importer.sync(ImportState(), now)
        assertTrue(first.errors.toString(), first.errors.isEmpty())
        assertEquals(7, first.fillsFetched)
        assertEquals(7 + 7 + 1, store.size())
        assertTrue("paged with idLessThan", http.calls.any { it.startsWith("FILLS") && it.contains("idLessThan=") })
        assertNotNull(first.state.anchor); assertTrue(near(1000.0, first.state.anchor!!.walletUsd))
        val before = PortfolioAccounting.totals(store.all())
        val second = importer.sync(first.state, now + 60_000)
        assertEquals(0, second.added.inserted)
        assertEquals(before, PortfolioAccounting.totals(store.all()))
        assertEquals(first.state.anchor, second.state.anchor)
        assertEquals(first.state.coverageStartMs, second.state.coverageStartMs)
    }

    @Test fun aFailedStreamKeepsItsCursorSoTheSpanIsReadAgain() = runBlocking {
        val now = t0 + 100_000_000L
        val (fills, bills) = history(now)
        val http = FakeBitget(fills, bills, 1000.0, 0.0, now).also { it.failFills = true }
        val importer = BitgetHistoryImporter(http, LedgerStore(tmp.newFile("l.jsonl")), pageDelayMs = 0)
        val r = importer.sync(ImportState(), now)
        assertTrue(r.errors.isNotEmpty())
        assertEquals(0L, r.state.fillsSyncedToMs)
        assertEquals(now, r.state.billsSyncedToMs)
        http.failFills = false
        val ok = importer.sync(r.state, now + 1000)
        assertEquals(7, ok.fillsFetched); assertEquals(now + 1000, ok.state.fillsSyncedToMs)
    }

    @Test fun endToEndANewTradeIsAppliedOnceAndTheAccountStaysReconciled() = runBlocking {
        val t1 = t0 + 100_000_000L
        val open = fillJson("2001", "p1", "buy", "open", 100.0, 1.0, 0.0, 0.1, t1 - 600_000)
        val close = fillJson("2002", "p2", "sell", "close", 110.0, 1.0, 10.0, 0.1, t1 - 300_000)
        val bills1 = listOf(billJson("7001", "open_long", 0.0, -0.1, t1 - 600_000), billJson("7002", "close_long", 10.0, -0.1, t1 - 300_000))
        val store = LedgerStore(tmp.newFile("e2e.jsonl"))
        // First sync: Bitget reports 1000 wallet; the trade above is older than the anchor? No: anchor is taken now, so only later flows count.
        val http1 = FakeBitget(listOf(open, close), bills1, 1000.0, 0.0, t1)
        val importer = BitgetHistoryImporter(http1, store, pageDelayMs = 0)
        val s1 = importer.sync(ImportState(), t1)
        assertTrue(s1.errors.toString(), s1.errors.isEmpty())
        // A second trade closes after the anchor: +5 gross, 0.2 fees, so the wallet becomes 1004.8.
        val t2 = t1 + 3_600_000L
        val open2 = fillJson("2003", "p3", "sell", "open", 200.0, 1.0, 0.0, 0.1, t1 + 600_000)
        val close2 = fillJson("2004", "p4", "buy", "close", 195.0, 1.0, 5.0, 0.1, t1 + 1_200_000)
        val bills2 = bills1 + listOf(billJson("7003", "open_short", 0.0, -0.1, t1 + 600_000), billJson("7004", "close_short", 5.0, -0.1, t1 + 1_200_000))
        val http2 = FakeBitget(listOf(open, close, open2, close2), bills2, 1004.8, 0.0, t2)
        val s2 = BitgetHistoryImporter(http2, store, pageDelayMs = 0).sync(s1.state, t2)
        val s3 = BitgetHistoryImporter(http2, store, pageDelayMs = 0).sync(s2.state, t2 + 60_000)
        assertEquals(0, s3.added.inserted)
        val rows = store.all()
        val totals = PortfolioAccounting.totals(rows)
        assertTrue(near(15.0, totals.grossRealized)); assertTrue(near(0.4, totals.fees)); assertTrue(near(14.6, totals.netRealized))
        val recon = EquityEngine.reconcile(ReconInput(s3.account, s3.positions, rows, s3.state.anchor, s3.state.coverageStartMs, t2 - 60_000, 0, 0), t2)
        assertEquals(recon.checks.joinToString { it.name + "=" + it.status + " " + it.diff }, CheckStatus.OK, recon.status)
        val trades = TradeAssembler.assemble(rows, t2 + 120_000).trades
        assertEquals(2, trades.size)
        assertTrue(near(totals.netRealized, trades.sumOf { it.net }))
    }

    // ---- reconciliation -----------------------------------------------------------------------------------------

    private fun reconcile(rows: List<LedgerRow>, account: AccountFigures?, anchor: Anchor?, positions: List<OpenPositionFigure>? = emptyList(), to: Long = t0 + 10_000_000L) =
        EquityEngine.reconcile(ReconInput(account, positions, rows, anchor, t0 - 1, to), t0 + 10_000_000L)

    private fun billRowsFor(rows: List<LedgerRow>) = rows.filter { it.kind == RowKind.FILL }.map {
        LedgerRow("bill:b${it.key}", RowKind.BILL_TRADE, it.symbol, it.atMs, realized = it.realized, fee = it.fee, cash = it.realized - it.fee, businessType = "close_long")
    }

    @Test fun reconciliationIsCleanWhenLedgerAndBitgetAgree() {
        val rows = sampleRows()
        val anchor = Anchor(t0 - 10, 1000.0)
        val wallet = 1000.0 + 10.0 - 0.105 - 0.02
        val account = AccountFigures("USDT", wallet + 3.0, 3.0, null, null, t0 + 120_000)
        val pos = listOf(OpenPositionFigure("ETHUSDT", "LONG", 2.0, 100.0, 101.5, 3.0))
        val r = reconcile(rows + billRowsFor(rows), account, anchor, pos)
        assertEquals(r.checks.joinToString { it.name + "=" + it.status }, CheckStatus.OK, r.status)
        assertTrue(near(wallet, r.checks.first { it.name == "Wallet balance" }.jp!!, 1e-9))
    }

    @Test fun aMissedTradeShowsAsAWalletAndEquityMismatch() {
        val rows = sampleRows()
        val anchor = Anchor(t0 - 10, 1000.0)
        val trueWallet = 1000.0 + 10.0 - 0.105 - 0.02 + 25.0   // 25 USDT of P&L the ledger never received
        val r = reconcile(rows + billRowsFor(rows), AccountFigures("USDT", trueWallet, 0.0, null, null, t0 + 120_000), anchor)
        assertEquals(CheckStatus.MISMATCH, r.checks.first { it.name == "Wallet balance" }.status)
        assertEquals(CheckStatus.MISMATCH, r.checks.first { it.name == "Account equity" }.status)
        assertEquals(CheckStatus.MISMATCH, r.status)
    }

    @Test fun fillsAndBillsDisagreeingOnTheNetAreFlaggedButASplitDifferenceOnlyWarns() {
        val rows = sampleRows()
        val skewedNet = billRowsFor(rows).map { it.copy(realized = it.realized + 3.0) }
        val bad = reconcile(rows + skewedNet, null, null)
        assertEquals(CheckStatus.MISMATCH, bad.checks.first { it.name.startsWith("Trade net") }.status)
        val splitOnly = billRowsFor(rows).map { it.copy(realized = it.realized - 0.2, fee = it.fee - 0.2) }
        val ok = reconcile(rows + splitOnly, null, null)
        assertEquals(CheckStatus.OK, ok.checks.first { it.name.startsWith("Trade net") }.status)
        assertTrue(ok.status != CheckStatus.MISMATCH)
    }

    @Test fun withoutBillsOrAnAccountNothingIsClaimed() {
        val r = reconcile(sampleRows(), null, null)
        assertEquals(CheckStatus.UNAVAILABLE, r.status)
    }

    @Test fun equitySnapshotUsesBitgetWhenPresentAndAnEstimateOtherwise() {
        val rows = sampleRows()
        val acct = AccountFigures("USDT", 1050.0, 50.0, 10.0, 5.0, t0)
        val s = EquityEngine.snapshot(acct, null, rows, null, t0)
        assertEquals(EquitySource.EXCHANGE, s.source); assertTrue(near(1050.0, s.equityUsd!!)); assertTrue(near(1000.0, s.walletUsd!!))
        val est = EquityEngine.snapshot(null, listOf(OpenPositionFigure("ETHUSDT", "SHORT", 1.0, 100.0, 98.0, null)), rows, Anchor(t0 - 10, 1000.0), t0 + 1_000_000)
        assertEquals(EquitySource.ESTIMATED, est.source); assertTrue(near(1000.0 + 9.875 + 2.0, est.equityUsd!!, 1e-9))
        assertEquals(EquitySource.UNAVAILABLE, EquityEngine.snapshot(null, null, rows, null, t0).source)
    }

    // ---- journal ------------------------------------------------------------------------------------------------

    @Test fun journalTotalsSplitForwardAndLiveAndMatchingUsesTimeAndPrice() {
        val totals = JournalTotals.of(listOf(JournalLine("LIVE", 3.0), JournalLine("LIVE", -1.0), JournalLine("FORWARD", 7.0)))
        val live = totals.first { it.mode == "LIVE" }
        assertEquals(2, live.trades); assertEquals(1, live.wins); assertTrue(near(2.0, live.net)); assertTrue(near(3.0, live.profitFactor!!))
        val trade = TradeAssembler.assemble(sampleRows(), t0 + 3_600_000).trades.single()
        assertTrue(JournalMatch.matches("BTCUSDT", "LONG", t0 + 60_500, 100.01, 110.0, trade))
        assertFalse(JournalMatch.matches("BTCUSDT", "LONG", t0 + 600_000, 100.0, 110.0, trade))
        assertFalse(JournalMatch.matches("BTCUSDT", "SHORT", t0 + 60_000, 100.0, 110.0, trade))
        assertFalse(JournalMatch.matches("BTCUSDT", "LONG", t0 + 60_000, 120.0, 110.0, trade))
    }
}
