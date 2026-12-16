package com.d4viddf.hyperbridge.service.charging

import com.d4viddf.hyperbridge.models.ChargingSpeedMode
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ChargingSource { WIRED, WIRELESS, DOCK }

/** What the charging island shows; two equal states never need a re-render. */
data class ChargingState(
    val percent: Int,
    val isFull: Boolean,
    /** False when plugged in but held (e.g. a charge limit or a weak USB port). */
    val isCharging: Boolean,
    val source: ChargingSource,
    val watts: Int?,
    val minutesToFull: Int?,
    /**
     * Estimated state of charge (two decimals kept). [percent] stays the integer Android reports
     * (what SystemUI and the progress rings use); this is the value the island text shows in its
     * decimal modes (`ChargingDesignConfig.percentPrecision`). Always inside `[percent, percent+1]`.
     */
    val precisePercent: Double = percent.toDouble(),
    /** Where [precisePercent] came from; see `BatteryPercentEstimator.SOURCE_*`. */
    val percentSource: String = "",
    /** 0..1 trust in [precisePercent]; shown as metadata, never used to hide the decimals. */
    val percentConfidence: Double = 0.0,
    /** Live rate in %/min, signed: positive while charging. 0 when unknown. */
    val percentPerMinute: Double = 0.0,
    /**
     * Plugged in, but the pack is still emptying: the charger cannot keep up with the load
     * (gaming, camera, hotspot). Xiaomi keeps reporting "charging" in this state, so the only
     * reliable signal is a negative net current.
     */
    val isSupplyLimited: Boolean = false
) {
    /**
     * Whole-number value for progress bars and rings. Truncated, not rounded: the fraction is
     * never allowed to push a ring past the percentage the system itself reports.
     */
    val progressPercent: Int get() = precisePercent.coerceIn(0.0, 100.0).toInt().coerceIn(0, 100)

    /**
     * True when the estimate's confidence clears the trust threshold. Kept as diagnostics only:
     * the decimal display modes show [precisePercent] regardless, because a decimal switched on in
     * settings must always stay visible.
     */
    val hasPrecisePercent: Boolean get() = percentConfidence >= 0.35
}

object ChargingStateResolver {

    /**
     * What this device's own voltage behaviour has been observed to be. Used to sanity-check
     * readings and to report a plausible pack voltage, never to manufacture one: a modelled
     * voltage that is wrong for the hardware would corrupt every number derived from it.
     */
    @Volatile
    var voltageModel: BatteryVoltageModel = BatteryVoltageModel.DEFAULT

    /**
     * What the phone itself draws while charging. Subtracted from the charger's rating so the
     * estimate describes the power reaching the pack, not the power leaving the charger.
     */
    @Volatile
    var loadModel: ChargingLoadModel = ChargingLoadModel.DEFAULT
    // android.os.BatteryManager constants, inlined so the resolver stays a plain-JVM unit.
    private const val STATUS_CHARGING = 2
    private const val STATUS_FULL = 5
    private const val PLUGGED_USB = 2
    private const val PLUGGED_WIRELESS = 4
    private const val PLUGGED_DOCK = 8

    private const val MAX_PLAUSIBLE_WATTS = 250.0
    private const val MIN_SHOWN_WATTS = 1.0
    private const val MAX_PLAUSIBLE_CHARGE_TIME_MS = 10 * 3_600_000L

    /** Below this confidence the reading is flagged as low trust in diagnostics metadata only. */
    private const val MIN_DISPLAYED_CONFIDENCE = 0.35

    /** Below this net current the charger is no longer winning: the phone is running off the pack. */
    private const val SUPPLY_LIMITED_MA = 60

