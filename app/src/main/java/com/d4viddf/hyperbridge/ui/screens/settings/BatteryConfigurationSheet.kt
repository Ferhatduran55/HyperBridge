package com.d4viddf.hyperbridge.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.d4viddf.hyperbridge.R
import com.d4viddf.hyperbridge.service.charging.BatteryConfiguration
import com.d4viddf.hyperbridge.service.charging.UsageInsight
import com.d4viddf.hyperbridge.service.charging.UsageProfile

/**
 * First-run battery setup.
 *
 * The wording and the flow follow one rule: the user is only ever asked for numbers they can
 * actually read off their own device (the specs sheet, the session numbers the app itself
 * measures). Capacity is asked **once**, as the total the phone reports.
 *
 * There is deliberately no "how are your cells wired?" question. No phone prints its cell count,
 * users cannot answer it reliably, and a wrong answer silently corrupts every voltage-derived
 * number — which is exactly the failure the flow exists to avoid. The app measures this device's
 * own empty/full voltages instead, so the curve describes the hardware without asking about it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatteryConfigurationSheet(
    initial: BatteryConfiguration,
    measuredCapacityMah: Int? = null,
    usageInsight: UsageInsight = UsageInsight.EMPTY,
    onDismiss: () -> Unit,
    onSave: (BatteryConfiguration) -> Unit
) {
    // Local alias: the step body reads better with a short name, and it keeps the summary
    // rendering independent of the parameter name.
    val insight = usageInsight
    var step by remember { mutableIntStateOf(0) }
    var capacity by remember { mutableIntStateOf(initial.capacityMah) }
    var customCapacity by remember { mutableStateOf("") }
    // Preselect from what the sessions measured, so the common case needs no interaction at all.
    var usage by remember {
        mutableStateOf(
            if (usageInsight.hasData) usageInsight.suggestion else initial.usageProfile
        )
    }

    val steps = 3

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier
                .padding(24.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.battery_setup_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.battery_setup_skip))
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (step + 1).toFloat() / steps },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.battery_setup_step, step + 1, steps),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))

            when (step) {
                // ---------------------------------------------------------------- capacity
                0 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_capacity_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.battery_setup_capacity_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.battery_setup_capacity_value, capacity),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    // Presets cover the range real phones ship with, so nobody has to hunt for
                    // their number with a slider.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        CAPACITY_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = capacity == preset,
                                onClick = { capacity = preset; customCapacity = "" },
                                label = { Text("$preset") }
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = customCapacity,
                        onValueChange = { text ->
                            customCapacity = text.filter { it.isDigit() }.take(5)
                            customCapacity.toIntOrNull()?.let { typed ->
                                if (typed in BatteryConfiguration.MIN_CAPACITY_MAH..BatteryConfiguration.MAX_CAPACITY_MAH) {
                                    capacity = typed
                                }
                            }
                        },
                        label = { Text(stringResource(R.string.battery_setup_capacity_other)) },
                        suffix = { Text("mAh") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = KeyboardType.Number
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(
                            R.string.battery_setup_capacity_range,
                            BatteryConfiguration.MIN_CAPACITY_MAH,
                            BatteryConfiguration.MAX_CAPACITY_MAH
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // --------------------------------------------------------- measured voltage
                1 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_voltage_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.battery_setup_voltage_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                    val empty = initial.measuredEmptyVolts
                    val full = initial.measuredFullVolts
                    val chargingFull = initial.chargingFullVolts
                    Text(
                        text = if (empty > 0.0 || full > 0.0) {
                            stringResource(R.string.battery_setup_voltage_measured, fmt(empty), fmt(full))
                        } else {
                            stringResource(R.string.battery_setup_voltage_none)
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (chargingFull > 0.0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                R.string.battery_setup_voltage_charging,
                                fmt(chargingFull),
                                fmt(initial.restingSagVolts)
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.battery_setup_voltage_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // --------------------------------------------------------- measured capacity
                2 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_measured_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.battery_setup_measured_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))

                    val measured = measuredCapacityMah
                    Text(
                        text = if (measured != null && measured > 0) {
                            stringResource(R.string.battery_setup_measured_value, measured)
                        } else {
                            stringResource(R.string.battery_setup_measured_none)
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))
                    val health = if (measured != null && measured > 0) {
                        ((measured.toDouble() / capacity.coerceAtLeast(1)) * 100).toInt().coerceIn(0, 130)
                    } else null
                    Text(
                        text = if (health != null) {
                            stringResource(R.string.battery_setup_health_detail, health)
                        } else {
                            stringResource(R.string.battery_setup_health_unknown)
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.battery_setup_health_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // ----------------------------------------------------------------- usage
                else -> Column {
                    Text(
                        stringResource(R.string.battery_setup_usage_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.battery_setup_usage_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))

                    // Lead with the measurement. The question below is only a correction for the
                    // case where the recorded sessions do not exist yet or describe an unusual
                    // week, so it must not be the whole step.
                    if (insight.hasData) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    text = stringResource(
                                        R.string.battery_setup_usage_measured_title,
                                        stringResource(usageShortLabel(insight.suggestion))
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = stringResource(
                                        R.string.battery_setup_usage_measured_detail,
                                        insight.drainLabel,
                                        String.format(
                                            java.util.Locale.US,
                                            "%.0f",
                                            insight.projectedRuntimeHours
                                        )
                                    ),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (insight.chargingDrawWatts > 0.0) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.battery_setup_usage_measured_load,
                                            insight.drawLabel,
                                            String.format(
                                                java.util.Locale.US,
                                                "%.0f",
                                                insight.chargingOverhead * 100
                                            )
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (insight.activeDrawMa > 0 || insight.standbyDrawMa > 0) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.battery_setup_usage_measured_current,
                                            insight.activeDrawMa,
                                            insight.standbyDrawMa
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!insight.confident) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.battery_setup_usage_measured_thin),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    } else {
                        Text(
                            text = stringResource(R.string.battery_setup_usage_no_data),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    UsageProfile.entries.forEach { profile ->
                        LayoutChoice(
                            label = stringResource(usageLabel(profile)),
                            detail = stringResource(
                                R.string.battery_setup_usage_evidence,
                                profile.minSamplesForTrust
                            ),
                            selected = usage == profile,
                            onSelect = { usage = profile }
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (step > 0) {
                    TextButton(onClick = { step-- }) {
                        Text(stringResource(R.string.battery_setup_back))
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        if (step < steps - 1) {
                            step++
                        } else {
                            onSave(
                                initial.copy(
                                    capacityMah = capacity,
                                    // A measured capacity is the honest "when new" reference:
                                    // health starts at 100 % and degrades from real wear.
                                    ratedCapacityMah = measuredCapacityMah
                                        ?.takeIf { it > 0 }
                                        ?: capacity,
                                    usageProfile = usage,
                                    configured = true
                                )
                            )
                        }
                    }
                ) {
                    Text(
                        stringResource(
                            if (step < steps - 1) R.string.battery_setup_next else R.string.battery_setup_finish
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun LayoutChoice(
    label: String,
    detail: String,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun usageLabel(profile: UsageProfile): Int = when (profile) {
    UsageProfile.LIGHT -> R.string.battery_setup_usage_light
    UsageProfile.MIXED -> R.string.battery_setup_usage_mixed
    UsageProfile.HEAVY -> R.string.battery_setup_usage_heavy
}

/** Short human name for the class, used inside the measured summary. */
private fun usageShortLabel(profile: UsageProfile): Int = when (profile) {
    UsageProfile.LIGHT -> R.string.battery_setup_usage_short_light
    UsageProfile.MIXED -> R.string.battery_setup_usage_short_mixed
    UsageProfile.HEAVY -> R.string.battery_setup_usage_short_heavy
}

/**
 * Capacities real phones ship with, so the common case is one tap: 3000 mAh budget models up to
 * the 15000 mAh big-battery phones, which are far more common than a 3-cell layout question.
 */
private val CAPACITY_PRESETS = listOf(
    3_000, 4_000, 5_000, 6_000, 7_000, 8_000, 10_000, 12_000, 15_000
)

/** `3.60`, `4.45` — one decimal pair is all a voltage anchor needs. */
private fun fmt(volts: Double): String = String.format(java.util.Locale.US, "%.2f", volts)
