package com.d4viddf.hyperbridge.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.TrendingDown
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.d4viddf.hyperbridge.R
import com.d4viddf.hyperbridge.data.AppPreferences
import com.d4viddf.hyperbridge.data.battery.BatteryStatsRange
import com.d4viddf.hyperbridge.data.battery.BatteryStatsRepository
import com.d4viddf.hyperbridge.data.battery.BatteryStatsSnapshot
import com.d4viddf.hyperbridge.data.db.AppDatabase
import com.d4viddf.hyperbridge.models.ChargingPercentPrecision
import com.d4viddf.hyperbridge.service.charging.BatteryFormat
import com.d4viddf.hyperbridge.service.charging.BatterySession
import com.d4viddf.hyperbridge.service.charging.ChargingIslandController
import com.d4viddf.hyperbridge.service.charging.CalibrationProgress
import com.d4viddf.hyperbridge.service.charging.ChargingSource
import com.d4viddf.hyperbridge.service.charging.SessionKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Battery statistics and the live state of charge.
 *
 * Everything on this screen comes from [BatteryStatsRepository]: the live block reads the last
 * recorded reading (or a fresh sample while the charging island service is running) and the
 * counters aggregate the sessions the island wrote. Nothing here polls the battery directly, so
 * the screen stays cheap and never competes with the notification listener.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatteryStatsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember {
        BatteryStatsRepository(AppDatabase.getDatabase(context).batteryStatsDao())
    }

    var range by remember { mutableStateOf(BatteryStatsRange.DAY) }
    var snapshot by remember { mutableStateOf<BatteryStatsSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var cleared by remember { mutableStateOf(false) }
    var liveState by remember { mutableStateOf(ChargingIslandController.lastLiveState) }
    var calibration by remember { mutableStateOf(ChargingIslandController.lastCalibrationProgress) }
    val preferences = remember { AppPreferences(context) }
    val percentPrecision by preferences.chargingPercentPrecisionFlow.collectAsState(
        initial = ChargingPercentPrecision.DEFAULT
    )

    // The listener publishes on its own cadence; a light tick keeps the live card honest while
    // the screen is visible without waking anything in the background.
    LaunchedEffect(Unit) {
        while (true) {
            liveState = ChargingIslandController.lastLiveState
            calibration = ChargingIslandController.lastCalibrationProgress
            delay(5_000)
        }
    }

    LaunchedEffect(range, cleared) {
        loading = true
        snapshot = repository.snapshot(range)
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.charging_stats_title)) },
                navigationIcon = {
                    FilledTonalIconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                repository.clear()
                                cleared = !cleared
                            }
                        }
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.charging_stats_clear))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LiveReadingCard(liveState, percentPrecision)
            CalibrationStatusCard(calibration)

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                BatteryStatsRange.entries.forEachIndexed { index, entry ->
                    SegmentedButton(
                        selected = range == entry,
                        onClick = { range = entry },
                        shape = SegmentedButtonDefaults.itemShape(index, BatteryStatsRange.entries.size)
                    ) {
                        Text(
                            stringResource(
                                when (entry) {
                                    BatteryStatsRange.DAY -> R.string.charging_stats_range_day
                                    BatteryStatsRange.WEEK -> R.string.charging_stats_range_week
                                    BatteryStatsRange.MONTH -> R.string.charging_stats_range_month
                                }
                            )
                        )
                    }
                }
            }

            if (loading && snapshot == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                val data = snapshot
                if (data == null || (data.summary.chargeCount + data.summary.dischargeCount) == 0) {
                    EmptyStatsCard()
                } else {
                    EnergyTotalsCard(data)
                    RateCard(data)
                    CountsCard(data)
                    SessionsCard(data.sessions)
                }
            }
        }
    }
}

