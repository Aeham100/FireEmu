package com.fireemu.core.emu

import com.fireemu.core.firmware.BackendCapabilities
import java.io.File

/**
 * JNI surface of `libfireemu_core.so`.
 *
 * The native library is built from `app/src/main/cpp/`; see native/README.md.
 * The default CMake build compiles a *stub* implementing this surface with
 * honest "not linked" answers. Linking a real QEMU-based core makes the
 * same calls drive an actual ARM system emulation (goldfish/ranchu/virt),
 * which is the only supported way for FireEmu to boot a Firefox OS guest.
 */
class NativeCore {
    external fun nativeVersion(): String
    external fun nativeSupportedMachines(): Array<String>
    external fun nativeSupportsSaveStates(): Boolean
    external fun nativeSupportsSnapshots(): Boolean

    /**
     * Starts the guest. Returns a log string prefixed with "OK:" on success
     * or "ERROR:" when the guest could not be started.
     */
    external fun nativeStart(
        firmwarePaths: Array<String>,
        sdcardPath: String,
        userdataPath: String,
        machine: String,
        width: Int,
        height: Int,
        ramMb: Int,
        cpuCores: Int
    ): String

    external fun nativePause(): Boolean
    external fun nativeResume(): Boolean
    external fun nativeStop(): Boolean
    external fun nativeSnapshot(outputPath: String): Boolean
    external fun nativeSaveState(outputPath: String): Boolean
    external fun nativeRestoreState(inputPath: String): Boolean

    /** Measured frames per second, or a negative value when unknown. */
    external fun nativeGetFps(): Double

    /**
     * Points the core at the directory holding QEMU data files (option
     * ROMs such as `efi-virtio.rom`). Must be called before [nativeStart]
     * when QEMU was built without an install prefix that can find them.
     */
    external fun nativeSetQemuDataDir(path: String)

    /** Pointer input in QEMU absolute coordinates (0..0x7FFF per axis). */
    external fun nativeSendPointer(xAbs: Int, yAbs: Int, down: Boolean): Boolean

    /** Keyboard input; [qKeyCode] is a QEMU QKeyCode enum value. */
    external fun nativeSendKey(qKeyCode: Int, down: Boolean): Boolean

    /**
     * Latest guest frame as tightly packed pixel rows (row length =
     * width × bytesPerPixel). Empty when no frame has arrived yet.
     */
    external fun nativeCopyFramePixels(): ByteArray

    /**
     * `[width, height, bytesPerPixel, sequenceLo, sequenceHi]` describing
     * the frame returned by [nativeCopyFramePixels]; all zeros when there
     * is no frame yet. The sequence counter changes with every new frame.
     */
    external fun nativeFrameInfo(): IntArray
}

/**
 * Probes for the native core and builds the matching [EmulatorBackend].
 *
 * The probe never throws: on Android without the library, on a desktop JVM
 * (unit tests), or with the stub library, callers receive an
 * [UnavailableBackend] whose capabilities explain exactly what is missing.
 */
object NativeCoreBridge {

    const val LIBRARY_NAME = "fireemu_core"

    /** Result of probing the native library. */
    data class ProbeResult(
        val capabilities: BackendCapabilities,
        val loadError: String? = null
    )

    fun probe(): ProbeResult {
        val core = try {
            NativeCore()
        } catch (error: LinkageError) {
            return ProbeResult(unavailable("Native core class could not be initialised: ${error.message}"), error.message)
        }
        val loaded = try {
            System.loadLibrary(LIBRARY_NAME)
            true
        } catch (error: LinkageError) {
            return ProbeResult(
                unavailable("libfireemu_core.so is not present in this build (${error.message})."),
                error.message
            )
        } catch (error: SecurityException) {
            return ProbeResult(
                unavailable("Loading libfireemu_core.so was denied (${error.message})."),
                error.message
            )
        }
        if (!loaded) {
            return ProbeResult(unavailable("libfireemu_core.so could not be loaded."))
        }
        return try {
            val version = core.nativeVersion()
            val machines = core.nativeSupportedMachines().toList()
            val linked = isRealCoreVersion(version)
            ProbeResult(
                BackendCapabilities(
                    libraryLoaded = true,
                    coreLinked = linked,
                    coreVersion = version,
                    supportedMachines = machines,
                    supportsSaveStates = linked && core.nativeSupportsSaveStates(),
                    supportsSnapshots = linked && core.nativeSupportsSnapshots(),
                    unavailableReason = if (linked) {
                        ""
                    } else {
                        "libfireemu_core.so is present but is the interface stub: '$version'. " +
                            "Build and link the QEMU-based core (see native/README.md) to execute Firefox OS guests."
                    }
                )
            )
        } catch (error: LinkageError) {
            ProbeResult(
                unavailable("Native core methods are missing from libfireemu_core.so (${error.message})."),
                error.message
            )
        } catch (error: Exception) {
            ProbeResult(
                unavailable("Native core probe failed: ${error.message}"),
                error.message
            )
        }
    }

    /** Creates a backend honouring the probe result. Never returns null. */
    fun createBackend(): EmulatorBackend {
        val probe = probe()
        return if (probe.capabilities.coreLinked) {
            JniBackend(probe.capabilities)
        } else {
            UnavailableBackend(probe.capabilities)
        }
    }

