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
 * Result of [BatteryPercentEstimator]: a percentage kept to two decimals plus how much the
 * estimator trusts it, so callers can show one or two decimals as configured.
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
 * Turns the coarse, whole-number battery readings HyperOS hands out into a fractional
 * percentage (two decimals kept) that follows the real pack state.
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
 * The output is constrained to a window that **slides with time**: it starts at Android's whole
 * number and is allowed to run through the whole percent (`92.00 … 92.99`, capped by [WINDOW]),
 * limited only by how far the pack can physically have moved since that reading was anchored
 * (`rate · elapsed`). A slow charge therefore creeps through `92.01 → 92.02 → 92.03` while the
 * system still reports `92`, and it no longer freezes at `92.90` waiting for the integer to move.
 * Every integer change re-anchors the window, so the estimate can never claim the next whole
 * percent before Android does, and it never runs backwards.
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
            // A fresh start inside a whole percent: charging climbs from the reported number,
            // discharging falls from the top of the window it hides in. Both stay inside [raw, raw+1).
            estimate = if (direction == BatteryDirection.CHARGING) raw.toDouble() else raw + WINDOW
            rememberCounter(sample)
            lastDirection = direction
            // The very first sample still knows the current and the charger, so the rate (and
            // therefore the time-to-full shown next to it) is available immediately.
            lastPercentPerMinute = percentPerMinute(sample, estimate)
            return reading(estimate, raw, SOURCE_RAW, RAW_FIRST_CONFIDENCE, direction)
        }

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

        if (raw != anchorRaw) {
            // A changed integer reading means the hardware crossed a whole percent. The estimate
            // moves to where it belongs inside the *new* whole percent; it must never carry the
            // old fraction across, because a fraction near the top of the old percent (`23.9`)
            // then lands on `24.9`, and the next samples have nowhere left to climb -- the value
            // sticks on `.9` and skips `24.0` entirely, on every step from then on.
            anchorRaw = raw
            estimate = alignIntoWindow(candidate.percent, raw, direction)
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
        // The pack current is enough on its own: it is in mA and the capacity is in mAh, so the
        // share of charge over Δt does not need the voltage at all. Requiring a voltage used to
        // push every reading without one into the "raw" branch, which froze the tenths.
        if (currentMa != null && abs(currentMa) >= MIN_MEANINGFUL_MA) {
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

    private fun percentPerMinute(sample: BatterySample, percent: Double): Double =
        percentPerMinuteFor(sample, percent, directionOf(sample))

    /**
     * Signed rate of change of the pack, in %/min. Charging is positive.
     *
     * The direction comes from the sample rather than from the previous iteration: on the very
     * first reading (and right after the cable is plugged in) the stored direction is still the
     * old one, and using it would report a *discharge* rate while the phone is filling — which
     * used to freeze the window at zero and leave the readout stuck on `.0`.
     */
    private fun percentPerMinuteFor(
        sample: BatterySample,
        percent: Double = estimate,
        direction: BatteryDirection = directionOf(sample)
    ): Double {
        val currentMa = sample.currentMa
        if (currentMa != null && abs(currentMa) >= MIN_MEANINGFUL_MA) {
            // mA / mAh is 1/h, so this is a share of the pack per hour: divide to get %/min.
            val magnitude = abs(currentMa) / capacityMah * 100.0 / 60.0
            return if (direction == BatteryDirection.CHARGING) magnitude else -magnitude
        }
        if (direction == BatteryDirection.CHARGING) {
            return ratesFor(sample).percentPerMinute(capacityMah, percent)
        }
        return 0.0
    }

    /**
     * Where inside `[raw, raw + WINDOW]` a value belongs after the system reading crossed a whole
     * percent.
     *
     * A candidate from the gauge counter or the integrated current is already an absolute state of
     * charge, so it only needs clamping and is used as it is. A candidate that arrived by
     * integration (`estimate + Δ`) or by curve extrapolation is only meaningful as a step from the
     * previous estimate; once the whole percent moves, that step is spent, and the honest position
     * is just inside the new percent. That keeps the tenths climbing smoothly (`23.7 -> 24.1 ->
     * 24.4`) at fast-charge rates and, above all, stops the readout from jumping straight back to
     * `.9` on every step and skipping the `.0` that the user expects to see next.
     */
    private fun alignIntoWindow(candidate: Double, raw: Int, direction: BatteryDirection): Double {
        val low = raw.toDouble()
        val high = raw + if (raw >= 100) 0.0 else WINDOW
        if (candidate in low..high) return candidate
        // Discharging hides at the top of the whole percent (Android shows `raw` from `raw.0`
        // until it drops to `raw - 1`), charging climbs from the bottom.
        return if (direction == BatteryDirection.CHARGING) low else high
    }

    /**
     * Clamps a guess into the window the system reading allows.
     *
     * The value itself stays **continuous** — deliberately not rounded here. Rounding the stored
     * estimate to a tenth on every sample would throw away the fraction that has not been
     * displayed yet, so the next integration step would start from the same place and the readout
     * would never get past `92.0`. Only [reading] truncates, and it does so on the way out.
     *
     * How fast the value travels inside the window is decided by the *physics*, not by this clamp:
     * the coulomb counter and the current integration move it by the charge that actually flowed,
     * and the curve extrapolator by the share of a percent that has elapsed. The clamp only keeps
     * any of them from disagreeing with Android's whole number by a full point.
     */
    private fun window(value: Double, raw: Int): Double {
        if (raw >= 100) return 100.0
        return value.coerceIn(raw.toDouble(), raw + WINDOW)
    }

    /**
     * Cut, never round: a digit is only shown once it is genuinely reached, so the readout can
     * never claim a level the pack has not got to yet. Two decimals are kept so the two-decimal
     * display mode has real hundredths to show instead of a trailing zero. The epsilon absorbs
     * binary floating point (`92.05 * 100` is `9204.9999…`), which would otherwise lose a digit
     * on exact boundaries.
     */
    private fun truncateToHundredth(value: Double): Double {
        val clamped = value.coerceIn(0.0, 100.0)
        return floor(clamped * 100.0 + 0.000_1) / 100.0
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
        percent = truncateToHundredth(percent),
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
        const val MIN_CAPACITY_MAH = BatteryConfiguration.MIN_CAPACITY_MAH
        const val MAX_CAPACITY_MAH = BatteryConfiguration.MAX_CAPACITY_MAH

        /**
         * How much of the next whole percent the estimate may anticipate: a full point, so the
         * readout can flow through `x.00 … x.99` instead of the window closing at `x.90` while the
         * system integer still says `x`. The estimator's own sliding guard (the rate times elapsed
         * time) still keeps it from jumping ahead abruptly, and the next integer re-anchors it.
         */
        const val WINDOW = 0.999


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
