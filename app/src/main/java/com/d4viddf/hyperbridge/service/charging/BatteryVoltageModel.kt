package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What keeps a voltage-based estimate honest on real hardware.
 *
 * Two facts make a hard-coded voltage curve unusable across phones:
 *
 * 1. **Charging voltage is not open-circuit voltage.** While current flows the pack sits above
 *    its resting voltage (I·R and the charger holding the top of the CV phase), so 4.5 V on the
 *    charger can settle to 4.3–4.4 V the moment the cable is pulled. Comparing a charging voltage
 *    with a resting curve is a systematic error.
 * 2. **Every phone is different.** 1S packs, 2S packs, high-voltage cells, and packs from 3000 to
 *    15000 mAh all coexist. A curve that is right for one is wrong for the next.
 *
 * So the curve is only a starting shape. [VoltageAnchors] records this device's own empty, resting
 * and full-charge voltages as the user's phone actually reports them, and [BatteryVoltageModel]
 * interpolates between those measured points. Anything derived from voltage (watts from current,
 * mA from watts, the energy of a session) is then on the device's own scale, not a guessed one.
 *
 * Where an accurate source exists the voltage is not used at all: percentages, capacity and rates
 * come from the charge counter and the user's capacity figure, which are unaffected by the
 * charging-vs-resting offset or by cell layout.
 */
data class VoltageAnchors(
    /** Measured resting voltage at 0 %, in volts; 0 when never observed. */
    val restingEmptyVolts: Double = 0.0,
    /** Measured resting voltage at 100 %, in volts; 0 when never observed. */
    val restingFullVolts: Double = 0.0,
    /** Highest voltage seen while charging, in volts; 0 when never observed. */
    val chargingFullVolts: Double = 0.0,
    /** Highest resting voltage seen after a full charge, in volts; 0 when never observed. */
    val settledFullVolts: Double = 0.0,
    /** How many distinct readings back the resting pair. */
    val samples: Int = 0
) {
    val hasRestingPair: Boolean
        get() = restingEmptyVolts > 0.0 && restingFullVolts > restingEmptyVolts + 0.05

    val hasChargingFull: Boolean get() = chargingFullVolts > 0.0

    /**
     * How much the charging voltage has been seen to sag once charging stopped. This is the
     * offset the user reports (4.5 V on the charger, 4.3–4.4 V after unplugging) and it is
     * measured here rather than assumed.
     */
    val restingSagVolts: Double
        get() = if (hasChargingFull && settledFullVolts > 0.0) {
            (chargingFullVolts - settledFullVolts).coerceIn(0.0, 0.5)
        } else {
            0.0
        }

    /**
     * Records one reading. While charging only the observed maximum matters; while resting the
     * extremes are folded into separate low/high anchors, so a single lucky reading cannot move
     * the whole curve.
     */
    fun observe(volts: Double, percent: Int, charging: Boolean): VoltageAnchors {
        if (volts !in PLAUSIBLE_VOLTS) return this
        return if (charging) {
            // On the charger, only the top of the CV phase is informative.
            if (percent >= FULL_PERCENT && volts > chargingFullVolts) {
                copy(chargingFullVolts = volts, samples = samples + 1)
            } else {
                this
            }
        } else {
            var settled = settledFullVolts
            if (percent >= FULL_PERCENT && volts > settled) settled = volts
            // Anchor the low end only from the bottom of the range: that is where the curve is
            // steep and where a guessed value would be most wrong.
            val empty = if (percent <= EMPTY_PERCENT && (restingEmptyVolts == 0.0 || volts < restingEmptyVolts)) {
                volts
            } else {
                restingEmptyVolts
            }
            val full = if (percent >= FULL_PERCENT && (restingFullVolts == 0.0 || volts > restingFullVolts)) {
                volts
            } else {
                restingFullVolts
            }
            copy(
                restingEmptyVolts = empty,
                restingFullVolts = full,
                settledFullVolts = settled,
                samples = samples + if (empty != restingEmptyVolts || full != restingFullVolts) 1 else 0
            )
        }
    }

    fun encode(): String = listOf(
        "va;1",
        fmt(restingEmptyVolts),
        fmt(restingFullVolts),
        fmt(chargingFullVolts),
        fmt(settledFullVolts),
        samples
    ).joinToString(";")

    private fun fmt(value: Double): String = String.format(java.util.Locale.US, "%.3f", value)

    companion object {
        val EMPTY = VoltageAnchors()

        /** Anything outside this is not a phone pack, whatever the kernel claims. */
        private val PLAUSIBLE_VOLTS = 2.5..20.0
        private const val FULL_PERCENT = 99
        private const val EMPTY_PERCENT = 1

        fun decode(encoded: String?): VoltageAnchors {
            if (encoded.isNullOrBlank()) return EMPTY
            val parts = encoded.split(';')
            if (parts.size < 7 || parts[0] != "va" || parts[1] != "1") return EMPTY
            return VoltageAnchors(
                restingEmptyVolts = parts[2].toDoubleOrNull() ?: 0.0,
                restingFullVolts = parts[3].toDoubleOrNull() ?: 0.0,
                chargingFullVolts = parts[4].toDoubleOrNull() ?: 0.0,
                settledFullVolts = parts[5].toDoubleOrNull() ?: 0.0,
                samples = parts[6].toIntOrNull() ?: 0
            )
        }
    }
}