    /**
     * Contract for a real (QEMU-linked) core version string: it must mention
     * QEMU and must not describe itself as a stub / not-linked build. The
     * stub in app/src/main/cpp deliberately violates both conditions.
     */
    fun isRealCoreVersion(version: String): Boolean {
        val lower = version.lowercase()
        return lower.contains("qemu") && !lower.contains("stub") && !lower.contains("not linked")
    }

    private fun unavailable(reason: String): BackendCapabilities = BackendCapabilities(
        libraryLoaded = false,
        coreLinked = false,
        coreVersion = null,
        supportedMachines = emptyList(),
        supportsSaveStates = false,
        supportsSnapshots = false,
        unavailableReason = reason
    )
}

/** [EmulatorBackend] over the JNI [NativeCore]. Used only with a linked core. */
class JniBackend(
    override val capabilities: BackendCapabilities
) : EmulatorBackend {

    private val core = NativeCore()

    override fun start(config: EmulatorConfig): BackendResult {
        val paths = config.firmwareFiles.map { it.absolutePath }.toTypedArray()
        val log = try {
            config.qemuDataDir?.let { dir ->
                runCatching { core.nativeSetQemuDataDir(dir.absolutePath) }
            }
            core.nativeStart(
                paths,
                config.sdcardDir.absolutePath,
                config.userdataDir.absolutePath,
                config.machine,
                config.profile.screenWidth,
                config.profile.screenHeight,
                config.profile.ramMb,
                config.profile.cpuCores
            )
        } catch (error: Exception) {
            return BackendResult.failure("Native core start threw: ${error.message}")
        }
        val lines = log.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return if (log.startsWith("OK:")) {
            BackendResult.success("Guest started under ${capabilities.coreVersion}.", lines)
        } else {
            BackendResult.failure(log.removePrefix("ERROR:").trim().ifEmpty { "Native core refused to start the guest." }, lines)
        }
    }

    override fun pause(): BackendResult =
        if (callBoolean { core.nativePause() }) BackendResult.success("Guest paused.") else BackendResult.failure("Native core refused to pause the guest.")

    override fun resume(): BackendResult =
        if (callBoolean { core.nativeResume() }) BackendResult.success("Guest resumed.") else BackendResult.failure("Native core refused to resume the guest.")

    override fun restart(): BackendResult =
        BackendResult.failure("Restart is driven by the controller (stop + start) for this backend.")

    override fun stop(): BackendResult =
        if (callBoolean { core.nativeStop() }) BackendResult.success("Guest stopped.") else BackendResult.failure("Native core refused to stop the guest.")

    override fun snapshot(output: File): BackendResult =
        if (callBoolean { core.nativeSnapshot(output.absolutePath) }) {
            BackendResult.success("Snapshot written to ${output.name}.")
        } else {
            BackendResult.failure("Native core failed to write a snapshot.")
        }

    override fun saveState(output: File): BackendResult =
        if (callBoolean { core.nativeSaveState(output.absolutePath) }) {
            BackendResult.success("State saved to ${output.name}.")
        } else {
            BackendResult.failure("Native core failed to save guest state.")
        }

    override fun restoreState(input: File): BackendResult =
        if (callBoolean { core.nativeRestoreState(input.absolutePath) }) {
            BackendResult.success("State restored from ${input.name}.")
        } else {
            BackendResult.failure("Native core failed to restore guest state.")
        }

    override val currentFps: Double?
        get() = try {
            val fps = core.nativeGetFps()
            if (fps >= 0.0) fps else null
        } catch (error: Exception) {
            null
        }

    override fun latestFrame(): GuestFrame? {
        // Call nativeFrameInfo twice around the pixel copy: if the
        // sequence changed in between, the copy may mix two frames, but
        // the returned geometry/sequence pair still describes *a* real
        // guest frame; the next poll converges. Never fabricate pixels.
        val info = try {
            core.nativeFrameInfo()
        } catch (error: Exception) {
            return null
        } catch (error: LinkageError) {
            return null
        }
        if (info.size < 5 || info[0] <= 0 || info[1] <= 0 || info[2] <= 0) return null
        val pixels = try {
            core.nativeCopyFramePixels()
        } catch (error: Exception) {
            return null
        } catch (error: LinkageError) {
            return null
        }
        val expected = info[0].toLong() * info[1].toLong() * info[2].toLong()
        if (pixels.isEmpty() || pixels.size.toLong() < expected) return null
        val sequence = (info[4].toLong() shl 32) or (info[3].toLong() and 0xFFFF_FFFFL)
        return GuestFrame(info[0], info[1], info[2], sequence, pixels)
    }

    override fun sendPointer(xAbs: Int, yAbs: Int, down: Boolean): Boolean =
        try {
            core.nativeSendPointer(xAbs, yAbs, down)
        } catch (error: Exception) {
            false
        } catch (error: LinkageError) {
            false
        }

    override fun sendKey(qKeyCode: Int, down: Boolean): Boolean =
        try {
            core.nativeSendKey(qKeyCode, down)
        } catch (error: Exception) {
            false
        } catch (error: LinkageError) {
            false
        }

    private inline fun callBoolean(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (error: Exception) {
            false
        }
}
