package com.d4viddf.hyperbridge.ui.screens.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.d4viddf.hyperbridge.R
import com.d4viddf.hyperbridge.data.AppPreferences
import com.d4viddf.hyperbridge.models.ChargingLeftDesign
import com.d4viddf.hyperbridge.models.ChargingPercentPrecision
import com.d4viddf.hyperbridge.models.ChargingRightDesign
import com.d4viddf.hyperbridge.models.ChargingSpeedMode
import com.d4viddf.hyperbridge.service.charging.CalibrationProgress
import com.d4viddf.hyperbridge.service.charging.ChargingIslandController
import com.d4viddf.hyperbridge.ui.theme.HyperBridgeTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargingSettingsScreen(
    onBack: () -> Unit,
    onOpenStatistics: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = remember { AppPreferences(context) }

    val leftDesign by preferences.chargingLeftDesignFlow.collectAsState(
        initial = ChargingLeftDesign.CHARGING_SPEED
    )
    val rightDesign by preferences.chargingRightDesignFlow.collectAsState(
        initial = ChargingRightDesign.BATTERY_PERCENTAGE
    )
    val speedMode by preferences.chargingSpeedModeFlow.collectAsState(
        initial = ChargingSpeedMode.REAL_TIME
    )
    val showExpandedProgressBar by preferences.chargingExpandedProgressBarFlow.collectAsState(
        initial = true
    )
    val showOnLockscreen by preferences.chargingIslandLockscreenFlow.collectAsState(
        initial = false
    )
    val percentPrecision by preferences.chargingPercentPrecisionFlow.collectAsState(
        initial = ChargingPercentPrecision.DEFAULT
    )
    val statsEnabled by preferences.chargingStatsEnabledFlow.collectAsState(
        initial = true
    )
    val calibrationEnabled by preferences.chargingCalibrationEnabledFlow.collectAsState(
        initial = true
    )
    val performancePlan by preferences.chargingPerformancePlanFlow.collectAsState(
        initial = com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.DEFAULT
    )
    val batteryConfig by preferences.chargingBatteryConfigFlow.collectAsState(
        initial = com.d4viddf.hyperbridge.service.charging.BatteryConfiguration.DEFAULT
    )
    // First run: the setup flow offers itself exactly once, ever. Two separate guards, because a
    // single one has now failed twice in the field:
    //
    //  * `dismissedThisSession` is plain composition state. The flow re-emits `batteryConfig` from
    //    the database every couple of seconds (calibration writes recompose this screen), and a
    //    re-emitted copy still carries `offered = false` until the write lands. Without this latch
    //    the sheet reopens on the very next emission, which is what the user sees as "it comes up
    //    every time".
    //  * the persisted `offered` flag stops it on later launches.
    var showSetup by remember { mutableStateOf(false) }
    var dismissedThisSession by remember { mutableStateOf(false) }
    LaunchedEffect(batteryConfig.configured, batteryConfig.offered, dismissedThisSession) {
        if (!batteryConfig.configured && !batteryConfig.offered && !dismissedThisSession) {
            showSetup = true
        }
    }
    var calibration by remember { mutableStateOf(ChargingIslandController.lastCalibrationProgress) }
    var calibrationReset by remember { mutableStateOf(false) }

    // The listener publishes calibration progress as it learns; poll it while this screen is up.
    LaunchedEffect(calibrationReset) {
        while (true) {
            calibration = ChargingIslandController.lastCalibrationProgress
            delay(2_000)
        }
    }

    ChargingSettingsContent(
        leftDesign = leftDesign,
        rightDesign = rightDesign,
        speedMode = speedMode,
        showExpandedProgressBar = showExpandedProgressBar,
        showOnLockscreen = showOnLockscreen,
        percentPrecision = percentPrecision,
        statsEnabled = statsEnabled,
        calibrationEnabled = calibrationEnabled,
        calibration = calibration,
        performancePlan = performancePlan,
        onPerformancePlanChange = { scope.launch { preferences.setChargingPerformancePlan(it) } },
        batteryConfig = batteryConfig,
        onOpenSetup = { showSetup = true },
        onCalibrationEnabledChange = { scope.launch { preferences.setChargingCalibrationEnabled(it) } },
        onResetCalibration = {
            scope.launch {
                // Wipe the live learner first (it holds the coverage in RAM), then the stored copy.
                ChargingIslandController.requestCalibrationReset()
                preferences.setChargingLearnedProfile(
                    com.d4viddf.hyperbridge.service.charging.LearnedBatteryProfile.EMPTY
                )
                calibration = CalibrationProgress.EMPTY
                calibrationReset = !calibrationReset
                android.widget.Toast.makeText(
                    context,
                    context.getString(R.string.charging_calibration_reset_done),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        },
        onPercentPrecisionChange = { scope.launch { preferences.setChargingPercentPrecision(it) } },
        onStatsEnabledChange = { scope.launch { preferences.setChargingStatsEnabled(it) } },
        onOpenStatistics = onOpenStatistics,
        onLeftDesignChange = { scope.launch { preferences.setChargingLeftDesign(it) } },
        onRightDesignChange = { scope.launch { preferences.setChargingRightDesign(it) } },
        onSpeedModeChange = { scope.launch { preferences.setChargingSpeedMode(it) } },
        onShowExpandedProgressBarChange = { scope.launch { preferences.setChargingExpandedProgressBar(it) } },
        onShowOnLockscreenChange = { scope.launch { preferences.setChargingIslandLockscreen(it) } },
        onBack = onBack
    )

    if (showSetup) {
        ModalBottomSheet(
            onDismissRequest = { showSetup = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            BatteryConfigurationSheet(
                initial = batteryConfig,
                measuredCapacityMah = ChargingIslandController.lastMeasuredCapacityMah,
                usageInsight = ChargingIslandController.lastUsageInsight,
                onDismiss = {
                    // Dismissed, not configured: keep the defaults but stop re-offering the flow.
                    dismissedThisSession = true
                    showSetup = false
                    // Written through the in-memory cache synchronously: the next launch must not
                    // depend on this coroutine surviving the screen going away.
                    preferences.setChargingBatteryConfigNow(batteryConfig.copy(offered = true))
                },
                onSave = {
                    dismissedThisSession = true
                    showSetup = false
                    preferences.setChargingBatteryConfigNow(it.copy(offered = true, configured = true))
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargingSettingsContent(
    leftDesign: ChargingLeftDesign = ChargingLeftDesign.CHARGING_SPEED,
    rightDesign: ChargingRightDesign = ChargingRightDesign.BATTERY_PERCENTAGE,
    speedMode: ChargingSpeedMode = ChargingSpeedMode.REAL_TIME,
    showExpandedProgressBar: Boolean = true,
    showOnLockscreen: Boolean,
    percentPrecision: ChargingPercentPrecision = ChargingPercentPrecision.DEFAULT,
    statsEnabled: Boolean = true,
    calibrationEnabled: Boolean = true,
    calibration: CalibrationProgress = CalibrationProgress.EMPTY,
    performancePlan: com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan =
        com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.DEFAULT,
    onPerformancePlanChange: (com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan) -> Unit = {},
    batteryConfig: com.d4viddf.hyperbridge.service.charging.BatteryConfiguration =
        com.d4viddf.hyperbridge.service.charging.BatteryConfiguration.DEFAULT,
    onOpenSetup: () -> Unit = {},
    onCalibrationEnabledChange: (Boolean) -> Unit = {},
    onResetCalibration: () -> Unit = {},
    onPercentPrecisionChange: (ChargingPercentPrecision) -> Unit = {},
    onStatsEnabledChange: (Boolean) -> Unit = {},
    onOpenStatistics: () -> Unit = {},
    onLeftDesignChange: (ChargingLeftDesign) -> Unit = {},
    onRightDesignChange: (ChargingRightDesign) -> Unit = {},
    onSpeedModeChange: (ChargingSpeedMode) -> Unit = {},
    onShowExpandedProgressBarChange: (Boolean) -> Unit = {},
    onShowOnLockscreenChange: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    var showLeftSheet by remember { mutableStateOf(false) }
    var showRightSheet by remember { mutableStateOf(false) }
    var showSpeedModeSheet by remember { mutableStateOf(false) }
    var showPrecisionSheet by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.charging_island_title)) },
                navigationIcon = {
                    FilledTonalIconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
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
                .padding(16.dp)
        ) {
            Text(
                stringResource(R.string.preview),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(16.dp))

            ChargingIslandPreview(left = leftDesign, right = rightDesign, percentPrecision = percentPrecision)

            Spacer(modifier = Modifier.height(32.dp))

            Text(
                stringResource(R.string.group_configuration),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(16.dp))

            // Configuration Options Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    // Left Content Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showLeftSheet = true }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.left_content),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when (leftDesign) {
                                    ChargingLeftDesign.CHARGING_SPEED -> stringResource(R.string.charging_left_option_speed)
                                    ChargingLeftDesign.REMAINING_TIME -> stringResource(R.string.charging_left_option_remaining_time)
                                    ChargingLeftDesign.BATTERY_PERCENTAGE -> stringResource(R.string.charging_left_option_percentage)
                                    ChargingLeftDesign.ICON_ONLY -> stringResource(R.string.charging_left_option_icon_only)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                    )

                    // Right Content Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showRightSheet = true }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.right_content),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when (rightDesign) {
                                    ChargingRightDesign.BATTERY_PERCENTAGE -> stringResource(R.string.charging_right_option_percentage)
                                    ChargingRightDesign.PROGRESS_CIRCLE -> stringResource(R.string.charging_right_option_progress_circle)
                                    ChargingRightDesign.CHARGING_SPEED -> stringResource(R.string.charging_right_option_speed)
                                    ChargingRightDesign.REMAINING_TIME -> stringResource(R.string.charging_right_option_remaining_time)
                                    ChargingRightDesign.NONE -> stringResource(R.string.charging_right_option_none)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                    )

                    // Charging Speed Mode Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSpeedModeSheet = true }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.charging_speed_mode_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when (speedMode) {
                                    ChargingSpeedMode.REAL_TIME -> stringResource(R.string.charging_speed_mode_real_time)
                                    ChargingSpeedMode.MAX_NEGOTIATED -> stringResource(R.string.charging_speed_mode_max_negotiated)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Expanded Progress Bar Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_charging_bolt),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(20.dp))
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(
                            stringResource(R.string.charging_island_expanded_progress),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.charging_island_expanded_progress_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = showExpandedProgressBar,
                        onCheckedChange = onShowExpandedProgressBarChange
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Lockscreen Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(20.dp))
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(
                            stringResource(R.string.charging_island_lockscreen),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.charging_island_lockscreen_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = showOnLockscreen, onCheckedChange = onShowOnLockscreenChange)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Percentage precision (whole number / one decimal / two decimals)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showPrecisionSheet = true }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BatteryChargingFull,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(20.dp))
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            stringResource(R.string.charging_island_decimal_percent),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.charging_island_decimal_percent_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = precisionLabel(percentPrecision),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Battery statistics
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.BarChart,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(20.dp))
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(
                                stringResource(R.string.charging_island_stats),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.charging_island_stats_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = statsEnabled, onCheckedChange = onStatsEnabledChange)
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenStatistics() }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.charging_stats_open),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.charging_stats_title),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            BatteryConfigCard(config = batteryConfig, onOpen = onOpenSetup)

            Spacer(modifier = Modifier.height(16.dp))

            CalibrationCard(
                enabled = calibrationEnabled,
                progress = calibration,
                onEnabledChange = onCalibrationEnabledChange,
                onReset = onResetCalibration
            )

            Spacer(modifier = Modifier.height(16.dp))

            PerformancePlanCard(
                selected = performancePlan,
                onSelect = onPerformancePlanChange
            )

            Spacer(modifier = Modifier.height(16.dp))

            DeviceReadingsCard(readings = ChargingIslandController.lastDeviceReadings)

            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    // Left Design Bottom Sheet
    if (showLeftSheet) {
        ChargingOptionBottomSheet(
            title = stringResource(R.string.left_content),
            options = ChargingLeftDesign.entries,
            selected = leftDesign,
            labelFor = { option ->
                when (option) {
                    ChargingLeftDesign.CHARGING_SPEED -> stringResource(R.string.charging_left_option_speed)
                    ChargingLeftDesign.REMAINING_TIME -> stringResource(R.string.charging_left_option_remaining_time)
                    ChargingLeftDesign.BATTERY_PERCENTAGE -> stringResource(R.string.charging_left_option_percentage)
                    ChargingLeftDesign.ICON_ONLY -> stringResource(R.string.charging_left_option_icon_only)
                }
            },
            onSelect = { newLeft ->
                onLeftDesignChange(newLeft)
            },
            onDismiss = { showLeftSheet = false }
        )
    }

    // Right Design Bottom Sheet
    if (showRightSheet) {
        ChargingOptionBottomSheet(
            title = stringResource(R.string.right_content),
            options = ChargingRightDesign.entries,
            selected = rightDesign,
            labelFor = { option ->
                when (option) {
                    ChargingRightDesign.BATTERY_PERCENTAGE -> stringResource(R.string.charging_right_option_percentage)
                    ChargingRightDesign.PROGRESS_CIRCLE -> stringResource(R.string.charging_right_option_progress_circle)
                    ChargingRightDesign.CHARGING_SPEED -> stringResource(R.string.charging_right_option_speed)
                    ChargingRightDesign.REMAINING_TIME -> stringResource(R.string.charging_right_option_remaining_time)
                    ChargingRightDesign.NONE -> stringResource(R.string.charging_right_option_none)
                }
            },
            onSelect = { newRight ->
                onRightDesignChange(newRight)
            },
            onDismiss = { showRightSheet = false }
        )
    }

    // Speed Mode Bottom Sheet
    if (showSpeedModeSheet) {
        ChargingOptionBottomSheet(
            title = stringResource(R.string.charging_speed_mode_title),
            options = ChargingSpeedMode.entries,
            selected = speedMode,
            labelFor = { option ->
                when (option) {
                    ChargingSpeedMode.REAL_TIME -> stringResource(R.string.charging_speed_mode_real_time)
                    ChargingSpeedMode.MAX_NEGOTIATED -> stringResource(R.string.charging_speed_mode_max_negotiated)
                }
            },
            onSelect = { newMode ->
                onSpeedModeChange(newMode)
            },
            onDismiss = { showSpeedModeSheet = false }
        )
    }

    // Percentage Precision Bottom Sheet
    if (showPrecisionSheet) {
        ChargingOptionBottomSheet(
            title = stringResource(R.string.charging_island_decimal_percent),
            options = ChargingPercentPrecision.entries,
            selected = percentPrecision,
            labelFor = { option -> precisionLabel(option) },
            onSelect = { onPercentPrecisionChange(it) },
            onDismiss = { showPrecisionSheet = false }
        )
    }
}

