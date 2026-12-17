package com.d4viddf.hyperbridge.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One completed charge or discharge stretch, as recorded by the charging island controller.
 *
 * Durations are stored as milliseconds and percentages as one-decimal doubles, so the statistics
 * screen can re-derive energy (`capacity · Δ% · nominal volts`) without keeping raw samples —
 * which would cost a row every five seconds for the lifetime of the install.
 */
@Entity(
    tableName = "battery_sessions",
    indices = [Index("startedAt"), Index("kind")]
)
data class BatterySessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** "CHARGE" or "DISCHARGE" — [com.d4viddf.hyperbridge.service.charging.SessionKind]. */
    val kind: String,
    val startedAt: Long,
    val endedAt: Long,
    val startPercent: Double,
    val endPercent: Double,
    val peakPercent: Double,
    /** "WIRED", "WIRELESS", "DOCK"; null for discharge sessions. */
    val source: String? = null,
    val peakWatts: Int? = null,
    @ColumnInfo(name = "capacityMah") val capacityMah: Int,
    /** Estimated energy moved in Wh, precomputed at insert time. */
    val energyWh: Double,
    /** Average pack current in mA over the session (charging-positive); null when unknown. */
    val averageCurrentMa: Double? = null,
    /**
     * Mean pack voltage measured during the session, in volts; 0 when the phone never reported
     * one. The energy figure was computed from this, so re-reading an old row keeps its number.
     */
    @ColumnInfo(name = "averageVolts") val averageVolts: Double = 0.0
)

@Dao
interface BatteryStatsDao {

    @Insert
    suspend fun insert(session: BatterySessionEntity): Long

    @Insert
    suspend fun insertAll(sessions: List<BatterySessionEntity>)

    @Query("SELECT * FROM battery_sessions WHERE endedAt >= :since ORDER BY startedAt DESC")
    suspend fun getSince(since: Long): List<BatterySessionEntity>

    @Query("SELECT * FROM battery_sessions ORDER BY startedAt DESC LIMIT :limit")
    fun getRecentFlow(limit: Int): Flow<List<BatterySessionEntity>>

    @Query("SELECT * FROM battery_sessions WHERE kind = :kind ORDER BY startedAt DESC LIMIT :limit")
    suspend fun getRecentOfKind(kind: String, limit: Int): List<BatterySessionEntity>

    @Query("DELETE FROM battery_sessions WHERE startedAt < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM battery_sessions")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM battery_sessions")
    suspend fun count(): Int

    @Query("SELECT MAX(endedAt) FROM battery_sessions")
    suspend fun lastRecordedAt(): Long?
}