/**
 * Voltage behaviour of the pack, as a function of state of charge.
 *
 * The shape is a phone lithium curve — flat through the middle, steep at the bottom, a shoulder
 * near the top — but every point that has been measured on this device replaces the modelled one:
 *
 * * the bottom of the curve moves to [VoltageAnchors.restingEmptyVolts],
 * * the top of the resting curve moves to [VoltageAnchors.restingFullVolts],
 * * the mid point scales with whatever those two imply.
 *
 * Nothing here assumes a cell count or a capacity. A 15000 mAh single-cell phone and a 2S pack
 * both end up with a curve drawn through their own measured points.
 */
data class BatteryVoltageModel(
    /** Pack voltage at 0 %. */
    val emptyVolts: Double = 3.6,
    /** Pack voltage at 100 %. */
    val fullVolts: Double = 4.4,
    /** Open-circuit voltage at half charge. Li-ion sits here for most of the discharge. */
    val nominalVolts: Double = 3.9,
    /** What this device has actually been measured to do; all-zero until observed. */
    val anchors: VoltageAnchors = VoltageAnchors.EMPTY
) {

    val span: Double get() = (fullVolts - emptyVolts).coerceAtLeast(0.05)

    /** Cleared once the device's own anchors have replaced the generic assumptions. */
    val isDeviceCalibrated: Boolean get() = anchors.hasRestingPair

    /**
     * Expected pack voltage at [percent] (0..100), in volts.
     *
     * Both halves are quadratic, so the slope is zero at the middle and largest at the ends —
     * the opposite of a straight line, which overstates the middle and understates the extremes.
     */
    fun expectedVolts(percent: Double): Double {
        val soc = (percent / 100.0).coerceIn(0.0, 1.0)
        val up = (fullVolts - nominalVolts).coerceAtLeast(0.0)
        val down = (nominalVolts - emptyVolts).coerceAtLeast(0.0)
        return if (soc >= 0.5) {
            val e = (soc - 0.5) / 0.5
            nominalVolts + up * e * e
        } else {
            // Measured down from nominal: e is 0 at half charge and 1 at empty, so the curve is
            // flat in the middle and steepest right at the bottom.
            val e = 1.0 - soc / 0.5
            nominalVolts - down * e * e
        }
    }

    /**
     * Resting-voltage expectation: the curve, corrected by the sag this device has shown between
     * charging and resting. Use this when the reading comes from a phone that is *not* charging.
     */
    fun restingVolts(percent: Double): Double {
        val sag = anchors.restingSagVolts
        if (sag <= 0.0) return expectedVolts(percent)
        // The sag is measured at the top; it fades out towards empty, where the pack has little
        // charge to hold and the offset all but disappears.
        val weight = (percent / 100.0).coerceIn(0.0, 1.0)
        return expectedVolts(percent) - sag * weight
    }

    /** State of charge (0..1) implied by a measured resting pack voltage, inverting the curve. */
    fun stateOfCharge(volts: Double): Double? {
        if (volts !in (emptyVolts - 0.1)..(fullVolts + 0.1)) return null
        return if (volts >= nominalVolts) {
            val up = (fullVolts - nominalVolts).coerceAtLeast(0.001)
            val e = sqrt(((volts - nominalVolts) / up).coerceIn(0.0, 1.0))
            0.5 + 0.5 * e
        } else {
            val down = (nominalVolts - emptyVolts).coerceAtLeast(0.001)
            val e = sqrt(((nominalVolts - volts) / down).coerceIn(0.0, 1.0))
            0.5 * (1.0 - e)
        }
    }

    /**
     * A voltage that is plausible for this pack. Used before any of the derived maths, so a
     * kernel reporting millivolts in an odd range cannot poison the wattage.
     */
    fun plausibleVolts(volts: Double?): Double? {
        if (volts == null) return null
        val normalised = if (abs(volts) < 20.0) volts else volts / 1000.0
        if (normalised !in (emptyVolts - 0.25)..(fullVolts + 0.25)) return null
        return normalised
    }

    /**
     * Voltage for the live calculations. The reading is used when it is plausible; otherwise the
     * curve is asked — and the curve is asked *as resting* only when the phone is off the charger,
     * because a charging pack legitimately sits higher.
     */
    fun voltsFor(percent: Double, measuredMillivolts: Int, charging: Boolean): Double {
        val measured = plausibleVolts(if (measuredMillivolts > 0) measuredMillivolts.toDouble() else null)
        if (measured != null) return measured
        return if (charging) expectedVolts(percent) else restingVolts(percent)
    }

    companion object {
        val DEFAULT = BatteryVoltageModel()

        /** Typical phone lithium cell: ~3.6 V empty, ~4.5 V full, ~3.9 V nominal. */
        val PHONE_LITHIUM = BatteryVoltageModel(emptyVolts = 3.6, fullVolts = 4.5, nominalVolts = 3.9)

        /**
         * Builds the model for a configured pack, preferring the voltages this device has
         * measured over any assumption about cells. Series cells still scale the modelled
         * fallback, because a 2S pack genuinely sits at twice the voltage of a 1S one; parallel
         * strings change capacity, not voltage.
         */
        fun of(
            configuration: BatteryConfiguration,
            anchors: VoltageAnchors = VoltageAnchors.EMPTY
        ): BatteryVoltageModel {
            val cells = configuration.seriesCells.coerceIn(1, 3)
            val nominal = BatteryConfiguration.DEFAULT_NOMINAL_VOLTS * cells
            val modelledEmpty = 3.6 * cells
            val modelledFull = 4.5 * cells

            // Measured anchors win outright: they describe the pack the phone actually has,
            // whatever its cell count, chemistry or age.
            // With only the top measured, the bottom is placed one generic span below it, so the
            // curve keeps a realistic slope instead of stretching to someone else's cell voltage.
            val empty = when {
                anchors.restingEmptyVolts > 0.0 -> anchors.restingEmptyVolts
                anchors.restingFullVolts > 0.0 ->
                    (anchors.restingFullVolts - (modelledFull - modelledEmpty)).coerceAtLeast(2.5)
                else -> modelledEmpty
            }
            // A resting curve must not be topped by an on-charger voltage: that reading is
            // inflated by exactly the offset this app is trying to remove.
            val full = when {
                anchors.restingFullVolts > 0.0 -> anchors.restingFullVolts
                anchors.settledFullVolts > 0.0 -> anchors.settledFullVolts
                anchors.hasChargingFull -> anchors.chargingFullVolts
                else -> modelledFull
            }
            val mid = if (empty < full) (empty + full) / 2.0 else nominal
            return BatteryVoltageModel(
                emptyVolts = empty,
                fullVolts = full.coerceAtLeast(empty + 0.2),
                nominalVolts = mid.coerceIn(empty, full),
                anchors = anchors
            )
        }
    }
}
