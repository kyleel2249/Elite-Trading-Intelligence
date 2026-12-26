package com.sigmael.bot.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SpecialistSquadTest {
    private val rising = (0 until 60).map { val p = 100.0 + it; Bar(it * 900_000L, p, p + 1.5, p - 0.5, p + 1, 10.0) }

    @Test fun emptyDataNeverProducesASignal() {
        val readings = SpecialistSquad.read(emptyList(), emptyList(), emptyMap(), null)
        assertEquals(16, readings.size)
        assertEquals(16, readings.count { it.lean == Lean.NO_DATA })
    }

    @Test fun trendAndSpreadAreRead() {
        val byName = SpecialistSquad.read(rising, rising, emptyMap(), Quote(100.0, 101.0, 9.0, 1.0)).associateBy { it.name }
        assertEquals(Lean.LONG, byName.getValue("Kestrel").lean)
        assertEquals(Lean.LONG, byName.getValue("Atlas").lean)
        assertEquals(Lean.LONG, byName.getValue("Nyx").lean)
        assertEquals(Lean.VETO, byName.getValue("Razor").lean)
    }
}
