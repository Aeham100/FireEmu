package com.fireemu.core

import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.firmware.BackendCapabilities
import com.fireemu.core.firmware.CheckSeverity
import com.fireemu.core.firmware.CompatibilityChecker
import com.fireemu.core.firmware.CompatibilityOverall
import com.fireemu.core.firmware.FirmwareAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityCheckerTest {

    private val noBackend = BackendCapabilities(unavailableReason = "no core")
    private val genericLinked = BackendCapabilities(
        libraryLoaded = true,
        coreLinked = true,
        coreVersion = "fireemu-core 0.0.0.1 (QEMU 9.0)",
        supportedMachines = listOf("goldfish", "ranchu"),
        supportsSnapshots = true,
        supportsSaveStates = false
    )

    private fun flamePackage() =
        FirmwareAnalyzer.analyze(tempBytesFile("b2g-37.0.en-US.flame.zip", flamePackageZip()))

    @Test
    fun retailImageWithoutBackendIsBlocked() {
        val verdict = CompatibilityChecker.check(listOf(flamePackage()), DeviceProfile.flame(), noBackend)
        assertEquals(CompatibilityOverall.BLOCKED, verdict.overall)
        assertTrue(verdict.items.any { it.code == "FW-RETAIL-DEVICE" && it.severity == CheckSeverity.ERROR })
        assertTrue(verdict.items.any { it.code == "FW-BACKEND-MISSING" })
    }

    @Test
    fun retailImageBlockedEvenWithGenericBackend() {
        val verdict = CompatibilityChecker.check(listOf(flamePackage()), DeviceProfile.flame(), genericLinked)
        assertEquals(CompatibilityOverall.BLOCKED, verdict.overall)
        assertTrue(verdict.items.any { it.code == "FW-RETAIL-DEVICE" })
    }

    @Test
    fun bootOnlyImageMissesSystem() {
        val boot = FirmwareAnalyzer.analyze(tempBytesFile("boot.img", bootImageBytes(1, legacy = false)))
        val verdict = CompatibilityChecker.check(listOf(boot), DeviceProfile.flame(), genericLinked)
        assertTrue(verdict.items.any { it.code == "FW-NO-SYSTEM" && it.severity == CheckSeverity.ERROR })
    }

    @Test
    fun completeEmulatorSetCanBeReadyForBootTest() {
        val zip = zipBytes(
            listOf(
                "boot.img" to bootImageBytes(1, legacy = false),
                "system.img" to ByteArray(2048) { 3 },
                "userdata.img" to ByteArray(512) { 4 },
                "system/build.prop" to
                    "ro.build.version.base_os=FirefoxOS_2.2\nandroidboot.hardware=goldfish\n".toByteArray()
            )
        )
        val pkg = FirmwareAnalyzer.analyze(tempBytesFile("b2g-2.2-emulator.zip", zip))
        val profile = DeviceProfile.emulatorSmall().copy(ramMb = 512)
        val verdict = CompatibilityChecker.check(listOf(pkg), profile, genericLinked)
        assertEquals(CompatibilityOverall.READY_FOR_BOOT_TEST, verdict.overall)
        // Static checks still warn that boot verification has not happened.
        assertTrue(verdict.items.any { it.code == "FW-NOT-BOOT-VERIFIED" })
    }

    @Test
    fun staticAnalysisNeverClaimsBootVerified() {
        val verdict = CompatibilityChecker.check(
            listOf(flamePackage()), DeviceProfile.flame(), genericLinked, bootVerified = false
        )
        assertTrue(verdict.overall != CompatibilityOverall.BOOT_VERIFIED)
    }

    @Test
    fun emulatorBuildWarnsWhenCoreHasNoGoldfishOrRanchu() {
        // The real linked adapter advertises only "virt": an emulator
        // (goldfish) build must be flagged, not silently passed.
        val virtOnly = BackendCapabilities(
            libraryLoaded = true, coreLinked = true,
            coreVersion = "fireemu-core 0.0.0.1 (QEMU 9.0.2)",
            supportedMachines = listOf("virt")
        )
        val zip = zipBytes(
            listOf(
                "boot.img" to bootImageBytes(1, legacy = false),
                "system.img" to ByteArray(2048) { 3 },
                "userdata.img" to ByteArray(512) { 4 },
                "system/build.prop" to
                    "ro.build.version.base_os=FirefoxOS_2.2\nandroidboot.hardware=goldfish\n".toByteArray()
            )
        )
        val pkg = FirmwareAnalyzer.analyze(tempBytesFile("b2g-2.2-emulator.zip", zip))
        val profile = DeviceProfile.emulatorSmall().copy(ramMb = 512)
        val verdict = CompatibilityChecker.check(listOf(pkg), profile, virtOnly)
        assertTrue(
            verdict.items.any {
                it.code == "FW-EMULATOR-MACHINE-MISMATCH" && it.severity == CheckSeverity.WARNING
            }
        )
        assertEquals(CompatibilityOverall.NEEDS_ATTENTION, verdict.overall)
    }
}
