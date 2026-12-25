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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.firmware.CheckSeverity
import com.fireemu.core.firmware.CompatibilityOverall
import com.fireemu.core.firmware.FirmwareKind
import com.fireemu.core.firmware.FirmwareSet
import com.fireemu.core.firmware.FirmwareSetResolver
import com.fireemu.core.firmware.FxOsVersions
import com.fireemu.data.FirmwareRecord
import com.fireemu.data.FireEmuViewModel
import com.fireemu.data.formatBytes
import com.fireemu.ui.components.ConfirmDialog
import com.fireemu.ui.components.DetailRow
import com.fireemu.ui.components.EmptyState
import com.fireemu.ui.components.SectionTitle
import com.fireemu.ui.components.StatusChip
import com.fireemu.ui.components.kindLabel
import com.fireemu.ui.components.overallContainerColor
import com.fireemu.ui.components.overallLabel

@Composable
fun FirmwareScreen(
    viewModel: FireEmuViewModel,
    openEmulator: (String) -> Unit,
    openEmulatorSet: (String) -> Unit
) {
    val firmware by viewModel.firmware.collectAsState()
    val sets by viewModel.firmwareSets.collectAsState()
    val busy by viewModel.importBusy.collectAsState()
    val progress by viewModel.importProgress.collectAsState()
    val selectedDeviceId by viewModel.selectedDeviceId.collectAsState()
    val caps by viewModel.backendCaps.collectAsState()
    var selectedId by remember { mutableStateOf<String?>(null) }
    var deleteSetTarget by remember { mutableStateOf<FirmwareSet?>(null) }
    val suggestions = remember(firmware) { viewModel.suggestedSets() }

    val selected = firmware.firstOrNull { it.id == selectedId }
    if (selected != null) {
        FirmwareDetail(
            viewModel = viewModel,
            record = selected,
            onBack = { selectedId = null },
            onRun = { openEmulator(selected.id) },
            onDeleted = { selectedId = null }
        )
        return
    }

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
            SectionTitle(
                title = stringResource(R.string.firmware_title),
                subtitle = stringResource(R.string.firmware_subtitle)
            )
            Button(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy
            ) {
                Text(stringResource(R.string.action_import))
            }
            if (busy) {
                Spacer(Modifier.height(12.dp))
                val progressValue = progress
                if (progressValue != null) {
                    LinearProgressIndicator(
                        progress = { progressValue ?: 0f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = stringResource(R.string.firmware_importing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.firmware_backup_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (sets.isNotEmpty() || suggestions.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.firmware_sets_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        items(sets, key = { "set-" + it.id }) { set ->
            val verdict = remember(set.id, selectedDeviceId, caps.coreLinked, caps.libraryLoaded) {
                viewModel.compatibilityForSet(set)
            }
            val missing = FirmwareSetResolver.missingPieces(viewModel.setRecords(set).map { it.report })
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = set.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        StatusChip(
                            text = overallLabel(verdict.overall),
                            containerColor = overallContainerColor(verdict.overall)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.firmware_set_files, set.recordIds.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (missing.isEmpty()) {
                            stringResource(R.string.firmware_set_complete)
                        } else {
                            stringResource(R.string.firmware_set_missing, missing.joinToString(", "))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { openEmulatorSet(set.id) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.firmware_run))
                        }
                        OutlinedButton(
                            onClick = { deleteSetTarget = set },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.action_delete)) }
                    }
                }
            }
        }

        items(suggestions, key = { "sugg-" + it.name }) { suggestion ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = suggestion.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.firmware_set_files, suggestion.reports.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (suggestion.missingPieces.isEmpty()) {
                            stringResource(R.string.firmware_set_complete)
                        } else {
                            stringResource(R.string.firmware_set_missing, suggestion.missingPieces.joinToString(", "))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            viewModel.createFirmwareSet(
                                suggestion.name,
                                suggestion.reports.map { it.sha256Hex }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.firmware_set_create)) }
                }
            }
        }

        if (firmware.isEmpty()) {
            item {
                EmptyState(text = stringResource(R.string.firmware_empty))
            }
        } else {
            items(firmware, key = { it.id }) { record ->
                FirmwareListCard(record = record, onClick = { selectedId = record.id })
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    deleteSetTarget?.let { set ->
        ConfirmDialog(
            title = stringResource(R.string.action_delete),
            text = stringResource(R.string.firmware_set_delete_confirm),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                viewModel.deleteFirmwareSet(set.id)
                deleteSetTarget = null
            },
            onDismiss = { deleteSetTarget = null }
        )
    }
}

