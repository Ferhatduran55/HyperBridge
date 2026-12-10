package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryConfigurationTest {

    @Test
    fun `configuration round trips through its stored form`() {
        val config = BatteryConfiguration(
            capacityMah = 5_400,
            parallelStrings = 2,
            seriesCells = 1,
            ratedCapacityMah = 6_000,
            usageProfile = UsageProfile.HEAVY,
            configured = true,
            chargeCycles = 214
        )
        val decoded = BatteryConfiguration.decode(BatteryConfiguration.encode(config))
        assertEquals(config, decoded)
    }

    @Test
    fun `the entered capacity is the pack total and cells only change the voltage`() {
        val single = BatteryConfiguration(capacityMah = 5_000)
        assertEquals(5_000, single.effectiveCapacityMah)
        assertEquals(3.85, single.nominalPackVolts, 0.001)

        // A 2S2P pack still holds the 5000 mAh the phone reports; series cells double the volts
        // and parallel strings split that capacity between the cells.
        val doubled = single.copy(parallelStrings = 2, seriesCells = 2)
        assertEquals(5_000, doubled.effectiveCapacityMah)
        assertEquals(7.7, doubled.nominalPackVolts, 0.001)
        assertEquals(2_500, doubled.capacityPerCellMah)
    }

    @Test
    fun `health compares measured capacity against the rated figure`() {
        val config = BatteryConfiguration(capacityMah = 4_000, ratedCapacityMah = 5_000)
        assertEquals(0.8, config.health(measuredCapacityMah = 4_000)!!, 0.001)
        assertNull(config.health(measuredCapacityMah = null))
        assertNull(config.health(measuredCapacityMah = 12))
    }

    @Test
    fun `milliampsForPercent uses the real capacity`() {
        val config = BatteryConfiguration(capacityMah = 5_000)
        assertEquals(1_000.0, config.milliampsForPercent(20.0), 0.001)
    }

    @Test
    fun `garbage and legacy values fall back instead of crashing`() {
        assertEquals(BatteryConfiguration.DEFAULT, BatteryConfiguration.decode(null))
        assertEquals(BatteryConfiguration.DEFAULT, BatteryConfiguration.decode(""))
        assertEquals(BatteryConfiguration.DEFAULT, BatteryConfiguration.decode("nonsense"))
        val partial = BatteryConfiguration.decode("cfg;1;cap=9999999")
        assertEquals(BatteryConfiguration.MAX_CAPACITY_MAH, partial.capacityMah)
        assertFalse(partial.configured)
    }

    @Test
    fun `a heavy usage profile demands more evidence before a band is trusted`() {
        val band = LearnedBandProfile(
            band = ChargerBand(ChargingSource.WIRED, 60, 3),
            ccRateMa = 5_000,
            cvRateMa = 3_000,
            cvStartPercent = 90,
            capacityMah = 5_000,
            samples = 24,
            dischargeMa = -400,
            dischargeSamples = 10,
            percentLow = 20,
            percentHigh = 95,
            coverageBits = -1L,
            coverageBitsHigh = -1L,
            updatedAtMs = 1L,
            minSamplesForProfile = UsageProfile.HEAVY.minSamplesForTrust
        )
        assertFalse("24 samples is not enough for a heavy-use phone", band.isUsable)
        assertTrue(band.copy(samples = 40).isUsable)
    }

    @Test
    fun `the learner adopts the confirmed capacity and usage threshold`() {
        val learner = ChargeProfileLearner()
        learner.configuration = BatteryConfiguration(
            capacityMah = 4_800,
            parallelStrings = 1,
            usageProfile = UsageProfile.LIGHT,
            configured = true
        )
        // The system's rounded design figure must not override what the user confirmed.
        learner.onSample(
            BatterySample(0, 50, null, 4_000.0, 4_300, 2, 1, 67, 3, designCapacityMah = 5_000),
            4_000.0
        )
        assertEquals(4_800, learner.snapshot().deviceCapacityMah)
        assertEquals(
            UsageProfile.LIGHT.minSamplesForTrust,
            learner.snapshot().bands.values.first().minSamplesForProfile
        )
    }
}
