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
    fun `series cells multiply voltage and parallel strings do not`() {
        val single = BatteryConfiguration(seriesCells = 1, parallelStrings = 1)
        val doubleSeries = single.copy(seriesCells = 2)
        val doubleParallel = single.copy(parallelStrings = 2)

        assertEquals(4.5, BatteryVoltageModel.of(single).fullVolts, 0.01)
        assertEquals(9.0, BatteryVoltageModel.of(doubleSeries).fullVolts, 0.01)
        assertEquals(4.5, BatteryVoltageModel.of(doubleParallel).fullVolts, 0.01)
    }

    @Test
    fun `the live rate uses the modelled voltage not a fixed constant`() {
        val atFull = ChargingStateResolver.livePercentPerMinute(
            watts = 30, capacityMah = 5_000, percent = 100, voltageMillivolts = 0
        )
        val atEmpty = ChargingStateResolver.livePercentPerMinute(
            watts = 30, capacityMah = 5_000, percent = 0, voltageMillivolts = 0
        )
        // Same wattage into a higher voltage is fewer amps, so a full pack fills more slowly.
        assertTrue("rate should differ: $atFull vs $atEmpty", atFull != atEmpty)
        assertTrue("full ($atFull) should be slower than empty ($atEmpty)", atFull < atEmpty)
    }
}