@Composable
private fun EmptyStatsCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                stringResource(R.string.charging_stats_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Live values while the phone is on a charger. [ChargingIslandController.lastLiveState] is
 * published by the notification listener, so this costs nothing when the service is not
 * running and still shows the last known reading right after opening the screen.
 */
@Composable
private fun LiveReadingCard(
    state: com.d4viddf.hyperbridge.service.charging.ChargingState?,
    percentPrecision: ChargingPercentPrecision = ChargingPercentPrecision.DEFAULT
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.BatteryChargingFull,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.charging_stats_live),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                val percentText = state?.let {
                    // Mirrors the island: a decimal mode always keeps its decimals visible, the
                    // integer mode shows the whole number Android reports.
                    if (percentPrecision == ChargingPercentPrecision.INTEGER) {
                        stringResource(R.string.charging_stats_live_percent, it.percent.toString())
                    } else {
                        stringResource(
                            R.string.charging_stats_live_percent,
                            BatteryFormat.percentNumber(it.precisePercent, percentPrecision)
                        )
                    }
                } ?: "—"
                Text(
                    percentText,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(10.dp))
            if (state == null) {
                Text(
                    stringResource(R.string.charging_stats_idle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LabeledValue(
                        label = stringResource(R.string.charging_stats_live_power),
                        value = state.watts?.let { stringResource(R.string.charging_stats_power, it.toString()) } ?: "—"
                    )
                    LabeledValue(
                        label = stringResource(R.string.charging_stats_rate_label),
                        value = stringResource(
                            R.string.charging_stats_rate,
                            BatteryFormat.percentOneDecimal(state.percentPerMinute * 60.0)
                        )
                    )
                    LabeledValue(
                        label = stringResource(R.string.charging_island_title),
                        value = when (state.source) {
                            ChargingSource.WIRELESS -> stringResource(R.string.charging_island_wireless)
                            else -> stringResource(R.string.charging_island_charging)
                        }
                    )
                }
            }
        }
    }
}

/** How well this phone is calibrated; the accuracy of every number on this screen depends on it. */
@Composable
private fun CalibrationStatusCard(progress: CalibrationProgress) {
    if (progress.samples == 0 && progress.coverage == 0.0) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The title yields to the progress line instead of the other way round: a long
                // translation ("Pil kalibrasyonu") used to be squeezed to one letter per line
                // beside the figure, so the card became a column of stray letters.
                Text(
                    stringResource(R.string.charging_calibration),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.charging_calibration_progress, progress.coveragePercent),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress.coverage.toFloat() },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (progress.isCalibrated) {
                    stringResource(R.string.charging_calibration_ready)
                } else {
                    stringResource(R.string.charging_calibration_idle)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Charged vs consumed energy for the selected range, drawn as a simple ratio bar. */
@Composable
private fun EnergyTotalsCard(data: BatteryStatsSnapshot) {
    val charged = data.summary.energyChargedWh
    val consumed = data.summary.energyConsumedWh
    val total = (charged + consumed).takeIf { it > 0.0 } ?: 1.0
    val chargedFraction = (charged / total).toFloat().coerceIn(0f, 1f)

    StatsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Bolt, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.charging_stats_charged),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                stringResource(
                    R.string.charging_stats_energy,
                    BatteryFormat.wattHours(charged)
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) {
            LinearProgressIndicator(
                progress = { chargedFraction },
                modifier = Modifier.fillMaxWidth().height(10.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.tertiary
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatPill(
                label = stringResource(R.string.charging_stats_charged_percent, BatteryFormat.percentOneDecimal(data.summary.chargedPercent)),
                value = stringResource(R.string.charging_stats_energy, BatteryFormat.wattHours(charged))
            )
            StatPill(
                label = stringResource(R.string.charging_stats_consumed_percent, BatteryFormat.percentOneDecimal(data.summary.dischargedPercent)),
                value = stringResource(R.string.charging_stats_energy, BatteryFormat.wattHours(consumed))
            )
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LabeledValue(
                label = stringResource(R.string.charging_stats_net),
                value = stringResource(
                    R.string.charging_island_percentage_decimal,
                    BatteryFormat.percentWithSign(data.netPercent)
                )
            )
            LabeledValue(
                label = stringResource(R.string.charging_stats_energy_total),
                value = stringResource(
                    R.string.charging_stats_energy,
                    BatteryFormat.wattHours(data.totalEnergyWh)
                )
            )
        }
    }
}

@Composable
private fun RateCard(data: BatteryStatsSnapshot) {
    StatsCard {
        Text(
            stringResource(R.string.charging_stats_live),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(12.dp))
        val fastest = data.summary.fastestChargeWatts
        val fastestPercent = data.summary.fastestChargePercentPerHour
        val avgCharge = data.summary.averageChargeWatts
        val avgDraw = data.summary.averageDrawWatts

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            IconValue(
                icon = Icons.Outlined.TrendingUp,
                label = stringResource(R.string.charging_stats_fastest),
                value = fastest?.let { stringResource(R.string.charging_stats_power, it.toString()) }
                    ?: fastestPercent?.let {
                        stringResource(R.string.charging_stats_rate, BatteryFormat.percentOneDecimal(it))
                    }
                    ?: "—"
            )
            IconValue(
                icon = Icons.Outlined.Bolt,
                label = stringResource(R.string.charging_stats_avg_charge_power),
                value = avgCharge?.let { stringResource(R.string.charging_stats_power, BatteryFormat.watts(it)) } ?: "—"
            )
            IconValue(
                icon = Icons.Outlined.TrendingDown,
                label = stringResource(R.string.charging_stats_avg_draw),
                value = avgDraw?.let { stringResource(R.string.charging_stats_power, BatteryFormat.watts(it)) } ?: "—"
            )
        }
    }
}

