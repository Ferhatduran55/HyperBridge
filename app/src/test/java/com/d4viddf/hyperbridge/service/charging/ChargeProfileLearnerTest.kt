package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeProfileLearnerTest {

    private fun sample(
        atMs: Long,
        percent: Int,
        currentMa: Double?,
        powerMax: Int = 67,
        quickChargeType: Int = 3,
        plugged: Int = 1,
        status: Int = 2,
        capacityMah: Int = 5_000
    ) = BatterySample(
        timestampMs = atMs,
        rawPercent = percent,
        chargeCounterMicroampHours = null,
        currentMa = currentMa,
        voltageMillivolts = 4_300,
        status = status,
        plugged = plugged,
        powerMaxWatts = powerMax,
        quickChargeType = quickChargeType,
        designCapacityMah = capacityMah
    )

    @Test
    fun `bucketing groups nearby chargers but separates different power classes`() {
        val a = ChargerBand.of(sample(0, 10, 1000.0, powerMax = 67))
        val b = ChargerBand.of(sample(0, 10, 1000.0, powerMax = 65))
        val c = ChargerBand.of(sample(0, 10, 1000.0, powerMax = 120))
        assertEquals(a.key(), b.key())
        assertTrue(a.key() != c.key())
    }

    @Test
    fun `band keys survive an encode decode round trip`() {
        val band = ChargerBand(ChargingSource.WIRELESS, 50, 2)
        assertEquals(band, ChargerBand.decodeKey(band.key()))
        assertNull(ChargerBand.decodeKey("nonsense"))
    }

    @Test
    fun `learning builds a measured constant current rate`() {
        val learner = ChargeProfileLearner()
        // Twelve samples at a steady 9 A.
        repeat(12) { learner.onSample(sample(it * 5_000L, 40, 9_000.0), 9_000.0) }
        val progress = learner.progress(sample(0, 40, 9_000.0))
        assertEquals(9_000, progress.ccRateMa)
        assertFalse(progress.isCalibrated)
    }

    @Test
    fun `a full sweep marks the profile usable and reports coverage`() {
        val learner = ChargeProfileLearner()
        var t = 0L
        for (percent in 20..90) {
            repeat(2) {
                learner.onSample(sample(t, percent, 6_000.0), 6_000.0)
                t += 5_000
            }
        }
        val progress = learner.progress(sample(t, 90, 6_000.0))
        assertTrue("coverage=${progress.coverage}", progress.coverage > 0.6)
        assertTrue(progress.isCalibrated)
        assertTrue(progress.confidence > 0.5)
        assertEquals(20, progress.percentLow)
        assertEquals(90, progress.percentHigh)
    }

    @Test
    fun `discharge readings feed the consumption baseline`() {
        val learner = ChargeProfileLearner()
        repeat(5) { learner.onSample(sample(it * 5_000L, 70, -600.0, status = 3), -600.0) }
        val profile = learner.snapshot()
        val band = profile.bands.values.single()
        assertEquals(-600, band.dischargeMa)
        assertEquals(5, band.dischargeSamples)
    }

    @Test
    fun `noise and missing current teach nothing`() {
        val learner = ChargeProfileLearner()
        learner.onSample(sample(0, 50, null), null)
        learner.onSample(sample(1_000, 50, 3.0), 3.0)
        assertTrue(learner.snapshot().bands.isEmpty())
        assertEquals(CalibrationProgress.EMPTY, learner.progress(null))
    }

    @Test
    fun `profile encodes and decodes losslessly`() {
        val learner = ChargeProfileLearner()
        var t = 0L
        for (percent in 30..80) {
            learner.onSample(sample(t, percent, 5_000.0, powerMax = 33, quickChargeType = 2), 5_000.0)
            t += 5_000
        }
        repeat(4) { learner.onSample(sample(t, 70, -450.0, status = 3), -450.0) }

        val encoded = learner.snapshot().encode()
        val decoded = LearnedBatteryProfile.decode(encoded)
        // Charging and discharging are learned per charger band, so there are two entries here;
        // the charged one is the one that carries the measured curve.
        val original = learner.snapshot().bands.values.single { it.ccRateMa > 0 }
        val restored = decoded.bands[original.band.key()]!!
        assertEquals(learner.snapshot().bands.size, decoded.bands.size)
        assertEquals(original.ccRateMa, restored.ccRateMa)
        assertEquals(original.capacityMah, restored.capacityMah)
        assertEquals(original.coverageBits, restored.coverageBits)
        assertEquals(original.coverageBitsHigh, restored.coverageBitsHigh)
        assertEquals(original.dischargeMa, restored.dischargeMa)
    }

    @Test
    fun `restoring continues a calibration instead of restarting it`() {
        val first = ChargeProfileLearner()
        var t = 0L
        for (percent in 30..60) {
            first.onSample(sample(t, percent, 7_000.0), 7_000.0)
            t += 5_000
        }
        val saved = first.snapshot().encode()

        val second = ChargeProfileLearner()
        second.restore(LearnedBatteryProfile.decode(saved))
        val before = second.progress(sample(t, 60, 7_000.0))
        assertTrue(before.samples > 0)
        assertEquals(7_000, before.ccRateMa)
        // New samples keep improving it rather than wiping the history.
        second.onSample(sample(t, 61, 7_000.0), 7_000.0)
        assertEquals(before.samples + 1, second.progress(sample(t, 61, 7_000.0)).samples)
    }

    @Test
    fun `malformed stored profiles are ignored rather than crashing`() {
        assertEquals(LearnedBatteryProfile.EMPTY, LearnedBatteryProfile.decode(null))
        assertEquals(LearnedBatteryProfile.EMPTY, LearnedBatteryProfile.decode(""))
        assertEquals(LearnedBatteryProfile.EMPTY, LearnedBatteryProfile.decode("garbage"))
        assertEquals(LearnedBatteryProfile.EMPTY, LearnedBatteryProfile.decode("profile;9;5000"))
        val valid = LearnedBatteryProfile(
            bands = mapOf("WIRED|60|3" to learnedBand("WIRED|60|3")),
            deviceCapacityMah = 5_000
        )
        val decoded = LearnedBatteryProfile.decode(valid.encode())
        assertEquals(5_000, decoded.deviceCapacityMah)
        assertNotNull(decoded.bands["WIRED|60|3"])
    }


    @Test
    fun `a drain-only history still persists its consumption baseline`() {
        val learner = ChargeProfileLearner()
        repeat(6) { learner.onSample(sample(it * 5_000L, 70, -550.0, status = 3, plugged = 0), -550.0) }
        val encoded = learner.snapshot().encode()
        val decoded = LearnedBatteryProfile.decode(encoded)
        val band = decoded.bands.values.single()
        assertEquals(-550, band.dischargeMa)
        assertEquals(6, band.dischargeSamples)
        assertEquals(0, band.ccRateMa)
    }

    @Test
    fun `restored profile keeps its measured capacity for the estimator`() {
        val learner = ChargeProfileLearner()
        repeat(3) { learner.onSample(sample(it * 5_000L, 50, 5_000.0, capacityMah = 4_700), 5_000.0) }
        val decoded = LearnedBatteryProfile.decode(learner.snapshot().encode())
        assertEquals(4_700, decoded.deviceCapacityMah)

        val estimator = BatteryPercentEstimator()
        estimator.learnedProfile = decoded
        estimator.update(sample(0, 50, 5_000.0, capacityMah = 4_700))
        assertEquals(4_700, estimator.resolvedCapacityMah())
    }

    @Test
    fun `session averages the pack current it saw`() {
        val tracker = LiveSessionTracker(capacityMah = 5_000)
        tracker.onReading(0, 40.0, BatteryDirection.CHARGING, ChargingSource.WIRED, 44, 4_000.0)
        tracker.onReading(60_000, 42.0, BatteryDirection.CHARGING, ChargingSource.WIRED, 44, 4_200.0)
        val closed = tracker.onReading(120_000, 43.0, BatteryDirection.DISCHARGING, null, null, -600.0)!!
        // Both charge readings are averaged; the discharge sample belongs to the next session.
        assertEquals(4_100.0, closed.averageCurrentMa!!, 0.5)
        assertEquals(SessionKind.CHARGE, closed.kind)
    }

    private fun learnedBand(key: String) = LearnedBandProfile(
        band = ChargerBand.decodeKey(key)!!,
        ccRateMa = 9_000,
        cvRateMa = 5_400,
        cvStartPercent = 90,
        capacityMah = 5_000,
        samples = 40,
        dischargeMa = -500,
        dischargeSamples = 10,
        percentLow = 20,
        percentHigh = 95,
        coverageBits = Long.MAX_VALUE,
        coverageBitsHigh = (1L shl 31) - 1,
        updatedAtMs = 1_000
    )

    // --- estimation accuracy ---------------------------------------------------

    private fun estimateError(learner: ChargeProfileLearner?, trueCcMa: Int, trueCvMa: Int): Double {
        val cap = 5_000
        val rates = XiaomiChargeRates(trueCcMa, trueCvMa)
        val start = 30
        val fullMs = rates.remainingMillis(cap, start.toDouble())
        val sampleStepMs = 30_000L
        val estimator = BatteryPercentEstimator()
        learner?.let { estimator.learnedProfile = it.snapshot() }
        var t = 0L
        var worst = 0.0
        while (t <= fullMs) {
            val elapsedShare = t.toDouble() / fullMs
            val truePercent = start + (100 - start) * elapsedShare
            val raw = truePercent.toInt()
            // A pack that is weaker than the Xiaomi table predicts: only the learner knows.
            val read = estimator.update(
                BatterySample(
                    timestampMs = t,
                    rawPercent = raw,
                    chargeCounterMicroampHours = null,
                    currentMa = null,
                    voltageMillivolts = 3_900,
                    status = if (raw >= 100) 5 else 2,
                    plugged = 1,
                    powerMaxWatts = 67,
                    quickChargeType = 3,
                    designCapacityMah = cap
                )
            )
            if (t > 0 && raw < 100) worst = maxOf(worst, kotlin.math.abs((read?.percent ?: 0.0) - truePercent))
            t += sampleStepMs
        }
        return worst
    }

    @Test
    fun `a calibrated device tracks a weak pack better than the stock table`() {
        // This pack delivers 6 A instead of the tabulated 9 A, and tapers to 5.4 A.
        val learner = ChargeProfileLearner()
        var t = 0L
        for (percent in 25..95) {
            repeat(2) {
                learner.onSample(sample(t, percent, 6_000.0), 6_000.0)
                t += 5_000
            }
        }
        val uncalibrated = estimateError(null, 6_000, 5_400)
        val calibrated = estimateError(learner, 6_000, 5_400)
        assertTrue("calibrated=$calibrated uncalibrated=$uncalibrated", calibrated <= uncalibrated)
    }

    @Test
    fun `voltage anchors are learned from plugged and unplugged readings alike`() {
        val learner = ChargeProfileLearner()

        fun reading(percent: Int, millivolts: Int, plugged: Int) = BatterySample(
            timestampMs = 0,
            rawPercent = percent,
            currentMa = null,
            voltageMillivolts = millivolts,
            status = if (plugged != 0) 2 else 3,
            plugged = plugged,
            designCapacityMah = 5_000
        )

        // Full on the charger, then the same level once it is unplugged.
        learner.observeVoltage(reading(100, 4_480, plugged = 1))
        learner.observeVoltage(reading(100, 4_320, plugged = 0))
        // Bottom of the range, resting.
        learner.observeVoltage(reading(1, 3_440, plugged = 0))

        val anchors = learner.voltageAnchors
        assertEquals(4_480.0 / 1000, anchors.chargingFullVolts, 0.001)
        assertEquals(4_320.0 / 1000, anchors.restingFullVolts, 0.001)
        assertEquals(3_440.0 / 1000, anchors.restingEmptyVolts, 0.001)
        assertEquals(0.16, anchors.restingSagVolts, 0.001)

        // A restart resumes from the stored configuration instead of starting over.
        val resumed = ChargeProfileLearner()
        resumed.configuration = BatteryConfiguration.DEFAULT.withVoltageAnchors(anchors)
        assertEquals(anchors.restingEmptyVolts, resumed.voltageAnchors.restingEmptyVolts, 0.001)
    }
}
