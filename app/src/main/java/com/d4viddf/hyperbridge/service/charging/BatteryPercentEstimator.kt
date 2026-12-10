package com.d4viddf.hyperbridge.service.charging

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * One reading of the battery, already normalised into the units the estimator works in.
 *
 * [rawPercent] is the integer percentage Android exposes (it only reports whole numbers), so it
 * doubles as the calibration anchor: the estimator interpolates a much finer-grained estimate
 * inside that whole percent and re-fastens it every time the integer moves, which keeps the
 * error from ever accumulating.
 */
data class BatterySample(
    val timestampMs: Long,
    val rawPercent: Int,
    /** `BATTERY_PROPERTY_CHARGE_COUNTER` / Xiaomi `charge_counter`, in microamp-hours. */
    val chargeCounterMicroampHours: Int? = null,
    /** Instantaneous pack current in milliamps, positive while charging. */
    val currentMa: Double? = null,
    val voltageMillivolts: Int = 0,
    val status: Int = 0,
    val plugged: Int = 0,
    /** Charger power negotiated by the system (`miui.intent.extra.POWER_MAX`), 0 when unknown. */
    val powerMaxWatts: Int = 0,
    val quickChargeType: Int = 0,
    /** Battery design capacity from `PowerProfile`, 0 when unreadable. */
    val designCapacityMah: Int = 0
)

enum class BatteryDirection { CHARGING, DISCHARGING }

/**
 * Result of [BatteryPercentEstimator]: a one-decimal percentage plus how much the estimator
 * trusts it, so callers can degrade gracefully instead of showing a wild number.
 */
data class PreciseBatteryReading(
    val percent: Double,
    val rawPercent: Int,
    /** [BatteryPercentEstimator.SOURCE_COULOMB], `_CURRENT`, `_EXTRAPOLATION` or `_RAW`. */
    val source: String,
    val confidence: Double,
    val direction: BatteryDirection,
    /** Pack current in mA at sample time, charging-positive. Null when the kernel gave none. */
    val currentMa: Double? = null
) {
    /** `"72.4"` / `"72,4"` depending on [locale] — for island text. */
    fun formatted(locale: Locale = Locale.getDefault()): String =
        String.format(locale, "%.1f", percent.coerceIn(0.0, 100.0))

    /** Whole number for anything that only takes integers (progress bars, circular rings). */
    val progressInt: Int get() = percent.coerceIn(0.0, 100.0).roundToInt().coerceIn(0, 100)

    /** Power the pack is taking in right now, in watts, from the current and pack voltage. */
    fun currentMaWatts(voltageMillivolts: Int): Int? {
        val ma = currentMa ?: return null
        val volts: Double = if (voltageMillivolts in 1..20) {
            voltageMillivolts.toDouble()
        } else {
            voltageMillivolts / 1000.0
        }
        if (volts !in 3.0..5.0) return null
        val watts = abs(ma) * volts / 1000.0
        return watts.takeIf { it in 1.0..250.0 }?.roundToInt()
    }
}

/**
 * Turns the coarse, whole-number battery readings HyperOS hands out into a one-decimal
 * percentage that follows the real pack state.
 *
 * Three independent signals are fused, in order of trust:
 *
 * 1. **Coulomb counting** — `charge_counter` is what the pack's gauge chip reports (µAh left,
 *    ~0.01% resolution). Divided by the design capacity it *is* the state of charge; this is the
 *    signal that makes a tenth of a percent meaningful instead of cosmetic.
 * 2. **Current integration** — with no gauge counter, the reported current (µA or mA, either
 *    sign) is integrated over monotonic time: `Δ% = 100 · I · Δt / capacity`.
 * 3. **Charge-curve extrapolation** — with neither available, the CC/CV curve of the charger
 *    Xiaomi negotiated advances the value at the physically expected rate, so the island keeps
 *    creeping between integer updates instead of freezing.
 *
 * Whatever the source, the output is constrained to **`[raw, raw + 1)`** and truncated to a
 * tenth. That invariant is what makes the readout trustworthy: it can anticipate the next whole
 * percent (which the coarse system reading is about to show anyway) but can never disagree with
 * Android's own number by more than one point, and it is monotonic across integer boundaries.
 * Every integer change re-fastens the estimate, so the error is bounded by one whole percent
 * forever, no matter how long the phone stays on the charger.
 *
 * Platform-free on purpose (no `android.*` imports, monotonic time injected) so the fusion logic
 * is unit-testable on a plain JVM, exactly like [ChargingStateResolver].
 */
class BatteryPercentEstimator {

