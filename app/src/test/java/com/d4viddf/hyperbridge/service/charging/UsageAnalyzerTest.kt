package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageAnalyzerTest {

    private fun discharge(
        deltaPercent: Double,
        hours: Double,
        currentMa: Double? = null
    ) = BatterySession(
        kind = SessionKind.DISCHARGE,
        startedAtMs = 0,
        endedAtMs = (hours * 3_600_000).toLong(),
        startPercent = 90.0,
        endPercent = 90.0 - deltaPercent,
        peakPercent = 90.0,
        source = null,
        peakWatts = null,
        capacityMah = 5_000,
        averageCurrentMa = currentMa
    )

    @Test
    fun `a gentle drain is classified as light`() {
        // 20% over 6 hours = 3.3%/h.
        val insight = UsageInsight.analyze(listOf(discharge(20.0, 6.0)), 5_000)
        assertEquals(UsageProfile.LIGHT, insight.suggestion)
        assertEquals(3.3, insight.drainPercentPerHour, 0.15)
        // Full-to-empty at that rate is ~30 h.
        assertEquals(30.0, insight.projectedRuntimeHours, 2.0)
    }

    @Test
    fun `a heavy drain is classified as heavy`() {
        // 45% over 2 hours = 22.5%/h: gaming or hotspot territory.
        val insight = UsageInsight.analyze(listOf(discharge(45.0, 2.0)), 5_000)
        assertEquals(UsageProfile.HEAVY, insight.suggestion)
        assertTrue(insight.drainPercentPerHour >= UsageInsight.HEAVY_MIN_PERCENT_PER_HOUR)
    }

    @Test
    fun `long sessions outweigh short ones`() {
        val short = discharge(3.0, 0.5)     // 6%/h, but only half an hour
        val long = discharge(20.0, 8.0)     // 2.5%/h, eight hours
        val insight = UsageInsight.analyze(listOf(short, long), 5_000)
        // The overnight session dominates, so the class follows it.
        assertTrue("drain was ${insight.drainPercentPerHour}", insight.drainPercentPerHour < 4.0)
        assertEquals(UsageProfile.LIGHT, insight.suggestion)
    }

    @Test
    fun `active and standby draw are separated`() {
        val active = discharge(10.0, 1.0, currentMa = 900.0)
        val standby = discharge(4.0, 8.0, currentMa = 120.0)
        val insight = UsageInsight.analyze(listOf(active, standby), 5_000)
        assertEquals(900, insight.activeDrawMa)
        assertEquals(120, insight.standbyDrawMa)
    }

    @Test
    fun `a charge session carries no drain rate`() {
        val charge = BatterySession(
            kind = SessionKind.CHARGE,
            startedAtMs = 0,
            endedAtMs = 3_600_000,
            startPercent = 20.0,
            endPercent = 80.0,
            peakPercent = 80.0,
            source = ChargingSource.WIRED,
            peakWatts = 67,
            capacityMah = 5_000,
            averageCurrentMa = 4_000.0
        )
        val insight = UsageInsight.analyze(listOf(charge, charge), 5_000)
        // Charging is what the island reasons about, so the session is counted — but it cannot
        // contribute a drain rate, which only discharge can measure.
        assertEquals(0.0, insight.drainPercentPerHour, 0.0)
        assertEquals(0.0, insight.projectedRuntimeHours, 0.0)
    }

    @Test
    fun `too little history is not presented as a measurement`() {
        val insight = UsageInsight.analyze(listOf(discharge(20.0, 6.0)), 5_000)
        assertTrue(insight.hasData)
        // One session is a reading, not a profile.
        assertFalse(insight.confident)
    }

    @Test
    fun `class boundaries are conservative`() {
        assertEquals(UsageProfile.LIGHT, UsageInsight.classify(5.9))
        assertEquals(UsageProfile.MIXED, UsageInsight.classify(6.0))
        assertEquals(UsageProfile.MIXED, UsageInsight.classify(14.9))
        assertEquals(UsageProfile.HEAVY, UsageInsight.classify(15.0))
    }

    @Test
    fun `an absurd implied rate cannot define the profile`() {
        // A 30% drop reported over one minute implies 1800%/h; it must not poison the average.
        val blip = discharge(30.0, 1.0 / 60.0)
        val real = discharge(20.0, 6.0)
        val insight = UsageInsight.analyze(listOf(blip, real), 5_000)
        assertTrue("drain was ${insight.drainPercentPerHour}", insight.drainPercentPerHour < 5.0)
    }
}
