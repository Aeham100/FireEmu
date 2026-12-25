package com.fireemu.ui.screens

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.fireemu.R
import com.fireemu.core.hardware.HardwareSupport
import com.fireemu.core.hardware.VirtualHardwareCatalog
import com.fireemu.core.logs.LogLevel
import com.fireemu.data.FireEmuViewModel
import com.fireemu.ui.components.ConfirmDialog
import com.fireemu.ui.components.EmptyState
import com.fireemu.ui.components.SectionTitle
import com.fireemu.ui.components.StatusChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ---------------------------------------------------------------------------
// Virtual Hardware
// ---------------------------------------------------------------------------

private fun hardwareIcon(id: String): ImageVector = when (id) {
    "touchscreen" -> Icons.Filled.TouchApp
    "keyboard" -> Icons.Filled.PhoneAndroid
    "microphone" -> Icons.Filled.Mic
    "camera" -> Icons.Filled.CameraAlt
    "wifi" -> Icons.Filled.Wifi
    "bluetooth" -> Icons.Filled.Bluetooth
    "gps" -> Icons.Filled.LocationOn
    "accelerometer", "gyroscope" -> Icons.Filled.Sensors
    "sim", "telephony" -> Icons.Filled.SimCard
    "sms" -> Icons.Filled.PhoneAndroid
    "sdcard" -> Icons.Filled.SdCard
    "battery" -> Icons.Filled.BatteryChargingFull
    else -> Icons.Filled.Build
}

