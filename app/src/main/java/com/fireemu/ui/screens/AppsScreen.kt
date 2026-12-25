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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fireemu.R
import com.fireemu.core.firmware.CheckSeverity
import com.fireemu.data.FireEmuViewModel
import com.fireemu.data.FxOsAppRecord
import com.fireemu.data.formatBytes
import com.fireemu.ui.components.ConfirmDialog
import com.fireemu.ui.components.EmptyState
import com.fireemu.ui.components.SectionTitle
import com.fireemu.ui.components.StatusChip
import com.fireemu.ui.components.overallContainerColor
import com.fireemu.ui.components.overallLabel

@Composable
fun AppsScreen(viewModel: FireEmuViewModel) {
    val apps by viewModel.fxosApps.collectAsState()
    var selected by remember { mutableStateOf<FxOsAppRecord?>(null) }
    var deleteTarget by remember { mutableStateOf<FxOsAppRecord?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFxOsApp(uri)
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
                title = stringResource(R.string.apps_title),
                subtitle = stringResource(R.string.apps_subtitle)
            )
            Button(
                onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.apps_import))
            }
        }

        if (apps.isEmpty()) {
            item { EmptyState(text = stringResource(R.string.apps_empty)) }
        } else {
            items(apps, key = { it.id }) { record ->
                val verdict = viewModel.appCompatibilityFor(record)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selected = record },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = record.report.appName ?: record.originalName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            StatusChip(
                                text = overallLabel(verdict.overall),
                                containerColor = overallContainerColor(verdict.overall)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = typeLabel(record.report.appType),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        record.report.version?.let { version ->
                            Text(
                                text = version,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = formatBytes(record.report.sizeBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    selected?.let { record ->
        val verdict = viewModel.appCompatibilityFor(record)
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(record.report.appName ?: record.originalName) },
            text = {
                Column {
                    Text(typeLabel(record.report.appType), style = MaterialTheme.typography.bodyMedium)
                    record.report.version?.let {
                        Text("Version: $it", style = MaterialTheme.typography.bodySmall)
                    }
                    record.report.launchPath?.let {
                        Text("launch_path: $it", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        record.report.sha256Hex.take(16) + "…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    for (item in verdict.items) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                        ) {
                            Text(
                                text = item.severity.name.take(1),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = when (item.severity) {
                                    CheckSeverity.ERROR -> MaterialTheme.colorScheme.error
                                    CheckSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                                    CheckSeverity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(item.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { deleteTarget = record }) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { selected = null }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    deleteTarget?.let { record ->
        ConfirmDialog(
            title = stringResource(R.string.action_delete),
            text = stringResource(R.string.apps_delete_confirm),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                viewModel.deleteFxOsApp(record)
                deleteTarget = null
                selected = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun typeLabel(type: String?): String = stringResource(
    when (type?.lowercase()) {
        "certified" -> R.string.apps_type_certified
        "privileged" -> R.string.apps_type_privileged
        else -> R.string.apps_type_web
    }
)
