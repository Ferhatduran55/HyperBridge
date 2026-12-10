package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingPerformancePlanTest {

    @Test
    fun `the default plan adds no work at all`() {
        assertFalse(ChargingPerformancePlan.DEFAULT.pollingEnabled)
        assertEquals(0L, ChargingPerformancePlan.DEFAULT.pollIntervalMs)
        assertEquals(ChargingPerformancePlan.SYSTEM, ChargingPerformancePlan.DEFAULT)
    }

    @Test
    fun `faster plans poll faster`() {
        assertEquals(1_000L, ChargingPerformancePlan.BALANCED.pollIntervalMs)
        assertEquals(250L, ChargingPerformancePlan.PRECISE.pollIntervalMs)
        assertTrue(ChargingPerformancePlan.BALANCED.pollingEnabled)
        assertTrue(
            ChargingPerformancePlan.PRECISE.pollIntervalMs < ChargingPerformancePlan.BALANCED.pollIntervalMs
        )
    }

    @Test
    fun `unknown stored values fall back to the system plan`() {
        assertEquals(ChargingPerformancePlan.SYSTEM, ChargingPerformancePlan.fromName(null))
        assertEquals(ChargingPerformancePlan.SYSTEM, ChargingPerformancePlan.fromName(""))
        assertEquals(ChargingPerformancePlan.SYSTEM, ChargingPerformancePlan.fromName("turbo"))
        assertEquals(ChargingPerformancePlan.PRECISE, ChargingPerformancePlan.fromName("precise"))
    }

    @Test
    fun `the plan cannot ask for work while the feature is off`() {
        // The controller only starts its loop when island or statistics are enabled; the default
        // plan additionally asks for zero polling, so "off" and "default" both cost nothing.
        ChargingPerformancePlan.entries.forEach { plan ->
            if (!plan.pollingEnabled) {
                assertEquals(0L, plan.pollIntervalMs)
            } else {
                assertTrue("${plan.name} must declare a positive interval", plan.pollIntervalMs > 0)
            }
        }
    }
}