@Composable
fun HardwareScreen(viewModel: FireEmuViewModel) {
    val enabled by viewModel.hardwareEnabled.collectAsState()
    val context = LocalContext.current
    var pendingPermissionId by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val id = pendingPermissionId
        pendingPermissionId = null
        if (granted && id != null) {
            viewModel.setHardwareEnabled(id, true)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                title = stringResource(R.string.hardware_title),
                subtitle = stringResource(R.string.hardware_subtitle)
            )
        }
        items(VirtualHardwareCatalog.items, key = { it.id }) { item ->
            val isOn = item.id in enabled
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = hardwareIcon(item.id),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(28.dp)
                            .padding(end = 4.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            StatusChip(text = supportLabel(item.support))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        item.androidPermission?.let { permission ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.hardware_permission_needed, permission.substringAfterLast('.')),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = isOn,
                        onCheckedChange = { checked ->
                            if (checked && item.androidPermission != null &&
                                ContextCompat.checkSelfPermission(context, item.androidPermission) != PackageManager.PERMISSION_GRANTED
                            ) {
                                pendingPermissionId = item.id
                                permissionLauncher.launch(item.androidPermission)
                            } else {
                                viewModel.setHardwareEnabled(item.id, checked)
                            }
                        }
                    )
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun supportLabel(support: HardwareSupport): String = stringResource(
    when (support) {
        HardwareSupport.EMULATED -> R.string.hardware_emulated
        HardwareSupport.SIMULATED -> R.string.hardware_simulated
        HardwareSupport.HOST_PASSTHROUGH -> R.string.hardware_passthrough
        HardwareSupport.UNSUPPORTED -> R.string.hardware_unsupported
    }
)

// ---------------------------------------------------------------------------
// File Manager (virtual SD card, host side)
// ---------------------------------------------------------------------------

@Composable
fun FilesScreen(viewModel: FireEmuViewModel) {
    val selectedId by viewModel.selectedDeviceId.collectAsState()
    val devices by viewModel.devices.collectAsState()
    val deviceName = devices.firstOrNull { it.id == selectedId }?.name ?: selectedId

    var path by remember(selectedId) { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }
    var nameDialog by remember { mutableStateOf<Boolean?>(null) } // true = file, false = folder
    var nameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<File?>(null) }

    val entries by produceState(initialValue = emptyList(), path, selectedId, refreshTick) {
        value = withContext(Dispatchers.IO) {
            viewModel.listSdEntries(selectedId, path) ?: emptyList()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                title = stringResource(R.string.files_title),
                subtitle = "$deviceName · ${viewModel.selectedDevice.id}" +
                    "\n" + stringResource(R.string.files_subtitle)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { nameDialog = true; nameInput = "" }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.files_new_file))
                }
                OutlinedButton(onClick = { nameDialog = false; nameInput = "" }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.files_new_folder))
                }
            }
            if (path.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { path = path.substringBeforeLast('/', "") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.files_up) + ": /$path")
                }
            }
        }

        if (entries.isEmpty()) {
            item { EmptyState(text = stringResource(R.string.files_empty)) }
        } else {
            items(entries, key = { it.absolutePath }) { entry ->
                val relative = entry.relativeTo(viewModel.sdcardRootFile(selectedId)).path
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = entry.isDirectory) {
                            path = relative
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                viewModel.sdEntrySize(entry),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { deleteTarget = entry }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete))
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    nameDialog?.let { isFile ->
        AlertDialog(
            onDismissRequest = { nameDialog = null },
            title = {
                Text(stringResource(if (isFile) R.string.files_new_file else R.string.files_new_folder))
            },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(stringResource(R.string.files_name_hint)) },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    val sanitized = nameInput.trim().replace("/", "_").replace("\\", "_")
                    if (sanitized.isNotBlank() && sanitized != "." && sanitized != "..") {
                        val target = viewModel.resolveSdPath(selectedId, if (path.isEmpty()) sanitized else "$path/$sanitized")
                        if (target != null) {
                            viewModel.appendLog("files", "Created ${if (isFile) "file" else "folder"} /${if (path.isEmpty()) sanitized else "$path/$sanitized"} on virtual SD card.")
                            if (isFile) {
                                if (!target.exists()) target.createNewFile()
                            } else {
                                target.mkdirs()
                            }
                            refreshTick++
                        }
                    }
                    nameDialog = null
                }) { Text(stringResource(R.string.action_create)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { nameDialog = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    deleteTarget?.let { entry ->
        ConfirmDialog(
            title = stringResource(R.string.action_delete),
            text = stringResource(R.string.files_delete_confirm, entry.name),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                val deleted = withDeleteGuard(viewModel, selectedId, entry)
                if (deleted) {
                    viewModel.appendLog("files", "Deleted ${entry.name} from virtual SD card.")
                    refreshTick++
                }
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

private fun withDeleteGuard(viewModel: FireEmuViewModel, deviceId: String, entry: File): Boolean {
    val root = viewModel.sdcardRootFile(deviceId).canonicalFile
    val target = entry.canonicalFile
    if (!target.path.startsWith(root.path) || target.path == root.path) return false
    return if (target.isDirectory) target.deleteRecursively() else target.delete()
}

// ---------------------------------------------------------------------------
// Logs & Diagnostics
// ---------------------------------------------------------------------------

@Composable
fun LogsScreen(viewModel: FireEmuViewModel) {
    val logs by viewModel.logs.collectAsState()
    var filter by remember { mutableStateOf<LogLevel?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) viewModel.exportLogsTo(uri)
    }

    val filtered = if (filter == null) logs else logs.filter { it.level == filter }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                title = stringResource(R.string.logs_title),
                subtitle = stringResource(R.string.logs_subtitle)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { exportLauncher.launch("fireemu-logs.txt") },
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.logs_export)) }
                OutlinedButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.action_clear)) }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilterChip(
                    selected = filter == null,
                    onClick = { filter = null },
                    label = { Text(stringResource(R.string.logs_all)) }
                )
                for (level in LogLevel.values()) {
                    androidx.compose.material3.FilterChip(
                        selected = filter == level,
                        onClick = { filter = level },
                        label = { Text(level.name) }
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            item { EmptyState(text = stringResource(R.string.logs_empty)) }
        } else {
            items(filtered.reversed()) { entry ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = entry.level.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = when (entry.level) {
                                    LogLevel.ERROR -> MaterialTheme.colorScheme.error
                                    LogLevel.WARNING -> MaterialTheme.colorScheme.tertiary
                                    LogLevel.INFO -> MaterialTheme.colorScheme.primary
                                    LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${entry.formattedTime()} · ${entry.tag}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(entry.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showClearConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.action_clear),
            text = stringResource(R.string.logs_clear_confirm),
            confirmLabel = stringResource(R.string.action_clear),
            onConfirm = {
                viewModel.clearLogs()
                showClearConfirm = false
            },
            onDismiss = { showClearConfirm = false }
        )
    }
}

// ---------------------------------------------------------------------------
// About
// ---------------------------------------------------------------------------

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            // No browser available; the text remains readable in-app.
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                title = stringResource(R.string.about_title),
                subtitle = stringResource(R.string.about_version)
            )
        }
        item {
            AboutCard { Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodyMedium) }
        }
        item {
            AboutCard {
                Text(
                    stringResource(R.string.about_status_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_status_body), style = MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            AboutCard {
                Text(
                    stringResource(R.string.about_licence_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_licence_body), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { openUrl("https://github.com/Aeham100/FireEmu") }) {
                    Text("github.com/Aeham100/FireEmu")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { openUrl("https://wiki.mozilla.org/B2G") }) {
                    Text("wiki.mozilla.org/B2G")
                }
            }
        }
        item {
            Text(
                text = "FireEmu · com.fireemu · 0.0.0.1",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AboutCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) { content() }
    }
}
