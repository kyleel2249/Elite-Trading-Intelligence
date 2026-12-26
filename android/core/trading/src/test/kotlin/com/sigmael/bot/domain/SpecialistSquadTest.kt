package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SpecialistSquadTest {
    private val rising = (0 until 60).map { val p = 100.0 + it; Bar(it * 900_000L, p, p + 1.5, p - 0.5, p + 1, 10.0) }

    @Test fun emptyDataNeverProducesASignal() {
        val readings = SpecialistSquad.read(emptyList(), emptyList(), null)
        assertEquals(16, readings.size)
        assertEquals(16, readings.count { it.lean == Lean.NO_DATA })
    }

    @Test fun freshSpotDataFeedsOracleAndMeridianAndStaleDataDoesNot() {
        val spot = mapOf("A" to rising, "B" to rising)
        fun read(now: Long) = SpecialistSquad.read(rising, rising, null, "A", spot, now).associateBy { it.name }
        val fresh = read(60 * 900_000L)
        assertEquals(Lean.NEUTRAL, fresh.getValue("Oracle").lean)
        assertEquals("B 1.00", fresh.getValue("Meridian").note)
        assertEquals(Lean.NO_DATA, read(1_000 * 900_000L).getValue("Meridian").lean)
    }

    @Test fun trendAndSpreadAreRead() {
        val byName = SpecialistSquad.read(rising, rising, Quote(100.0, 101.0, 9.0, 1.0)).associateBy { it.name }
        assertEquals(Lean.LONG, byName.getValue("Kestrel").lean)
        assertEquals(Lean.LONG, byName.getValue("Atlas").lean)
        assertEquals(Lean.LONG, byName.getValue("Nyx").lean)
        assertEquals(Lean.VETO, byName.getValue("Razor").lean)
    }
}