@Composable
private fun CountsCard(data: BatteryStatsSnapshot) {
    StatsCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LabeledValue(
                label = stringResource(R.string.charging_stats_charge_count),
                value = data.summary.chargeCount.toString()
            )
            LabeledValue(
                label = stringResource(R.string.charging_stats_discharge_count),
                value = data.summary.dischargeCount.toString()
            )
            LabeledValue(
                label = stringResource(R.string.charging_stats_sessions),
                value = formatDuration(data.summary.totalChargeMs + data.summary.totalDischargeMs)
            )
        }
    }
}

@Composable
private fun SessionsCard(sessions: List<BatterySession>) {
    if (sessions.isEmpty()) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Text(
                stringResource(R.string.charging_stats_sessions),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .semantics { heading() }
            )
            sessions.take(20).forEachIndexed { index, session ->
                SessionRow(session)
                if (index != sessions.take(20).lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
            }
        }
    }
}

@Composable
private fun SessionRow(session: BatterySession) {
    val charging = session.kind == SessionKind.CHARGE
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(
                    if (charging) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.tertiaryContainer
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (charging) Icons.Outlined.Bolt else Icons.Outlined.TrendingDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (charging) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(
                    if (charging) R.string.charging_stats_session_charge
                    else R.string.charging_stats_session_discharge,
                    BatteryFormat.percentOneDecimal(session.startPercent),
                    BatteryFormat.percentOneDecimal(session.endPercent)
                ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(session.startedAtMs)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                stringResource(
                    R.string.charging_stats_energy,
                    BatteryFormat.wattHours(session.energyWh)
                ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = formatDuration(session.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatsCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) { content() }
    }
}

@Composable
private fun StatPill(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun IconValue(icon: ImageVector, label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun formatDuration(durationMs: Long): String {
    val (hours, minutes) = BatteryFormat.splitDuration(durationMs)
    return if (hours > 0) {
        stringResource(R.string.charging_stats_duration_hours, hours.toInt(), minutes.toInt())
    } else {
        stringResource(R.string.charging_stats_duration_minutes, minutes.toInt().coerceAtLeast(1))
    }
}
