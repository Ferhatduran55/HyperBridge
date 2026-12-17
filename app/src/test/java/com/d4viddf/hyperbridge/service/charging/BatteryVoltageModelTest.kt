package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryVoltageModelTest {

    private val model = BatteryVoltageModel.PHONE_LITHIUM

    @Test
    fun `the curve hits the real endpoints of the pack`() {
        assertEquals(3.6, model.expectedVolts(0.0), 0.01)
        assertEquals(3.9, model.expectedVolts(50.0), 0.01)
        assertEquals(4.5, model.expectedVolts(100.0), 0.01)
    }

    @Test
    fun `voltage rises monotonically across the whole range`() {
        var previous = -1.0
        for (percent in 0..100) {
            val volts = model.expectedVolts(percent.toDouble())
            assertTrue("dropped at $percent%: $volts after $previous", volts >= previous)
            previous = volts
        }
    }

    @Test
    fun `the middle of the curve stays flat while the ends bend`() {
        // A raw linear model would move 0.009 V per percent everywhere. A real cell barely
        // moves between 40% and 60% and moves a lot near empty.
        val middle = model.expectedVolts(60.0) - model.expectedVolts(40.0)
        val foot = model.expectedVolts(10.0) - model.expectedVolts(0.0)
        assertTrue("middle ($middle) should move less per 20% than the foot ($foot)", middle < foot)
    }

    @Test
    fun `voltage inverts back to the same state of charge exactly`() {
        for (percent in 0..100) {
            val soc = model.stateOfCharge(model.expectedVolts(percent.toDouble()))!!
            assertEquals(percent.toDouble(), soc * 100, 0.5)
        }
    }

    @Test
    fun `an implausible voltage is rejected rather than used`() {
        assertNull(model.plausibleVolts(9.9))
        assertNull(model.plausibleVolts(0.0))
        assertEquals(4.2, model.plausibleVolts(4.2)!!, 0.001)
        assertEquals(4.2, model.plausibleVolts(4200.0)!!, 0.001)
    }

    @Test
    fun `measured anchors replace the generic cell assumptions`() {
        // This phone reports 3.42 V empty and 4.31 V full: nothing like a 1S 3.6/4.5 assumption.
        val anchors = VoltageAnchors(
            restingEmptyVolts = 3.42,
            restingFullVolts = 4.31,
            chargingFullVolts = 4.48,
            settledFullVolts = 4.31,
            samples = 20
        )
        val model = BatteryVoltageModel.of(BatteryConfiguration(capacityMah = 15_000), anchors)

        assertTrue(model.isDeviceCalibrated)
        assertEquals(3.42, model.expectedVolts(0.0), 0.001)
        assertEquals(4.31, model.expectedVolts(100.0), 0.001)
        assertEquals((3.42 + 4.31) / 2.0, model.expectedVolts(50.0), 0.01)
        // A curve that is right for one phone would be wrong for this one: 4.5 V is above its
        // own full-charge resting voltage.
        assertTrue(model.expectedVolts(100.0) < 4.5)
    }

    @Test
    fun `the charging voltage is recorded separately from the resting one`() {
        var anchors = VoltageAnchors.EMPTY
        // Full on the charger: 4.48 V.
        anchors = anchors.observe(4.48, percent = 100, charging = true)
        anchors = anchors.observe(4.48, percent = 100, charging = true)
        // Unplugged, it settles lower — exactly the offset the user describes.
        anchors = anchors.observe(4.31, percent = 100, charging = false)

        assertEquals(4.48, anchors.chargingFullVolts, 0.001)
        assertEquals(4.31, anchors.restingFullVolts, 0.001)
        assertEquals(0.17, anchors.restingSagVolts, 0.001)

        // The resting curve uses the measured pair; the sag is reported, not silently folded in.
        val model = BatteryVoltageModel.of(BatteryConfiguration(), anchors)
        assertEquals(4.31, model.expectedVolts(100.0), 0.001)
        // Still on the charger mid-pack, the curve sits one sag higher than at rest.
        assertEquals(model.expectedVolts(50.0) - 0.17 * 0.5, model.restingVolts(50.0), 0.01)
    }

    @Test
    fun `a charging reading never moves the resting anchors`() {
        val resting = VoltageAnchors(
            restingEmptyVolts = 3.45,
            restingFullVolts = 4.30,
            samples = 4
        )
        val onCharger = resting.observe(4.47, percent = 100, charging = true)
        assertEquals(4.30, onCharger.restingFullVolts, 0.001)
        assertEquals(4.47, onCharger.chargingFullVolts, 0.001)
    }

    @Test
    fun `anchors round trip through their stored form`() {
        val anchors = VoltageAnchors(3.41, 4.29, 4.51, 4.29, 9)
        assertEquals(anchors, VoltageAnchors.decode(anchors.encode()))
        assertEquals(VoltageAnchors.EMPTY, VoltageAnchors.decode(null))
    }

    @Test
    fun `without a reading the live rate falls back to the curve, never to a guessed voltage`() {
        // No voltage was reported and no watts are known: the CC/CV table answers instead of a
        // fabricated pack voltage that could be wrong for this hardware.
        val withVolts = ChargingStateResolver.livePercentPerMinute(
            watts = 30, capacityMah = 5_000, percent = 50, voltageMillivolts = 4_000
        )
        val withoutVolts = ChargingStateResolver.livePercentPerMinute(
            watts = 30, capacityMah = 5_000, percent = 50, voltageMillivolts = 0
        )
        assertTrue("measured volts should be used: $withVolts", withVolts > 0.0)
        assertTrue("table fallback should be used: $withoutVolts", withoutVolts > 0.0)
        assertTrue(withVolts != withoutVolts)
    }
}
