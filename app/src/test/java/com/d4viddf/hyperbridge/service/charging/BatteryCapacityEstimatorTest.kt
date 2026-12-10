package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryCapacityEstimatorTest {

    private fun session(
        deltaPercent: Double,
        currentMa: Double,
        minutes: Long
    ) = BatterySession(
        kind = SessionKind.CHARGE,
        startedAtMs = 0,
        endedAtMs = minutes * 60_000L,
        startPercent = 20.0,
        endPercent = 20.0 + deltaPercent,
        peakPercent = 20.0 + deltaPercent,
        source = ChargingSource.WIRED,
        peakWatts = 30,
        capacityMah = 5_000,
        averageCurrentMa = currentMa
    )

    @Test
    fun `a wide charge reveals the real capacity`() {
        // 4000 mA for 1 hour at 80% of the pack => 4000 mAh / 0.8 = 5000 mAh.
        val estimate = BatteryCapacityEstimator.estimate(listOf(session(80.0, currentMa = 4_000.0, minutes = 60)))
        assertEquals(5_000, estimate)
    }

    @Test
    fun `short or narrow sessions are ignored`() {
        assertNull(BatteryCapacityEstimator.capacityFrom(session(1.0, 4_000.0, 60)))
        assertNull(BatteryCapacityEstimator.capacityFrom(session(80.0, 4_000.0, 1)))
    }

    @Test
    fun `wider swings dominate the average`() {
        val narrow = session(6.0, currentMa = 6_000.0, minutes = 10) // implies 10 Ah, wrong
        val wide = session(80.0, currentMa = 4_000.0, minutes = 60)   // implies 5 Ah, right
        val estimate = BatteryCapacityEstimator.estimate(listOf(narrow, wide))!!
        assertTrue("wide session should win: $estimate", estimate in 4_800..5_600)
    }

    @Test
    fun `confidence grows with evidence and is bounded`() {
        val one = listOf(session(80.0, 4_000.0, 60))
        val many = List(8) { session(40.0, 4_000.0, 60) }
        assertTrue(BatteryCapacityEstimator.confidence(many) > BatteryCapacityEstimator.confidence(one))
        assertTrue(BatteryCapacityEstimator.confidence(many) <= 1.0)
        assertEquals(0.0, BatteryCapacityEstimator.confidence(emptyList()), 0.0)
    }

    @Test
    fun `the configured capacity is usable as-is`() {
        // The whole point: a 6000 mAh phone enters 6000, not 3000.
        val config = BatteryConfiguration(capacityMah = 6_000, parallelStrings = 2)
        assertEquals(6_000, config.effectiveCapacityMah)
        assertEquals(6_000.0, config.milliampsForPercent(100.0), 0.001)
    }
}
