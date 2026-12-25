package com.fireemu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.device.DeviceType
import com.fireemu.data.FireEmuViewModel
import com.fireemu.ui.components.ConfirmDialog
import com.fireemu.ui.components.SectionTitle
import com.fireemu.ui.components.StatusChip

@Composable
fun DevicesScreen(viewModel: FireEmuViewModel) {
    val devices by viewModel.devices.collectAsState()
    val selectedId by viewModel.selectedDeviceId.collectAsState()
    var editing by remember { mutableStateOf<DeviceProfile?>(null) }
    var deleteTarget by remember { mutableStateOf<DeviceProfile?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                title = stringResource(R.string.devices_title),
                subtitle = stringResource(R.string.devices_subtitle)
            )
            Button(
                onClick = { editing = viewModel.newDevice() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(" " + stringResource(R.string.action_new_device))
            }
        }

        items(devices, key = { it.id }) { device ->
            val isSelected = device.id == selectedId
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.selectDevice(device.id) },
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = device.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (device.isPreset) {
                            StatusChip(text = stringResource(R.string.devices_preset_badge))
                        }
                        if (isSelected) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = stringResource(R.string.devices_selected),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .size(20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${device.screenWidth}×${device.screenHeight} · ${device.dpi} dpi · ${device.cpuCores} CPU · ${device.ramMb} MB RAM · ${device.storageMb} MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    device.codename?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        IconButton(onClick = { editing = device }) {
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                        }
                        if (!device.isPreset) {
                            IconButton(onClick = { deleteTarget = device }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete))
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    editing?.let { profile ->
        DeviceEditDialog(
            initial = profile,
            onDismiss = { editing = null },
            onSave = { edited ->
                val error = viewModel.saveDevice(edited)
                if (error == null) {
                    editing = null
                    null
                } else {
                    error
                }
            }
        )
    }

    deleteTarget?.let { device ->
        ConfirmDialog(
            title = stringResource(R.string.action_delete),
            text = stringResource(R.string.devices_delete_confirm),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                viewModel.deleteDevice(device.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

private data class ResolutionPreset(val label: String, val width: Int, val height: Int, val dpi: Int)

@Composable
private fun DeviceEditDialog(
    initial: DeviceProfile,
    onDismiss: () -> Unit,
    onSave: (DeviceProfile) -> String?
) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var type by remember(initial.id) { mutableStateOf(initial.deviceType) }
    var cpuCores by remember(initial.id) { mutableStateOf(initial.cpuCores.toFloat()) }
    var ramMb by remember(initial.id) { mutableStateOf(initial.ramMb.toString()) }
    var storageMb by remember(initial.id) { mutableStateOf(initial.storageMb.toString()) }
    var width by remember(initial.id) { mutableStateOf(initial.screenWidth.toString()) }
    var height by remember(initial.id) { mutableStateOf(initial.screenHeight.toString()) }
    var dpi by remember(initial.id) { mutableStateOf(initial.dpi.toString()) }
    var errorText by remember(initial.id) { mutableStateOf<String?>(null) }

    val presets = listOf(
        ResolutionPreset("480×854 (Flame)", 480, 854, 240),
        ResolutionPreset("480×800", 480, 800, 240),
        ResolutionPreset("768×1280 (Nexus 4)", 768, 1280, 320),
        ResolutionPreset("320×480 (Emulator)", 320, 480, 160),
        ResolutionPreset("800×600", 800, 600, 160),
        ResolutionPreset("1280×800 (Tablet)", 1280, 800, 160)
    )

    fun buildProfile(): DeviceProfile = DeviceProfile(
        id = initial.id,
        name = name.trim(),
        deviceType = type,
        codename = initial.codename,
        cpuCores = cpuCores.toInt(),
        ramMb = ramMb.toIntOrNull() ?: -1,
        storageMb = storageMb.toIntOrNull() ?: -1,
        screenWidth = width.toIntOrNull() ?: -1,
        screenHeight = height.toIntOrNull() ?: -1,
        dpi = dpi.toIntOrNull() ?: -1,
        isPreset = initial.isPreset
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.devices_edit_title)) },
        text = {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.devices_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = type == DeviceType.PHONE,
                        onClick = { type = DeviceType.PHONE },
                        label = { Text("Phone") }
                    )
                    FilterChip(
                        selected = type == DeviceType.TABLET,
                        onClick = { type = DeviceType.TABLET },
                        label = { Text("Tablet") }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${stringResource(R.string.devices_cpu_cores)}: ${cpuCores.toInt()}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = cpuCores,
                    onValueChange = { cpuCores = it },
                    valueRange = 1f..8f,
                    steps = 6
                )
                NumberField(stringResource(R.string.devices_ram), ramMb) { ramMb = it }
                NumberField(stringResource(R.string.devices_storage), storageMb) { storageMb = it }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.devices_resolution_preset),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (preset in presets) {
                        val active = width.toIntOrNull() == preset.width && height.toIntOrNull() == preset.height
                        FilterChip(
                            selected = active,
                            onClick = {
                                width = preset.width.toString()
                                height = preset.height.toString()
                                dpi = preset.dpi.toString()
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(stringResource(R.string.devices_width), width, Modifier.weight(1f)) { width = it }
                    NumberField(stringResource(R.string.devices_height), height, Modifier.weight(1f)) { height = it }
                }
                NumberField("DPI", dpi) { dpi = it }
                errorText?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                errorText = onSave(buildProfile())
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onValueChange(text.filter { it.isDigit() }.take(6)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.fillMaxWidth()
    )
}