    private var initialized = false
    private var anchorRaw = 0
    private var lastTimestampMs = 0L
    private var lastChargeCounterUah = 0
    private var estimate = 0.0
    private var lastDirection = BatteryDirection.DISCHARGING
    private var lastPercentPerMinute = 0.0
    private var capacityMah = BatteryPercentEstimator.DEFAULT_CAPACITY_MAH
    private var lastSampleCurrentMa: Double? = null

    /**
     * Device-specific curve learned from this phone's own charging (see [ChargeProfileLearner]).
     * When present it replaces the model-wide Xiaomi table, which is what takes the estimate from
     * "right on average" to "right on *this* battery".
     */
    var learnedProfile: LearnedBatteryProfile = LearnedBatteryProfile.EMPTY
        set(value) {
            field = value
            value.deviceCapacityMah
                .takeIf { it in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH }
                ?.let { capacityMah = it }
        }

    fun update(sample: BatterySample): PreciseBatteryReading? {
        val raw = sample.rawPercent.coerceIn(0, 100)
        capacityMah = resolveCapacity(sample)
        val direction = directionOf(sample)
        val nowMs = sample.timestampMs
        lastSampleCurrentMa = sample.currentMa

        if (!initialized) {
            initialized = true
            anchorRaw = raw
            lastTimestampMs = nowMs
            estimate = raw.toDouble()
            rememberCounter(sample)
            lastDirection = direction
            // The very first sample still knows the current and the charger, so the rate (and
            // therefore the time-to-full shown next to it) is available immediately.
            lastPercentPerMinute = percentPerMinute(sample, estimate)
            return reading(estimate, raw, SOURCE_RAW, RAW_FIRST_CONFIDENCE, direction)
        }

        val previousRaw = anchorRaw
        val elapsedMs = (nowMs - lastTimestampMs).coerceIn(0L, MAX_INTERPOLATION_GAP_MS)
        val counter = sample.chargeCounterMicroampHours?.takeIf { it > 0 }
        val coulomb = coulombPercent(counter, capacityMah)

        val candidate = when {
            coulomb != null && abs(coulomb - raw) <= COULOMB_MAX_DRIFT ->
                Candidate(coulomb, SOURCE_COULOMB, coulombConfidence(coulomb, raw))
            lastChargeCounterUah > 0 && counter != null && coulomb == null ->
                // Counter present but unusable as an absolute value: integrate its delta instead.
                integrate(lastChargeCounterUah, counter)?.let { deltaPercent ->
                    Candidate(estimate + deltaPercent, SOURCE_CURRENT, CURRENT_CONFIDENCE)
                } ?: fallbackCandidate(sample, raw, direction, elapsedMs)
            else -> fallbackCandidate(sample, raw, direction, elapsedMs)
        }

        // A changed integer reading means the hardware crossed a whole percent. Fast-charging
        // Xiaomi phones can skip several whole points between two broadcasts, so the *fraction*
        // observed so far is carried across the jump instead of being thrown away: that is what
        // keeps the tenths continuous while the pack is filling at 2-4% per minute.
        if (raw != anchorRaw) {
            anchorRaw = raw
            val plausible = candidate.percent in raw.toDouble()..(raw + WINDOW).toDouble()
            estimate = when {
                plausible -> candidate.percent
                // Keep the observed fraction and move it with the jump, so fast charging stays smooth.
                else -> estimate + (raw - previousRaw)
            }
        } else {
            estimate = candidate.percent
        }

        estimate = window(estimate, raw)
        rememberCounter(sample)
        lastTimestampMs = nowMs
        lastDirection = direction
        lastPercentPerMinute = percentPerMinute(sample, estimate)

        if (raw >= 100 && sample.status == STATUS_FULL) {
            estimate = 100.0
            return reading(100.0, raw, candidate.source, 1.0, BatteryDirection.CHARGING)
        }
        return reading(estimate, raw, candidate.source, candidate.confidence.coerceIn(0.0, 1.0), direction)
    }

    /** Rate in %/min the estimator currently expects, for statistics and time-to-full maths. */
    fun percentPerMinute(): Double = lastPercentPerMinute

    /** Design capacity the estimator resolved; 0 until the first sample. */
    fun resolvedCapacityMah(): Int = if (initialized) capacityMah else 0

    fun reset() {
        initialized = false
        anchorRaw = 0
        lastTimestampMs = 0L
        lastChargeCounterUah = 0
        estimate = 0.0
        lastDirection = BatteryDirection.DISCHARGING
        lastPercentPerMinute = 0.0
        capacityMah = if (learnedProfile.deviceCapacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) {
            learnedProfile.deviceCapacityMah
        } else {
            DEFAULT_CAPACITY_MAH
        }
        lastSampleCurrentMa = null
    }

