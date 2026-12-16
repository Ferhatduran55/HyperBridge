package com.d4viddf.hyperbridge.service.charging

import com.d4viddf.hyperbridge.models.ChargingPercentPrecision
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a session did to the pack. */
enum class SessionKind { CHARGE, DISCHARGE }

/**
 * A continuous stretch of the battery moving in one direction, measured half-open in time
 * (`startedAtMs <= t < endedAtMs`) so consecutive sessions never double-count a millisecond.
 */
data class BatterySession(
    val kind: SessionKind,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val startPercent: Double,
    val endPercent: Double,
    /** Highest fractional value seen during the session. */
    val peakPercent: Double,
    val source: ChargingSource?,
    val peakWatts: Int?,
    val capacityMah: Int,
    /** Average pack current over the session in mA (charging-positive); null when unknown. */
    val averageCurrentMa: Double? = null,
    /**
     * Mean pack voltage measured during the session, in volts; 0 when the phone never reported
     * one. This is what the phone actually saw, so it beats any modelled figure — including on a
     * device whose curve we have never observed.
     */
    val averageVolts: Double = 0.0
) {
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
    val deltaPercent: Double get() = (abs(endPercent - startPercent) * 10).roundToInt() / 10.0

    /**
     * Energy moved in watt-hours. `capacity (mAh) · Δ% / 100` gives the charge in mAh, so the
     * division by 1000 turns `mAh · V` (mWh) into Wh.
     *
     * The voltage is the one measured during the session whenever the phone reported one.
     * Only when it never did does the modelled curve stand in — and that curve is a guess that
     * differs per device, which is exactly why the measurement is preferred.
     */
    val energyWh: Double
        get() = energyWhAt(
            averageVolts.takeIf { it in 2.5..5.5 }
                ?: BatteryVoltageModel.DEFAULT.expectedVolts((startPercent + endPercent) / 2.0)
        )

    /** Energy in Wh for an explicit pack voltage, when the caller knows it better. */
    fun energyWhAt(volts: Double): Double =
        capacityMah.toDouble() * deltaPercent / 100.0 * volts / 1000.0

    /** Average power over the session, in watts. */
    val averageWatts: Double?
        get() = durationMs.takeIf { it >= 60_000 }?.let { energyWh / (it / 3_600_000.0) }

    /** Percent gained/lost per hour; the number the stats screen shows. */
    val percentPerHour: Double?
        get() = durationMs.takeIf { it >= 60_000 }?.let { deltaPercent / (it / 3_600_000.0) }

    /** Estimated minutes to go from [from] to 100% at this session's rate, or null when idle. */
    fun minutesToFull(from: Double): Int? {
        val rate = percentPerHour?.takeIf { kind == SessionKind.CHARGE && it > 0.5 } ?: return null
        return (((100.0 - from) / rate) * 60.0).roundToInt().takeIf { it in 1..MAX_MINUTES }
    }

    companion object {
        /** Android's own historical figure; [BatteryVoltageModel] supersedes it for real maths. */
        const val NOMINAL_CELL_VOLTS = 3.85
        private const val MAX_MINUTES = 24 * 60
    }
}

/**
 * Summary counters for the statistics screen. Pure data, so the [BatteryStatsAggregator] that
 * produces it is testable without Room or a device.
 */
data class BatteryStatsSummary(
    val chargeCount: Int,
    val dischargeCount: Int,
    val chargedPercent: Double,
    val dischargedPercent: Double,
    val energyChargedWh: Double,
    val energyConsumedWh: Double,
    val fastestChargeWatts: Int?,
    val fastestChargePercentPerHour: Double?,
    val totalChargeMs: Long,
    val totalDischargeMs: Long
) {
    val totalEnergyWh: Double get() = energyChargedWh + energyConsumedWh

    /** Average charger power across all completed charge sessions. */
    val averageChargeWatts: Double?
        get() = totalChargeMs.takeIf { it >= 60_000 }?.let { energyChargedWh / (it / 3_600_000.0) }

    /** Average consumption in watts while discharging. */
    val averageDrawWatts: Double?
        get() = totalDischargeMs.takeIf { it >= 60_000 }?.let { energyConsumedWh / (it / 3_600_000.0) }

    companion object {
        val EMPTY = BatteryStatsSummary(
            chargeCount = 0,
            dischargeCount = 0,
            chargedPercent = 0.0,
            dischargedPercent = 0.0,
            energyChargedWh = 0.0,
            energyConsumedWh = 0.0,
            fastestChargeWatts = null,
            fastestChargePercentPerHour = null,
            totalChargeMs = 0L,
            totalDischargeMs = 0L
        )
    }
}

