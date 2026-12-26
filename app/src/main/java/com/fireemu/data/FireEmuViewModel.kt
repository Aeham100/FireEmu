package com.fireemu.data

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.emu.EmulatorConfig
import com.fireemu.core.emu.EmulatorController
import com.fireemu.core.emu.MachineResolver
import com.fireemu.core.emu.EmulatorState
import com.fireemu.core.emu.NativeCoreBridge
import com.fireemu.core.emu.UnavailableBackend
import com.fireemu.core.firmware.BackendCapabilities
import com.fireemu.core.firmware.CheckItem
import com.fireemu.core.firmware.CheckSeverity
import com.fireemu.core.firmware.CompatibilityChecker
import com.fireemu.core.firmware.CompatibilityOverall
import com.fireemu.core.firmware.FirmwareSet
import com.fireemu.core.firmware.FirmwareSetResolver
import com.fireemu.core.firmware.CompatibilityVerdict
import com.fireemu.core.firmware.FxOsAppAnalyzer
import com.fireemu.core.hardware.VirtualHardwareCatalog
import com.fireemu.core.logs.LogEntry
import com.fireemu.core.logs.LogStore
import com.fireemu.core.settings.EmulatorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Single ViewModel for FireEmu: owns repositories, the in-memory log, the
 * emulator controller and all UI state. Screens stay dumb and render state.
 */
class FireEmuViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    private val firmwareRepository = FirmwareRepository(appContext)
    private val firmwareSetRepository = FirmwareSetRepository(appContext)
    private val appRepository = AppRepository(appContext)
    private val deviceRepository = DeviceRepository(appContext)
    private val preferencesRepository = PreferencesRepository(appContext)

    val logStore = LogStore()

    private val _messages = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 32)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _firmware = MutableStateFlow<List<FirmwareRecord>>(emptyList())
    val firmware: StateFlow<List<FirmwareRecord>> = _firmware.asStateFlow()

    private val _firmwareSets = MutableStateFlow<List<FirmwareSet>>(emptyList())
    val firmwareSets: StateFlow<List<FirmwareSet>> = _firmwareSets.asStateFlow()

    private val _fxosApps = MutableStateFlow<List<FxOsAppRecord>>(emptyList())
    val fxosApps: StateFlow<List<FxOsAppRecord>> = _fxosApps.asStateFlow()

    private val _devices = MutableStateFlow<List<DeviceProfile>>(DeviceProfile.presets())
    val devices: StateFlow<List<DeviceProfile>> = _devices.asStateFlow()

    private val _selectedDeviceId = MutableStateFlow(DeviceProfile.flame().id)
    val selectedDeviceId: StateFlow<String> = _selectedDeviceId.asStateFlow()

    private val _settings = MutableStateFlow(EmulatorSettings())
    val settings: StateFlow<EmulatorSettings> = _settings.asStateFlow()

    private val _hardwareEnabled = MutableStateFlow(VirtualHardwareCatalog.defaultEnabledIds())
    val hardwareEnabled: StateFlow<Set<String>> = _hardwareEnabled.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _backendCaps = MutableStateFlow(UnavailableBackend().capabilities)
    val backendCaps: StateFlow<BackendCapabilities> = _backendCaps.asStateFlow()

    private val _emulatorState = MutableStateFlow(EmulatorState.STOPPED)
    val emulatorState: StateFlow<EmulatorState> = _emulatorState.asStateFlow()

    private val _fps = MutableStateFlow<Double?>(null)
    val fps: StateFlow<Double?> = _fps.asStateFlow()

    private val _importBusy = MutableStateFlow(false)
    val importBusy: StateFlow<Boolean> = _importBusy.asStateFlow()

    private val _importProgress = MutableStateFlow<Float?>(null)
    val importProgress: StateFlow<Float?> = _importProgress.asStateFlow()

    @Volatile
    private var controller: EmulatorController = EmulatorController(UnavailableBackend())
    @Volatile
    private var lastConfig: EmulatorConfig? = null
    @Volatile
    private var activeFirmware: FirmwareRecord? = null

    val selectedDevice: DeviceProfile
        get() = _devices.value.firstOrNull { it.id == _selectedDeviceId.value }
            ?: _devices.value.firstOrNull()
            ?: DeviceProfile.flame()

    init {
        appendLog("FireEmu", "FireEmu started (version 0.0.0.1).")
        viewModelScope.launch {
            preferencesRepository.settings.collect { _settings.value = it }
        }
        viewModelScope.launch {
            preferencesRepository.hardwareEnabled.collect { _hardwareEnabled.value = it }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val deviceState = deviceRepository.load()
            _devices.value = deviceState.devices
            _selectedDeviceId.value = deviceState.selectedDeviceId
            _firmware.value = firmwareRepository.listRecords()
            _fxosApps.value = appRepository.listRecords()
            _firmwareSets.value = firmwareSetRepository.list()
            appendLog(
                "storage",
                "Loaded ${_firmware.value.size} firmware record(s), ${_fxosApps.value.size} app package(s), ${deviceState.devices.size} device(s)."
            )
        }
        refreshBackendProbe(showMessage = false)
    }

    // ------------------------------------------------------------------ logs

    fun appendLog(tag: String, message: String, isError: Boolean = false, isWarning: Boolean = false) {
        when {
            isError -> logStore.error(tag, message)
            isWarning -> logStore.warning(tag, message)
            else -> logStore.info(tag, message)
        }
        _logs.value = logStore.snapshot()
    }

    private fun showMessage(message: String) {
        viewModelScope.launch { _messages.emit(message) }
    }

    // --------------------------------------------------------------- firmware

    fun importFirmware(uri: Uri) {
        if (_importBusy.value) return
        viewModelScope.launch {
            _importBusy.value = true
            _importProgress.value = null
            val outcome = firmwareRepository.importFromUri(uri) { copied, total ->
                _importProgress.value = if (total > 0) copied.toFloat() / total.toFloat() else null
            }
            _importBusy.value = false
            _importProgress.value = null
            when (outcome) {
                is ImportOutcome.Success -> {
                    _firmware.value = firmwareRepository.listRecords()
                    val version = outcome.record.report.fxOsGuess.version
                    val detected = outcome.record.report.fxOsGuess
                    if (outcome.duplicate) {
                        appendLog("firmware", "Duplicate import ignored (SHA-256 already stored): ${outcome.record.originalName}", isWarning = true)
                        showMessage("Already stored (identical SHA-256). Nothing was replaced.")
                    } else {
                        appendLog(
                            "firmware",
                            "Imported ${outcome.record.originalName} -> ${outcome.record.report.kind} (${outcome.record.report.sizeBytes} bytes)" +
                                if (version != null) ", detected Firefox OS $version (${detected.confidence})" else ", version not determined"
                        )
                        showMessage("Firmware imported: ${outcome.record.originalName}")
                    }
                }
                is ImportOutcome.Failure -> {
                    appendLog("firmware", "Import failed: ${outcome.message}", isError = true)
                    showMessage("Import failed: ${outcome.message}")
                }
            }
        }
    }

    fun deleteFirmware(record: FirmwareRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            firmwareRepository.delete(record)
            _firmware.value = firmwareRepository.listRecords()
            appendLog("firmware", "Deleted stored firmware ${record.originalName} (${record.id.take(12)}…)")
            showMessage("Firmware deleted.")
        }
    }

    fun exportFirmware(record: FirmwareRecord, uri: Uri) {
        viewModelScope.launch {
            try {
                firmwareRepository.exportTo(record, uri)
                appendLog("firmware", "Exported ${record.originalName} to user-selected destination.")
                showMessage("Exported ${record.originalName}.")
            } catch (e: Exception) {
                appendLog("firmware", "Export failed: ${e.message}", isError = true)
                showMessage("Export failed: ${e.message}")
            }
        }
    }

    fun backupFirmware(record: FirmwareRecord, uri: Uri) {
        viewModelScope.launch {
            try {
                firmwareRepository.exportBackupTo(record, uri)
                appendLog("firmware", "Wrote verified FireEmu backup for ${record.originalName}.")
                showMessage("Backup written for ${record.originalName}.")
            } catch (e: Exception) {
                appendLog("firmware", "Backup failed: ${e.message}", isError = true)
                showMessage("Backup failed: ${e.message}")
            }
        }
    }

    fun compatibilityFor(record: FirmwareRecord): CompatibilityVerdict =
        CompatibilityChecker.check(listOf(record.report), selectedDevice, _backendCaps.value)

    fun appCompatibilityFor(record: FxOsAppRecord) = FxOsAppAnalyzer.check(record.report)

    // ------------------------------------------------------------- boot sets

    fun suggestedSets(): List<FirmwareSetResolver.SuggestedSet> =
        FirmwareSetResolver.suggestSets(_firmware.value.map { it.report })

    fun createFirmwareSet(name: String, recordIds: List<String>) {
        if (recordIds.isEmpty()) return
        val id = firmwareSetRepository.deterministicId(recordIds)
        if (_firmwareSets.value.any { it.id == id }) {
            showMessage("That boot set already exists.")
            return
        }
        val set = FirmwareSet(
            id = id,
            name = name,
            recordIds = recordIds,
            createdAtMillis = System.currentTimeMillis()
        )
        _firmwareSets.value = listOf(set) + _firmwareSets.value
        persistSets()
        appendLog("firmware", "Created boot set '$name' (${recordIds.size} file(s)).")
        showMessage("Boot set saved: $name")
    }

    fun deleteFirmwareSet(id: String) {
        val target = _firmwareSets.value.firstOrNull { it.id == id } ?: return
        _firmwareSets.value = _firmwareSets.value.filter { it.id != id }
        persistSets()
        appendLog("firmware", "Deleted boot set '${target.name}' (firmware files kept).")
        showMessage("Boot set deleted.")
    }

    fun setRecords(set: FirmwareSet): List<FirmwareRecord> =
        set.recordIds.mapNotNull { id -> _firmware.value.firstOrNull { it.id == id } }

    fun compatibilityForSet(set: FirmwareSet): CompatibilityVerdict {
        val records = setRecords(set)
        if (records.size != set.recordIds.size) {
            return CompatibilityVerdict(
                items = listOf(
                    CheckItem(
                        "FW-SET-MISSING",
                        CheckSeverity.ERROR,
                        "Boot set '${set.name}' references ${set.recordIds.size - records.size} firmware file(s) that are no longer stored. Re-import them or delete the set."
                    )
                ),
                overall = CompatibilityOverall.BLOCKED
            )
        }
        return CompatibilityChecker.check(records.map { it.report }, selectedDevice, _backendCaps.value)
    }

    fun exportExpandedSparse(record: FirmwareRecord, uri: Uri) {
        viewModelScope.launch {
            try {
                val result = firmwareRepository.exportExpandedSparse(record, uri)
                appendLog(
                    "firmware",
                    "Expanded sparse image ${record.originalName} -> ${result.expandedSizeBytes} bytes " +
                        "(${result.totalChunks} chunks: ${result.rawChunks} raw, ${result.fillChunks} fill, " +
                        "${result.dontCareChunks} dont-care, ${result.crcChunksVerified} CRC verified)."
                )
                showMessage("Expanded image exported (${formatBytes(result.expandedSizeBytes)}).")
            } catch (e: Exception) {
                appendLog("firmware", "Sparse expansion failed: ${e.message}", isError = true)
                showMessage("Expansion failed: ${e.message}")
            }
        }
    }

    private fun persistSets() {
        viewModelScope.launch(Dispatchers.IO) {
            firmwareSetRepository.save(_firmwareSets.value)
        }
    }

    // ------------------------------------------------------------------ apps

    fun importFxOsApp(uri: Uri) {
        viewModelScope.launch {
            when (val outcome = appRepository.importFromUri(uri)) {
                is AppImportOutcome.Success -> {
                    _fxosApps.value = appRepository.listRecords()
                    if (outcome.duplicate) {
                        showMessage("Application package already stored. Nothing was replaced.")
                    } else {
                        appendLog("apps", "Imported app package ${outcome.record.originalName} (manifest=${outcome.record.report.manifestFound}).")
                        showMessage("Application package imported.")
                    }
                }
                is AppImportOutcome.Failure -> {
                    appendLog("apps", "App import failed: ${outcome.message}", isError = true)
                    showMessage("Import failed: ${outcome.message}")
                }
            }
        }
    }

    fun deleteFxOsApp(record: FxOsAppRecord) {
        viewModelScope.launch(Dispatchers.IO) {
            appRepository.delete(record)
            _fxosApps.value = appRepository.listRecords()
            appendLog("apps", "Removed stored app package ${record.originalName}.")
            showMessage("Application package removed.")
        }
    }

    // ---------------------------------------------------------------- devices

    fun selectDevice(id: String) {
        _selectedDeviceId.value = id
        persistDevices()
        val device = _devices.value.firstOrNull { it.id == id }
        if (device != null) appendLog("devices", "Selected device profile: ${device.name}.")
    }

    fun saveDevice(profile: DeviceProfile): String? {
        val errors = profile.validationErrors()
        if (errors.isNotEmpty()) {
            return errors.joinToString("\n")
        }
        val updated = _devices.value.toMutableList()
        val index = updated.indexOfFirst { it.id == profile.id }
        if (index >= 0) {
            updated[index] = profile.copy(isPreset = updated[index].isPreset)
        } else {
            updated += profile
        }
        _devices.value = updated
        persistDevices()
        appendLog("devices", "Saved device profile ${profile.name} (${profile.cpuCores} cores, ${profile.ramMb} MB, ${profile.screenWidth}x${profile.screenHeight}).")
        return null
    }

    fun newDevice(): DeviceProfile {
        val settings = _settings.value
        return DeviceProfile.newCustomProfile().copy(
            cpuCores = settings.defaultCpuCores,
            ramMb = settings.defaultRamMb,
            screenWidth = settings.defaultScreenWidth,
            screenHeight = settings.defaultScreenHeight
        )
    }

    fun deleteDevice(id: String) {
        val target = _devices.value.firstOrNull { it.id == id } ?: return
        if (target.isPreset) {
            showMessage("Preset devices cannot be deleted (edit them instead).")
            return
        }
        val updated = _devices.value.filter { it.id != id }
        _devices.value = updated
        if (_selectedDeviceId.value == id) {
            _selectedDeviceId.value = updated.firstOrNull()?.id ?: DeviceProfile.flame().id
        }
        persistDevices()
        appendLog("devices", "Deleted device profile ${target.name}.")
        showMessage("Device deleted.")
    }

    private fun persistDevices() {
        viewModelScope.launch(Dispatchers.IO) {
            deviceRepository.save(DeviceState(_devices.value, _selectedDeviceId.value))
        }
    }

    // ---------------------------------------------------------------- settings

    fun updateSettings(transform: (EmulatorSettings) -> EmulatorSettings) {
        viewModelScope.launch { preferencesRepository.updateSettings(transform) }
    }

    fun setHardwareEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setHardwareEnabled(id, enabled) }
        appendLog("hardware", "Virtual hardware '$id' ${if (enabled) "enabled" else "disabled"} (applies when the guest next starts).")
    }

    // ------------------------------------------------------------------ backend

    fun refreshBackendProbe(showMessage: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = controller.state
            if (state == EmulatorState.RUNNING || state == EmulatorState.PAUSED || state == EmulatorState.STARTING) {
                if (showMessage) showMessage("Stop the emulator before re-checking the native core.")
                return@launch
            }
            val backend = NativeCoreBridge.createBackend()
            val caps = backend.capabilities
            controller = EmulatorController(backend)
            _backendCaps.value = caps
            _emulatorState.value = controller.state
            _fps.value = null
            if (caps.coreLinked) {
                appendLog("backend", "Native core linked: ${caps.coreVersion} (machines: ${caps.supportedMachines.joinToString()}).")
            } else if (caps.libraryLoaded) {
                appendLog("backend", "Native library loaded but core is a stub: ${caps.coreVersion}", isWarning = true)
                appendLog("backend", caps.unavailableReason, isWarning = true)
            } else {
                appendLog("backend", "No linked native core: ${caps.unavailableReason}", isWarning = true)
            }
            if (showMessage) {
                showMessage(
                    if (caps.coreLinked) "Native core linked (${caps.coreVersion})."
                    else "Native core not linked — see Logs or About for details."
                )
            }
        }
    }

    fun firmwareStorageBytes(): Long = _firmware.value.sumOf { it.report.sizeBytes }

    fun deviceSdcardDir(deviceId: String): File =
        File(appContext.filesDir, "virtual-sd/$deviceId/sdcard").apply { mkdirs() }

    fun deviceUserdataDir(deviceId: String): File =
        File(appContext.filesDir, "virtual-sd/$deviceId/userdata").apply { mkdirs() }

    fun sdcardRootFile(deviceId: String): File = deviceSdcardDir(deviceId)

    // ---------------------------------------------------------------- emulator

    fun startGuest(record: FirmwareRecord) {
        val config = buildConfig(record)
        lastConfig = config
        activeFirmware = record
        launchStart(config)
    }

    fun startGuestSet(set: FirmwareSet) {
        val records = setRecords(set)
        if (records.size != set.recordIds.size || records.isEmpty()) {
            appendLog("emulator", "Cannot start boot set '${set.name}': member firmware is missing.", isError = true)
            showMessage("Boot set is incomplete — a member firmware file is missing from storage.")
            return
        }
        val codename = records.firstOrNull { it.report.detectedDeviceCodename != null }?.report?.detectedDeviceCodename
        val config = buildConfigFiles(records.map { it.storedFile }, codename)
        lastConfig = config
        activeFirmware = null
        appendLog("emulator", "Starting boot set '${set.name}' with ${records.size} artefact(s).")
        launchStart(config)
    }

    private fun launchStart(config: EmulatorConfig) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = controller.start(config)
            appendBackendResult("start", result)
            syncEmulatorUi()
            showMessage(result.message)
        }
    }

    fun pauseGuest() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = controller.pause()
            appendBackendResult("pause", result)
            syncEmulatorUi()
            showMessage(result.message)
        }
    }

    fun resumeGuest() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = controller.resume()
            appendBackendResult("resume", result)
            syncEmulatorUi()
            showMessage(result.message)
        }
    }

    fun restartGuest() {
        val config = lastConfig
        if (config == null) {
            showMessage("Nothing to restart yet — start a guest first.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = controller.restart(config)
            appendBackendResult("restart", result)
            syncEmulatorUi()
            showMessage(result.message)
        }
    }

    fun stopGuest() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = controller.stop()
            appendBackendResult("stop", result)
            syncEmulatorUi()
            showMessage(result.message)
            if (result.ok) activeFirmware = null
        }
    }

    fun takeSnapshot() {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = snapshotDir()
            val file = File(dir, "fireemu-snapshot-${System.currentTimeMillis()}.png")
            val result = controller.snapshot(file)
            appendBackendResult("snapshot", result)
            syncEmulatorUi()
            showMessage(if (result.ok) "Snapshot saved: ${file.name}" else result.message)
        }
    }

    fun saveGuestState() {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(appContext.filesDir, "states").apply { mkdirs() }
            val file = File(dir, "state-${System.currentTimeMillis()}.bin")
            val result = controller.saveState(file)
            appendBackendResult("save-state", result)
            syncEmulatorUi()
            showMessage(if (result.ok) "Guest state saved (${file.name})." else result.message)
        }
    }

    fun restoreGuestStateFromUri(uri: Uri) {
        val config = lastConfig ?: activeFirmware?.let { buildConfig(it) }
        if (config == null) {
            showMessage("Start a firmware first, then restore a state.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(appContext.filesDir, "states").apply { mkdirs() }
            val target = File(dir, "restore-${System.currentTimeMillis()}.bin")
            try {
                copyUriToFile(appContext, uri, target, -1L) { _, _ -> }
                val result = controller.restoreState(target, config)
                appendBackendResult("restore-state", result)
                syncEmulatorUi()
                showMessage(result.message)
            } catch (e: Exception) {
                appendLog("emulator", "State restore failed: ${e.message}", isError = true)
                showMessage("State restore failed: ${e.message}")
            }
        }
    }

    fun pollFps() {
        _fps.value = controller.currentFps
    }

    /**
     * Latest real guest frame from the backend, or null when no guest is
     * producing frames. Called from the emulator screen's polling loop;
     * the native copy happens inside the backend call.
     */
    fun latestGuestFrame(): com.fireemu.core.emu.GuestFrame? = controller.latestFrame()

    /** Forwards absolute pointer input (QEMU 0..0x7FFF space) to the guest. */
    fun sendPointerToGuest(xAbs: Int, yAbs: Int, down: Boolean) {
        controller.sendPointer(xAbs, yAbs, down)
    }

    /** Forwards a key event (QEMU QKeyCode value, see QKeyCodes) to the guest. */
    fun sendKeyToGuest(qKeyCode: Int, down: Boolean) {
        controller.sendKey(qKeyCode, down)
    }

    fun activeFirmwareRecord(): FirmwareRecord? = activeFirmware

    private fun buildConfig(record: FirmwareRecord): EmulatorConfig =
        buildConfigFiles(listOf(record.storedFile), record.report.detectedDeviceCodename)

    private fun buildConfigFiles(files: List<File>, codenameHint: String?): EmulatorConfig {
        val profile = selectedDevice
        val requestedMachine = if (codenameHint.isNullOrBlank() || codenameHint == "emulator") {
            "goldfish"
        } else {
            codenameHint
        }
        // The codename is a hint, not a machine the core implements:
        // resolve it against what the backend actually advertises
        // (the linked QEMU adapter today implements only "virt").
        // The compatibility verdict stays the gate for retail images.
        val machine = MachineResolver.resolve(requestedMachine, _backendCaps.value.supportedMachines)
        return EmulatorConfig(
            profile = profile,
            firmwareFiles = files,
            sdcardDir = deviceSdcardDir(profile.id),
            userdataDir = deviceUserdataDir(profile.id),
            machine = machine,
            qemuDataDir = QemuRuntimeFiles.ensureDataDir(appContext)
        )
    }

    private fun appendBackendResult(action: String, result: com.fireemu.core.emu.BackendResult) {
        for (line in result.logLines) {
            appendLog("backend", line, isWarning = line.startsWith("ERROR", ignoreCase = true))
        }
        appendLog(
            "emulator",
            "Guest $action: ${if (result.ok) "OK" else "FAILED"} — ${result.message}",
            isError = !result.ok,
            isWarning = false
        )
    }

    private fun syncEmulatorUi() {
        _emulatorState.value = controller.state
        _fps.value = controller.currentFps
    }

    private fun snapshotDir(): File {
        val external = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        val dir = if (external != null) File(external, "FireEmu") else File(appContext.cacheDir, "snapshots")
        dir.mkdirs()
        return dir
    }

    // --------------------------------------------------------------------- logs

    fun exportLogsTo(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                appContext.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write("FireEmu log export\n\n".toByteArray(Charsets.UTF_8))
                    for (line in logStore.exportLines()) {
                        output.write((line + "\n").toByteArray(Charsets.UTF_8))
                    }
                } ?: throw IllegalStateException("Could not open the export destination.")
                appendLog("logs", "Exported ${logStore.size} log entries.")
                showMessage("Logs exported.")
            } catch (e: Exception) {
                appendLog("logs", "Log export failed: ${e.message}", isError = true)
                showMessage("Log export failed: ${e.message}")
            }
        }
    }

    fun clearLogs() {
        logStore.clear()
        _logs.value = emptyList()
        appendLog("logs", "Logs cleared.")
    }

    // --------------------------------------------------------------- file manager

    /** Lists a directory inside the virtual SD card; null if path escapes the root. */
    fun listSdEntries(deviceId: String, relativePath: String): List<File>? {
        val root = deviceSdcardDir(deviceId).canonicalFile
        val target = File(root, relativePath).canonicalFile
        if (!target.path.startsWith(root.path)) return null
        if (!target.exists() || !target.isDirectory) return emptyList()
        val children = target.listFiles()?.toList() ?: return emptyList()
        return children.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    fun resolveSdPath(deviceId: String, relativePath: String): File? {
        val root = deviceSdcardDir(deviceId).canonicalFile
        val target = File(root, relativePath).canonicalFile
        return if (target.path.startsWith(root.path)) target else null
    }

    fun sdEntrySize(file: File): String = when {
        file.isDirectory -> "${file.listFiles()?.size ?: 0} items"
        else -> formatBytes(file.length())
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return String.format("%.1f %s", value, units[unitIndex])
}