    private fun fallbackCandidate(
        sample: BatterySample,
        raw: Int,
        direction: BatteryDirection,
        elapsedMs: Long
    ): Candidate {
        val currentMa = sample.currentMa
        if (currentMa != null && abs(currentMa) >= MIN_MEANINGFUL_MA && sample.voltageMillivolts > 0) {
            val signedMa = if (direction == BatteryDirection.CHARGING) abs(currentMa) else -abs(currentMa)
            val deltaPercent = signedMa * (elapsedMs / 3_600_000.0) / capacityMah * 100.0
            return Candidate(estimate + deltaPercent, SOURCE_CURRENT, CURRENT_CONFIDENCE)
        }
        if (direction == BatteryDirection.CHARGING && elapsedMs > 0L) {
            // No usable current: advance by the share of a whole percent that has elapsed on the
            // charge curve, split proportionally when a broadcast covers more than one percent.
            val deltaPercent = curveDeltaPercent(sample, elapsedMs)
            return Candidate(estimate + deltaPercent, SOURCE_EXTRAPOLATION, EXTRAPOLATION_CONFIDENCE)
        }
        return Candidate(raw.toDouble(), SOURCE_RAW, RAW_CONFIDENCE)
    }

    /**
     * Fraction of a percent the CC/CV curve says elapsed over [elapsedMs] at the current level.
     * The interval shrinks as the pack fills, so this stays accurate across the CV taper.
     */
    private fun curveDeltaPercent(sample: BatterySample, elapsedMs: Long): Double {
        var remaining = elapsedMs
        var percent = estimate
        var delta = 0.0
        var guard = 0
        while (remaining > 0 && guard < MAX_CURVE_STEPS) {
            val whole = percent.toInt().coerceIn(0, 99)
            val interval = ratesFor(sample).percentIntervalMillis(capacityMah, whole)
            if (remaining >= interval) {
                // Whole percent crossed inside this gap: each step is one point of the curve.
                remaining -= interval
                delta += 1.0
                percent = whole + 1.0
            } else {
                delta += remaining.toDouble() / interval
                remaining = 0
            }
            guard++
        }
        return delta
    }

    private fun percentPerMinute(sample: BatterySample, percent: Double): Double {
        if (lastDirection == BatteryDirection.CHARGING) {
            val currentMa = sample.currentMa
            if (currentMa != null && abs(currentMa) >= MIN_MEANINGFUL_MA) {
                // mA / mAh is 1/h, so this is a share of the pack per hour: divide to get %/min.
                return abs(currentMa) / capacityMah * 100.0 / 60.0
            }
            return ratesFor(sample).percentPerMinute(capacityMah, percent)
        }
        val currentMa = sample.currentMa
        return if (currentMa != null && abs(currentMa) >= MIN_MEANINGFUL_MA) {
            -abs(currentMa) / capacityMah * 100.0 / 60.0
        } else 0.0
    }

    /**
     * Clamps a guess into the one-percent window the system reading allows, then truncates to a
     * tenth so a value is only shown once it is genuinely reached (never rounds *up* past the
     * next whole percent, never reports 100.0 before Android does).
     */
    private fun window(value: Double, raw: Int): Double {
        val upper = if (raw >= 100) 100.0 else raw + WINDOW
        val clamped = value.coerceIn(raw.toDouble(), upper)
        return floor(clamped * 10.0 + 0.000_001) / 10.0
    }

    private fun integrate(previousUah: Int, currentUah: Int): Double? {
        val deltaMah = (currentUah - previousUah) / 1000.0
        if (abs(deltaMah) > MAX_COUNTER_STEP_MAH) return null
        return deltaMah / capacityMah * 100.0
    }

    private fun resolveCapacity(sample: BatterySample): Int {
        if (sample.designCapacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) return sample.designCapacityMah
        val counter = sample.chargeCounterMicroampHours ?: 0
        if (counter > 0 && sample.rawPercent >= 20) {
            val derived = ((counter / 1000.0) / (sample.rawPercent / 100.0)).toInt()
            if (derived in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) return derived
        }
        return if (capacityMah in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) capacityMah else DEFAULT_CAPACITY_MAH
    }

    private fun coulombPercent(counterUah: Int?, capacityMah: Int): Double? {
        if (counterUah == null || counterUah <= 0) return null
        val percent = (counterUah / 1000.0) / capacityMah * 100.0
        // A counter outside the pack's own plausible range is a vendor quirk, not a reading.
        return percent.takeIf { it in 0.0..104.0 }?.coerceIn(0.0, 100.0)
    }

    private fun coulombConfidence(percent: Double, raw: Int): Double =
        (1.0 - abs(percent - raw) / COULOMB_MAX_DRIFT).coerceIn(0.0, 1.0)

    private fun rememberCounter(sample: BatterySample) {
        sample.chargeCounterMicroampHours?.takeIf { it > 0 }?.let { lastChargeCounterUah = it }
    }