/**
 * Splits a list of [BatterySession]s into a [BatteryStatsSummary].
 *
 * Sessions shorter than [MIN_SESSION_MS] are ignored: a charger that is plugged in for five
 * seconds, or a sample taken while the phone reboots, would otherwise pollute both the counters
 * and the averages with a 0.0% "session".
 */
object BatteryStatsAggregator {

    const val MIN_SESSION_MS = 60_000L

    fun summarize(sessions: List<BatterySession>): BatteryStatsSummary {
        if (sessions.isEmpty()) return BatteryStatsSummary.EMPTY
        val useful = sessions.filter { it.durationMs >= MIN_SESSION_MS }
        val charges = useful.filter { it.kind == SessionKind.CHARGE }
        val discharges = useful.filter { it.kind == SessionKind.DISCHARGE }

        return BatteryStatsSummary(
            chargeCount = charges.size,
            dischargeCount = discharges.size,
            chargedPercent = roundTenth(charges.sumOf { it.deltaPercent }),
            dischargedPercent = roundTenth(discharges.sumOf { it.deltaPercent }),
            energyChargedWh = roundTenth(charges.sumOf { it.energyWh }),
            energyConsumedWh = roundTenth(discharges.sumOf { it.energyWh }),
            fastestChargeWatts = charges.mapNotNull { it.peakWatts }.maxOrNull(),
            fastestChargePercentPerHour = charges.mapNotNull { it.percentPerHour }.maxOrNull()
                ?.let { roundTenth(it) },
            totalChargeMs = charges.sumOf { it.durationMs },
            totalDischargeMs = discharges.sumOf { it.durationMs }
        )
    }

    private fun roundTenth(value: Double): Double = (value * 10).roundToInt() / 10.0
}

/**
 * Accumulates a live session while the estimator feeds it samples, so statistics are available
 * before the session is written to the database. Platform-free and deterministic.
 *
 * A session opens on the first sample and closes when the direction flips, when the charger is
 * removed, or when the gap between samples is longer than [MAX_IDLE_GAP_MS] (the listener was
 * killed, the phone slept, …). On a flip the closed session and the opening of its successor are
 * returned together, so time is never lost between them.
 */
