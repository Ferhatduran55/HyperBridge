package com.d4viddf.hyperbridge.service.charging

/**
 * Everything the user tells us about their own pack on first run — the questions Battery Guru asks
 * before it can predict anything.
 *
 * Android only exposes a generic `PowerProfile` capacity, which on most Xiaomi devices is a rounded
 * nominal figure and is often simply wrong after a battery replacement. Two phones with identical
 * nominal capacity can hold very different amounts of charge depending on how the cells are wired,
 * how old they are and how they are used. Nothing here is guessed silently: the values start from
 * the system figure and a middle-of-the-road estimate, and the calibration flow refines them.
 */
data class BatteryConfiguration(
    /** Nominal capacity in mAh the user confirmed (or the system reported). */
    val capacityMah: Int = DEFAULT_CAPACITY_MAH,
    /**
     * Parallel strings inside the pack. This does **not** rescale [capacityMah]: the user states
     * the total capacity they know from the specs or the label, which is what a phone reports.
     * The cell layout only describes how that total is built, and is used for the voltage model.
     */
    val parallelStrings: Int = 1,
    /** Cells in series; pack voltage is `seriesCells` × the nominal cell voltage. */
    val seriesCells: Int = 1,
    /**
     * Cell chemistry's nominal voltage. Li-ion pouch cells in phones are 3.85 V nominal; some
     * budget cells are 3.8 V, and older packs 3.7 V.
     */
    val nominalCellVolts: Double = 3.85,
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

    /** Pack voltage at nominal charge; series cells multiply it, parallel strings don't. */
    val nominalPackVolts: Double
        get() = nominalCellVolts * seriesCells.coerceIn(1, 3)

    /** Capacity per physical cell, shown so the numbers on the pack can be checked. */
    val capacityPerCellMah: Int
        get() = capacityMah / parallelStrings.coerceIn(1, 2).coerceAtLeast(1)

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
        const val MAX_CAPACITY_MAH = 15_000

        val DEFAULT = BatteryConfiguration()

        /** Splits the stored `key=value;…` string the preferences table holds. */
        fun encode(config: BatteryConfiguration): String = buildString {
            append("cfg;1")
            append(";cap=").append(config.capacityMah)
            append(";par=").append(config.parallelStrings)
            append(";ser=").append(config.seriesCells)
            append(";volt=").append(config.nominalCellVolts)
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
                nominalCellVolts = map["volt"]?.toDoubleOrNull()?.takeIf { it in 3.5..4.0 } ?: 3.85,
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
