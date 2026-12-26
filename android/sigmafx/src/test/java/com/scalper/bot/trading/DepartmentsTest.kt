package com.scalper.bot.trading

import com.scalper.bot.data.DirectMarketData
import com.scalper.bot.desk.intel.DepthReading
import com.scalper.bot.engine.ActiveScalpPosition
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class DepartmentsTest {
    private fun position(id: String, symbol: String, capital: Double = 10.0) =
        ActiveScalpPosition(id, symbol, "Bitget", "LONG", "Cipher", capital, 100.0, 100.0, 99.0, 102.0, 0.0)

    private fun managed(id: String, symbol: String, dept: TradingDept?, capital: Double = 10.0) =
        ManagedPosition(position(id, symbol, capital), 1.0, 0.5, "s", 20, dept = dept, openedAtMs = 1_000L)

    /** Random walk with drift; deterministic per seed. */
    private fun series(n: Int, seed: Long, barMs: Long): Series {
        val r = Random(seed)
        val drift = (r.nextDouble() - 0.5) * 0.001
        var price = 100.0
        val t = LongArray(n); val o = DoubleArray(n); val h = DoubleArray(n); val l = DoubleArray(n); val c = DoubleArray(n); val v = DoubleArray(n)
        for (i in 0 until n) {
            t[i] = 1_700_000_000_000L / barMs * barMs + i * barMs
            o[i] = price
            price *= 1.0 + drift + r.nextGaussian() * 0.003
            c[i] = price
            h[i] = maxOf(o[i], c[i]) * (1.0 + Math.abs(r.nextGaussian()) * 0.002)
            l[i] = minOf(o[i], c[i]) * (1.0 - Math.abs(r.nextGaussian()) * 0.002)
            v[i] = 100.0 + Math.abs(r.nextGaussian()) * 200.0
        }
        return Series(t, o, h, l, c, v)
    }

    private fun book(imbalance: Double, spread: Double = 1.0) = DepthReading(spread, imbalance, imbalance, 1e6, 0.0, 0.0, false, 0, 90, "test")

    @Test
    fun departmentsTradeExactlyTheRequestedPairs() {
        TradingUniverse.select(TradingUniverse.defaultSelection)
        // Scalping and Day both execute and each holds the one pair (commit 4600b13).
        assertEquals(listOf("GBPUSDUSDT"), TradingDept.SCALPING.pairs)
        assertEquals(listOf("GBPUSDUSDT"), TradingDept.DAY.pairs)
        assertTrue(TradingDept.allPairs.all(TradingUniverse::allows))
        assertFalse(listOf("SOLUSDT", "JUPUSDT", "WIFUSDT", "BONKUSDT", "XAUTUSDT").any(TradingUniverse::allows))
        assertFalse(listOf("BTCUSDT", "ETHUSDT", "XRPUSDT", "XAUUSDT", "").any(TradingUniverse::allows))
    }

    @Test
    fun noSelectionCanWidenTheUniverseBeyondTheGbpUsdPerpetual() {
        try {
            TradingUniverse.select(PairSelection(listOf("gbpusdt", "BTCUSDT", "bad symbol"), listOf("EURUSDUSDT", "DOGEUSDT")))
            assertEquals(listOf("GBPUSDUSDT"), TradingDept.SCALPING.pairs)
            assertEquals(listOf("GBPUSDUSDT"), TradingDept.DAY.pairs)
            assertTrue(TradingUniverse.allows("GBPUSDUSDT"))
            assertFalse(TradingUniverse.allows("EURUSDUSDT"))
            assertFalse(TradingUniverse.allows("SOLUSDT"))
            TradingUniverse.select(PairSelection(emptyList(), emptyList()))
            assertEquals(listOf("GBPUSDUSDT"), TradingDept.allPairs)
        } finally {
            TradingUniverse.select(TradingUniverse.defaultSelection)
        }
    }

    @Test
    fun configRoundTripsAndBadTextFallsBack() {
        val c = DepartmentConfig(PairUniverse.FULL_SCANNER, false, true, 2, 4, 7, true)
        assertEquals(c.sanitized(), DepartmentConfig.decode(c.encode()))
        assertEquals(DepartmentConfig(), DepartmentConfig.decode("nonsense"))
        assertEquals(TradingUniverse.MAX_PER_DEPARTMENT, DepartmentConfig(maxScalping = 99).sanitized().maxScalping)
    }

    @Test
    fun legacyDepartmentConfigDefaultsDaySquadLiveGateOnWithoutEnablingScalpingLive() {
        val legacy = "DEPARTMENTS,true,true,5,9,5,false"
        val decoded = DepartmentConfig.decode(legacy)
        assertTrue(decoded.liveDaySquadEnabled)
        assertTrue(!decoded.liveDepartmentStrategies)
        assertTrue(decoded.encode().split(',').size == 10)
    }

    @Test
    fun daySquadHasFiveDistinctBotIdentitiesAndIndividualRiskPolicies() {
        val bots = DayTradingBotPersona.values().toList()
        assertEquals(5, bots.size)
        assertEquals(5, bots.map { it.botId }.toSet().size)
        bots.forEach {
            assertTrue(it.maxStopPct > 0.0 && it.maxStopPct <= DayTradingStrategy.MAX_SL)
            assertTrue(it.minRewardRisk >= DayTradingStrategy.MIN_RR)
            assertTrue(it.requiredTags.isNotEmpty())
            assertTrue(it.triggerTags.isNotEmpty())
        }
    }

    @Test
    fun dayBotsHaveNoDailyLossCircuitBreaker() {
        val cap = DayBotRiskPolicy.dailyLossCapUsd(10.0, 20, 1.5, 2.0)
        assertEquals(6.0, cap, 1e-9)
        assertTrue(!DayBotRiskPolicy.blocks(-600.0, cap))
        assertTrue(!DayBotRiskPolicy.blocks(Double.NaN, cap))
        assertTrue(!DayBotRiskPolicy.blocks(0.0, 0.0))
    }

    @Test
    fun daySquadDoesNotSignalWithoutSufficientClosedCandleHistory() {
        val result = DayTradingSquad.evaluate(series(100, 42L, 900_000L))
        assertNull(result.signal)
        assertEquals(5, result.botAssessments.size)
    }

    @Test
    fun daySquadSignalsAlwaysComeFromTheCouncilWithItsOwnersRiskPolicy() {
        for (seed in 1L..100L) {
            val candles = series(600, seed, 900_000L)
            val decision = DayTradingSquad.evaluate(candles)
            assertEquals(5, decision.botAssessments.size)
            assertEquals(5, decision.botAssessments.map { it.botId }.toSet().size)
            assertEquals(16, decision.personaVotes.size)
            assertTrue(decision.personaVotes.all { it.strategyId.startsWith("agent_") || it.strategyId.startsWith("bot_") })
            val signal = decision.signal ?: continue
            // The Day council decides: every signal carries its arithmetic, an owner whose own risk policy accepts the
            // trade, and a consensus the owner's score floor and the council's minimum both allow.
            val bot = DayTradingBotPersona.values().first { it.botId == signal.botId }
            val council = requireNotNull(decision.council)
            assertTrue("day_council" in signal.tags)
            assertEquals(bot.displayName, council.owner)
            assertEquals(signal.score, council.consensus)
            assertTrue(signal.score >= DayCouncil.MIN_CONSENSUS && signal.score >= bot.minScore)
            assertTrue(signal.slPercent > 0.0 && signal.slPercent <= bot.maxStopPct + 1e-9)
            assertTrue(signal.tpPercent / signal.slPercent >= bot.minRewardRisk - 1e-9)
            // Full institutional confluence is only claimed when its three evidence families really are present.
            if ("institutional_15m" in signal.tags && "liquidity_fvg_confluence" in signal.tags) {
                assertTrue(signal.tags.any { it == "bos" || it == "choch" })
                assertTrue(signal.tags.any { it == "htf_liquidity_sweep" || it == "session_sweep" })
                assertTrue(signal.tags.any { it == "fvg_retest" || it == "order_block" })
            }
        }
    }

    @Test
    fun positionsAreNeverLimitedByCountSymbolOrDepartment() {
        val cfg = DepartmentConfig(maxScalping = 1)
        val open = listOf(managed("1", "BTCUSDT", TradingDept.SCALPING), managed("2", "ETHUSDT", TradingDept.SCALPING))
        assertNull(PositionRules.refusal(open, "BTCUSDT", TradingDept.SCALPING, cfg))
        assertNull(PositionRules.refusal(open, "SOLUSDT", TradingDept.SCALPING, cfg))
        assertNull(PositionRules.refusal(open, "SOLUSDT", TradingDept.DAY, cfg))
    }

    @Test
    fun departmentPositionsExpireAndManualOnesDoNot() {
        assertTrue(managed("1", "BTCUSDT", TradingDept.SCALPING).expired(1_000L + TradingDept.SCALPING.maxHoldMs))
        assertTrue(!managed("1", "BTCUSDT", null).expired(Long.MAX_VALUE))
    }

    @Test
    fun snapshotKeepsEveryPositionAndUpgradesSingleOnes() {
        val list = listOf(managed("1", "BTCUSDT", TradingDept.SCALPING), managed("2", "XAUTUSDT", TradingDept.DAY), managed("3", "SOLUSDT", null))
        val snap = AutoTradeSnapshot(true, AutoConfig(), null, null, null, null, null, positions = list, usedSignals = mapOf("DAY:XAUTUSDT" to 42L))
        val back = AutoTradeSnapshot.fromJson(snap.toJson())!!
        assertEquals(list, back.restoredPositions())
        assertEquals(42L, back.usedSignals["DAY:XAUTUSDT"])
        val old = AutoTradeSnapshot(true, AutoConfig(), position("9", "ETHUSDT"), 0.6, 0.3, "x", 10)
        val upgraded = AutoTradeSnapshot.fromJson(old.toJson())!!.restoredPositions().single()
        assertEquals(10, upgraded.leverage)
        assertEquals(0.6, upgraded.tpPercent, 1e-12)
    }

    @Test
    fun tapeMeasuresAggressionAndIgnoresDuplicates() {
        val tape = TradeTape()
        val prints = (0 until 30).map { TapePrint("$it", 10_000L + it, 100.0, 1.0, it < 24) }
        tape.add(prints, 11_000L)
        tape.add(prints, 11_000L)
        val r = tape.reading(11_000L)!!
        assertEquals(30, r.prints)
        assertEquals(0.8, r.buyShare, 1e-9)
        assertEquals(18.0, r.cvd, 1e-9)
        assertNull(tape.reading(11_000L + 120_000L))
    }

    @Test
    fun bitgetTradesAreParsed() {
        val body = """{"code":"00000","data":[{"tradeId":"1","price":"100.5","size":"2","side":"Buy","ts":"1700000000000"},{"tradeId":"2","price":"x","size":"1","side":"sell","ts":"1"}]}"""
        val out = DirectMarketData.parseTrades("bitget", body)
        assertEquals(1, out.size)
        assertTrue(out[0].buy)
    }

    @Test
    fun strategiesRefuseShortHistoryAndMissingBook() {
        assertNull(ScalpingStrategy.evaluate(series(20, 1, 60_000L), book(0.0), null).signal)
        assertNull(ScalpingStrategy.evaluate(series(200, 1, 60_000L), null, null).signal)
        assertNull(DayTradingStrategy.evaluate(series(100, 1, 900_000L)).signal)
    }

    @Test
    fun scalpSignalsHaveSaneRiskAndRespectTheBook() {
        var found = 0
        for (seed in 1L..600L) {
            val s = series(200, seed, 60_000L)
            for (dir in listOf(1, -1)) {
                val sig = ScalpingStrategy.evaluate(s, book(0.3 * dir), null).signal ?: continue
                found++
                assertTrue(sig.slPercent >= ScalpingStrategy.MIN_SL && sig.slPercent <= ScalpingStrategy.MAX_SL)
                assertEquals(sig.slPercent * ScalpingStrategy.REWARD, sig.tpPercent, 1e-9)
                assertNull(ScalpingStrategy.evaluate(s, book(-0.6 * sig.direction), null).signal?.takeIf { it.direction == sig.direction })
                assertNull(ScalpingStrategy.evaluate(s, book(0.0, spread = 50.0), null).signal)
            }
        }
        assertTrue("expected the scalping engine to produce signals, got $found", found > 0)
    }

    @Test
    fun daySignalsHaveSaneRisk() {
        var found = 0
        for (seed in 1L..300L) {
            val sig = DayTradingStrategy.evaluate(series(600, seed, 900_000L)).signal ?: continue
            found++
            assertTrue(sig.slPercent >= DayTradingStrategy.MIN_SL && sig.slPercent <= DayTradingStrategy.MAX_SL)
            assertTrue(sig.tpPercent / sig.slPercent >= DayTradingStrategy.MIN_RR - 1e-9)
            assertTrue(sig.direction == 1 || sig.direction == -1)
        }
        assertTrue("expected the day-trading engine to produce signals, got $found", found > 0)
    }

    @Test fun metalContractsCannotEnterTheForexOnlyPairSelection() {
        assertEquals(listOf("GBPUSDUSDT"), TradingUniverse.clean(listOf("XAUTUSDT", "XAUUSDT", "BTCUSDT")))
        assertFalse(listOf("XAUTUSDT", "XAUUSDT", "BTCUSDT").any(TradingUniverse::allows))
        assertTrue(RetestAgent.values().all { TradingUniverse.allows(it.contract) })
    }
}