    /** Returns null when the phone is not on a charger. */
    fun resolve(
        plugged: Int,
        status: Int,
        level: Int,
        scale: Int,
        voltageMillivolts: Int,
        currentNow: Int?,
        chargeTimeRemainingMillis: Long,
        powerMaxWatts: Int = 0,
        quickChargeType: Int = 0,
        maxChargingCurrentMicroamps: Int = 0,
        maxChargingVoltageMicrovolts: Int = 0,
        chargeCounterMicroampHours: Int = 0,
        designCapacityMah: Int = 0,
        speedMode: ChargingSpeedMode = ChargingSpeedMode.REAL_TIME,
        /** Fused fractional reading from [BatteryPercentEstimator], when one is available. */
        precise: PreciseBatteryReading? = null
    ): ChargingState? {
        if (plugged == 0) return null
        val percent = if (scale > 0) (level * 100f / scale).roundToInt().coerceIn(0, 100) else level.coerceIn(0, 100)
        val isFull = status == STATUS_FULL || percent >= 100
        val source = when {
            plugged and PLUGGED_WIRELESS != 0 -> ChargingSource.WIRELESS
            plugged and PLUGGED_DOCK != 0 -> ChargingSource.DOCK
            else -> ChargingSource.WIRED
        }
        val charging = status == STATUS_CHARGING && !isFull
        val negotiatedMax = if (charging) {
            negotiatedMaxWatts(
                powerMaxWatts = powerMaxWatts,
                maxChargingCurrentMicroamps = maxChargingCurrentMicroamps,
                maxChargingVoltageMicrovolts = maxChargingVoltageMicrovolts
            )
        } else null
        val liveWatts = if (charging) {
            watts(
                voltageMillivolts = voltageMillivolts,
                currentNow = currentNow,
                negotiatedMaxWatts = negotiatedMax
            )
        } else null
        // The charger's rating is an input figure, not a pack figure. Discounting the phone's own
        // draw turns it into what the battery actually receives.
        fun toPack(watts: Int?): Int? = watts?.let {
            val net = loadModel.netWatts(it.toDouble()).roundToInt()
            net.coerceAtLeast(1)
        }
        val resolvedWatts = if (charging) {
            when (speedMode) {
                ChargingSpeedMode.MAX_NEGOTIATED -> toPack(negotiatedMax ?: liveWatts)
                ChargingSpeedMode.REAL_TIME -> toPack(liveWatts ?: negotiatedMax)
            }
        } else null
        val remainingMillis = if (charging) {
            estimateChargeTimeRemainingMillis(
                plugged = plugged,
                percent = percent,
                voltageMillivolts = voltageMillivolts,
                currentNow = currentNow,
                systemChargeTimeRemainingMillis = chargeTimeRemainingMillis,
                powerMaxWatts = negotiatedMax ?: powerMaxWatts.coerceAtLeast(0),
                quickChargeType = quickChargeType,
                chargeCounterMicroampHours = chargeCounterMicroampHours,
                designCapacityMah = designCapacityMah
            )
        } else -1L
        val trusted = precise?.takeIf { it.confidence >= MIN_DISPLAYED_CONFIDENCE }
        // The estimator already slides inside the one-percent window, so its fraction is safe to
        // show even when confidence is low: a decimal mode selected in settings must never fall
        // back to a bare whole number. Never let a fused value disagree with the system reading by
        // more than one point.
        val precisePercent = precise?.percent
            ?.coerceIn(percent.toDouble(), (percent + 1).coerceAtMost(100).toDouble())
            ?: percent.toDouble()
        return ChargingState(
            percent = percent,
            isFull = isFull,
            isCharging = charging,
            source = source,
            watts = resolvedWatts,
            minutesToFull = remainingMillis
                .takeIf { charging && it > 0 }
                ?.let { ((it + 59_999) / 60_000).toInt().coerceAtLeast(1) },
            precisePercent = precisePercent,
            percentSource = trusted?.source.orEmpty(),
            percentConfidence = trusted?.confidence ?: 0.0,
            percentPerMinute = if (charging) {
                // Keep the rate consistent with the watts and ETA shown next to it.
                livePercentPerMinute(
                    watts = resolvedWatts,
                    capacityMah = designCapacityMah,
                    percent = percent,
                    voltageMillivolts = voltageMillivolts,
                    source = source,
                    powerMaxWatts = powerMaxWatts,
                    quickChargeType = quickChargeType
                )
            } else 0.0,
            // Plugged in but the pack still empties: the charger is losing to the load. Xiaomi
            // happily keeps reporting "charging" here, so the negative net current is the signal.
            isSupplyLimited = plugged != 0 && (currentNow ?: 0) <= -SUPPLY_LIMITED_MA
        )
    }