/**
 * Self-calibration card: shows how much of the charge curve has been learned, what that means in
 * measurable terms (real current, real drain) and lets the user start over after a battery swap.
 */
@Composable
private fun CalibrationCard(
    enabled: Boolean,
    progress: CalibrationProgress,
    onEnabledChange: (Boolean) -> Unit,
    onReset: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.BatteryChargingFull,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(20.dp))
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        stringResource(R.string.charging_calibration),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.charging_calibration_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }

            if (enabled) {
                Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            stringResource(R.string.charging_calibration_progress, progress.coveragePercent),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            stringResource(R.string.charging_calibration_confidence, progress.confidencePercent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { progress.coverage.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                    Spacer(Modifier.height(10.dp))
                    if (progress.samples > 0) {
                        Text(
                            stringResource(
                                R.string.charging_calibration_charged_range,
                                progress.percentLow,
                                progress.percentHigh
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (progress.chargerLabel.isNotBlank()) {
                            Text(
                                stringResource(R.string.charging_calibration_charger, progress.chargerLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (progress.ccRateMa > 0) {
                            Text(
                                stringResource(R.string.charging_calibration_rates, progress.ccRateMa),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (progress.dischargeMa != 0) {
                            Text(
                                stringResource(
                                    R.string.charging_calibration_discharge,
                                    kotlin.math.abs(progress.dischargeMa)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            if (progress.isCalibrated) R.string.charging_calibration_ready
                            else R.string.charging_calibration_idle
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (progress.isCalibrated) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
            )
            var resetDialogOpen by remember { mutableStateOf(false) }
            if (resetDialogOpen) {
                AlertDialog(
                    onDismissRequest = { resetDialogOpen = false },
                    title = { Text(stringResource(R.string.charging_calibration_reset)) },
                    text = { Text(stringResource(R.string.charging_calibration_reset_desc)) },
                    confirmButton = {
                        TextButton(onClick = {
                            resetDialogOpen = false
                            onReset()
                        }) { Text(stringResource(R.string.charging_calibration_reset_confirm)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { resetDialogOpen = false }) {
                            Text(stringResource(android.R.string.cancel))
                        }
                    }
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { resetDialogOpen = true }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.charging_calibration_reset),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.charging_calibration_reset_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.charging_calibration_reset),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Shows what the app believes about this pack, and reopens the setup flow so it can be corrected
 * later (a battery replacement makes every stored figure wrong).
 */
/**
 * Shows what the phone reports, unedited: model, Android version, the current unit the kernel
 * uses, the capacities involved, the measured voltage anchors, and the platform's own power
 * model. When a figure looks wrong this is where the evidence is, instead of a guess about why.
 */
@Composable
private fun DeviceReadingsCard(
    readings: com.d4viddf.hyperbridge.service.charging.DeviceReadings
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(20.dp))
                Text(
                    text = stringResource(R.string.charging_readings_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.charging_readings_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            ReadingRow(
                label = stringResource(R.string.charging_readings_device),
                value = readings.deviceLabel.ifBlank { "—" }
            )
            ReadingRow(
                label = stringResource(R.string.charging_readings_android),
                value = readings.androidLabel.ifBlank { "—" }
            )
            ReadingRow(
                label = stringResource(R.string.charging_readings_current_unit),
                value = readings.currentUnitLabel.ifBlank { "—" }
            )
            ReadingRow(
                label = stringResource(R.string.charging_readings_raw_current),
                value = if (readings.rawCurrent != 0) readings.rawCurrent.toString() else "—"
            )
            ReadingRow(
                label = stringResource(R.string.charging_readings_system_capacity),
                value = if (readings.systemCapacityMah > 0) {
                    "${readings.systemCapacityMah} mAh"
                } else {
                    stringResource(R.string.charging_readings_hidden)
                }
            )
            ReadingRow(
                label = stringResource(R.string.charging_readings_configured_capacity),
                value = "${readings.configuredCapacityMah} mAh"
            )
            // The anchors only exist once the pack has been seen near empty and near full, which
            // can take days. Show the voltage arriving right now, and add the learned range
            // beneath it once it exists instead of leaving the row on "measuring".
            if (readings.lastVolts > 0.0) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_voltage),
                    value = stringResource(
                        R.string.charging_readings_voltage_now,
                        String.format(java.util.Locale.US, "%.2f", readings.lastVolts)
                    )
                )
            }
            if (readings.hasVoltageAnchors) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_voltage_anchors),
                    value = stringResource(
                        R.string.charging_readings_voltage_value,
                        String.format(java.util.Locale.US, "%.2f", readings.emptyVolts),
                        String.format(java.util.Locale.US, "%.2f", readings.fullVolts)
                    )
                )
            } else if (readings.lastVolts <= 0.0) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_voltage),
                    value = stringResource(R.string.charging_readings_pending)
                )
            }
            if (readings.chargingFullVolts > 0.0) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_charging_peak),
                    value = stringResource(
                        R.string.charging_readings_charging_value,
                        String.format(java.util.Locale.US, "%.2f", readings.chargingFullVolts),
                        String.format(java.util.Locale.US, "%.2f", readings.sagVolts)
                    )
                )
            }
            if (readings.chargingDrawWatts > 0.0) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_load),
                    value = if (readings.chargingDrawSamples >= com.d4viddf.hyperbridge.service.charging.ChargingLoadModel.MIN_SAMPLES) {
                        stringResource(
                            R.string.charging_readings_load_value,
                            String.format(java.util.Locale.US, "%.1f", readings.chargingDrawWatts)
                        )
                    } else {
                        stringResource(
                            R.string.charging_readings_load_early,
                            String.format(java.util.Locale.US, "%.1f", readings.chargingDrawWatts)
                        )
                    }
                )
            }
            if (readings.powerProfileConstants.isNotEmpty()) {
                ReadingRow(
                    label = stringResource(R.string.charging_readings_power_model),
                    value = readings.powerProfileSummary
                )
            }
        }
    }
}

