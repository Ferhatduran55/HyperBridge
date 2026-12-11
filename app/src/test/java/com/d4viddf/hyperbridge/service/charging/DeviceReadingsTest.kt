package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceReadingsTest {

    @Test
    fun `the kernel current unit is detected from its magnitude`() {
        // A phone drawing 1.8 A reports microamps on most kernels, milliamps on some.
        assertEquals("µA", DeviceReadings.currentUnitFor(-1_800_000))
        assertEquals("mA", DeviceReadings.currentUnitFor(-1_800))
        // Microamp readings while idling are still microamps: 120 mA is 120000 µA.
        assertEquals("µA", DeviceReadings.currentUnitFor(120_000))
        assertEquals("mA", DeviceReadings.currentUnitFor(120))
        // Nothing reported, nothing claimed.
        assertEquals("", DeviceReadings.currentUnitFor(0))
        assertEquals("", DeviceReadings.currentUnitFor(null))
    }

    @Test
    fun `the power model summary joins the platform constants`() {
        val readings = DeviceReadings(
            powerProfileConstants = listOf("cpu.active" to 249_000, "wifi.on" to 642_000)
        )
        assertEquals("249000, 642000", readings.powerProfileSummary)
    }

    @Test
    fun `anchors are only claimed once something was measured`() {
        assertTrue(!DeviceReadings().hasVoltageAnchors)
        assertTrue(DeviceReadings(emptyVolts = 3.44).hasVoltageAnchors)
        assertTrue(DeviceReadings(fullVolts = 4.31).hasVoltageAnchors)
    }
}
