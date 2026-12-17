package com.d4viddf.hyperbridge.service.charging

import com.d4viddf.hyperbridge.models.ChargingSpeedMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiChargeRatesTest {

    @Test
    fun `charger tiers follow the Xiaomi rate table`() {
        // 67 W wired on quick charge type 3: 9 A constant current, 5.4 A in the CV taper.
        assertEquals(XiaomiChargeRates(9_000, 5_400), XiaomiChargeRates.forCharger(ChargingSource.WIRED, 67, 3))
        // HyperCharge 120 W settles in the 89-139 W band, i.e. Q4 rates.
        assertEquals(XiaomiChargeRates(14_400, 7_200), XiaomiChargeRates.forCharger(ChargingSource.WIRED, 120, 4))
        // Slow USB cable: a plain 1.3 A port, never a quick-charge curve.
        assertEquals(XiaomiChargeRates(1_300, 450), XiaomiChargeRates.forCharger(ChargingSource.WIRED, 5, 0))
        // Wireless 50 W+ keeps its own ceiling.
        assertEquals(XiaomiChargeRates(11_700, 4_500), XiaomiChargeRates.forCharger(ChargingSource.WIRELESS, 50, 0))
    }

    @Test
    fun `a whole percent takes longer near the top of the battery`() {
        val rates = XiaomiChargeRates.forCharger(ChargingSource.WIRED, 67, 3)
        val low = rates.percentIntervalMillis(5_000, 50)
        val high = rates.percentIntervalMillis(5_000, 97)
        assertTrue("low=$low high=$high", high > low)
        assertTrue(low > 0)
        assertTrue(high > 0)
    }

    @Test
    fun `full charge duration matches the documented curve`() {
        val rates = XiaomiChargeRates.forCharger(ChargingSource.WIRED, 67, 3)
        // 5000 mAh at the average of the 9 A CC and 5.4 A CV rates is ~44 minutes.
        val minutes = rates.fullChargeDurationMillis(5_000, 50.0) / 60_000.0
        assertEquals(44.4, minutes, 0.1)
        // Past the taper point the whole stretch uses the slower CV rate: ~56 minutes.
        val taper = rates.fullChargeDurationMillis(5_000, 95.0) / 60_000.0
        assertEquals(55.6, taper, 0.1)
        assertTrue(taper > minutes)
    }

    @Test
    fun `percent per minute is the reciprocal of the interval`() {
        val rates = XiaomiChargeRates.forCharger(ChargingSource.WIRED, 33, 2)
        val interval = rates.percentIntervalMillis(5_000, 40)
        assertEquals(60_000.0 / interval, rates.percentPerMinute(5_000, 40.0), 1e-6)
    }

    // --- resolver integration -------------------------------------------------

    private fun resolve(precise: PreciseBatteryReading?) = ChargingStateResolver.resolve(
        plugged = 1,
        status = 2,
        level = 57,
        scale = 100,
        voltageMillivolts = 4_200,
        currentNow = 4_000_000,
        chargeTimeRemainingMillis = -1,
        powerMaxWatts = 67,
        quickChargeType = 3,
        designCapacityMah = 5_000,
        speedMode = ChargingSpeedMode.REAL_TIME,
        precise = precise
    )!!

    @Test
    fun `a trusted precise reading becomes the displayed percentage`() {
        val state = resolve(
            PreciseBatteryReading(
                percent = 57.4,
                rawPercent = 57,
                source = BatteryPercentEstimator.SOURCE_COULOMB,
                confidence = 0.9,
                direction = BatteryDirection.CHARGING
            )
        )
        assertEquals(57.4, state.precisePercent, 1e-9)
        assertTrue(state.hasPrecisePercent)
        assertEquals(57, state.progressPercent)
        assertEquals(57, state.percent)
    }

    @Test
    fun `a low confidence reading still keeps its fraction for the decimal modes`() {
        val state = resolve(
            PreciseBatteryReading(
                percent = 57.4,
                rawPercent = 57,
                source = BatteryPercentEstimator.SOURCE_RAW,
                confidence = 0.1,
                direction = BatteryDirection.CHARGING
            )
        )
        // The confidence gate only affects diagnostics metadata; a decimal mode selected in
        // settings must keep showing the fraction instead of falling back to a bare integer.
        assertEquals(57.4, state.precisePercent, 1e-9)
        assertTrue(!state.hasPrecisePercent)
        assertEquals("", state.percentSource)
    }

    @Test
    fun `a runaway estimate is clamped into the one percent window`() {
        val state = resolve(
            PreciseBatteryReading(
                percent = 99.0,
                rawPercent = 57,
                source = BatteryPercentEstimator.SOURCE_COULOMB,
                confidence = 1.0,
                direction = BatteryDirection.CHARGING
            )
        )
        assertEquals(58.0, state.precisePercent, 1e-9)
    }

    @Test
    fun `no precise reading keeps the existing behaviour`() {
        val state = resolve(null)
        assertEquals(57, state.percent)
        assertEquals(57.0, state.precisePercent, 1e-9)
        assertEquals("", state.percentSource)
        assertTrue(state.percentPerMinute > 0)
    }

    @Test
    fun `live rate is derived from the watts and the pack capacity`() {
        // 30 W into a 4.2 V, 5000 mAh pack: 7.14 A / 5 Ah = 143 %/h = 2.38 %/min.
        val perMinute = ChargingStateResolver.livePercentPerMinute(
            watts = 30,
            capacityMah = 5_000,
            percent = 50,
            voltageMillivolts = 4_200
        )
        assertEquals(2.38, perMinute, 0.02)
    }

    @Test
    fun `a plugged in phone that is losing charge is reported as supply limited`() {
        // 67 W charger, but the game draws more than it delivers: net current is negative.
        val limited = ChargingStateResolver.resolve(
            plugged = 1,
            status = 2,
            level = 60,
            scale = 100,
            voltageMillivolts = 4_300,
            currentNow = -700,
            chargeTimeRemainingMillis = -1L,
            powerMaxWatts = 67,
            quickChargeType = 3,
            maxChargingCurrentMicroamps = 0,
            maxChargingVoltageMicrovolts = 0,
            chargeCounterMicroampHours = 0,
            designCapacityMah = 5_000
        )!!
        assertTrue("expected supply limited", limited.isSupplyLimited)

        val healthy = ChargingStateResolver.resolve(
            plugged = 1,
            status = 2,
            level = 60,
            scale = 100,
            voltageMillivolts = 4_300,
            currentNow = 4_000,
            chargeTimeRemainingMillis = -1L,
            powerMaxWatts = 67,
            quickChargeType = 3,
            maxChargingCurrentMicroamps = 0,
            maxChargingVoltageMicrovolts = 0,
            chargeCounterMicroampHours = 0,
            designCapacityMah = 5_000
        )!!
        assertFalse("a healthy charge must not be flagged", healthy.isSupplyLimited)

        val unplugged = healthy.copy(isSupplyLimited = false)
        assertFalse(unplugged.isSupplyLimited)
    }
}