/** One label on the left, its value right-aligned so a list of numbers stays scannable. */
@Composable
private fun ReadingRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f)
        )
    }
}

@Composable
private fun BatteryConfigCard(
    config: com.d4viddf.hyperbridge.service.charging.BatteryConfiguration,
    onOpen: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpen() }
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.BatteryStd,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (config.configured) R.string.battery_setup_recalibrate
                        else R.string.battery_setup_run
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = if (config.configured) {
                        if (config.hasVoltageAnchors) {
                            stringResource(
                                R.string.battery_setup_pack_summary_measured,
                                config.effectiveCapacityMah,
                                String.format(
                                    java.util.Locale.US,
                                    "%.2f",
                                    config.nominalPackVolts
                                )
                            )
                        } else {
                            stringResource(
                                R.string.battery_setup_pack_summary,
                                config.effectiveCapacityMah,
                                String.format(java.util.Locale.US, "%.2f", config.nominalPackVolts)
                            )
                        }
                    } else {
                        stringResource(R.string.battery_setup_run_desc)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Lets the user trade smoothness for power. "System default" is selected out of the box and adds
 * no work at all, so a user who never opens this screen keeps exactly the upstream behaviour.
 */
@Composable
private fun PerformancePlanCard(
    selected: com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan,
    onSelect: (com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan) -> Unit
) {
    val plans = com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.entries
    val labels = mapOf(
        com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.SYSTEM to
            (R.string.charging_plan_system to R.string.charging_plan_system_desc),
        com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.BALANCED to
            (R.string.charging_plan_balanced to R.string.charging_plan_balanced_desc),
        com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.PRECISE to
            (R.string.charging_plan_precise to R.string.charging_plan_precise_desc)
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(vertical = 16.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Speed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(
                        stringResource(R.string.charging_plan),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.charging_plan_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            plans.forEach { plan ->
                val (title, desc) = labels[plan] ?: return@forEach
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = plan == selected,
                            onClick = { onSelect(plan) },
                            role = Role.RadioButton
                        )
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = plan == selected, onClick = { onSelect(plan) })
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            stringResource(title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            stringResource(desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/** Human-readable name of a precision mode, shared by the row, its sheet and the preview. */
@Composable
private fun precisionLabel(precision: ChargingPercentPrecision): String = when (precision) {
    ChargingPercentPrecision.INTEGER -> stringResource(R.string.charging_decimal_integer)
    ChargingPercentPrecision.ONE_DECIMAL -> stringResource(R.string.charging_decimal_one_place)
    ChargingPercentPrecision.TWO_DECIMALS -> stringResource(R.string.charging_decimal_two_places)
}

@Composable
private fun ChargingIslandPreview(
    left: ChargingLeftDesign,
    right: ChargingRightDesign,
    percentPrecision: ChargingPercentPrecision = ChargingPercentPrecision.DEFAULT
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 36.dp, horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black)
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessLow
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                SymmetricalChargingIslandLayout(
                    left = left,
                    right = right,
                    percentPrecision = percentPrecision
                )
            }
        }
    }
}

@Composable
private fun SymmetricalChargingIslandLayout(
    left: ChargingLeftDesign,
    right: ChargingRightDesign,
    modifier: Modifier = Modifier,
    percentPrecision: ChargingPercentPrecision = ChargingPercentPrecision.DEFAULT
) {
    // Mirrors the live island: the whole number in integer mode, one or two decimals otherwise,
    // so the preview cannot drift away from what the notification will show.
    val previewPercent = when (percentPrecision) {
        ChargingPercentPrecision.INTEGER -> "75"
        ChargingPercentPrecision.ONE_DECIMAL -> "74,6"
        ChargingPercentPrecision.TWO_DECIMALS -> "74,63"
    }
    val previewProgress = 0.7463f
    val horizontalPaddingPx = with(LocalDensity.current) { 16.dp.roundToPx() }
    val cameraGapPx = with(LocalDensity.current) { 10.dp.roundToPx() }
    val minSideWidthPx = with(LocalDensity.current) { 16.dp.roundToPx() }
    val pillHeightPx = with(LocalDensity.current) { 44.dp.roundToPx() }

    Layout(
        modifier = modifier,
        content = {
            // Measurable 0: Left Content
            Box(contentAlignment = Alignment.CenterStart) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.ic_charging_bolt),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    if (left != ChargingLeftDesign.ICON_ONLY) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when (left) {
                                ChargingLeftDesign.CHARGING_SPEED -> stringResource(R.string.charging_island_watts, 67)
                                ChargingLeftDesign.REMAINING_TIME -> stringResource(R.string.charging_island_minutes, 25)
                                ChargingLeftDesign.BATTERY_PERCENTAGE -> "$previewPercent%"
                                ChargingLeftDesign.ICON_ONLY -> ""
                            },
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            // Measurable 1: Camera Cutout (Realistic punch-hole)
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E1E1E)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0F0F0F))
                )
            }

            // Measurable 2: Right Content
            Box(contentAlignment = Alignment.CenterEnd) {
                when (right) {
                    ChargingRightDesign.BATTERY_PERCENTAGE -> {
                        Text(
                            text = "$previewPercent%",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                    ChargingRightDesign.PROGRESS_CIRCLE -> {
                        CircularProgressIndicator(
                            progress = { previewProgress },
                            modifier = Modifier.size(16.dp),
                            color = Color(0xFF34C759),
                            trackColor = Color.DarkGray,
                            strokeWidth = 2.dp
                        )
                    }
                    ChargingRightDesign.CHARGING_SPEED -> {
                        Text(
                            text = stringResource(R.string.charging_island_watts, 67),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                    ChargingRightDesign.REMAINING_TIME -> {
                        Text(
                            text = stringResource(R.string.charging_island_minutes, 25),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                    ChargingRightDesign.NONE -> {
                        // Empty slot
                    }
                }
            }
        }
    ) { measurables, constraints ->
        val unconstrained = constraints.copy(minWidth = 0, minHeight = 0)
        val leftPlaceable = measurables[0].measure(unconstrained)
        val cameraPlaceable = measurables[1].measure(unconstrained)
        val rightPlaceable = measurables[2].measure(unconstrained)

        // Make left and right symmetrical by taking the width of the widest side
        val sideWidth = maxOf(leftPlaceable.width, rightPlaceable.width, minSideWidthPx)

        val totalWidth = (horizontalPaddingPx * 2) + (sideWidth * 2) + cameraPlaceable.width + (cameraGapPx * 2)
        val totalHeight = pillHeightPx

        layout(totalWidth, totalHeight) {
            leftPlaceable.placeRelative(
                x = horizontalPaddingPx,
                y = (totalHeight - leftPlaceable.height) / 2
            )

            val cameraX = horizontalPaddingPx + sideWidth + cameraGapPx
            cameraPlaceable.placeRelative(
                x = cameraX,
                y = (totalHeight - cameraPlaceable.height) / 2
            )

            val rightX = totalWidth - horizontalPaddingPx - rightPlaceable.width
            rightPlaceable.placeRelative(
                x = rightX,
                y = (totalHeight - rightPlaceable.height) / 2
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChargingOptionBottomSheet(
    title: String,
    options: List<T>,
    selected: T,
    labelFor: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(16.dp))

            options.forEach { option ->
                val isSelected = option == selected
                Surface(
                    onClick = {
                        onSelect(option)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        Color.Transparent
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = labelFor(option),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        RadioButton(
                            selected = isSelected,
                            onClick = null
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun ChargingSettingsPreview() {
    HyperBridgeTheme {
        ChargingSettingsContent(
            leftDesign = ChargingLeftDesign.CHARGING_SPEED,
            rightDesign = ChargingRightDesign.BATTERY_PERCENTAGE,
            showExpandedProgressBar = true,
            showOnLockscreen = true,
            percentPrecision = ChargingPercentPrecision.ONE_DECIMAL,
            statsEnabled = true,
            calibrationEnabled = true,
            calibration = CalibrationProgress.EMPTY,
            performancePlan = com.d4viddf.hyperbridge.service.charging.ChargingPerformancePlan.DEFAULT,
            onLeftDesignChange = {},
            onRightDesignChange = {},
            onShowExpandedProgressBarChange = {},
            onShowOnLockscreenChange = {},
            onBack = {}
        )
    }
}

@Preview(showBackground = true)
@Composable
fun ChargingIslandPreviewVariants() {
    HyperBridgeTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ChargingIslandPreview(ChargingLeftDesign.CHARGING_SPEED, ChargingRightDesign.BATTERY_PERCENTAGE)
            ChargingIslandPreview(ChargingLeftDesign.REMAINING_TIME, ChargingRightDesign.PROGRESS_CIRCLE)
            ChargingIslandPreview(ChargingLeftDesign.ICON_ONLY, ChargingRightDesign.CHARGING_SPEED)
            ChargingIslandPreview(
                ChargingLeftDesign.BATTERY_PERCENTAGE,
                ChargingRightDesign.BATTERY_PERCENTAGE,
                ChargingPercentPrecision.TWO_DECIMALS
            )
        }
    }
}
