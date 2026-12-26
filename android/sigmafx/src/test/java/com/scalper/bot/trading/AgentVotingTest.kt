package com.scalper.bot.trading

import com.scalper.bot.data.Kline
import com.scalper.bot.strategy.Series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class AgentVotingTest {
    private val barMs = 300_000L

    private fun series(closes: List<Double>, volumes: List<Double> = List(closes.size) { 100.0 }, wick: Double = 0.0005): Series {
        val n = closes.size
        val o = DoubleArray(n) { if (it == 0) closes[0] else closes[it - 1] }
        return Series(
            LongArray(n) { 1_700_000_100_000L + it * barMs }, o,
            DoubleArray(n) { maxOf(o[it], closes[it]) * (1 + wick) },
            DoubleArray(n) { minOf(o[it], closes[it]) * (1 - wick) },
            closes.toDoubleArray(), volumes.toDoubleArray()
        )
    }

    private fun walk(n: Int, seed: Long): Series {
        val r = Random(seed)
        var p = 100.0
        val closes = List(n) { p *= 1 + r.nextGaussian() * 0.003 + (seed % 3 - 1) * 0.0004; p }
        return series(closes, List(n) { 100 + abs(r.nextGaussian()) * 150 }, 0.002)
    }

    /** A zig-zag up-trend that ends in a high-volume run. */
    private fun rally(): Series {
        var p = 100.0
        val closes = ArrayList<Double>()
        val volumes = ArrayList<Double>()
        repeat(192) { p *= if (it % 12 < 8) 1.002 else 0.998; closes += p; volumes += 100.0 }
        repeat(8) { p *= 1.004; closes += p; volumes += if (it == 3) 500.0 else 150.0 }
        return series(closes, volumes)
    }

    private fun ballot(family: EvidenceFamily, direction: Int, observation: String, gate: Boolean? = null) =
        AgentBallot(family, family.key, direction, "seen", observation, gate)

    private val passingGates = listOf(
        ballot(EvidenceFamily.EXECUTION, 0, "", true), ballot(EvidenceFamily.RISK_REGIME, 0, "", true)
    )

    @Test
    fun twoSeparateObservationsAreNeeded() {
        val one = listOf(ballot(EvidenceFamily.MARKET_STRUCTURE, 1, "bar:1")) + passingGates
        assertEquals(VoteOutcome.REJECTED, VoteCount.tally(1, one).outcome)
        val two = one + ballot(EvidenceFamily.LIQUIDITY, 1, "bar:2")
        assertEquals(VoteOutcome.APPROVED, VoteCount.tally(1, two).outcome)
        // The same ballots argue against the other side.
        assertEquals(VoteOutcome.REJECTED, VoteCount.tally(-1, two).outcome)
    }

    @Test
    fun oneCandleReadByTwoAgentsIsOneVote() {
        val same = listOf(
            ballot(EvidenceFamily.MARKET_STRUCTURE, 1, "bar:1"), ballot(EvidenceFamily.MOMENTUM_VOLUME, 1, "bar:1")
        ) + passingGates
        val t = VoteCount.tally(1, same)
        assertEquals(1, t.support)
        assertFalse(t.passed)
    }

    @Test
    fun anObservationReadBothWaysProvesNeither() {
        val t = VoteCount.tally(1, listOf(
            ballot(EvidenceFamily.MARKET_STRUCTURE, 1, "bar:1"), ballot(EvidenceFamily.LIQUIDITY, -1, "bar:1")
        ) + passingGates)
        assertEquals(0, t.support)
        assertEquals(0, t.oppose)
    }

    @Test
    fun equalOppositionBlocksAndSoDoesAFailedGate() {
        val split = listOf(
            ballot(EvidenceFamily.MARKET_STRUCTURE, 1, "a"), ballot(EvidenceFamily.LIQUIDITY, 1, "b"),
            ballot(EvidenceFamily.MOMENTUM_VOLUME, -1, "c"), ballot(EvidenceFamily.ORDER_FLOW, -1, "d")
        )
        assertFalse(VoteCount.tally(1, split + passingGates).passed)
        val support = split.take(2)
        assertFalse(VoteCount.tally(1, support + ballot(EvidenceFamily.EXECUTION, 0, "", false) + passingGates[1]).passed)
        // A missing gate never counts as passed.
        assertFalse(VoteCount.tally(1, support + passingGates.take(1)).passed)
    }

    @Test
    fun agentsReadOnlyTheMarketSoTheProposedSideCannotChangeABallot() {
        for (seed in 1L..40L) {
            val s = walk(300, seed)
            val quote = QuoteEvidence(s.c[s.size - 1])
            val first = VotingAgents.poll(MarketEvidence(s), quote, 1.0)
            assertEquals(first, VotingAgents.poll(MarketEvidence(s), quote, 1.0))
            VoteCount.tally(1, first)
            VoteCount.tally(-1, first)
            assertEquals(6, first.size)
            first.forEach {
                assertTrue(it.evidence.isNotBlank())
                assertTrue(it.direction in -1..1)
                if (it.direction != 0) assertTrue(it.observation.isNotBlank())
            }
            assertEquals(listOf(null, null, null, null), first.take(4).map { it.gate })
            // Long and short can never both be approved on the same evidence.
            assertFalse(VoteCount.tally(1, first).passed && VoteCount.tally(-1, first).passed)
        }
    }

    @Test
    fun aRallyIsReadAsBullishAndItsMirrorAsBearish() {
        val up = rally()
        val momentum = VotingAgents.momentum(MarketEvidence(up))
        assertEquals(momentum.evidence, 1, momentum.direction)
        assertEquals(1, VotingAgents.structure(MarketEvidence(up)).direction)
        val down = series(up.c.map { 10_000.0 / it }, up.v.toList())
        assertEquals(-1, VotingAgents.momentum(MarketEvidence(down)).direction)
        assertEquals(-1, VotingAgents.structure(MarketEvidence(down)).direction)
    }

    @Test
    fun orderFlowAbstainsWithoutRealPrints() {
        val m = MarketEvidence(rally())
        assertEquals(0, VotingAgents.orderFlow(m).direction)
        val few = MarketEvidence(rally(), OrderFlowSnapshot(TapeReading(3, 0.9, 5.0, 5.0, 0.8), null, null, false))
        assertEquals(0, VotingAgents.orderFlow(few).direction)
        val buying = MarketEvidence(rally(), OrderFlowSnapshot(TapeReading(80, 0.8, 5.0, 5.0, 0.6, complete1m = true), null, null, true))
        assertEquals(1, VotingAgents.orderFlow(buying).direction)
    }

    @Test
    fun theExecutionGateRefusesMissingPricesWideSpreadsAndRunawayPrice() {
        val m = MarketEvidence(rally())
        val last = m.series.c[m.last]
        assertEquals(false, VotingAgents.execution(m, QuoteEvidence(null)).gate)
        assertEquals(true, VotingAgents.execution(m, QuoteEvidence(null, serverQuoted = true)).gate)
        assertEquals(true, VotingAgents.execution(m, QuoteEvidence(last, last * 0.9999, last * 1.0001)).gate)
        assertEquals(false, VotingAgents.execution(m, QuoteEvidence(last, last * 0.998, last * 1.002)).gate)
        assertEquals(false, VotingAgents.execution(m, QuoteEvidence(last * 1.2)).gate)
    }

    @Test
    fun theRiskGateRefusesAStopInsideNoiseAndDoesNotCallAVolumelessFeedDead() {
        val calm = walk(300, 4L)
        val noVolume = series(calm.c.toList(), List(calm.size) { 0.0 }, 0.002)
        assertEquals(VotingAgents.risk(MarketEvidence(noVolume), 2.0).evidence, true, VotingAgents.risk(MarketEvidence(noVolume), 2.0).gate)
        assertEquals(false, VotingAgents.risk(MarketEvidence(noVolume), 0.01).gate)
        assertEquals(false, VotingAgents.risk(MarketEvidence(series(List(20) { 100.0 + it })), 1.0).gate)
    }

    @Test
    fun enforcementFollowsTheChosenAccounts() {
        assertFalse(VoteEnforcement.ADVISORY.blocks(false))
        assertFalse(VoteEnforcement.LIVE_ONLY.blocks(false))
        assertTrue(VoteEnforcement.LIVE_ONLY.blocks(true))
    }

    private fun record(s: Series, at: Int, direction: Int) = VoteRecord(
        1L, "BTCUSDT", "5m", s.t[at], s.c[at], 1, false, "id", VoteOutcome.APPROVED, false, "ok",
        listOf(ballot(EvidenceFamily.MARKET_STRUCTURE, direction, "bar:1"), ballot(EvidenceFamily.EXECUTION, 0, "", true))
    )

    @Test
    fun agentsAreScoredOnlyAfterTheHorizonHasClosed() {
        val s = rally()
        val old = record(s, 100, 1)
        val recent = record(s, s.size - 2, 1)
        val scored = VoteScorecard.resolve(listOf(old, recent), "BTCUSDT", "5m", s)
        assertTrue(scored[0].movePct!! != 0.0)
        assertNull(scored[1].movePct)
        assertNull(VoteScorecard.resolve(listOf(old), "ETHUSDT", "5m", s)[0].movePct)
        val right = if (scored[0].movePct!! > 0) 1 else 0
        assertEquals(right to 1, VoteScorecard.accuracy(scored)[EvidenceFamily.MARKET_STRUCTURE.key])
        assertEquals(old.fingerprint, scored[0].fingerprint)
    }

    @Test
    fun recordsSurviveStorageAndAnEditChangesTheFingerprint() {
        val r = record(rally(), 100, -1).copy(movePct = 0.5)
        val back = VoteCodec.decode(VoteCodec.encode(listOf(r)))
        assertEquals(listOf(r), back)
        assertEquals(64, r.fingerprint.length)
        assertNotEquals(r.fingerprint, r.copy(reason = "edited").fingerprint)
        assertTrue(VoteCodec.decode("not json").isEmpty())
        assertTrue(VoteCodec.decode(null).isEmpty())
    }

    @Test
    fun theGateJudgesOnlyFreshClosedCandles() {
        val now = 1_000_000_000L
        fun bars(count: Int, lastOpen: Long) = List(count) { Kline(lastOpen - (count - 1 - it) * barMs, 1.0, 1.0, 1.0, 1.0, 1.0) }
        val forming = bars(200, now - 1_000L)
        assertEquals(199, AgentVoteGate.usable(forming, barMs, now)!!.size)
        assertNull(AgentVoteGate.usable(bars(60, now - barMs), barMs, now))
        assertNull(AgentVoteGate.usable(bars(200, now - 10 * barMs), barMs, now))
        assertEquals("1m", AgentVoteGate.interval("FOREX:SCALP_EMA_MOMENTUM"))
        assertEquals("15m", AgentVoteGate.interval("FXBR:GBP_USD"))
        assertEquals("5m", AgentVoteGate.interval(null))
        assertEquals(3_600_000L, AgentVoteGate.barMs("1h"))
    }
}
