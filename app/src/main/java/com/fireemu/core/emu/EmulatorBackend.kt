package com.fireemu.core.emu

import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.firmware.BackendCapabilities
import java.io.File

/** Everything a backend needs to create and boot one guest. */
data class EmulatorConfig(
    val profile: DeviceProfile,
    /** Verified firmware artefacts (boot/system/userdata images or a package). */
    val firmwareFiles: List<File>,
    /** Directory mounted as the guest SD card. */
    val sdcardDir: File,
    /** Directory holding the guest userdata partition image/state. */
    val userdataDir: File,
    /**
     * QEMU-style machine model to request. Defaults to "virt", the
     * generic ARM machine the linked core implements; callers should
     * resolve codename hints through [MachineResolver] against the
     * backend's advertised machines before constructing this.
     */
    val machine: String = "virt",
    /**
     * Directory containing QEMU data files (option ROMs). The linked core
     * is built without a system datadir, so the app extracts the bundled
     * ROMs here before starting; null keeps whatever the core defaults to.
     */
    val qemuDataDir: File? = null
)

/**
 * One real frame of guest pixels, tightly packed rows
 * (row length = [width] × [bytesPerPixel]). [sequence] increments with
 * every new frame so callers can skip unchanged frames.
 */
class GuestFrame(
    val width: Int,
    val height: Int,
    val bytesPerPixel: Int,
    val sequence: Long,
    val pixels: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GuestFrame) return false
        return width == other.width && height == other.height &&
            bytesPerPixel == other.bytesPerPixel && sequence == other.sequence &&
            pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + bytesPerPixel
        result = 31 * result + sequence.hashCode()
        result = 31 * result + pixels.contentHashCode()
        return result
    }

    override fun toString(): String =
        "GuestFrame(${width}x$height, bpp=$bytesPerPixel, seq=$sequence, ${pixels.size} bytes)"
}

data class BackendResult(
    val ok: Boolean,
    val message: String,
    val logLines: List<String> = emptyList()
) {
    companion object {
        fun success(message: String, logLines: List<String> = emptyList()) =
            BackendResult(ok = true, message = message, logLines = logLines)

        fun failure(message: String, logLines: List<String> = emptyList()) =
            BackendResult(ok = false, message = message, logLines = logLines)
    }
}

/**
 * A system-emulation engine that can actually execute a Firefox OS guest.
 *
 * Implementations must run the real guest (kernel + Gecko/Gaia), never a
 * picture or a re-implementation of the Firefox OS interface. The JNI
 * implementation drives the linked QEMU core; the unavailable implementation
 * exists so the rest of FireEmu can report an honest, actionable error.
 */
interface EmulatorBackend {
    val capabilities: BackendCapabilities

    fun start(config: EmulatorConfig): BackendResult
    fun pause(): BackendResult
    fun resume(): BackendResult
    fun restart(): BackendResult
    fun stop(): BackendResult

    /** Captures a PNG screenshot of the guest display. */
    fun snapshot(output: File): BackendResult =
        BackendResult.failure("Snapshots are not supported by this backend.")

    /** Serialises guest state (save state) to [output]. */
    fun saveState(output: File): BackendResult =
        BackendResult.failure("Save states are not supported by this backend.")

    /** Restores guest state previously written by [saveState]. */
    fun restoreState(input: File): BackendResult =
        BackendResult.failure("Save states are not supported by this backend.")

    /** Frames per second reported by the backend; null until it measures real frames. */
    val currentFps: Double?

    /**
     * Latest guest frame, or null when the backend has produced none
     * (guest not running, or this backend cannot surface pixels). Frames
     * are always real guest output — never a placeholder image.
     */
    fun latestFrame(): GuestFrame? = null

    /**
     * Injects an absolute pointer event (QEMU space, 0..0x7FFF per axis).
     * Returns false when no guest is running or input is unsupported.
     */
    fun sendPointer(xAbs: Int, yAbs: Int, down: Boolean): Boolean = false

    /** Injects a key event (QEMU QKeyCode value). False when unsupported. */
    fun sendKey(qKeyCode: Int, down: Boolean): Boolean = false
}

/**
 * Backend used when no QEMU core is linked. Every operation fails with the
 * reason recorded in [capabilities], so the UI shows instructions instead
 * of a fake emulator.
 */
class UnavailableBackend(
    override val capabilities: BackendCapabilities = BackendCapabilities(
        libraryLoaded = false,
        coreLinked = false,
        coreVersion = null,
        supportedMachines = emptyList(),
        supportsSaveStates = false,
        supportsSnapshots = false,
        unavailableReason = "The native QEMU emulation core (libfireemu_core.so) is not linked into this FireEmu build. See native/README.md for build instructions."
    )
) : EmulatorBackend {

    private fun unavailable(action: String): BackendResult =
        BackendResult.failure("Cannot $action: ${capabilities.unavailableReason}")

    override fun start(config: EmulatorConfig): BackendResult = unavailable("start the guest")
    override fun pause(): BackendResult = unavailable("pause the guest")
    override fun resume(): BackendResult = unavailable("resume the guest")
    override fun restart(): BackendResult = unavailable("restart the guest")
    override fun stop(): BackendResult = unavailable("stop the guest")
    override fun snapshot(output: File): BackendResult = unavailable("take a snapshot")
    override fun saveState(output: File): BackendResult = unavailable("save guest state")
    override fun restoreState(input: File): BackendResult = unavailable("restore guest state")
    override val currentFps: Double? get() = null
}

/**
 * Orchestrates backend calls and the lifecycle state machine.
 *
 * The controller is the only path by which the UI starts/stops a guest, and
 * it only reports RUNNING after the backend itself reported a successful
 * start — there is no code path that fakes a running guest.
 */
