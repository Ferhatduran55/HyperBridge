package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What this phone's own sessions say about how hard it is worked.
 *
 * Asking "light, mixed or heavy?" gets an answer that is a guess about the future. Measuring it
 * does not, and the sessions already recorded contain the evidence.
 *
 * The primary evidence is the *charging* sessions, because that is the only time this feature
 * reasons about anything: the island, the rate and the time-to-full all exist while a cable is
 * connected. What matters there is not how fast the pack empties afterwards, but how much of the
 * charger's output the phone keeps for itself — a phone gaming on a 67 W charger fills slowly, and
 * that is the case the estimate has to get right.
 *
 * Discharge history is still used, for the two things it is genuinely good at: the drain rate and
 * the projection of how long a full pack lasts. It just no longer decides the usage class on its
 * own.
 *
 * Everything here is pure, so it is testable on a plain JVM and has no opinion about Android.
 */
data class UsageInsight(
    /** Mean drain across the discharge sessions, in percent per hour. 0 when nothing usable. */
    val drainPercentPerHour: Double = 0.0,
    /**
     * Power the phone kept for itself while charging, in watts. This is the figure that explains a
     * slow charge, and the one the class is inferred from when charging history exists.
     */
    val chargingDrawWatts: Double = 0.0,
    /** Share of the charger's output that never reached the pack, 0..1. */
    val chargingOverhead: Double = 0.0,
    /** Mean current while the phone is busy, in mA. */
    val activeDrawMa: Int = 0,
    /** Mean current while the phone is idle, in mA. */
    val standbyDrawMa: Int = 0,
    /** Hours from full to empty at [drainPercentPerHour]. 0 when unknown. */
    val projectedRuntimeHours: Double = 0.0,
    /** What the measurements suggest. */
    val suggestion: UsageProfile = UsageProfile.MIXED,
    /** True when the data actually justifies the suggestion. */
    val confident: Boolean = false,
    /** Sessions that fed the figures. */
    val sessionsUsed: Int = 0
) {
    val hasData: Boolean
        get() = sessionsUsed > 0 && (drainPercentPerHour > 0.0 || chargingDrawWatts > 0.0)

    /** `2.4` — one decimal is enough to explain a charge that feels slow. */
    val drawLabel: String
        get() = String.format(java.util.Locale.US, "%.1f", chargingDrawWatts)

    /** Drain shown as one decimal, for the string that explains the suggestion. */
    val drainLabel: String get() = String.format(java.util.Locale.US, "%.1f", drainPercentPerHour)

    companion object {
        val EMPTY = UsageInsight()

        /** Below this many usable discharge sessions the summary is noise, not evidence. */
        const val MIN_SESSIONS = 2

        /**
         * Drain rate that separates the classes, in percent per hour.
         *
         * A modern 5000 mAh phone idling with messages lands around 4 %/h; a gaming or hotspot
         * session is several times that. The boundaries are deliberately conservative: it is
         * better to under-promise "heavy" than to call a normal day heavy and raise the evidence
         * threshold for no reason.
         */
        const val LIGHT_MAX_PERCENT_PER_HOUR = 6.0
        const val HEAVY_MIN_PERCENT_PER_HOUR = 15.0

        /**
         * Current that divides "the phone is working" from "the phone is waiting", in mA. Below
         * roughly this figure the screen is usually off and the radio is idle.
         */
        const val ACTIVE_DRAW_MA = 350.0

        /** Below this the phone is essentially idle on the charger. */
        const val LIGHT_DRAW_WATTS = 2.0

        /** Above this the phone is being used while plugged in. */
        const val HEAVY_DRAW_WATTS = 4.0

        /**
         * Builds the insight from recorded discharge sessions.
         *
         * Only discharge sessions count: a charge session says something about the charger, not
         * about the user. Sessions are weighted by duration, so an eight-hour overnight drain
         * outweighs a four-minute dip.
         */
        fun analyze(
            sessions: List<BatterySession>,
            capacityMah: Int,
            loadModel: ChargingLoadModel = ChargingLoadModel.DEFAULT
        ): UsageInsight {
            val charges = sessions.filter {
                it.kind == SessionKind.CHARGE &&
                    it.durationMs >= BatteryStatsAggregator.MIN_SESSION_MS &&
                    it.deltaPercent > 0.0 &&
                    (it.peakWatts ?: 0) > 0
            }
            val discharges = sessions.filter {
                it.kind == SessionKind.DISCHARGE &&
                    it.durationMs >= BatteryStatsAggregator.MIN_SESSION_MS &&
                    it.deltaPercent > 0.0
            }
            if (charges.isEmpty() && discharges.isEmpty()) return EMPTY

            // --- charging: how much of the charger the phone keeps ------------------------------
            // Weighted by duration, so a long slow overnight charge counts for more than a blip.
            var chargeHours = 0.0
            var chargerWattsWeighted = 0.0
            charges.forEach { session ->
                val hours = session.durationMs / 3_600_000.0
                val watts = (session.peakWatts ?: 0).toDouble()
                if (watts > 0.0) {
                    chargerWattsWeighted += watts * hours
                    chargeHours += hours
                }
            }
            val avgChargerWatts = if (chargeHours > 0.0) chargerWattsWeighted / chargeHours else 0.0

            // The draw the learner measured. A prior is never used here: an inferred class has to
            // rest on observation, otherwise the app would be agreeing with its own assumption.
            val draw = loadModel.drawWatts.takeIf { loadModel.samples > 0 } ?: 0.0
            val overhead = if (avgChargerWatts > 0.0 && draw > 0.0) {
                (draw / avgChargerWatts).coerceIn(0.0, ChargingLoadModel.MAX_LOAD_FRACTION)
            } else {
                0.0
            }

            // --- discharging: how the pack empties ----------------------------------------------
            var weightedDrain = 0.0
            var totalHours = 0.0
            var activeSum = 0.0
            var activeWeight = 0.0
            var standbySum = 0.0
            var standbyWeight = 0.0

            discharges.forEach { session ->
                val hours = session.durationMs / 3_600_000.0
                val drain = session.deltaPercent / hours
                // Very short sessions can imply absurd rates: one blip must not define the profile.
                if (drain in 0.0..MAX_PLAUSIBLE_DRAIN) {
                    weightedDrain += drain * hours
                    totalHours += hours
                }
                val ma = abs(session.averageCurrentMa ?: 0.0)
                if (ma > 0.0) {
                    if (ma >= ACTIVE_DRAW_MA) {
                        activeSum += ma * hours
                        activeWeight += hours
                    } else {
                        standbySum += ma * hours
                        standbyWeight += hours
                    }
                }
            }

            val drainRate = if (totalHours > 0.0) {
                (weightedDrain / totalHours).coerceIn(0.0, MAX_PLAUSIBLE_DRAIN)
            } else {
                0.0
            }
            // Runtime only means something from discharge data; a charge session cannot provide it.
            val runtime = if (drainRate > 0.1) 100.0 / drainRate else 0.0

            // The class follows the charging draw when that was measured, because the charging
            // draw is what the estimate acts on. Otherwise the drain rate stands in.
            val suggestion = when {
                draw > 0.0 && loadModel.samples > 0 -> classifyFromDraw(draw)
                drainRate > 0.0 -> classify(drainRate)
                else -> UsageProfile.MIXED
            }
            val observedHours = chargeHours + totalHours
            val confident = observedHours >= CONFIDENT_HOURS &&
                (charges.size + discharges.size) >= MIN_SESSIONS

            return UsageInsight(
                drainPercentPerHour = drainRate,
                chargingDrawWatts = draw,
                chargingOverhead = overhead,
                activeDrawMa = if (activeWeight > 0.0) (activeSum / activeWeight).roundToInt() else 0,
                standbyDrawMa = if (standbyWeight > 0.0) (standbySum / standbyWeight).roundToInt() else 0,
                projectedRuntimeHours = runtime.coerceAtMost(MAX_RUNTIME_HOURS),
                suggestion = suggestion,
                confident = confident,
                sessionsUsed = charges.size + discharges.size
            )
        }

        /**
         * Class from the phone's own draw while charging. A phone pulling under 2 W is idle on the
         * charger; above 4 W it is being used while plugged in, which is what makes a charge slow.
         */
        fun classifyFromDraw(drawWatts: Double): UsageProfile = when {
            drawWatts <= 0.0 -> UsageProfile.MIXED
            drawWatts < LIGHT_DRAW_WATTS -> UsageProfile.LIGHT
            drawWatts >= HEAVY_DRAW_WATTS -> UsageProfile.HEAVY
            else -> UsageProfile.MIXED
        }

        fun classify(drainPercentPerHour: Double): UsageProfile = when {
            drainPercentPerHour <= 0.0 -> UsageProfile.MIXED
            drainPercentPerHour < LIGHT_MAX_PERCENT_PER_HOUR -> UsageProfile.LIGHT
            drainPercentPerHour >= HEAVY_MIN_PERCENT_PER_HOUR -> UsageProfile.HEAVY
            else -> UsageProfile.MIXED
        }

        /** A rate above this cannot be a real discharge curve; it is a measurement artefact. */
        private const val MAX_PLAUSIBLE_DRAIN = 60.0

        /** Hours of observed discharge before the suggestion stops being a guess. */
        private const val CONFIDENT_HOURS = 3.0

        private const val MAX_RUNTIME_HOURS = 48.0
    }
}
