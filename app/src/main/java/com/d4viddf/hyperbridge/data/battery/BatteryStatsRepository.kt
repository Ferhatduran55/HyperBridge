package com.d4viddf.hyperbridge.data.battery

import com.d4viddf.hyperbridge.data.db.BatterySessionEntity
import com.d4viddf.hyperbridge.data.db.BatteryStatsDao
import com.d4viddf.hyperbridge.service.charging.BatterySession
import com.d4viddf.hyperbridge.service.charging.BatteryStatsAggregator
import com.d4viddf.hyperbridge.service.charging.BatteryStatsSummary
import com.d4viddf.hyperbridge.service.charging.ChargingSource
import com.d4viddf.hyperbridge.service.charging.SessionKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A range of history the statistics screen can ask for. */
enum class BatteryStatsRange(val durationMs: Long) {
    DAY(24L * 60 * 60 * 1000),
    WEEK(7L * 24 * 60 * 60 * 1000),
    MONTH(30L * 24 * 60 * 60 * 1000)
}

/**
 * Everything the statistics screen needs in one snapshot, computed off the main thread.
 */
data class BatteryStatsSnapshot(
    val range: BatteryStatsRange,
    val summary: BatteryStatsSummary,
    val sessions: List<BatterySession>,
    /** Charged-minus-consumed percent, i.e. the net pack movement over the range. */
    val netPercent: Double,
    /** Total energy throughput in Wh (charged + consumed). */
    val totalEnergyWh: Double
)

class BatteryStatsRepository(
    private val dao: BatteryStatsDao,
    private val clock: () -> Long = System::currentTimeMillis
) {

    fun recentSessionsFlow(limit: Int = 100): Flow<List<BatterySession>> =
        dao.getRecentFlow(limit).map { rows -> rows.map { it.toModel() } }

    suspend fun snapshot(range: BatteryStatsRange): BatteryStatsSnapshot {
        val since = clock() - range.durationMs
        val sessions = dao.getSince(since).map { it.toModel() }
        val summary = BatteryStatsAggregator.summarize(sessions)
        return BatteryStatsSnapshot(
            range = range,
            summary = summary,
            sessions = sessions,
            netPercent = roundTenth(summary.chargedPercent - summary.dischargedPercent),
            totalEnergyWh = roundTenth(summary.energyChargedWh + summary.energyConsumedWh)
        )
    }

    /**
     * Records a closed session. Sub-minute sessions are dropped before they hit the table: a
     * charger that was plugged in for three seconds is noise, not a charge cycle, and keeping it
     * would slowly make the "average charging power" meaningless.
     */
    suspend fun record(session: BatterySession) {
        if (session.durationMs < BatteryStatsAggregator.MIN_SESSION_MS) return
        dao.insert(session.toEntity())
    }

    suspend fun recordAll(sessions: List<BatterySession>) {
        val rows = sessions.filter { it.durationMs >= BatteryStatsAggregator.MIN_SESSION_MS }
        if (rows.isNotEmpty()) dao.insertAll(rows.map { it.toEntity() })
    }

    /** Drops everything older than [keepDays] so the table cannot grow without bound. */
    suspend fun prune(keepDays: Int = 180) {
        dao.deleteOlderThan(clock() - keepDays.toLong() * 24 * 60 * 60 * 1000)
    }

    suspend fun clear() = dao.deleteAll()

    suspend fun count(): Int = dao.count()

    private fun roundTenth(value: Double): Double = kotlin.math.round(value * 10) / 10.0

    private fun BatterySessionEntity.toModel() = BatterySession(
        kind = runCatching { SessionKind.valueOf(kind) }.getOrDefault(SessionKind.DISCHARGE),
        startedAtMs = startedAt,
        endedAtMs = endedAt,
        startPercent = startPercent,
        endPercent = endPercent,
        peakPercent = peakPercent,
        source = source?.let { runCatching { ChargingSource.valueOf(it) }.getOrNull() },
        peakWatts = peakWatts,
        capacityMah = capacityMah,
        averageCurrentMa = averageCurrentMa,
        averageVolts = averageVolts
    )

    private fun BatterySession.toEntity() = BatterySessionEntity(
        kind = kind.name,
        startedAt = startedAtMs,
        endedAt = endedAtMs,
        startPercent = startPercent,
        endPercent = endPercent,
        peakPercent = peakPercent,
        source = source?.name,
        peakWatts = peakWatts,
        capacityMah = capacityMah,
        energyWh = energyWh,
        averageCurrentMa = averageCurrentMa,
        averageVolts = averageVolts
    )
}
