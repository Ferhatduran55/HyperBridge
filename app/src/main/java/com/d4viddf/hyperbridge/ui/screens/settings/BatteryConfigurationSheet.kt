package com.d4viddf.hyperbridge.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.d4viddf.hyperbridge.R
import com.d4viddf.hyperbridge.service.charging.BatteryConfiguration
import com.d4viddf.hyperbridge.service.charging.UsageProfile

/**
 * First-run battery setup, modelled on the questions Battery Guru asks before it can predict
 * anything: capacity, how the cells are wired, the rated capacity, and how the phone is used.
 *
 * It is deliberately answerable in seconds and skippable — every value has a sane default — but
 * once answered the estimates stop being generic: the estimator divides by the confirmed capacity
 * instead of the rounded `PowerProfile` figure, and the learner demands more evidence on a phone
 * the user told us is under heavy load.
 */
@Composable
fun BatteryConfigurationSheet(
    initial: BatteryConfiguration,
    onDismiss: () -> Unit,
    onSave: (BatteryConfiguration) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    var capacity by remember { mutableIntStateOf(initial.capacityMah) }
    var series by remember { mutableIntStateOf(initial.seriesCells) }
    var parallel by remember { mutableIntStateOf(initial.parallelStrings) }
    var rated by remember { mutableIntStateOf(initial.ratedCapacityMah.takeIf { it > 0 } ?: initial.capacityMah) }
    var usage by remember { mutableStateOf(initial.usageProfile) }
    val volts by remember { mutableStateOf(initial.nominalCellVolts) }

    val steps = 4
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(24.dp)) {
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
            Spacer(Modifier.height(20.dp))

            when (step) {
                0 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_capacity_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.battery_setup_capacity_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.battery_setup_capacity_value, capacity),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Slider(
                        value = capacity.toFloat(),
                        onValueChange = { capacity = (it / 100).toInt() * 100 },
                        valueRange = 3_000f..7_500f
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(4_500, 5_000, 5_500).forEach { preset ->
                            AssistChip(
                                onClick = { capacity = preset },
                                label = { Text("$preset mAh") },
                                colors = AssistChipDefaults.assistChipColors()
                            )
                        }
                    }
                }

                1 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_cells_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.battery_setup_cells_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    ChoiceRow(
                        label = stringResource(R.string.battery_setup_series, 1),
                        selected = series == 1,
                        onSelect = { series = 1 }
                    )
                    ChoiceRow(
                        label = stringResource(R.string.battery_setup_series, 2),
                        selected = series == 2,
                        onSelect = { series = 2 }
                    )
                    ChoiceRow(
                        label = stringResource(R.string.battery_setup_parallel, 1),
                        selected = parallel == 1,
                        onSelect = { parallel = 1 }
                    )
                    ChoiceRow(
                        label = stringResource(R.string.battery_setup_parallel, 2),
                        selected = parallel == 2,
                        onSelect = { parallel = 2 }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.battery_setup_pack_summary,
                            (capacity * parallel),
                            volts * series
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                2 -> Column {
                    Text(
                        stringResource(R.string.battery_setup_rated_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.battery_setup_rated_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.battery_setup_capacity_value, rated),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Slider(
                        value = rated.toFloat(),
                        onValueChange = { rated = (it / 100).toInt() * 100 },
                        valueRange = 3_000f..7_500f
                    )
                    Text(
                        text = stringResource(
                            R.string.battery_setup_health_hint,
                            ((capacity.toDouble() / rated.coerceAtLeast(1)) * 100).toInt()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                else -> Column {
                    Text(
                        stringResource(R.string.battery_setup_usage_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.battery_setup_usage_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    UsageProfile.entries.forEach { profile ->
                        ChoiceRow(
                            label = stringResource(usageLabel(profile)),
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
                        if (step < steps - 1) step++ else onSave(
                            initial.copy(
                                capacityMah = capacity,
                                seriesCells = series,
                                parallelStrings = parallel,
                                ratedCapacityMah = rated,
                                usageProfile = usage,
                                configured = true
                            )
                        )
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
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun usageLabel(profile: UsageProfile): Int = when (profile) {
    UsageProfile.LIGHT -> R.string.battery_setup_usage_light
    UsageProfile.MIXED -> R.string.battery_setup_usage_mixed
    UsageProfile.HEAVY -> R.string.battery_setup_usage_heavy
}