    /**
     * Percent per minute implied by the live charge power. Energy lands in the pack at
     * `watts / cellVolts` mA, so `%/min = mA / capacity · 100 / 60`. Without a watt figure the
     * Xiaomi CC/CV curve provides the same number.
     */
    fun livePercentPerMinute(
        watts: Int?,
        capacityMah: Int,
        percent: Int,
        voltageMillivolts: Int,
        source: ChargingSource = ChargingSource.WIRED,
        powerMaxWatts: Int = 0,
        quickChargeType: Int = 0
    ): Double {
        val capacity = capacityMah.takeIf { it in BatteryConfiguration.MIN_CAPACITY_MAH..BatteryConfiguration.MAX_CAPACITY_MAH } ?: 5_000
        // Only a voltage the phone actually reported is used here. A modelled voltage would be a
        // guess about this device's cells, and it is the whole reason an estimate can be badly
        // wrong on hardware whose pack does not match the model. No reading, no voltage maths:
        // the CC/CV curve below does not need one.
        val measuredVolts = normalizedVolts(voltageMillivolts)
        if (watts != null && watts > 0 && measuredVolts != null) {
            val milliamps = watts * 1000.0 / measuredVolts
            return milliamps / capacity * 100.0 / 60.0
        }
        return XiaomiChargeRates.forCharger(source, powerMaxWatts, quickChargeType)
            .percentPerMinute(capacity, percent.toDouble())
    }

    /**
     * Resolves the charger's negotiated maximum power in watts.
     * Prioritizes Xiaomi's sticky broadcast extra `miui.intent.extra.POWER_MAX` and falls back to
     * Android's standard `max_charging_current` / `max_charging_voltage` extras.
     */
    fun negotiatedMaxWatts(
        powerMaxWatts: Int,
        maxChargingCurrentMicroamps: Int = 0,
        maxChargingVoltageMicrovolts: Int = 0
    ): Int? {
        if (powerMaxWatts > 0 && powerMaxWatts <= MAX_PLAUSIBLE_WATTS) {
            return powerMaxWatts
        }
        if (maxChargingCurrentMicroamps <= 0) return null
        val amps = if (maxChargingCurrentMicroamps >= 50_000) {
            maxChargingCurrentMicroamps / 1_000_000.0
        } else {
            maxChargingCurrentMicroamps / 1_000.0
        }
        val volts = when {
            maxChargingVoltageMicrovolts >= 500_000 -> maxChargingVoltageMicrovolts / 1_000_000.0
            maxChargingVoltageMicrovolts >= 1_000 -> maxChargingVoltageMicrovolts / 1_000.0
            else -> 5.0
        }
        val watts = amps * volts
        return watts.takeIf { it in MIN_SHOWN_WATTS..MAX_PLAUSIBLE_WATTS }?.roundToInt()
    }

    /**
     * BATTERY_PROPERTY_CURRENT_NOW is documented in microamps, but vendors disagree on both the
     * unit (some kernels report milliamps) and the sign while charging. Take the magnitude, try
     * microamps first, fall back to milliamps, compensate for dual-cell packs when Xiaomi's
     * negotiated max power indicates a high-wattage dual-cell charger, and drop anything that is
     * not a believable charger.
     */
    fun watts(
        voltageMillivolts: Int,
        currentNow: Int?,
        negotiatedMaxWatts: Int? = null
    ): Int? {
        val volts = normalizedVolts(voltageMillivolts) ?: return null
        val amps = currentAmps(volts, currentNow) ?: return null
        var watts = volts * amps
        if (
            negotiatedMaxWatts != null &&
            negotiatedMaxWatts >= 50 &&
            volts in 3.0..4.65 &&
            watts >= 4.0 &&
            watts < negotiatedMaxWatts * 0.58 &&
            watts * 2.0 <= negotiatedMaxWatts * 1.15
        ) {
            // Dual-cell Xiaomi battery reporting single-cell voltage (~3.8-4.5V) and per-cell current.
            watts *= 2.0
        }
        if (negotiatedMaxWatts != null && watts > negotiatedMaxWatts * 1.15) {
            watts = negotiatedMaxWatts.toDouble()
        }
        return watts.takeIf { it in MIN_SHOWN_WATTS..MAX_PLAUSIBLE_WATTS }?.roundToInt()
    }

