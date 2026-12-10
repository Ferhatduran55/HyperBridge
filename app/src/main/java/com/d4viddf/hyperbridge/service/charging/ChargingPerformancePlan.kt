package com.d4viddf.hyperbridge.service.charging

/**
 * How hard the charging island is allowed to work.
 *
 * The percentages only look "live" if the island re-reads the battery more often than Android
 * broadcasts it, and every extra read costs a little power. Rather than guessing a single interval
 * for everyone, the plan is an explicit, user-visible trade-off between smoothness and battery.
 *
 * [SYSTEM] is the default and deliberately does *no* extra work: the island only updates when
 * HyperOS pushes a battery broadcast, exactly like the rest of HyperBridge. Anything faster is an
 * opt-in.
 */
enum class ChargingPerformancePlan(
    /** Extra polling period in ms; 0 means "only react to system broadcasts". */
    val pollIntervalMs: Long,
    /** How many current samples are averaged to keep the wattage from flickering. */
    val currentWindow: Int,
    /** Distinguish charging (net inflow) from "powered but draining" from this share onwards. */
    val adaptiveRefresh: Boolean
) {
    /** HyperOS-driven only. No polling, no extra wakeups — the default. */
    SYSTEM(pollIntervalMs = 0L, currentWindow = 3, adaptiveRefresh = false),

    /** Balanced: one cheap read a second while charging, none while unplugged. */
    BALANCED(pollIntervalMs = 1_000L, currentWindow = 4, adaptiveRefresh = true),

    /** Smoothest readout: four reads a second while charging. Costs the most power. */
    PRECISE(pollIntervalMs = 250L, currentWindow = 5, adaptiveRefresh = true);

    val pollingEnabled: Boolean get() = pollIntervalMs > 0L

    companion object {
        val DEFAULT = SYSTEM

        fun fromName(name: String?): ChargingPerformancePlan =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DEFAULT
    }
}