class LiveSessionTracker(
    private val capacityMah: Int = BatteryPercentEstimator.DEFAULT_CAPACITY_MAH
) {

    private var kind: SessionKind? = null
    private var startedAtMs = 0L
    private var lastAtMs = 0L
    private var startPercent = 0.0
    private var currentPercent = 0.0
    private var peakPercent = 0.0
    private var source: ChargingSource? = null
    private var peakWatts: Int? = null
    private var currentSumMa = 0.0
    private var currentSamples = 0
    private var voltsSum = 0.0
    private var voltsSamples = 0

    val activeKind: SessionKind? get() = kind
    val startedAt: Long? get() = if (kind == null) null else startedAtMs

    /**
     * Feeds one reading. Returns the session that was closed by this reading, if any; the new
     * session (if the direction changed) stays open and is identified by [activeKind].
     */
    fun onReading(
        atMs: Long,
        percent: Double,
        direction: BatteryDirection,
        chargingSource: ChargingSource? = null,
        watts: Int? = null,
        currentMa: Double? = null,
        /** Pack voltage for this reading, in volts; 0 when the phone did not report one. */
        volts: Double = 0.0
    ): BatterySession? {
        val nextKind = when (direction) {
            BatteryDirection.CHARGING -> SessionKind.CHARGE
            BatteryDirection.DISCHARGING -> SessionKind.DISCHARGE
        }
        var closed: BatterySession? = null

        if (kind != null) {
            val stale = atMs - lastAtMs > MAX_IDLE_GAP_MS
            if (kind != nextKind || stale) {
                closed = snapshot(atMs = if (stale) lastAtMs else atMs)
                kind = null
            }
        }
        if (kind == null) {
            kind = nextKind
            startedAtMs = atMs
            startPercent = percent
            currentPercent = percent
            peakPercent = percent
            this.source = if (nextKind == SessionKind.CHARGE) chargingSource else null
            peakWatts = if (nextKind == SessionKind.CHARGE) watts else null
            currentSumMa = currentMa ?: 0.0
            currentSamples = if (currentMa != null) 1 else 0
            voltsSum = if (volts > 0.0) volts else 0.0
            voltsSamples = if (volts > 0.0) 1 else 0
        } else {
            currentMa?.let { currentSumMa += it; currentSamples++ }
            if (volts > 0.0) {
                voltsSum += volts
                voltsSamples++
            }
            currentPercent = percent
            peakPercent = max(peakPercent, percent)
            if (nextKind == SessionKind.CHARGE) {
                chargingSource?.let { source = it }
                watts?.let { peakWatts = max(peakWatts ?: 0, it) }
            }
        }
        lastAtMs = atMs
        return closed
    }

    /** Closes the open session (charger unplugged, listener stopped, day boundary). */
    fun finish(atMs: Long): BatterySession? {
        if (kind == null) return null
        val session = snapshot(atMs = min(atMs, lastAtMs + MAX_IDLE_GAP_MS))
        kind = null
        return session
    }

    private fun snapshot(atMs: Long): BatterySession = BatterySession(
        kind = kind ?: SessionKind.DISCHARGE,
        startedAtMs = startedAtMs,
        endedAtMs = max(atMs, startedAtMs),
        startPercent = startPercent,
        endPercent = currentPercent,
        peakPercent = peakPercent,
        source = source,
        peakWatts = peakWatts,
        capacityMah = capacityMah,
        averageCurrentMa = if (currentSamples > 0) currentSumMa / currentSamples else null,
        averageVolts = if (voltsSamples > 0) voltsSum / voltsSamples else 0.0
    )

    companion object {
        const val MAX_IDLE_GAP_MS = 15 * 60_000L
    }
}

/** Formatting helpers shared by the charging island and the statistics screen. */
object BatteryFormat {

    /**
     * Battery percentage formatted with [precision] decimal places, cut rather than rounded so a
     * digit is only shown once the estimate has genuinely reached it — the same rule the
     * estimator uses. A decimal precision always emits its decimals (`12,0`, `12,30`), never a
     * bare whole number, so the decimal part stays visible while the estimate settles.
     */
    fun percentNumber(
        value: Double,
        precision: ChargingPercentPrecision,
        locale: Locale = Locale.getDefault()
    ): String {
        val clamped = value.coerceIn(0.0, 100.0)
        val decimals = precision.decimals
        if (decimals == 0) return clamped.toInt().toString()
        val factor = when (decimals) {
            1 -> 10.0
            else -> 100.0
        }
        val cut = kotlin.math.floor(clamped * factor + 0.000_1) / factor
        return String.format(locale, "%.${decimals}f", cut)
    }

    fun percentOneDecimal(value: Double, locale: Locale = Locale.getDefault()): String =
        String.format(locale, "%.1f", value.coerceIn(0.0, 100.0))

    fun percentWithSign(value: Double, locale: Locale = Locale.getDefault()): String =
        String.format(locale, "%+.1f", value)

    fun wattHours(value: Double, locale: Locale = Locale.getDefault()): String =
        if (value < 10.0) String.format(locale, "%.2f", value) else String.format(locale, "%.1f", value)

    fun watts(value: Double, locale: Locale = Locale.getDefault()): String =
        String.format(locale, "%.1f", value)

    /** `"1 sa 24 dk"`-style durations are built from resources; this is the raw split. */
    fun splitDuration(durationMs: Long): Pair<Long, Long> {
        val minutes = (durationMs.coerceAtLeast(0L) / 60_000L)
        return (minutes / 60) to (minutes % 60)
    }
}