@Composable
private fun FirmwareListCard(record: FirmwareRecord, onClick: () -> Unit) {
    val report = record.report
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = record.originalName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                StatusChip(text = kindLabel(report.kind))
            }
            Spacer(Modifier.height(6.dp))
            val version = report.fxOsGuess.version
            Text(
                text = if (version != null) {
                    stringResource(R.string.firmware_detected_version, FxOsVersions.describe(version))
                } else {
                    stringResource(R.string.firmware_version_unknown)
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = formatBytes(report.sizeBytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (report.errors.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = report.errors.first(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun FirmwareDetail(
    viewModel: FireEmuViewModel,
    record: FirmwareRecord,
    onBack: () -> Unit,
    onRun: () -> Unit,
    onDeleted: () -> Unit
) {
    val report = record.report
    val selectedDeviceId by viewModel.selectedDeviceId.collectAsState()
    val caps by viewModel.backendCaps.collectAsState()
    val verdict = remember(record.id, selectedDeviceId, caps.libraryLoaded, caps.coreLinked) {
        viewModel.compatibilityFor(record)
    }

    var showDeleteConfirm by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) viewModel.exportFirmware(record, uri)
    }
    val backupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) viewModel.backupFirmware(record, uri)
    }
    val expandLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) viewModel.exportExpandedSparse(record, uri)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
                }
                Text(
                    text = stringResource(R.string.firmware_details),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        record.originalName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    DetailRow(stringResource(R.string.firmware_type), kindLabel(report.kind))
                    DetailRow(stringResource(R.string.firmware_size), formatBytes(report.sizeBytes))
                    val version = report.fxOsGuess.version
                    DetailRow(
                        stringResource(R.string.firmware_detected_version, ""),
                        version?.let { FxOsVersions.describe(it) }
                            ?: stringResource(R.string.firmware_version_unknown)
                    )
                    report.fxOsGuess.geckoVersion?.let { geckoVersion ->
                        DetailRow("Gecko", geckoVersion)
                    }
                    report.detectedDeviceCodename?.let { codename ->
                        DetailRow("Device", codename)
                    }
                    DetailRow(
                        stringResource(R.string.firmware_sha256),
                        report.sha256Hex.take(16) + "…"
                    )
                }
            }
        }

        report.bootImage?.let { boot ->
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.firmware_boot_info),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        DetailRow("Header version", boot.headerVersion.toString())
                        DetailRow("Page size", "${boot.pageSize} B")
                        DetailRow("Kernel", formatBytes(boot.kernelSize))
                        DetailRow("Ramdisk", formatBytes(boot.ramdiskSize))
                        boot.osVersion?.let { DetailRow("OS version", it) }
                        if (boot.cmdlineHints.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                boot.cmdlineHints.joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        report.sparseImage?.let { sparse ->
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.firmware_sparse_info),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        DetailRow("Block size", "${sparse.blockSize} B")
                        DetailRow("Total blocks", sparse.totalBlocks.toString())
                        DetailRow("Chunks", sparse.totalChunks.toString())
                    }
                }
            }
        }

        if (report.innerImages.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.firmware_contents),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        for (name in report.innerImages) {
                            Text(
                                name,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }

        if (report.entries.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.firmware_contents) + " (${report.entries.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            items(report.entries.take(200)) { entry ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    if (entry.size >= 0) {
                        Text(
                            formatBytes(entry.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.firmware_compatibility),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        StatusChip(
                            text = overallLabel(verdict.overall),
                            containerColor = overallContainerColor(verdict.overall),
                            contentColor = if (verdict.overall == CompatibilityOverall.BLOCKED) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    for (checkItem in verdict.items) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            val color = when (checkItem.severity) {
                                CheckSeverity.ERROR -> MaterialTheme.colorScheme.error
                                CheckSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                                CheckSeverity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = checkItem.severity.name.take(1),
                                style = MaterialTheme.typography.labelMedium,
                                color = color,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = checkItem.message,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRun, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.firmware_run))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { exportLauncher.launch(record.originalName) },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.action_export)) }
                    OutlinedButton(
                        onClick = { backupLauncher.launch(record.originalName + ".fireemu-backup.zip") },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.action_backup)) }
                }
                if (report.kind == FirmwareKind.SPARSE_IMAGE) {
                    OutlinedButton(
                        onClick = { expandLauncher.launch(record.originalName) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.firmware_expand_sparse)) }
                }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.action_delete)) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showDeleteConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.action_delete),
            text = stringResource(R.string.firmware_delete_confirm),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                showDeleteConfirm = false
                viewModel.deleteFirmware(record)
                onDeleted()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}
