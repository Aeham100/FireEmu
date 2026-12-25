package com.fireemu.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.emu.EmulatorState
import com.fireemu.core.firmware.BackendCapabilities
import com.fireemu.data.FireEmuViewModel
import com.fireemu.data.formatBytes
import com.fireemu.ui.Dest
import com.fireemu.ui.components.StatusChip

@Composable
fun HomeScreen(viewModel: FireEmuViewModel, navigate: (Dest) -> Unit) {
    val firmware by viewModel.firmware.collectAsState()
    val apps by viewModel.fxosApps.collectAsState()
    val devices by viewModel.devices.collectAsState()
    val caps by viewModel.backendCaps.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val emulatorState by viewModel.emulatorState.collectAsState()

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFirmware(uri)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.home_title),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            BackendStatusCard(
                caps = caps,
                emulatorState = emulatorState,
                onRefresh = { viewModel.refreshBackendProbe() },
                onImport = { importLauncher.launch(arrayOf("*/*")) }
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.home_firmware_count, firmware.size),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_devices_count, devices.size),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_apps_count, apps.size),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_storage_used, formatBytes(viewModel.firmwareStorageBytes())),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        val sections = listOf(
            Triple(R.string.home_open_firmware, Icons.Filled.FolderZip, Dest.FIRMWARE),
            Triple(R.string.home_open_devices, Icons.Filled.PhoneAndroid, Dest.DEVICES),
            Triple(R.string.home_open_apps, Icons.Filled.Apps, Dest.APPS),
            Triple(R.string.home_open_hardware, Icons.Filled.SdCard, Dest.HARDWARE),
            Triple(R.string.home_open_files, Icons.Filled.Folder, Dest.FILES),
            Triple(R.string.home_open_logs, Icons.Filled.Terminal, Dest.LOGS),
            Triple(R.string.home_open_settings, Icons.Filled.Settings, Dest.SETTINGS),
            Triple(R.string.home_open_about, Icons.Filled.Info, Dest.ABOUT)
        )
        items(sections.chunked(2)) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((labelRes, icon, dest) in row) {
                    SectionCard(
                        label = stringResource(labelRes),
                        icon = icon,
                        modifier = Modifier.weight(1f),
                        onClick = { navigate(dest) }
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        item {
            Text(
                text = stringResource(R.string.home_recent_logs),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (logs.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.home_no_logs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(logs.takeLast(6).reversed()) { entry ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = entry.formattedTime(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = entry.message,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun BackendStatusCard(
    caps: BackendCapabilities,
    emulatorState: EmulatorState,
    onRefresh: () -> Unit,
    onImport: () -> Unit
) {
    val (labelRes, container, content) = when {
        caps.coreLinked -> Triple(
            R.string.home_backend_ready,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        caps.libraryLoaded -> Triple(
            R.string.home_backend_stub,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        else -> Triple(
            R.string.home_backend_unavailable,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                StatusChip(
                    text = stringResource(labelRes),
                    containerColor = container,
                    contentColor = content
                )
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_refresh))
                }
            }
            Spacer(Modifier.height(8.dp))
            if (caps.coreLinked) {
                Text(
                    text = caps.coreVersion ?: "",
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
            } else {
                Text(
                    text = caps.unavailableReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (emulatorState == EmulatorState.RUNNING || emulatorState == EmulatorState.PAUSED) {
                Spacer(Modifier.height(8.dp))
                StatusChip(
                    text = if (emulatorState == EmulatorState.RUNNING) {
                        stringResource(R.string.emulator_state_running)
                    } else {
                        stringResource(R.string.emulator_state_paused)
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.FolderZip, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_import_firmware))
            }
        }
    }
}

@Composable
private fun SectionCard(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