    private fun directionOf(sample: BatterySample): BatteryDirection = when {
        sample.plugged != 0 && sample.status == STATUS_CHARGING -> BatteryDirection.CHARGING
        sample.status == STATUS_FULL -> BatteryDirection.CHARGING
        else -> BatteryDirection.DISCHARGING
    }

    /**
     * The curve used for extrapolation: this device's measured rates when calibration has
     * enough data for the charger in use, the Xiaomi population table otherwise. A partially
     * calibrated band is blended by its confidence so a handful of samples cannot make things
     * worse than the defaults.
     */
    internal fun ratesFor(sample: BatterySample): XiaomiChargeRates {
        val fallback = XiaomiChargeRates.forCharger(
            source = sourceOf(sample.plugged),
            powerMaxWatts = sample.powerMaxWatts,
            quickChargeType = sample.quickChargeType
        )
        val learned = learnedProfile.bands[ChargerBand.of(sample).key()] ?: return fallback
        if (learned.ccRateMa <= 0) return fallback
        val weight = learned.confidence.coerceIn(0.0, 1.0)
        if (weight <= 0.0) return fallback
        val learnedRates = learned.toChargeRates()
        fun blend(model: Int, measured: Int): Int =
            (model * (1.0 - weight) + measured * weight).roundToInt().coerceAtLeast(1)
        return XiaomiChargeRates(
            fastRateMa = blend(fallback.fastRateMa, learnedRates.fastRateMa),
            cvRateMa = blend(fallback.cvRateMa, learnedRates.cvRateMa)
        )
    }

    private fun sourceOf(plugged: Int): ChargingSource = when {
        plugged and PLUGGED_WIRELESS != 0 -> ChargingSource.WIRELESS
        plugged and PLUGGED_DOCK != 0 -> ChargingSource.DOCK
        else -> ChargingSource.WIRED
    }

    private fun reading(
        percent: Double,
        raw: Int,
        source: String,
        confidence: Double,
        direction: BatteryDirection
    ) = PreciseBatteryReading(
        percent = percent.coerceIn(0.0, 100.0),
        rawPercent = raw,
        source = source,
        confidence = confidence,
        direction = direction,
        currentMa = lastSampleCurrentMa
    )

    private data class Candidate(val percent: Double, val source: String, val confidence: Double)

    companion object {
        const val SOURCE_COULOMB = "coulomb"
        const val SOURCE_CURRENT = "current"
        const val SOURCE_EXTRAPOLATION = "extrapolation"
        const val SOURCE_RAW = "raw"

        const val DEFAULT_CAPACITY_MAH = 5_000
        const val MIN_CAPACITY_MAH = 2_000
        const val MAX_CAPACITY_MAH = 15_000

        /** How much of the next whole percent the estimate may anticipate. */
        const val WINDOW = 0.9

        private const val COULOMB_MAX_DRIFT = 1.6
        private const val MAX_COUNTER_STEP_MAH = 400.0
        private const val MIN_MEANINGFUL_MA = 25.0
        private const val MAX_INTERPOLATION_GAP_MS = 15 * 60_000L
        private const val RAW_FIRST_CONFIDENCE = 0.25
        private const val RAW_CONFIDENCE = 0.15
        private const val CURRENT_CONFIDENCE = 0.7
        private const val EXTRAPOLATION_CONFIDENCE = 0.5
        private const val MAX_CURVE_STEPS = 8

        // android.os.BatteryManager constants, inlined to keep this file plain-JVM.
        private const val STATUS_CHARGING = 2
        private const val STATUS_FULL = 5
        private const val PLUGGED_WIRELESS = 4
        private const val PLUGGED_DOCK = 8

        /**
         * Normalises `BATTERY_PROPERTY_CURRENT_NOW` into milliamps with a charging-positive
         * sign, coping with kernels that report microamps (most) and those that report
         * milliamps (some Xiaomi/Qualcomm kernels), in either sign.
         */
        fun normalizeCurrentMa(rawCurrent: Int?, charging: Boolean): Double? {
            if (rawCurrent == null || rawCurrent == 0 ||
                rawCurrent == Int.MIN_VALUE || rawCurrent == Int.MAX_VALUE
            ) {
                return null
            }
            val magnitude = abs(rawCurrent.toLong()).toDouble()
            val milliamps = if (magnitude >= MICROAMP_THRESHOLD) magnitude / 1_000.0 else magnitude
            if (milliamps !in MIN_MEANINGFUL_MA..MAX_PLAUSIBLE_MA) return null
            return if (charging) milliamps else -milliamps
        }

        private const val MICROAMP_THRESHOLD = 50_000.0
        private const val MAX_PLAUSIBLE_MA = 20_000.0
    }
}
