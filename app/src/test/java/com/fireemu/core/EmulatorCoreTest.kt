package com.fireemu.core

import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.emu.BackendResult
import com.fireemu.core.emu.EmulatorBackend
import com.fireemu.core.emu.EmulatorConfig
import com.fireemu.core.emu.EmulatorController
import com.fireemu.core.emu.EmulatorEvent
import com.fireemu.core.emu.EmulatorState
import com.fireemu.core.emu.EmulatorStateMachine
import com.fireemu.core.emu.NativeCoreBridge
import com.fireemu.core.emu.UnavailableBackend
import com.fireemu.core.firmware.BackendCapabilities
import com.fireemu.core.firmware.FxOsAppAnalyzer
import com.fireemu.core.hardware.HardwareSupport
import com.fireemu.core.hardware.VirtualHardwareCatalog
import com.fireemu.core.logs.LogLevel
import com.fireemu.core.logs.LogStore
import com.fireemu.core.settings.EmulatorSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EmulatorCoreTest {

    @Test
    fun stateMachineHappyPathAndInvalidEvents() {
        val machine = EmulatorStateMachine()
        assertEquals(EmulatorState.STOPPED, machine.state)
        assertFalse(machine.dispatch(EmulatorEvent.PAUSE).accepted)
        assertEquals(EmulatorState.STOPPED, machine.state)

        assertTrue(machine.dispatch(EmulatorEvent.START).accepted)
        assertEquals(EmulatorState.STARTING, machine.state)
        assertTrue(machine.dispatch(EmulatorEvent.START_SUCCEEDED).accepted)
        assertEquals(EmulatorState.RUNNING, machine.state)
        assertTrue(machine.dispatch(EmulatorEvent.PAUSE).accepted)
        assertEquals(EmulatorState.PAUSED, machine.state)
        assertTrue(machine.dispatch(EmulatorEvent.RESUME).accepted)
        assertTrue(machine.dispatch(EmulatorEvent.RESTART).accepted)
        assertEquals(EmulatorState.STARTING, machine.state)
        assertTrue(machine.dispatch(EmulatorEvent.FAIL).accepted)
        assertEquals(EmulatorState.FAILED, machine.state)
        assertTrue(machine.dispatch(EmulatorEvent.STOP).accepted)
        assertEquals(EmulatorState.STOPPED, machine.state)
    }

    @Test
    fun controllerRefusesToFakeARunningGuest() {
        val controller = EmulatorController(UnavailableBackend())
        val config = EmulatorConfig(DeviceProfile.emulatorSmall(), listOf(File("/tmp/x.img")), File("/tmp/sd"), File("/tmp/ud"))
        val result = controller.start(config)
        assertFalse(result.ok)
        assertEquals(EmulatorState.FAILED, controller.state)
        assertNull(controller.currentFps)
        assertFalse(controller.snapshot(File("/tmp/snap.png")).ok)
    }

    @Test
    fun controllerDrivesALinkedBackend() {
        val backend = object : EmulatorBackend {
            override val capabilities = BackendCapabilities(
                libraryLoaded = true, coreLinked = true,
                coreVersion = "fireemu-core 0.0.0.1 (QEMU 9.0)",
                supportedMachines = listOf("goldfish")
            )
            override fun start(config: EmulatorConfig) = BackendResult.success("started")
            override fun pause() = BackendResult.success("paused")
            override fun resume() = BackendResult.success("resumed")
            override fun restart() = BackendResult.success("restarted")
            override fun stop() = BackendResult.success("stopped")
            override val currentFps: Double? get() = 59.9
        }
        val controller = EmulatorController(backend)
        val config = EmulatorConfig(DeviceProfile.emulatorSmall(), listOf(File("/tmp/x.img")), File("/tmp/sd"), File("/tmp/ud"))
        assertTrue(controller.start(config).ok)
        assertEquals(EmulatorState.RUNNING, controller.state)
        assertEquals(59.9, controller.currentFps!!, 0.001)
        assertTrue(controller.pause().ok)
        assertEquals(EmulatorState.PAUSED, controller.state)
        assertTrue(controller.resume().ok)
        assertTrue(controller.stop().ok)
        assertEquals(EmulatorState.STOPPED, controller.state)
    }

    @Test
    fun nativeProbeOnDesktopReportsUnlinkedCore() {
        val probe = NativeCoreBridge.probe()
        assertFalse(probe.capabilities.coreLinked)
        assertTrue(probe.capabilities.unavailableReason.isNotBlank())
        assertFalse(NativeCoreBridge.isRealCoreVersion("fireemu-core 0.0.0.1-stub (QEMU not linked)"))
        assertTrue(NativeCoreBridge.isRealCoreVersion("fireemu-core 0.0.0.1 (QEMU 9.1.0)"))
    }

    @Test
    fun deviceProfilesValidate() {
        assertTrue(DeviceProfile.presets().all { it.isValid() })
        val bad = DeviceProfile.flame().copy(ramMb = 0, cpuCores = 99, screenWidth = 10)
        assertTrue(bad.validationErrors().size >= 3)
    }

    @Test
    fun packagedWebAppIsAnalysed() {
        val manifest = """
            {
              "name": "Example App",
              "version": "1.2.3",
              "launch_path": "/index.html",
              "type": "web",
              "icons": { "60": "/img/icon-60.png" }
            }
        """.trimIndent().toByteArray()
        val file = tempBytesFile(
            "example-app.zip",
            zipBytes(
                listOf(
                    "manifest.webapp" to manifest,
                    "index.html" to "<html></html>".toByteArray(),
                    "img/icon-60.png" to ByteArray(100) { 9 }
                )
            )
        )
        val report = FxOsAppAnalyzer.analyze(file)
        assertTrue(report.manifestFound)
        assertEquals("Example App", report.appName)
        assertEquals("web", report.appType)
        assertEquals("/index.html", report.launchPath)
    }

    @Test
    fun certifiedAppIsBlocked() {
        val file = tempBytesFile(
            "cert-app.zip",
            zipBytes(
                listOf(
                    "manifest.webapp" to """{"name":"System","type":"certified","launch_path":"/x.html"}""".toByteArray(),
                    "x.html" to ByteArray(4)
                )
            )
        )
        val verdict = FxOsAppAnalyzer.check(FxOsAppAnalyzer.analyze(file))
        assertTrue(verdict.items.any { it.code == "APP-CERTIFIED" })
        assertTrue(verdict.hasErrors)
    }

    @Test
    fun logStoreRingBufferAndExport() {
        val logs = LogStore(capacity = 3)
        logs.info("tag", "one")
        logs.append(LogLevel.WARNING, "tag", "two")
        logs.error("tag", "three")
        logs.info("tag", "four")
        assertEquals(3, logs.size)
        assertEquals("two", logs.snapshot().first().message)
        val export = File.createTempFile("fireemu-log-", ".txt")
        logs.exportTo(export)
        assertTrue(export.readText().contains("WARNING/tag: two"))
        logs.clear()
        assertEquals(0, logs.size)
    }

    @Test
    fun settingsAndHardwareCatalogueAreHonest() {
        assertTrue(EmulatorSettings().isValid())
        assertFalse(EmulatorSettings(defaultRamMb = 10).isValid())
        assertTrue(VirtualHardwareCatalog.items.any { it.support == HardwareSupport.UNSUPPORTED })
        assertEquals(HardwareSupport.SIMULATED, VirtualHardwareCatalog.byId("sim")?.support)
        assertEquals(
            HardwareSupport.HOST_PASSTHROUGH,
            VirtualHardwareCatalog.byId("microphone")?.support
        )
    }
}
