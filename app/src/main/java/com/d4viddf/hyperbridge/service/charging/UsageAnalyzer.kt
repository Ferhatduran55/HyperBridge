package com.d4viddf.hyperbridge.service.charging

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What this phone's discharge history actually says about how it is used.
 *
 * Asking "light, mixed or heavy?" gets an answer that is a guess about the future. Measuring it
 * does not: the sessions already recorded contain the drain rate, how much of it happens while
 * the phone is working versus idling, and how deep the discharges go. From those three numbers a
 * usage class can be inferred, and — more usefully — the app can say *why*.
 *
 * Everything here is pure, so it is testable on a plain JVM and has no opinion about Android.
 */
data class UsageInsight(
    /** Mean drain across the discharge sessions, in percent per hour. 0 when nothing usable. */
    val drainPercentPerHour: Double = 0.0,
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
    val hasData: Boolean get() = sessionsUsed > 0 && drainPercentPerHour > 0.0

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

        /**
         * Builds the insight from recorded discharge sessions.
         *
         * Only discharge sessions count: a charge session says something about the charger, not
         * about the user. Sessions are weighted by duration, so an eight-hour overnight drain
         * outweighs a four-minute dip.
         */
        fun analyze(sessions: List<BatterySession>, capacityMah: Int): UsageInsight {
            // A session must have lasted long enough to mean something and moved the level at
            // all: a one-minute stretch that did not shift the gauge teaches nothing.
            val usable = sessions.filter {
                it.kind == SessionKind.DISCHARGE &&
                    it.durationMs >= BatteryStatsAggregator.MIN_SESSION_MS &&
                    it.deltaPercent > 0.0
            }
            // A single long session already carries a real measurement; it just is not enough to
            // call the habit settled, which is what `confident` reports separately.
            if (usable.isEmpty()) return EMPTY

            var weightedDrain = 0.0
            var totalHours = 0.0
            var activeSum = 0.0
            var activeWeight = 0.0
            var standbySum = 0.0
            var standbyWeight = 0.0

            usable.forEach { session ->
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

            if (totalHours <= 0.0) return EMPTY
            val drain = (weightedDrain / totalHours).coerceIn(0.0, MAX_PLAUSIBLE_DRAIN)
            val suggestion = classify(drain)
            // Confidence rises with how much time was actually observed, not with how many rows
            // happen to be in the table.
            val confident = totalHours >= CONFIDENT_HOURS && usable.size >= MIN_SESSIONS
            // Full-to-empty at the measured rate, which is what the user recognises as runtime.
            val runtime = if (drain > 0.1) 100.0 / drain else 0.0

            return UsageInsight(
                drainPercentPerHour = drain,
                activeDrawMa = if (activeWeight > 0.0) (activeSum / activeWeight).roundToInt() else 0,
                standbyDrawMa = if (standbyWeight > 0.0) (standbySum / standbyWeight).roundToInt() else 0,
                projectedRuntimeHours = if (capacityMah > 0) runtime.coerceAtMost(MAX_RUNTIME_HOURS) else 0.0,
                suggestion = suggestion,
                confident = confident,
                sessionsUsed = usable.size
            )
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
