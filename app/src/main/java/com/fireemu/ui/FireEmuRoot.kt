package com.fireemu.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.fireemu.R
import com.fireemu.data.FireEmuViewModel
import com.fireemu.ui.screens.AboutScreen
import com.fireemu.ui.screens.AppsScreen
import com.fireemu.ui.screens.DevicesScreen
import com.fireemu.ui.screens.EmulatorScreen
import com.fireemu.ui.screens.FilesScreen
import com.fireemu.ui.screens.FirmwareScreen
import com.fireemu.ui.screens.HardwareScreen
import com.fireemu.ui.screens.HomeScreen
import com.fireemu.ui.screens.LogsScreen
import com.fireemu.ui.screens.SettingsScreen

enum class Dest { HOME, DEVICES, FIRMWARE, APPS, SETTINGS, HARDWARE, FILES, LOGS, ABOUT, EMULATOR }

@Composable
fun FireEmuRoot(viewModel: FireEmuViewModel) {
    var dest by remember { mutableStateOf(Dest.HOME) }
    var emulatorFirmwareId by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    BackHandler(enabled = dest == Dest.EMULATOR) {
        dest = Dest.HOME
    }

    val navigate: (Dest) -> Unit = { dest = it }
    val openEmulator: (String) -> Unit = { firmwareId ->
        emulatorFirmwareId = firmwareId
        dest = Dest.EMULATOR
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (dest != Dest.EMULATOR) {
                NavigationBar {
                    NavigationBarItem(
                        selected = dest == Dest.HOME,
                        onClick = { dest = Dest.HOME },
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_home)) }
                    )
                    NavigationBarItem(
                        selected = dest == Dest.DEVICES,
                        onClick = { dest = Dest.DEVICES },
                        icon = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_devices)) }
                    )
                    NavigationBarItem(
                        selected = dest == Dest.FIRMWARE,
                        onClick = { dest = Dest.FIRMWARE },
                        icon = { Icon(Icons.Filled.FolderZip, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_firmware)) }
                    )
                    NavigationBarItem(
                        selected = dest == Dest.APPS,
                        onClick = { dest = Dest.APPS },
                        icon = { Icon(Icons.Filled.Apps, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_apps)) }
                    )
                    NavigationBarItem(
                        selected = dest == Dest.SETTINGS,
                        onClick = { dest = Dest.SETTINGS },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_settings)) }
                    )
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (dest) {
                Dest.HOME -> HomeScreen(viewModel = viewModel, navigate = navigate)
                Dest.DEVICES -> DevicesScreen(viewModel = viewModel)
                Dest.FIRMWARE -> FirmwareScreen(viewModel = viewModel, openEmulator = openEmulator)
                Dest.APPS -> AppsScreen(viewModel = viewModel)
                Dest.SETTINGS -> SettingsScreen(
                    viewModel = viewModel,
                    navigate = navigate
                )
                Dest.HARDWARE -> HardwareScreen(viewModel = viewModel)
                Dest.FILES -> FilesScreen(viewModel = viewModel)
                Dest.LOGS -> LogsScreen(viewModel = viewModel)
                Dest.ABOUT -> AboutScreen()
                Dest.EMULATOR -> {
                    val firmware by viewModel.firmware.collectAsState()
                    val record = firmware.firstOrNull { it.id == emulatorFirmwareId }
                    if (record != null) {
                        EmulatorScreen(
                            viewModel = viewModel,
                            record = record,
                            onBack = { dest = Dest.HOME }
                        )
                    } else {
                        HomeScreen(viewModel = viewModel, navigate = navigate)
                    }
                }
            }
        }
    }
}
