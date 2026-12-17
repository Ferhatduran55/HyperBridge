package com.d4viddf.hyperbridge.service.charging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryStatsTest {

    private fun session(
        kind: SessionKind,
        startPercent: Double,
        endPercent: Double,
        durationMs: Long,
        peakWatts: Int? = null,
        capacityMah: Int = 5_000
    ) = BatterySession(
        kind = kind,
        startedAtMs = 1_000_000,
        endedAtMs = 1_000_000 + durationMs,
        startPercent = startPercent,
        endPercent = endPercent,
        peakPercent = maxOf(startPercent, endPercent),
        source = if (kind == SessionKind.CHARGE) ChargingSource.WIRED else null,
        peakWatts = peakWatts,
        capacityMah = capacityMah
    )

    @Test
    fun `energy follows the percentage and the design capacity`() {
        val s = session(SessionKind.CHARGE, 20.0, 70.0, 30 * 60_000L)
        assertEquals(50.0, s.deltaPercent, 1e-9)
        // 5000 mAh · 50% = 2500 mAh, at the modelled voltage halfway through the session
        // (45%, where the curve sits at 3.897 V) rather than a fixed 3.85 V => 9.7425 Wh.
        assertEquals(9.7425, s.energyWh, 0.01)
        // Average power over the half hour follows the same energy figure.
        assertEquals(19.485, s.averageWatts!!, 0.05)
    }

    @Test
    fun `sub-minute sessions are ignored by the aggregator`() {
        val summary = BatteryStatsAggregator.summarize(
            listOf(
                session(SessionKind.CHARGE, 40.0, 40.5, 20_000L),
                session(SessionKind.CHARGE, 40.0, 60.0, 20 * 60_000L, peakWatts = 49)
            )
        )
        assertEquals(1, summary.chargeCount)
        assertEquals(20.0, summary.chargedPercent, 1e-9)
        assertEquals(49, summary.fastestChargeWatts)
    }

    @Test
    fun `summaries add charge and discharge halves separately`() {
        val summary = BatteryStatsAggregator.summarize(
            listOf(
                session(SessionKind.CHARGE, 20.0, 80.0, 40 * 60_000L, peakWatts = 67),
                session(SessionKind.DISCHARGE, 80.0, 55.0, 3 * 60 * 60_000L)
            )
        )
        assertEquals(60.0, summary.chargedPercent, 1e-9)
        assertEquals(25.0, summary.dischargedPercent, 1e-9)
        assertEquals(1, summary.chargeCount)
        assertEquals(1, summary.dischargeCount)
        assertNotNull(summary.averageDrawWatts)
        assertTrue(summary.averageChargeWatts!! > 0)
    }

    @Test
    fun `percent per hour reflects the session rate`() {
        val s = session(SessionKind.CHARGE, 20.0, 80.0, 2 * 60 * 60_000L)
        assertEquals(30.0, s.percentPerHour!!, 1e-6)
        // From 80% at 30%/h there are 20% / 30%-per-hour = 40 minutes left to full.
        assertEquals(40, s.minutesToFull(80.0))
    }

    @Test
    fun `only charge sessions can project a time to full`() {
        assertNull(session(SessionKind.DISCHARGE, 80.0, 40.0, 60 * 60_000L).minutesToFull(40.0))
        assertNull(session(SessionKind.CHARGE, 20.0, 80.0, 20_000L).minutesToFull(80.0))
    }

    @Test
    fun `tracker opens a charge session and closes it on unplug`() {
        val tracker = LiveSessionTracker(capacityMah = 5_000)
        tracker.onReading(1_000, 40.0, BatteryDirection.CHARGING, ChargingSource.WIRED, 44)
        tracker.onReading(61_000, 42.5, BatteryDirection.CHARGING, ChargingSource.WIRED, 51)
        val closed = tracker.onReading(121_000, 45.0, BatteryDirection.DISCHARGING)!!
        assertEquals(SessionKind.CHARGE, closed.kind)
        assertEquals(40.0, closed.startPercent, 1e-9)
        // The charge stretch ends on the last reading taken while still charging.
        assertEquals(42.5, closed.endPercent, 1e-9)
        assertEquals(120_000L, closed.durationMs)
        assertEquals(51, closed.peakWatts)
        assertEquals(SessionKind.DISCHARGE, tracker.activeKind)
    }

    @Test
    fun `a long gap closes the session instead of merging unrelated stretches`() {
        val tracker = LiveSessionTracker()
        tracker.onReading(0, 50.0, BatteryDirection.CHARGING, ChargingSource.WIRED, 33)
        val closed = tracker.onReading(
            LiveSessionTracker.MAX_IDLE_GAP_MS + 60_000,
            54.0,
            BatteryDirection.CHARGING,
            ChargingSource.WIRED,
            33
        )!!
        assertEquals(0L, closed.startedAtMs)
        assertTrue(closed.endedAtMs <= LiveSessionTracker.MAX_IDLE_GAP_MS)
        // A new session is already open for the continued stretch.
        assertEquals(SessionKind.CHARGE, tracker.activeKind)
    }

    @Test
    fun `finish closes an open session once`() {
        val tracker = LiveSessionTracker()
        tracker.onReading(0, 10.0, BatteryDirection.DISCHARGING)
        tracker.onReading(60_000, 9.0, BatteryDirection.DISCHARGING)
        assertNotNull(tracker.finish(90_000))
        assertNull(tracker.finish(120_000))
        assertNull(tracker.activeKind)
    }

    @Test
    fun `empty input aggregates to empty instead of throwing`() {
        val summary = BatteryStatsAggregator.summarize(emptyList())
        assertEquals(0, summary.chargeCount)
        assertEquals(0.0, summary.totalEnergyWh, 1e-9)
        assertNull(summary.averageChargeWatts)
    }

    @Test
    fun `percent number shows the requested number of decimals`() {
        val us = java.util.Locale.US
        assertEquals("12", BatteryFormat.percentNumber(12.34, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.INTEGER, us))
        assertEquals("12.3", BatteryFormat.percentNumber(12.34, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.ONE_DECIMAL, us))
        assertEquals("12.34", BatteryFormat.percentNumber(12.34, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.TWO_DECIMALS, us))
        // A decimal mode always keeps its decimals visible, even when the estimate is whole.
        assertEquals("12.0", BatteryFormat.percentNumber(12.0, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.ONE_DECIMAL, us))
        assertEquals("12.00", BatteryFormat.percentNumber(12.0, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.TWO_DECIMALS, us))
        // Cut, never round: the display cannot claim a digit the pack has not reached.
        assertEquals("12.3", BatteryFormat.percentNumber(12.39, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.ONE_DECIMAL, us))
        // Locale-aware decimal separator (the Turkish convention used in the UI copy).
        assertEquals("12,34", BatteryFormat.percentNumber(12.34, com.d4viddf.hyperbridge.models.ChargingPercentPrecision.TWO_DECIMALS, java.util.Locale.forLanguageTag("tr-TR")))
    }

    @Test
    fun `duration splitting is used by the ui formatter`() {
        assertEquals(2L to 5L, BatteryFormat.splitDuration(2 * 3_600_000L + 5 * 60_000L + 30_000L))
        assertEquals(0L to 0L, BatteryFormat.splitDuration(-1L))
    }
}
