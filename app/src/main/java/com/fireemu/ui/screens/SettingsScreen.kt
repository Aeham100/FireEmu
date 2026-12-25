package com.fireemu.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.settings.ThemeMode
import com.fireemu.data.FireEmuViewModel
import com.fireemu.ui.Dest
import com.fireemu.ui.components.SectionTitle
import com.fireemu.ui.components.StatusChip

@Composable
fun SettingsScreen(viewModel: FireEmuViewModel, navigate: (Dest) -> Unit) {
    val settings by viewModel.settings.collectAsState()
    val caps by viewModel.backendCaps.collectAsState()

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(title = stringResource(R.string.settings_title))
        }

        item {
            SettingsCard(title = stringResource(R.string.settings_theme)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.themeMode == ThemeMode.SYSTEM,
                        onClick = { viewModel.updateSettings { it.copy(themeMode = ThemeMode.SYSTEM) } },
                        label = { Text(stringResource(R.string.settings_theme_system)) }
                    )
                    FilterChip(
                        selected = settings.themeMode == ThemeMode.LIGHT,
                        onClick = { viewModel.updateSettings { it.copy(themeMode = ThemeMode.LIGHT) } },
                        label = { Text(stringResource(R.string.settings_theme_light)) }
                    )
                    FilterChip(
                        selected = settings.themeMode == ThemeMode.DARK,
                        onClick = { viewModel.updateSettings { it.copy(themeMode = ThemeMode.DARK) } },
                        label = { Text(stringResource(R.string.settings_theme_dark)) }
                    )
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.settings_defaults)) {
                StepperRow(
                    label = stringResource(R.string.devices_cpu_cores),
                    value = settings.defaultCpuCores.toString(),
                    onMinus = {
                        viewModel.updateSettings { it.copy(defaultCpuCores = (it.defaultCpuCores - 1).coerceAtLeast(1)) }
                    },
                    onPlus = {
                        viewModel.updateSettings { it.copy(defaultCpuCores = (it.defaultCpuCores + 1).coerceAtMost(8)) }
                    }
                )
                StepperRow(
                    label = "${stringResource(R.string.devices_ram)} (−/+128)",
                    value = settings.defaultRamMb.toString(),
                    onMinus = {
                        viewModel.updateSettings { it.copy(defaultRamMb = (it.defaultRamMb - 128).coerceAtLeast(128)) }
                    },
                    onPlus = {
                        viewModel.updateSettings { it.copy(defaultRamMb = (it.defaultRamMb + 128).coerceAtMost(8192)) }
                    }
                )
                StepperRow(
                    label = stringResource(R.string.devices_width),
                    value = settings.defaultScreenWidth.toString(),
                    onMinus = {
                        viewModel.updateSettings { it.copy(defaultScreenWidth = (it.defaultScreenWidth - 20).coerceAtLeast(240)) }
                    },
                    onPlus = {
                        viewModel.updateSettings { it.copy(defaultScreenWidth = (it.defaultScreenWidth + 20).coerceAtMost(2560)) }
                    }
                )
                StepperRow(
                    label = stringResource(R.string.devices_height),
                    value = settings.defaultScreenHeight.toString(),
                    onMinus = {
                        viewModel.updateSettings { it.copy(defaultScreenHeight = (it.defaultScreenHeight - 20).coerceAtLeast(320)) }
                    },
                    onPlus = {
                        viewModel.updateSettings { it.copy(defaultScreenHeight = (it.defaultScreenHeight + 20).coerceAtMost(2560)) }
                    }
                )
                Spacer(Modifier.height(8.dp))
                Text("Simulated battery", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (percent in listOf(-1, 25, 50, 75, 100)) {
                        FilterChip(
                            selected = settings.simulatedBatteryPercent == percent,
                            onClick = {
                                viewModel.updateSettings { it.copy(simulatedBatteryPercent = percent) }
                            },
                            label = { Text(if (percent == -1) "Host" else "$percent%") }
                        )
                    }
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.emulator_controls)) {
                ToggleRow(
                    label = stringResource(R.string.settings_fps_overlay),
                    checked = settings.showFpsOverlay,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(showFpsOverlay = checked) }
                    }
                )
                ToggleRow(
                    label = stringResource(R.string.settings_fullscreen),
                    checked = settings.startFullscreen,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(startFullscreen = checked) }
                    }
                )
                ToggleRow(
                    label = stringResource(R.string.settings_keep_screen_on),
                    checked = settings.keepScreenOnWhileRunning,
                    onCheckedChange = { checked ->
                        viewModel.updateSettings { it.copy(keepScreenOnWhileRunning = checked) }
                    }
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.settings_backend)) {
                StatusChip(
                    text = if (caps.coreLinked) {
                        stringResource(R.string.home_backend_ready)
                    } else if (caps.libraryLoaded) {
                        stringResource(R.string.home_backend_stub)
                    } else {
                        stringResource(R.string.home_backend_unavailable)
                    }
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = caps.coreVersion ?: caps.unavailableReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (caps.supportedMachines.isNotEmpty()) {
                    Text(
                        text = caps.supportedMachines.joinToString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { viewModel.refreshBackendProbe() }) {
                    Text(stringResource(R.string.settings_probe_refresh))
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.nav_hardware)) {
                NavRow(label = stringResource(R.string.nav_hardware)) { navigate(Dest.HARDWARE) }
                NavRow(label = stringResource(R.string.nav_files)) { navigate(Dest.FILES) }
                NavRow(label = stringResource(R.string.nav_logs)) { navigate(Dest.LOGS) }
                NavRow(label = stringResource(R.string.nav_about)) { navigate(Dest.ABOUT) }
            }
        }

        item {
            Text(
                text = stringResource(R.string.settings_language_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun StepperRow(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = onMinus) {
            Icon(Icons.Filled.Remove, contentDescription = "-")
        }
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        IconButton(onClick = onPlus) {
            Icon(Icons.Filled.Add, contentDescription = "+")
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NavRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onClick) {
            Text("›")
        }
    }
}
