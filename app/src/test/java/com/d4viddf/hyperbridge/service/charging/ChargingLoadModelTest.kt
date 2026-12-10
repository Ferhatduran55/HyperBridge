package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingLoadModelTest {

    private fun learned(charger: Double, net: Double, times: Int = 60): ChargingLoadModel {
        var model = ChargingLoadModel()
        repeat(times) { model = model.observe(charger, net) }
        return model
    }

    @Test
    fun `the phone's own draw is the difference between input and what reaches the pack`() {
        // 67 W in, 45 W into the pack: the phone kept 22 W.
        val model = learned(charger = 67.0, net = 45.0)
        assertTrue(model.isMeasured)
        assertEquals(22.0, model.drawWatts, 0.5)
        assertEquals(45.0, model.netWatts(67.0), 0.5)
    }

    @Test
    fun `a busy phone on the same charger delivers far less to the pack`() {
        val idle = learned(67.0, 45.0)
        val gaming = learned(67.0, 12.0)
        assertTrue(
            "gaming (${gaming.netWatts(67.0)}) should be slower than idle (${idle.netWatts(67.0)})",
            gaming.netWatts(67.0) < idle.netWatts(67.0)
        )
        // Exponential smoothing converges towards 55 W over the samples; the point is that it is
        // far above the idle draw, not that it lands exactly on the first reading.
        assertTrue("draw was ${gaming.drawWatts}", gaming.drawWatts > 40.0)
    }

    @Test
    fun `a slow small charger is not reported as delivering nothing`() {
        // A phone drawing more than a weak charger supplies: the floor keeps the figure sane.
        val model = learned(10.0, 9.0, times = 5)
        assertTrue(model.netWatts(10.0) >= 10.0 * 0.25)
    }

    @Test
    fun `impossible readings are ignored instead of smoothed in`() {
        val base = learned(67.0, 45.0)
        // Net above input cannot happen; neither can a 2 W "charger".
        assertEquals(base, base.observe(67.0, 80.0))
        assertEquals(base, base.observe(2.0, 1.0))
        assertEquals(base, base.observe(67.0, 0.0))
    }

    @Test
    fun `one measurement is not a calibration`() {
        val single = ChargingLoadModel().observe(67.0, 45.0)
        assertFalse(single.isMeasured)
        assertTrue(learned(67.0, 45.0).isMeasured)
    }

    @Test
    fun `the load fraction is capped so a noisy reading cannot claim everything`() {
        val model = learned(67.0, 1.0)
        assertEquals(ChargingLoadModel.MAX_LOAD_FRACTION, model.loadFraction(67.0), 0.001)
    }

    @Test
    fun `the prior is used only before anything is measured`() {
        val light = ChargingLoadModel.of(BatteryConfiguration(usageProfile = UsageProfile.LIGHT), ChargingLoadModel())
        val heavy = ChargingLoadModel.of(BatteryConfiguration(usageProfile = UsageProfile.HEAVY), ChargingLoadModel())
        assertTrue(heavy.drawWatts > light.drawWatts)

        val measured = learned(67.0, 45.0)
        assertEquals(measured, ChargingLoadModel.of(BatteryConfiguration(), measured))
    }

    @Test
    fun `the model survives a round trip`() {
        val model = learned(67.0, 45.0)
        val decoded = ChargingLoadModel.decode(model.encode())
        assertEquals(model.drawWatts, decoded.drawWatts, 0.01)
        assertEquals(model.samples, decoded.samples)
        assertEquals(ChargingLoadModel.DEFAULT, ChargingLoadModel.decode("nonsense"))
    }
}