    /**
     * Estimates remaining charge duration in milliseconds.
     *
     * On Xiaomi HyperOS, `BatteryManager.computeChargeTimeRemaining()` often returns stale
     * multi-hour historical averages from `batterystats`, whereas Xiaomi's Security app
     * (`com.miui.powercenter.batteryhistory.b` / `BatteryChargeTimeHelper`) computes remaining
     * time using a two-phase CC/CV rate curve based on `POWER_MAX`, `quick_charge_type`, plug
     * type, and battery capacity.
     */
    internal fun estimateChargeTimeRemainingMillis(
        plugged: Int,
        percent: Int,
        voltageMillivolts: Int,
        currentNow: Int?,
        systemChargeTimeRemainingMillis: Long,
        powerMaxWatts: Int,
        quickChargeType: Int,
        chargeCounterMicroampHours: Int,
        designCapacityMah: Int
    ): Long {
        val remainingPercent = (100 - percent).coerceIn(0, 100)
        if (remainingPercent == 0) return -1L

        val hasXiaomiOrCapacityContext =
            powerMaxWatts > 0 || quickChargeType > 0 || designCapacityMah > 0 || chargeCounterMicroampHours > 0

        if (!hasXiaomiOrCapacityContext) {
            return systemChargeTimeRemainingMillis.takeIf { it in 1..MAX_PLAUSIBLE_CHARGE_TIME_MS } ?: -1L
        }

        val capacityMah = resolveCapacityMah(
            designCapacityMah = designCapacityMah,
            chargeCounterMicroampHours = chargeCounterMicroampHours,
            percent = percent
        )

        val profileRemainingMs = xiaomiProfileRemainingMillis(
            plugged = plugged,
            percent = percent,
            capacityMah = capacityMah,
            powerMaxWatts = powerMaxWatts,
            quickChargeType = quickChargeType
        )

        // Only a measured voltage can turn current into watts; without one the profile curve
        // above (or the system estimate) is used instead of inventing a voltage.
        val volts = normalizedVolts(voltageMillivolts)
        val currentMa = volts?.let { currentAmps(it, currentNow) }?.times(1000.0)
        val currentBasedRemainingMs = if (currentMa != null && currentMa >= 250.0) {
            val remainingMah = capacityMah * (remainingPercent / 100.0)
            val taperFactor = if (percent > 90) 1.35 else 1.20
            ((remainingMah / currentMa) * taperFactor * 3_600_000.0).toLong()
        } else -1L

        val hasFastChargeContext = powerMaxWatts > 0 || quickChargeType > 0
        if (hasFastChargeContext) {
            // Replicate Xiaomi SecurityCenter's BatteryChargeTimeHelper primary curve,
            // with light live-current adaptation when the measured current is in family.
            return if (
                currentBasedRemainingMs > 0 &&
                currentBasedRemainingMs in (profileRemainingMs / 2)..(profileRemainingMs * 2)
            ) {
                (profileRemainingMs * 0.75 + currentBasedRemainingMs * 0.25).toLong()
            } else {
                profileRemainingMs
            }
        }

        // Standard/normal charging with capacity context: reject stale battery stats outliers.
        val validSystemMs = systemChargeTimeRemainingMillis.takeIf { it in 1..MAX_PLAUSIBLE_CHARGE_TIME_MS }
        return when {
            validSystemMs != null && currentBasedRemainingMs > 0 &&
                validSystemMs in (currentBasedRemainingMs / 2)..(currentBasedRemainingMs * 2) ->
                ((validSystemMs + currentBasedRemainingMs) / 2)
            currentBasedRemainingMs in 60_000L..MAX_PLAUSIBLE_CHARGE_TIME_MS ->
                currentBasedRemainingMs
            validSystemMs != null && validSystemMs <= profileRemainingMs * 2 ->
                validSystemMs
            else -> profileRemainingMs
        }
    }

