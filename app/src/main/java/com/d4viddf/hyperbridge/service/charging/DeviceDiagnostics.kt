package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs

/**
 * What the phone itself reports, shown to the user instead of kept hidden.
 *
 * When a battery figure looks wrong, the useful question is "what did the phone actually say?" —
 * not "what does the app think". These readings are the raw inputs every prediction is built
 * from: the kernel's current unit, the system's own capacity figure, the voltages observed so far,
 * and the constants the platform publishes for its power model.
 *
 * Nothing here is derived or corrected. It is a mirror, so a wrong number can be traced instead
 * of guessed at.
 */
data class DeviceReadings(
    /** Manufacturer and model, e.g. `POCO X7 Pro`. */
    val deviceLabel: String = "",
    /** Android version and API level, e.g. `Android 14 (API 34)`. */
    val androidLabel: String = "",
    /** Capacity `PowerProfile` reports, or 0 when the platform hides it. */
    val systemCapacityMah: Int = 0,
    /** Capacity the user entered. */
    val configuredCapacityMah: Int = 0,
    /** Unit the kernel reports `CURRENT_NOW` in, as detected: `µA`, `mA`, or empty when unknown. */
    val currentUnitLabel: String = "",
    /** Last raw `CURRENT_NOW` value, exactly as the kernel returned it. */
    val rawCurrent: Int = 0,
    /** Anchors measured on this device, all zero until observed. */
    val emptyVolts: Double = 0.0,
    val fullVolts: Double = 0.0,
    val chargingFullVolts: Double = 0.0,
    val sagVolts: Double = 0.0,
    /** Readings behind the anchors. */
    val voltageSamples: Int = 0,
    /** Smoothed power the phone keeps for itself while charging, and the samples behind it. */
    val chargingDrawWatts: Double = 0.0,
    val chargingDrawSamples: Int = 0,
    /** `PowerProfile` constants the platform exposes, in mW, as name/value pairs. */
    val powerProfileConstants: List<Pair<String, Int>> = emptyList()
) {
    val hasVoltageAnchors: Boolean get() = emptyVolts > 0.0 || fullVolts > 0.0

    val powerProfileSummary: String
        get() = powerProfileConstants.joinToString(", ") { it.second.toString() }

    companion object {
        /**
         * Which unit the kernel is reporting `CURRENT_NOW` in.
         *
         * Android documents microamps, but several kernels report milliamps, and the two differ by
         * a factor of 1000. A pack drawing thousands of milliamps cannot be doing so in
         * microamps, so the magnitude settles it: anything above the threshold is microamps.
         */
        fun currentUnitFor(raw: Int?): String {
            if (raw == null || raw == 0) return ""
            val magnitude = abs(raw.toLong())
            return if (magnitude >= MICROAMP_THRESHOLD) "µA" else "mA"
        }

        /** Above this, a raw reading can only be microamps: 50 A in mA is not a phone. */
        const val MICROAMP_THRESHOLD = 50_000L
    }
}
