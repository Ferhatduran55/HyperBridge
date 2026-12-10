package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryPercentEstimatorTest {

    private val capacity = 5_000

    private fun sample(
        atMs: Long,
        raw: Int,
        counterUah: Int? = null,
        currentMa: Double? = null,
        status: Int = 2,
        plugged: Int = 1,
        powerMax: Int = 67,
        quickChargeType: Int = 3,
        designCapacity: Int = capacity
    ) = BatterySample(
        timestampMs = atMs,
        rawPercent = raw,
        chargeCounterMicroampHours = counterUah,
        currentMa = currentMa,
        voltageMillivolts = 4_300,
        status = status,
        plugged = plugged,
        powerMaxWatts = powerMax,
        quickChargeType = quickChargeType,
        designCapacityMah = designCapacity
    )

    @Test
    fun `first sample reports the system percentage`() {
        val reading = BatteryPercentEstimator().update(sample(0, 57))!!
        assertEquals(57.0, reading.percent, 1e-9)
        assertEquals(BatteryPercentEstimator.SOURCE_RAW, reading.source)
    }

    @Test
    fun `coulomb counter yields a one decimal value inside the whole percent`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 57, counterUah = 2_850_000))
        // 2850 mAh of 5000 mAh = 57.0%; 2887 mAh = 57.74%
        val reading = estimator.update(sample(5_000, 57, counterUah = 2_887_000))!!
        assertEquals(BatteryPercentEstimator.SOURCE_COULOMB, reading.source)
        assertEquals(57.7, reading.percent, 1e-9)
        assertTrue(reading.confidence > 0.5)
    }

    @Test
    fun `estimate never leaves the one percent window above the system value`() {
        val estimator = BatteryPercentEstimator()
        // A gauge that claims almost a full percent ahead must be clamped.
        estimator.update(sample(0, 40, counterUah = 2_000_000))
        val reading = estimator.update(sample(60_000, 40, counterUah = 2_030_000))!!
        assertTrue("percent=${reading.percent}", reading.percent <= 40.0 + BatteryPercentEstimator.WINDOW + 1e-9)
        assertTrue(reading.percent >= 40.0)
    }

    @Test
    fun `implausible gauge counter is rejected`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 50))
        // 9 Ah on a 5 Ah pack: impossible, so the estimator must not jump to 180%. It may still
        // advance along the charge curve, but never outside the one-percent window.
        val reading = estimator.update(sample(5_000, 50, counterUah = 9_000_000))!!
        assertTrue("percent=${reading.percent}", reading.percent in 50.0..51.0)
        assertTrue(reading.source != BatteryPercentEstimator.SOURCE_COULOMB)
    }

    @Test
    fun `current integration advances the estimate between integer steps`() {
        val estimator = BatteryPercentEstimator()
        // 4000 mA into a 5000 mAh pack is 0.8 C = 80 %/h, i.e. 0.667% over 30 s.
        estimator.update(sample(0, 30, currentMa = 4_000.0, counterUah = null))
        val reading = estimator.update(sample(30_000, 30, currentMa = 4_000.0, counterUah = null))!!
        assertEquals(BatteryPercentEstimator.SOURCE_CURRENT, reading.source)
        assertEquals(30.6, reading.percent, 0.06)
    }

    @Test
    fun `the estimate is always truncated to one decimal`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 30, counterUah = 1_500_000))
        val reading = estimator.update(sample(10_000, 30, counterUah = 1_517_000))!!
        // 1517/5000 = 30.34% -> 30.3, never 30.4
        assertEquals(30.3, reading.percent, 1e-9)
        assertEquals("30.3", reading.formatted(java.util.Locale.US))
    }

    @Test
    fun `a new integer reading re-anchors the estimate`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 30, counterUah = 1_500_000))
        estimator.update(sample(30_000, 30, counterUah = 1_545_000))
        // Hardware now says 31%: the estimate must move into the 31.x window, not stay at 30.9.
        val reading = estimator.update(sample(60_000, 31, counterUah = 1_550_000))!!
        assertTrue("percent=${reading.percent}", reading.percent in 31.0..31.9)
    }

    @Test
    fun `full battery reports exactly one hundred`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 100, status = 5, counterUah = 5_000_000))
        val reading = estimator.update(sample(10_000, 100, status = 5, counterUah = 5_000_000))!!
        assertEquals(100.0, reading.percent, 1e-9)
        assertEquals(100, reading.progressInt)
    }

    @Test
    fun `the current rate is exposed per minute, not per hour`() {
        val estimator = BatteryPercentEstimator()
        // 3 A into a 5 Ah pack is 0.6 C = 60 %/h = 1 %/min.
        estimator.update(sample(0, 60, currentMa = 3_000.0))
        assertEquals(1.0, estimator.percentPerMinute(), 1e-6)
    }

    @Test
    fun `curve driven rate scales with the charger`() {
        val fast = BatteryPercentEstimator()
        fast.update(sample(0, 40, currentMa = null, powerMax = 120, quickChargeType = 4))
        val slow = BatteryPercentEstimator()
        slow.update(sample(0, 40, currentMa = null, powerMax = 15, quickChargeType = 1))
        assertTrue("fast=${fast.percentPerMinute()} slow=${slow.percentPerMinute()}",
            fast.percentPerMinute() > slow.percentPerMinute() * 2)
    }

    @Test
    fun `reset forgets everything`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sample(0, 60, counterUah = 3_000_000))
        estimator.reset()
        assertEquals(0, estimator.resolvedCapacityMah())
        assertEquals(0.0, estimator.percentPerMinute(), 1e-9)
    }

    @Test
    fun `current normalisation copes with microamps milliamps and both signs`() {
        assertEquals(4_000.0, BatteryPercentEstimator.normalizeCurrentMa(-4_000_000, charging = true)!!, 1e-9)
        assertEquals(4_000.0, BatteryPercentEstimator.normalizeCurrentMa(4_000_000, charging = true)!!, 1e-9)
        assertEquals(2_000.0, BatteryPercentEstimator.normalizeCurrentMa(2_000, charging = true)!!, 1e-9)
        assertEquals(-2_000.0, BatteryPercentEstimator.normalizeCurrentMa(-2_000, charging = false)!!, 1e-9)
        assertNull(BatteryPercentEstimator.normalizeCurrentMa(0, charging = true))
        assertNull(BatteryPercentEstimator.normalizeCurrentMa(Int.MIN_VALUE, charging = true))
        assertNull(BatteryPercentEstimator.normalizeCurrentMa(Int.MAX_VALUE, charging = true))
        // 10 mA is below the noise floor of any real charger current.
        assertNull(BatteryPercentEstimator.normalizeCurrentMa(10, charging = true))
    }

    @Test
    fun `design capacity from the power profile drives the coulomb maths`() {
        val estimator = BatteryPercentEstimator()
        // 4000 mAh of a 5500 mAh pack = 72.7%, not the 80% the system claims.
        val reading = estimator.update(sample(0, 80, counterUah = 4_000_000, designCapacity = 5_500))!!
        assertEquals(5_500, estimator.resolvedCapacityMah())
        // The counter disagrees with the system reading, so it is clamped into the 80.x window.
        assertTrue(reading.percent in 80.0..81.0)
    }

    // --- decimals must actually move --------------------------------------------

    private fun sampleAt(t: Long, raw: Int, currentMa: Double?, plugged: Int = 1, status: Int = 2) =
        BatterySample(
            timestampMs = t,
            rawPercent = raw,
            chargeCounterMicroampHours = null,
            currentMa = currentMa,
            voltageMillivolts = 4_300,
            status = status,
            plugged = plugged,
            powerMaxWatts = 67,
            quickChargeType = 3,
            designCapacityMah = 5_000
        )

    @Test
    fun `a slow charge advances the tenths instead of freezing on point zero`() {
        // 180 mA into 5 Ah is 0.6 %/min: one tenth roughly every ten seconds.
        val estimator = BatteryPercentEstimator()
        estimator.update(sampleAt(0, 92, 180.0))
        val seen = mutableListOf<Double>()
        var t = 0L
        repeat(60) {
            t += 5_000
            seen += estimator.update(sampleAt(t, 92, 180.0))!!.percent
        }
        // 5 minutes at 0.6 %/min is 3 whole points, so it must walk the window, not sit on .0.
        assertTrue("no movement at all: ${seen.distinct()}", seen.distinct().size >= 4)
        assertEquals(92.0, seen.first(), 0.05)
        assertTrue("ran past the window: ${seen.max()}", seen.max() <= 92.9)
        seen.zipWithNext().forEach { (a, b) -> assertTrue("went backwards: $a -> $b", b >= a) }
    }

    @Test
    fun `the tenths keep moving when the phone is unplugged`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sampleAt(0, 60, -420.0, plugged = 0, status = 3))
        val seen = mutableListOf<Double>()
        var t = 0L
        repeat(40) {
            t += 5_000
            seen += estimator.update(sampleAt(t, 60, -420.0, plugged = 0, status = 3))!!.percent
        }
        assertTrue("frozen while discharging: ${seen.distinct()}", seen.distinct().size > 3)
    }

    @Test
    fun `a reading without a voltage still integrates the current`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(
            BatterySample(0, 50, null, 3_000.0, voltageMillivolts = 0, status = 2, plugged = 1, designCapacityMah = 5_000)
        )
        var last = 0.0
        repeat(20) {
            last = estimator.update(
                BatterySample(it * 5_000L + 5_000L, 50, null, 3_000.0, 0, 2, 1, designCapacityMah = 5_000)
            )!!.percent
        }
        assertTrue("voltage-gated integration stalled: $last", last > 50.0)
    }

    @Test
    fun `the estimate never anticipates more than the pack could have moved`() {
        val estimator = BatteryPercentEstimator()
        estimator.update(sampleAt(0, 80, 100.0))
        // Ten seconds at 1.2 %/min is 0.2 % — it must not leap to the far end of the window.
        val after = estimator.update(sampleAt(10_000, 80, 100.0))!!.percent
        assertTrue("jumped too far: $after", after <= 80.3)
    }
}