    private fun resolveCapacityMah(
        designCapacityMah: Int,
        chargeCounterMicroampHours: Int,
        percent: Int
    ): Int {
        if (designCapacityMah in BatteryConfiguration.MIN_CAPACITY_MAH..BatteryConfiguration.MAX_CAPACITY_MAH) return designCapacityMah
        if (chargeCounterMicroampHours > 0 && percent >= 15) {
            val derived = ((chargeCounterMicroampHours / 1000.0) / (percent / 100.0)).roundToInt()
            if (derived in BatteryConfiguration.MIN_CAPACITY_MAH..BatteryConfiguration.MAX_CAPACITY_MAH) return derived
        }
        return 5_000
    }

    /**
     * Replicates `com.miui.powercenter.batteryhistory.b.f`, `b.h`, and `b.i` from Xiaomi's
     * SecurityCenter (`BatteryChargeTimeHelper`):
     * - `fastRateMa` (`b.i`): Constant-Current (CC) rate in mA
     * - `cvRateMa` (`b.h`): Constant-Voltage (CV) taper rate in mA
     * - Above 90% (`percent > 90`), only `maxChargeTime` (`cvRateMa`) is used; at or below 90%,
     *   the average of `minChargeTime` and `maxChargeTime` is scaled by `(100 - percent) / 100f`.
     */
    private fun xiaomiProfileRemainingMillis(
        plugged: Int,
        percent: Int,
        capacityMah: Int,
        powerMaxWatts: Int,
        quickChargeType: Int
    ): Long {
        // Rates live in XiaomiChargeRates so the estimators and the ETA cannot drift apart.
        val source = when {
            plugged and PLUGGED_WIRELESS != 0 -> ChargingSource.WIRELESS
            plugged and PLUGGED_DOCK != 0 -> ChargingSource.DOCK
            else -> ChargingSource.WIRED
        }
        val rates = if (plugged == PLUGGED_USB && quickChargeType == 0 && powerMaxWatts <= 10) {
            // A plain USB port never quick-charges, whatever the charger advertises.
            XiaomiChargeRates(1_300, 450)
        } else {
            XiaomiChargeRates.forCharger(source, powerMaxWatts, quickChargeType)
        }
        val minFullTimeMs = capacityMah.toLong() * 3_600_000L / rates.fastRateMa
        val maxFullTimeMs = capacityMah.toLong() * 3_600_000L / rates.cvRateMa
        val fullChargeDurationMs = if (percent > XiaomiChargeRates.CV_TAPER_START_PERCENT.toInt()) {
            maxFullTimeMs
        } else {
            (minFullTimeMs / 2) + (maxFullTimeMs / 2)
        }
        val remainingFraction = (100 - percent).coerceIn(0, 100) / 100.0
        return (fullChargeDurationMs * remainingFraction).toLong()
    }

    private fun normalizedVolts(voltageMillivolts: Int): Double? {
        if (voltageMillivolts <= 0) return null
        val mv = if (voltageMillivolts in 1..20) voltageMillivolts * 1000 else voltageMillivolts
        return mv / 1000.0
    }

    private fun currentAmps(volts: Double, currentNow: Int?): Double? {
        if (currentNow == null || currentNow == 0 || currentNow == Int.MIN_VALUE || currentNow == Int.MAX_VALUE) {
            return null
        }
        val raw = abs(currentNow.toLong()).toDouble()
        val candidates = listOf(raw / 1_000_000.0, raw / 1000.0)
        return candidates.firstOrNull { amps ->
            val w = volts * amps
            w in MIN_SHOWN_WATTS..MAX_PLAUSIBLE_WATTS
        }
    }
}

