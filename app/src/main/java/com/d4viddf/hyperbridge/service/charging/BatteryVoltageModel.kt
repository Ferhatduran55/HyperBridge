package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Voltage behaviour of the pack, as a function of state of charge.
 *
 * A phone battery is not a constant number of volts: this device idles around 3.9 V, sags to
 * ~3.6 V when nearly empty and climbs to ~4.5 V when full. Treating one average figure as "the"
 * voltage skews every calculation that divides by it — wattage from current, mA from watts, the
 * cell current that drives the percentage rate — and the error is worst exactly where it matters,
 * at the two ends of the curve.
 *
 * This maps the characteristic shape instead: a plateau in the middle, a steep foot near empty and
 * a shoulder near full, expressed as a fraction of the pack's own min/max rather than as absolute
 * millivolts, so it holds for different chemistries and cell counts.
 */
data class BatteryVoltageModel(
    /** Pack voltage when the phone reports 0 %. */
    val emptyVolts: Double = 3.6,
    /** Pack voltage at 100 %. */
    val fullVolts: Double = 4.4,
    /**
     * Open-circuit voltage at half charge. Li-ion sits here for most of the discharge, which is
     * why a single "average" number is tempting — and wrong at the ends.
     */
    val nominalVolts: Double = 3.9
) {

    val span: Double get() = (fullVolts - emptyVolts).coerceAtLeast(0.05)

    /**
     * Expected pack voltage at [percent] (0..100), in volts.
     *
     * Shape taken from a real discharge: a steep foot just above empty, a long plateau around the
     * nominal voltage, then a shoulder that climbs to the full charge voltage. Both halves are
     * quadratic so the slope is zero at 50 % and largest at the ends — the opposite of a straight
     * line, which overstates the middle and understates the extremes.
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

    /** State of charge (0..1) implied by a measured pack voltage, inverting [expectedVolts]. */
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

    companion object {
        val DEFAULT = BatteryVoltageModel()

        /** Poco X7 Pro class packs: ~3.6 V empty, ~4.5 V full, ~3.9 V nominal. */
        val PHONE_LITHIUM = BatteryVoltageModel(emptyVolts = 3.6, fullVolts = 4.5, nominalVolts = 3.9)

        /**
         * Builds the model for a configured pack. Series cells multiply every voltage point;
         * parallel strings change capacity, not voltage.
         */
        fun of(configuration: BatteryConfiguration): BatteryVoltageModel {
            val cells = configuration.seriesCells.coerceIn(1, 3)
            val perCell = BatteryVoltageModel(
                emptyVolts = 3.6,
                fullVolts = 4.5,
                nominalVolts = configuration.nominalCellVolts.coerceIn(3.5, 4.0)
            )
            return BatteryVoltageModel(
                emptyVolts = perCell.emptyVolts * cells,
                fullVolts = perCell.fullVolts * cells,
                nominalVolts = perCell.nominalVolts * cells
            )
        }
    }
}
