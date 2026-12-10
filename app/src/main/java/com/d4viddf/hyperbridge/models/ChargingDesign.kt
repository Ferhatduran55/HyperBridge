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

data class ChargingDesignConfig(
    val left: ChargingLeftDesign = ChargingLeftDesign.CHARGING_SPEED,
    val right: ChargingRightDesign = ChargingRightDesign.BATTERY_PERCENTAGE,
    val showExpandedProgressBar: Boolean = true,
    val speedMode: ChargingSpeedMode = ChargingSpeedMode.REAL_TIME,
    /**
     * Show the estimated percentage with one decimal (`72,4%`) instead of the whole number the
     * system exposes. On by default; the charging island computes the fraction from the gauge
     * counter and the charge curve, see `BatteryPercentEstimator`.
     */
    val decimalPercent: Boolean = true
)
