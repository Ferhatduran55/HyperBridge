package com.d4viddf.hyperbridge.service.charging

/**
 * How much power the phone itself uses while it charges, so the power that actually reaches the
 * pack can be told apart from the power the charger delivers.
 *
 * This distinction only exists while a cable is connected, and it is the whole reason a charging
 * estimate drifts: a 67 W charger does not put 67 W into the battery. The screen, the modem and the
 * CPU take their share first, and what is left is what fills the pack. A phone sitting idle on a
 * 67 W charger may push 45 W into the battery; the same phone gaming on the same charger may push
 * 12 W. Predicting from the charger's rating alone is therefore wrong by an amount that changes
 * with what the user is doing — which is exactly the error this model removes.
 *
 * The draw is measured, not assumed: the app already knows the negotiated input power and the net
 * current into the pack, and the difference between them is the phone's own consumption. Only when
 * nothing has been measured yet does it fall back to a per-usage-class prior.
 */
data class ChargingLoadModel(
    /** Smoothed measured draw of the phone itself while charging, in watts. */
    val drawWatts: Double = 0.0,
    /** Weighted number of measurements behind [drawWatts]. */
    val samples: Int = 0,
    /** Charger rating the last measurement was taken against, in watts. */
    val lastChargerWatts: Int = 0
) {

    /** True once the draw is a measurement rather than a prior. */
    val isMeasured: Boolean get() = samples >= MIN_SAMPLES && drawWatts > 0.0

    /**
     * Share of the charger's output the phone keeps for itself, 0..1. Shown to the user because it
     * is the number that explains a slow charge on a fast charger.
     */
    fun loadFraction(chargerWatts: Double): Double {
        if (chargerWatts <= 0.0) return 0.0
        return (drawWatts / chargerWatts).coerceIn(0.0, MAX_LOAD_FRACTION)
    }

    /**
     * Power that actually reaches the pack, given a charger rated [chargerWatts].
     *
     * Never returns less than [MIN_PASS_THROUGH] of the input: a phone in standby still charges,
     * and a runaway estimate must not convince the island that a 67 W charger is delivering 2 W.
     */
    fun netWatts(chargerWatts: Double): Double {
        if (chargerWatts <= 0.0) return 0.0
        val net = chargerWatts - drawWatts
        return net.coerceAtLeast(chargerWatts * MIN_PASS_THROUGH)
    }

    /**
     * Folds one measurement in. [chargerWatts] is the negotiated input, [netWatts] the power the
     * pack is actually receiving. Readings that cannot be a real split (net above input, or input
     * too small to be a charger) are ignored rather than smoothed in.
     */
    fun observe(chargerWatts: Double, netWatts: Double): ChargingLoadModel {
        if (chargerWatts < MIN_MEASURABLE_WATTS || netWatts <= 0.0) return this
        if (netWatts > chargerWatts) return this
        val draw = (chargerWatts - netWatts).coerceIn(0.0, chargerWatts * MAX_LOAD_FRACTION)
        val next = if (samples == 0) draw else drawWatts + (draw - drawWatts) * SMOOTHING
        return copy(
            drawWatts = next.coerceIn(0.0, MAX_DRAW_WATTS),
            samples = (samples + 1).coerceAtMost(MAX_SAMPLES),
            lastChargerWatts = chargerWatts.toInt()
        )
    }

    fun encode(): String = listOf(
        "load;1",
        String.format(java.util.Locale.US, "%.2f", drawWatts),
        samples,
        lastChargerWatts
    ).joinToString(";")

    companion object {
        val DEFAULT = ChargingLoadModel()

        /** Below this the charger's own overhead dominates and the split is meaningless. */
        private const val MIN_MEASURABLE_WATTS = 5.0

        /** Measurements needed before the figure is treated as measured rather than a prior. */
        const val MIN_SAMPLES = 20

        /** Bounded so a burst of noise cannot take over the estimate. */
        private const val MAX_SAMPLES = 400

        /** Exponential smoothing: reacts within a few minutes, ignores single odd readings. */
        private const val SMOOTHING = 0.08

        /** A phone never keeps more than this share of the charger's output. */
        const val MAX_LOAD_FRACTION = 0.75

        /** Even a busy phone leaves at least this share for the pack on a real charger. */
        private const val MIN_PASS_THROUGH = 0.25

        /**
         * Upper bound on the inferred draw. Generous on purpose: a phone rendering a game with the
         * screen at full brightness really can pull tens of watts, and clamping low would make the
         * model claim a fast charge that is not happening.
         */
        private const val MAX_DRAW_WATTS = 60.0

        /**
         * Starting point before anything is measured, by declared usage while charging. These are
         * deliberately conservative: too high makes every charge look slow, too low makes a busy
         * phone look like it is charging faster than it is.
         */
        fun priorFor(profile: UsageProfile): Double = when (profile) {
            UsageProfile.LIGHT -> 1.2
            UsageProfile.MIXED -> 2.2
            UsageProfile.HEAVY -> 4.5
        }

        /**
         * The model to start from for a configuration: the measured draw when there is one,
         * otherwise the usage class's prior.
         */
        fun of(configuration: BatteryConfiguration, stored: ChargingLoadModel): ChargingLoadModel {
            if (stored.isMeasured) return stored
            val prior = priorFor(configuration.usageProfile)
            return stored.copy(drawWatts = if (stored.drawWatts > 0.0) stored.drawWatts else prior)
        }

        fun decode(encoded: String?): ChargingLoadModel {
            if (encoded.isNullOrBlank()) return DEFAULT
            val parts = encoded.split(';')
            if (parts.size < 4 || parts[0] != "load" || parts[1] != "1") return DEFAULT
            return ChargingLoadModel(
                drawWatts = parts[2].toDoubleOrNull()?.coerceIn(0.0, MAX_DRAW_WATTS) ?: 0.0,
                samples = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                lastChargerWatts = parts.getOrNull(4)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            )
        }
    }
}
