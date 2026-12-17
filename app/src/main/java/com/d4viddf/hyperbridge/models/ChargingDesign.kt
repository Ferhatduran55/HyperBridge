package com.d4viddf.hyperbridge.models

enum class ChargingLeftDesign {
    CHARGING_SPEED,
    REMAINING_TIME,
    BATTERY_PERCENTAGE,
    ICON_ONLY
}

enum class ChargingRightDesign {
    BATTERY_PERCENTAGE,
    PROGRESS_CIRCLE,
    CHARGING_SPEED,
    REMAINING_TIME,
    NONE
}

enum class ChargingSpeedMode {
    REAL_TIME,
    MAX_NEGOTIATED
}

/**
 * How many decimal places the charging percentage shows.
 *
 * [INTEGER] is the default and mirrors the whole number the system reports (`12%`). The two
 * decimal modes always keep their fraction visible (`12,3%` / `12,34%`) instead of dropping
 * back to a whole number when the estimate's confidence is low — the fraction is fused from
 * the gauge counter and the charge curve, see `BatteryPercentEstimator`.
 */
enum class ChargingPercentPrecision(val decimals: Int) {
    INTEGER(0),
    ONE_DECIMAL(1),
    TWO_DECIMALS(2);

    companion object {
        val DEFAULT = INTEGER

        /** Parses a stored enum name; null when the value is absent or unrecognised. */
        fun parse(value: String?): ChargingPercentPrecision? =
            value?.let { runCatching { ChargingPercentPrecision.valueOf(it) }.getOrNull() }
    }
}

data class ChargingDesignConfig(
    val left: ChargingLeftDesign = ChargingLeftDesign.CHARGING_SPEED,
    val right: ChargingRightDesign = ChargingRightDesign.BATTERY_PERCENTAGE,
    val showExpandedProgressBar: Boolean = true,
    val speedMode: ChargingSpeedMode = ChargingSpeedMode.REAL_TIME,
    /**
     * How the percentage is rendered: as the whole number the system exposes or with one/two
     * decimals (`72,4%` / `72,42%`) from the estimated state of charge.
     */
    val percentPrecision: ChargingPercentPrecision = ChargingPercentPrecision.DEFAULT
)