class EmulatorController(
    private val backend: EmulatorBackend,
    val stateMachine: EmulatorStateMachine = EmulatorStateMachine()
) {
    val state: EmulatorState get() = stateMachine.state
    val capabilities: BackendCapabilities get() = backend.capabilities
    val currentFps: Double? get() = backend.currentFps

    /**
     * Latest guest frame from the backend, or null when there is none.
     * Safe to poll from a UI frame callback: when no guest is running the
     * backend returns null rather than a fabricated image.
     */
    fun latestFrame(): GuestFrame? = try {
        backend.latestFrame()
    } catch (error: Exception) {
        null
    } catch (error: LinkageError) {
        null
    }

    /** Forwards absolute pointer input (QEMU 0..0x7FFF space) to the backend. */
    fun sendPointer(xAbs: Int, yAbs: Int, down: Boolean): Boolean = try {
        backend.sendPointer(xAbs, yAbs, down)
    } catch (error: Exception) {
        false
    } catch (error: LinkageError) {
        false
    }

    /** Forwards a key event (QEMU QKeyCode value) to the backend. */
    fun sendKey(qKeyCode: Int, down: Boolean): Boolean = try {
        backend.sendKey(qKeyCode, down)
    } catch (error: Exception) {
        false
    } catch (error: LinkageError) {
        false
    }

    fun start(config: EmulatorConfig): BackendResult {
        val transition = stateMachine.dispatch(EmulatorEvent.START)
        if (!transition.accepted) {
            return BackendResult.failure(transition.message ?: "Cannot start the emulator now.")
        }
        if (!backend.capabilities.coreLinked) {
            stateMachine.dispatch(EmulatorEvent.FAIL)
            return BackendResult.failure(
                "Cannot start the guest: ${backend.capabilities.unavailableReason}"
            )
        }
        val result = runCatchingBackend { backend.start(config) }
        return if (result.ok) {
            stateMachine.dispatch(EmulatorEvent.START_SUCCEEDED)
            result
        } else {
            stateMachine.dispatch(EmulatorEvent.FAIL)
            result
        }
    }

    fun pause(): BackendResult {
        val transition = stateMachine.dispatch(EmulatorEvent.PAUSE)
        if (!transition.accepted) return BackendResult.failure(transition.message ?: "Cannot pause now.")
        val result = runCatchingBackend { backend.pause() }
        if (!result.ok) {
            // Backend refused: stay in RUNNING rather than lie about being paused.
            stateMachine.reset()
            stateMachine.dispatch(EmulatorEvent.START)
            stateMachine.dispatch(EmulatorEvent.START_SUCCEEDED)
        }
        return result
    }

    fun resume(): BackendResult {
        val transition = stateMachine.dispatch(EmulatorEvent.RESUME)
        if (!transition.accepted) return BackendResult.failure(transition.message ?: "Cannot resume now.")
        val result = runCatchingBackend { backend.resume() }
        if (!result.ok) {
            stateMachine.dispatch(EmulatorEvent.FAIL)
        }
        return result
    }

    fun restart(config: EmulatorConfig): BackendResult {
        val transition = stateMachine.dispatch(EmulatorEvent.RESTART)
        if (!transition.accepted) return BackendResult.failure(transition.message ?: "Cannot restart now.")
        val stopResult = runCatchingBackend { backend.stop() }
        if (!stopResult.ok) {
            stateMachine.dispatch(EmulatorEvent.FAIL)
            return stopResult
        }
        val startResult = runCatchingBackend { backend.start(config) }
        return if (startResult.ok) {
            stateMachine.dispatch(EmulatorEvent.START_SUCCEEDED)
            startResult
        } else {
            stateMachine.dispatch(EmulatorEvent.FAIL)
            startResult
        }
    }

    fun stop(): BackendResult {
        val transition = stateMachine.dispatch(EmulatorEvent.STOP)
        if (!transition.accepted) return BackendResult.failure(transition.message ?: "Cannot stop now.")
        val result = runCatchingBackend { backend.stop() }
        if (!result.ok) {
            stateMachine.dispatch(EmulatorEvent.FAIL)
        }
        return result
    }

    fun snapshot(output: File): BackendResult {
        if (!stateMachine.isRunning) {
            return BackendResult.failure("Start the emulator before taking a snapshot.")
        }
        if (!backend.capabilities.supportsSnapshots) {
            return BackendResult.failure("Snapshots are not supported by this backend (${backend.capabilities.coreVersion ?: "unknown core"}).")
        }
        return runCatchingBackend { backend.snapshot(output) }
    }

    fun saveState(output: File): BackendResult {
        if (!stateMachine.isRunning) {
            return BackendResult.failure("Start the emulator before saving state.")
        }
        if (!backend.capabilities.supportsSaveStates) {
            return BackendResult.failure("Save states are not supported by this backend (${backend.capabilities.coreVersion ?: "unknown core"}).")
        }
        return runCatchingBackend { backend.saveState(output) }
    }

    fun restoreState(input: File, config: EmulatorConfig): BackendResult {
        if (!backend.capabilities.supportsSaveStates) {
            return BackendResult.failure("Save states are not supported by this backend (${backend.capabilities.coreVersion ?: "unknown core"}).")
        }
        val startResult = start(config)
        if (!startResult.ok) return startResult
        return runCatchingBackend { backend.restoreState(input) }
    }

    private inline fun runCatchingBackend(block: () -> BackendResult): BackendResult =
        try {
            block()
        } catch (error: Exception) {
            BackendResult.failure("Emulation backend threw an exception: ${error.message}")
        } catch (error: LinkageError) {
            BackendResult.failure("Emulation backend failed to link: ${error.message}")
        }
}
