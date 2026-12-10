package com.d4viddf.hyperbridge.service.charging

/**
 * Constant-current (CC) and constant-voltage (CV) rates, in milliamps, used by Xiaomi's
 * SecurityCenter `BatteryChargeTimeHelper` (`com.miui.powercenter.batteryhistory.b`).
 *
 * Xiaomi's batteries do not charge linearly: the pack takes a fast CC rate up to ~90% and then
 * tapers down through the CV phase. Every estimate that wants to be accurate past 90% has to
 * follow that curve, which is also why `BatteryManager.computeChargeTimeRemaining()` (a rolling
 * average from `batterystats`) is off by hours on HyperOS.
 */
data class XiaomiChargeRates(
    val fastRateMa: Int,
    val cvRateMa: Int
) {

    /**
     * Full 0→100% duration in milliseconds. Above 90% Xiaomi only uses the slow CV rate;
     * at or below 90% it averages the CC and CV durations.
     */
    fun fullChargeDurationMillis(capacityMah: Int, percent: Double): Long {
        val minFullTimeMs = capacityMah.toLong() * 3_600_000L / fastRateMa
        val maxFullTimeMs = capacityMah.toLong() * 3_600_000L / cvRateMa
        return if (percent > CV_TAPER_START_PERCENT) {
            maxFullTimeMs
        } else {
            (minFullTimeMs / 2) + (maxFullTimeMs / 2)
        }
    }

    /** Remaining charge time in milliseconds for a battery sitting at [percent]. */
    fun remainingMillis(capacityMah: Int, percent: Double): Long {
        val remainingFraction = (100.0 - percent).coerceIn(0.0, 100.0) / 100.0
        return (fullChargeDurationMillis(capacityMah, percent) * remainingFraction).toLong()
    }

    /**
     * Milliseconds needed to go from [percent] to [percent] + 1, i.e. how long one whole percent
     * lasts on this curve. Monotonic and strictly positive, which makes it safe to interpolate
     * with: the estimator advances the fraction by `elapsed / percentIntervalMillis` and can
     * never overshoot the next integer, however the CC/CV curve bends.
     */
    fun percentIntervalMillis(capacityMah: Int, percent: Int): Long {
        val clamped = percent.coerceIn(0, 99)
        val now = remainingMillis(capacityMah, clamped.toDouble())
        val after = remainingMillis(capacityMah, clamped + 1.0)
        return (now - after).coerceAtLeast(MIN_INTERVAL_MILLIS)
    }

    /** Expected percent-per-minute at [percent]; convenience wrapper over the interval. */
    fun percentPerMinute(capacityMah: Int, percent: Double): Double =
        60_000.0 / percentIntervalMillis(capacityMah, percent.toInt())

    companion object {
        const val CV_TAPER_START_PERCENT = 90.0
        private const val MIN_INTERVAL_MILLIS = 500L

        /**
         * Mirrors the rate table of Xiaomi's `BatteryChargeTimeHelper`, keyed by the charger the
         * system negotiated (`POWER_MAX` / `quick_charge_type`) rather than by peak marketing
         * numbers, so a 67 W phone on a 33 W charger still gets a realistic curve.
         */
        fun forCharger(
            source: ChargingSource,
            powerMaxWatts: Int,
            quickChargeType: Int
        ): XiaomiChargeRates = when {
            source == ChargingSource.WIRELESS -> when {
                powerMaxWatts >= 50 -> XiaomiChargeRates(11_700, 4_500)
                powerMaxWatts >= 30 -> XiaomiChargeRates(5_400, 3_600)
                quickChargeType >= 1 || powerMaxWatts >= 15 -> XiaomiChargeRates(2_700, 1_800)
                else -> XiaomiChargeRates(900, 450)
            }
            // Plain USB port / slow AC adapter.
            source == ChargingSource.WIRED && quickChargeType == 0 && powerMaxWatts <= 10 ->
                XiaomiChargeRates(1_300, 450)
            else -> when {
                powerMaxWatts in 140..250 -> XiaomiChargeRates(36_000, 7_200)
                powerMaxWatts in 89..139 || quickChargeType >= 4 -> XiaomiChargeRates(14_400, 7_200)
                quickChargeType == 3 || powerMaxWatts in 50..88 -> XiaomiChargeRates(9_000, 5_400)
                quickChargeType == 2 || powerMaxWatts in 28..49 -> XiaomiChargeRates(4_500, 2_700)
                quickChargeType == 1 || powerMaxWatts in 15..27 -> XiaomiChargeRates(3_600, 1_800)
                else -> XiaomiChargeRates(1_800, 900)
            }
        }
    }
}
