package com.d4viddf.hyperbridge.service.charging

/**
 * Everything the user tells us about their own pack on first run.
 *
 * Android only exposes a generic `PowerProfile` capacity, which on most Xiaomi devices is a
 * rounded nominal figure and is often simply wrong after a battery replacement. Packs run from a
 * few thousand to 15000 mAh, in one cell or several, so nothing here is guessed silently: the
 * values start from the system figure and the calibration flow refines them.
 *
 * The user is asked for exactly two things they can read off their own phone — the total capacity
 * and how quickly it discharges in real use. Everything else is measured. Cell counts are gone
 * from the flow on purpose: they are not printed on any phone, users cannot answer them reliably,
 * and a wrong answer corrupts every voltage-based figure. Measured anchors do the job better.
 */
data class BatteryConfiguration(
    /** Nominal capacity in mAh the user confirmed (or the system reported). */
    val capacityMah: Int = DEFAULT_CAPACITY_MAH,
    /**
     * Kept so configurations written by earlier versions still decode. No longer asked: a wrong
     * cell count corrupts every voltage-derived number, and the measured anchors below describe
     * the pack far better than a guess about its wiring.
     */
    val parallelStrings: Int = 1,
    /** Legacy counterpart of [parallelStrings]; see above. */
    val seriesCells: Int = 1,
    /**
     * Measured pack voltage at 0 % and at 100 %, in volts, taken from the phone's own readings.
     * These feed the voltage model and replace the generic per-cell assumption.
     */
    val measuredEmptyVolts: Double = 0.0,
    val measuredFullVolts: Double = 0.0,
    /** High-water mark seen on the charger, and how far it sagged afterwards. */
    val chargingFullVolts: Double = 0.0,
    val restingSagVolts: Double = 0.0,
    /** Readings behind the anchors above; 0 means "not calibrated yet". */
    val voltageSamples: Int = 0,
    /** Manufacturer's rated capacity at 0.2 C, used as the "new" reference for health. */
    val ratedCapacityMah: Int = capacityMah,
    /** How the phone is normally used; only affects how eagerly we trust short observations. */
    val usageProfile: UsageProfile = UsageProfile.MIXED,
    /** True once the user finished the first-run flow with their own values. */
    val configured: Boolean = false,
    /**
     * True once the flow has been shown at all. Dismissing sets this without [configured], so the
     * app stops asking on every visit while still knowing the values are the defaults.
     */
    val offered: Boolean = false,
    /** Full-charge count estimate from this app's own sessions, for the health figure. */
    val chargeCycles: Int = 0
) {
    /**
     * Capacity the gauge is interpreted against. The number the user entered already *is* the
     * pack total, so it is used as-is — multiplying it by the parallel count (as an earlier
     * version did) asked a 6000 mAh phone to enter 3000 to end up with 6000, which is backwards.
     */
    val effectiveCapacityMah: Int
        get() = capacityMah.takeIf { it in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH } ?: DEFAULT_CAPACITY_MAH

    /**
     * Mid-curve voltage: the middle of the measured pair once there is one, otherwise nothing —
     * callers that need a voltage should use the voltage model, which knows the shape.
     */
    val nominalPackVolts: Double
        get() = if (measuredEmptyVolts > 0.0 && measuredFullVolts > measuredEmptyVolts) {
            (measuredEmptyVolts + measuredFullVolts) / 2.0
        } else {
            DEFAULT_NOMINAL_VOLTS
        }

    /** True once this device's own voltage behaviour has been observed. */
    val hasVoltageAnchors: Boolean get() = voltageSamples > 0 && measuredEmptyVolts > 0.0

    /** The anchors in the form the voltage model consumes. */
    fun voltageAnchors(): VoltageAnchors = VoltageAnchors(
        restingEmptyVolts = measuredEmptyVolts,
        restingFullVolts = measuredFullVolts,
        chargingFullVolts = chargingFullVolts,
        settledFullVolts = if (measuredFullVolts > 0.0 && measuredFullVolts < chargingFullVolts) {
            measuredFullVolts
        } else {
            0.0
        },
        samples = voltageSamples
    )

    /** Same configuration with the measured voltage behaviour folded in. */
    fun withVoltageAnchors(anchors: VoltageAnchors): BatteryConfiguration = copy(
        measuredEmptyVolts = anchors.restingEmptyVolts,
        measuredFullVolts = anchors.restingFullVolts,
        chargingFullVolts = anchors.chargingFullVolts,
        restingSagVolts = anchors.restingSagVolts,
        voltageSamples = anchors.samples
    )

    /**
     * Estimated state of health, 0..1: how much of the rated capacity the pack can still hold.
     * Returns null until we have learned enough to say anything.
     */
    fun health(measuredCapacityMah: Int?): Double? {
        val measured = measuredCapacityMah?.takeIf { it in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH } ?: return null
        val rated = ratedCapacityMah.takeIf { it in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH } ?: return null
        return (measured.toDouble() / rated).coerceIn(0.3, 1.15)
    }

    /** mAh that have actually gone into the pack, from a percentage delta and the real capacity. */
    fun milliampsForPercent(deltaPercent: Double): Double = effectiveCapacityMah * deltaPercent / 100.0

    companion object {
        const val DEFAULT_CAPACITY_MAH = 5_000
        const val MIN_CAPACITY_MAH = 2_000
        /** Big-battery phones ship at 15000 mAh; a 20000 ceiling leaves room for future packs. */
        const val MAX_CAPACITY_MAH = 20_000

        /** Fallback mid-curve voltage when nothing has been measured yet. */
        const val DEFAULT_NOMINAL_VOLTS = 3.85

        val DEFAULT = BatteryConfiguration()

        /** Splits the stored `key=value;…` string the preferences table holds. */
        fun encode(config: BatteryConfiguration): String = buildString {
            append("cfg;1")
            append(";cap=").append(config.capacityMah)
            append(";par=").append(config.parallelStrings)
            append(";ser=").append(config.seriesCells)
            append(";vempty=").append(config.measuredEmptyVolts)
            append(";vfull=").append(config.measuredFullVolts)
            append(";vchg=").append(config.chargingFullVolts)
            append(";vsag=").append(config.restingSagVolts)
            append(";vsamp=").append(config.voltageSamples)
            // Kept so an older build reading this string does not lose its nominal voltage.
            append(";volt=").append(DEFAULT_NOMINAL_VOLTS)
            append(";rated=").append(config.ratedCapacityMah)
            append(";usage=").append(config.usageProfile.name)
            append(";done=").append(config.configured)
            append(";offered=").append(config.offered)
            append(";cycles=").append(config.chargeCycles)
        }

        fun decode(encoded: String?): BatteryConfiguration {
            if (encoded.isNullOrBlank() || !encoded.startsWith("cfg;1")) return DEFAULT
            val map = encoded.split(';').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to part.substring(i + 1)
            }.toMap()
            fun int(key: String, fallback: Int) = map[key]?.toIntOrNull() ?: fallback
            return BatteryConfiguration(
                capacityMah = int("cap", DEFAULT_CAPACITY_MAH).coerceIn(MIN_CAPACITY_MAH, MAX_CAPACITY_MAH),
                parallelStrings = int("par", 1).coerceIn(1, 2),
                seriesCells = int("ser", 1).coerceIn(1, 3),
                measuredEmptyVolts = map["vempty"]?.toDoubleOrNull()?.takeIf { it in 2.5..5.0 } ?: 0.0,
                measuredFullVolts = map["vfull"]?.toDoubleOrNull()?.takeIf { it in 3.0..5.5 } ?: 0.0,
                chargingFullVolts = map["vchg"]?.toDoubleOrNull()?.takeIf { it in 3.0..5.5 } ?: 0.0,
                restingSagVolts = map["vsag"]?.toDoubleOrNull()?.takeIf { it in 0.0..0.6 } ?: 0.0,
                voltageSamples = int("vsamp", 0).coerceAtLeast(0),
                ratedCapacityMah = int("rated", DEFAULT_CAPACITY_MAH)
                    .coerceIn(MIN_CAPACITY_MAH, MAX_CAPACITY_MAH),
                usageProfile = UsageProfile.fromName(map["usage"]),
                configured = map["done"]?.toBooleanStrictOrNull() ?: false,
                offered = map["offered"]?.toBooleanStrictOrNull() ?: false,
                chargeCycles = int("cycles", 0).coerceAtLeast(0)
            )
        }
    }
}

/**
 * Coarse usage class. It decides how much evidence the learner demands before it trusts an
 * observation: a gaming phone sees deep discharges and big swings, so a single short window says
 * less than it does on a phone that trickles between 40 % and 70 % all week.
 */
enum class UsageProfile(val minSamplesForTrust: Int) {
    /** Mostly light use, long standby — observations are stable and can be trusted sooner. */
    LIGHT(minSamplesForTrust = 16),

    /** Office/typical mixture; the default. */
    MIXED(minSamplesForTrust = 24),

    /** Gaming, hotspot, camera work: heavy loads, erratic current, needs more evidence. */
    HEAVY(minSamplesForTrust = 40);

    companion object {
        fun fromName(name: String?): UsageProfile =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MIXED
    }
}
