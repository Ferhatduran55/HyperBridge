package com.d4viddf.hyperbridge.service.charging

/**
 * Works out how much charge the pack really holds, from the app's own measurements rather than
 * from a table or a guess.
 *
 * The principle is simple and physical: if a session moved the charge by `Δ%` while pushing in
 * `mAh` (∫ current dt), then the capacity that makes those two agree is `mAh / (Δ% / 100)`. Doing
 * that over every usable session, and weighting by how far the level moved (a 2 % blip tells you
 * far less than a 40 % charge), converges on the true capacity quickly — and keeps tracking it as
 * the pack ages.
 *
 * Everything here is pure so it can be tested on a plain JVM.
 */
object BatteryCapacityEstimator {

    /** A session only teaches us something if it moved the level a meaningful amount. */
    const val MIN_DELTA_PERCENT = 5.0

    /** ... and lasted long enough that the current average means something. */
    const val MIN_SESSION_MS = 120_000L

    /**
     * Capacity implied by one session, in mAh, or null when the session cannot support a claim.
     *
     * Uses the session's own average current and duration rather than the reported percentage
     * alone, so a wrong percentage cannot silently skew the capacity.
     */
    fun capacityFrom(session: BatterySession): Int? {
        if (session.durationMs < MIN_SESSION_MS) return null
        if (session.deltaPercent < MIN_DELTA_PERCENT) return null
        val currentMa = session.averageCurrentMa ?: return null
        if (currentMa <= 0) return null
        val milliAmpHours = currentMa * (session.durationMs / 3_600_000.0)
        val implied = milliAmpHours / (session.deltaPercent / 100.0)
        return implied.takeIf { it in 500.0..20_000.0 }?.toInt()
    }

    /**
     * Weighted capacity across many sessions. Deltas weight the average because a wide swing pins
     * the capacity far more tightly than a narrow one.
     */
    fun estimate(sessions: List<BatterySession>): Int? {
        val samples = sessions.mapNotNull { session ->
            capacityFrom(session)?.let { it to weightOf(session) }
        }
        if (samples.isEmpty()) return null
        val totalWeight = samples.sumOf { it.second }
        if (totalWeight <= 0.0) return null
        val weighted = samples.sumOf { it.first * it.second } / totalWeight
        return weighted.takeIf { it > 0 }?.let { Math.round(it).toInt() }
    }

    /**
     * How much one session should count. Squaring the swing punishes narrow sessions sharply: a
     * 6 % blip carries a large relative error in both the current and the level, while a 40-80 %
     * charge pins the capacity down. Duration adds a mild bonus for long, steady sessions.
     */
    private fun weightOf(session: BatterySession): Double {
        val swing = session.deltaPercent.coerceIn(0.0, 100.0)
        val durationBonus = 1.0 + (session.durationMs / 3_600_000.0).coerceIn(0.0, 1.0)
        return swing * swing * durationBonus
    }

    /**
     * How much confidence the measurement deserves, 0..1, from how many sessions back it and how
     * wide the level swing was in total.
     */
    fun confidence(sessions: List<BatterySession>): Double {
        val usable = sessions.filter {
            capacityFrom(it) != null
        }
        if (usable.isEmpty()) return 0.0
        val swing = usable.sumOf { it.deltaPercent }
        val countScore = (usable.size / 6.0).coerceIn(0.0, 1.0)
        val swingScore = (swing / 120.0).coerceIn(0.0, 1.0)
        return (countScore * 0.4 + swingScore * 0.6).coerceIn(0.0, 1.0)
    }
}
