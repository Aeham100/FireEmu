package com.fireemu.core.firmware

import com.fireemu.core.device.DeviceProfile

enum class CheckSeverity { ERROR, WARNING, INFO }

data class CheckItem(
    val code: String,
    val severity: CheckSeverity,
    val message: String
)

enum class CompatibilityOverall {
    /** At least one ERROR: the guest cannot be boot-tested as-is. */
    BLOCKED,

    /** No errors, but warnings must be reviewed before a boot test. */
    NEEDS_ATTENTION,

    /** Static checks pass and a bootable backend is present. Still NOT boot-verified. */
    READY_FOR_BOOT_TEST,

    /** Reserved: only set after a real guest boot has been observed and logged. */
    BOOT_VERIFIED
}

data class CompatibilityVerdict(
    val items: List<CheckItem>,
    val overall: CompatibilityOverall
) {
    val errors: List<CheckItem> get() = items.filter { it.severity == CheckSeverity.ERROR }
    val warnings: List<CheckItem> get() = items.filter { it.severity == CheckSeverity.WARNING }
    val hasErrors: Boolean get() = errors.isNotEmpty()
}

/**
 * What the (optional) native emulation core can do.
 *
 * `libraryLoaded` means FireEmu found its JNI library; `coreLinked` means
 * that library actually contains a system-emulation engine (QEMU) rather
 * than the interface stub. Only `coreLinked` allows boot tests.
 */
data class BackendCapabilities(
    val libraryLoaded: Boolean = false,
    val coreLinked: Boolean = false,
    val coreVersion: String? = null,
    /** Machine models the core advertises, e.g. "goldfish", "ranchu", "virt". */
    val supportedMachines: List<String> = emptyList(),
    val supportsSaveStates: Boolean = false,
    val supportsSnapshots: Boolean = false,
    /** Human-readable explanation when no usable core is present. */
    val unavailableReason: String = "Native emulation core is not available in this build."
)

/**
 * Static compatibility assessment of firmware artefacts against a virtual
 * device and the available backend.
 *
 * Important honesty rules baked in here:
 *  - Static analysis can never produce BOOT_VERIFIED.
 *  - Retail-device images (Flame, Nexus 4, ...) require a machine model for
 *    that exact hardware; a generic ARM machine cannot boot them.
 *  - Without a linked native core every firmware is reported BLOCKED with
 *    build instructions, instead of pretending to run.
 */
object CompatibilityChecker {

    private val RETAIL_CODENAMES = setOf("flame", "mako", "otoro", "i9100", "unagi", "keon", "hamachi", "inari")

    fun check(
        reports: List<FirmwareReport>,
        profile: DeviceProfile,
        backend: BackendCapabilities,
        bootVerified: Boolean = false
    ): CompatibilityVerdict {
        val items = mutableListOf<CheckItem>()

        if (reports.isEmpty()) {
            items += CheckItem(
                "FW-EMPTY", CheckSeverity.ERROR,
                "No firmware selected. Import a Firefox OS image or package first."
            )
            return CompatibilityVerdict(items, CompatibilityOverall.BLOCKED)
        }

        val all = reports
        val anyZipPackage = all.any { it.kind == FirmwareKind.ZIP_PACKAGE }
        val anyBoot = all.any { it.hasBootImage || it.kind == FirmwareKind.BOOT_IMAGE || it.kind == FirmwareKind.RAW_KERNEL }
        val anySystem = all.any { it.hasSystemImage }
        val anyUserdata = all.any { it.hasUserdataImage }
        val geckoTree = all.any { it.hasB2gTree }
        val detectedCodenames = all.mapNotNull { it.detectedDeviceCodename }.distinct()
        val versions = all.mapNotNull { it.fxOsGuess.version }.distinct()

        // --- Artefact-level problems -------------------------------------
        for (report in all) {
            if (report.errors.isNotEmpty()) {
                items += CheckItem(
                    "FW-CORRUPT", CheckSeverity.ERROR,
                    "'${report.sourceName}' failed analysis: ${report.errors.joinToString("; ")}"
                )
            }
            if (report.sizeBytes == 0L && report.errors.isEmpty()) {
                items += CheckItem(
                    "FW-EMPTY-FILE", CheckSeverity.ERROR,
                    "'${report.sourceName}' is empty (0 bytes)."
                )
            }
            if (report.kind == FirmwareKind.UNKNOWN && report.errors.isEmpty()) {
                items += CheckItem(
                    "FW-UNKNOWN", CheckSeverity.ERROR,
                    "'${report.sourceName}' is not a recognisable ZIP package, boot image, sparse image, ext4 image or ARM kernel."
                )
            }
            for (warning in report.warnings) {
                items += CheckItem("FW-ANALYSIS", CheckSeverity.WARNING, "'${report.sourceName}': $warning")
            }
        }

        // --- Completeness of the image set --------------------------------
        if (!anySystem && !geckoTree) {
            items += CheckItem(
                "FW-NO-SYSTEM", CheckSeverity.ERROR,
                "No Firefox OS system image found. A bootable set needs a system image (system.img or an unpacked system/ tree) in addition to a kernel/boot image."
            )
        }
        if (!anyBoot) {
            items += if (anyZipPackage) {
                CheckItem(
                    "FW-NO-BOOT", CheckSeverity.WARNING,
                    "This package contains no boot.img/kernel. Mozilla's emulator packages ship the kernel separately; add the matching boot image from the same build before a boot test."
                )
            } else {
                CheckItem(
                    "FW-NO-BOOT", CheckSeverity.ERROR,
                    "No boot image or kernel found. Firefox OS cannot boot from a system image alone."
                )
            }
        }
        if (!anyUserdata) {
            items += CheckItem(
                "FW-NO-USERDATA", CheckSeverity.INFO,
                "No userdata image found. The guest will create its userdata partition on first boot; a matching userdata.img from the same build replaces that with factory contents."
            )
        }
        if (geckoTree) {
            items += CheckItem(
                "FW-GECKO-TREE", CheckSeverity.INFO,
                "A system/b2g (Gecko) tree was found, which is consistent with a genuine Firefox OS system image."
            )
        }

        // --- Version identification ---------------------------------------
        if (versions.isEmpty()) {
            items += CheckItem(
                "FW-VERSION-UNKNOWN", CheckSeverity.WARNING,
                "The Firefox OS version could not be determined from the file name or metadata. FireEmu will only trust the version reported by the guest itself after a successful boot."
            )
        } else {
            for (version in versions) {
                if (FxOsVersions.isKnownLine(version)) {
                    items += CheckItem(
                        "FW-VERSION-KNOWN", CheckSeverity.INFO,
                        "Detected ${FxOsVersions.describe(version)}. This release line is a FireEmu target but is not listed as supported until a genuine image has passed a boot test."
                    )
                } else {
                    items += CheckItem(
                        "FW-VERSION-UNLISTED", CheckSeverity.WARNING,
                        "Detected version '$version' is not one of the official Firefox OS lines FireEmu tracks (1.0-1.4, 2.0, 2.1, 2.2, 2.5). It may be a community build; treat compatibility as untested."
                    )
                }
            }
            val confidences = all.map { it.fxOsGuess.confidence }.distinct()
            if (DetectionConfidence.LOW in confidences && DetectionConfidence.HIGH !in confidences) {
                items += CheckItem(
                    "FW-VERSION-INFERRED", CheckSeverity.WARNING,
                    "Version detection relied on an inferred Gecko-version mapping (low confidence). Verify the version inside the booted guest before trusting it."
                )
            }
        }

        // --- Device / machine-model match ---------------------------------
        val profileCodename = profile.codename
        val retailTarget = detectedCodenames.firstOrNull { it in RETAIL_CODENAMES }
        when {
            retailTarget != null -> {
                val machineMatches = backend.supportedMachines.any { it.equals(retailTarget, ignoreCase = true) }
                if (!machineMatches) {
                    items += CheckItem(
                        "FW-RETAIL-DEVICE", CheckSeverity.ERROR,
                        "This is a retail '$retailTarget' device image. Booting it requires an exact machine model for that hardware (SoC, display, modem, sensors), which a generic ARM QEMU machine does not provide. ${backend.coreVersion ?: "The native core"} does not advertise a '$retailTarget' machine model, so this image cannot be boot-tested in FireEmu yet."
                    )
                }
                if (profileCodename != null && profileCodename != retailTarget && profileCodename != "emulator") {
                    items += CheckItem(
                        "FW-DEVICE-MISMATCH", CheckSeverity.WARNING,
                        "Selected device profile models '$profileCodename' but the firmware targets '$retailTarget'. Match the profile to the firmware's device, or use the generic emulator profile for emulator builds."
                    )
                }
            }
            detectedCodenames.contains("emulator") -> {
                items += CheckItem(
                    "FW-EMULATOR-BUILD", CheckSeverity.INFO,
                    "This looks like a Mozilla emulator build (goldfish/ranchu/generic). These are the images a generic system-emulation backend is designed to boot."
                )
                val emulatorMachines = setOf("goldfish", "ranchu")
                if (backend.coreLinked && backend.supportedMachines.none { it.lowercase() in emulatorMachines }) {
                    items += CheckItem(
                        "FW-EMULATOR-MACHINE-MISMATCH", CheckSeverity.WARNING,
                        "Emulator builds target goldfish/ranchu hardware, but the linked core advertises only " +
                            "${backend.supportedMachines.joinToString().ifBlank { "no machine models" }}. " +
                            "A kernel built for goldfish/ranchu will very likely not boot on a different machine; " +
                            "treat any boot attempt as untested."
                    )
                }
            }
            detectedCodenames.isNotEmpty() -> {
                items += CheckItem(
                    "FW-DEVICE-DETECTED", CheckSeverity.INFO,
                    "Firmware appears to target device '${detectedCodenames.joinToString()}'. The selected profile models '${profileCodename ?: "generic hardware"}'."
                )
            }
            else -> {
                items += CheckItem(
                    "FW-DEVICE-UNKNOWN", CheckSeverity.WARNING,
                    "The target device could not be determined from the firmware. If this is a retail-device image it will very likely fail to boot under a generic machine model."
                )
            }
        }

        // --- Profile sanity -------------------------------------------------
        for (error in profile.validationErrors()) {
            items += CheckItem("DEV-INVALID", CheckSeverity.ERROR, "Device profile is invalid: $error")
        }
        val maxVersion = versions.maxByOrNull { versionSortKey(it) }
        if (maxVersion != null && FxOsVersions.isKnownLine(maxVersion) &&
            versionSortKey(maxVersion) >= versionSortKey("2.0") && profile.ramMb < 512
        ) {
            items += CheckItem(
                "DEV-LOW-RAM", CheckSeverity.WARNING,
                "Firefox OS ${maxVersion} devices normally ship with at least 512 MB RAM; this profile allocates ${profile.ramMb} MB and the guest may fail to start Gaia/B2G correctly."
            )
        }
        if (profile.cpuCores < 1) {
            items += CheckItem("DEV-NO-CPU", CheckSeverity.ERROR, "Device profile allocates no CPU cores.")
        }

        // --- Backend availability ------------------------------------------
        if (!backend.coreLinked) {
            items += CheckItem(
                "FW-BACKEND-MISSING", CheckSeverity.ERROR,
                "No linked native emulation core: ${backend.unavailableReason} Firmware can be imported, verified and checked, but it cannot be executed until the QEMU-based core is built and linked (see native/README.md). FireEmu will not simulate a boot screen in its place."
            )
        } else {
            items += CheckItem(
                "FW-BACKEND-READY", CheckSeverity.INFO,
                "Native core ${backend.coreVersion ?: ""} is linked and advertises machine model(s): ${backend.supportedMachines.joinToString().ifEmpty { "(none reported)" }}."
            )
            if (!backend.supportsSaveStates) {
                items += CheckItem(
                    "FW-NO-SAVESTATES", CheckSeverity.INFO,
                    "The linked core does not report save-state support; save/restore will remain unavailable for this backend."
                )
            }
            if (!backend.supportsSnapshots) {
                items += CheckItem(
                    "FW-NO-SNAPSHOTS", CheckSeverity.INFO,
                    "The linked core does not report snapshot support; snapshots will remain unavailable for this backend."
                )
            }
        }

        // --- Overall ---------------------------------------------------------
        val overall = when {
            bootVerified -> CompatibilityOverall.BOOT_VERIFIED
            items.any { it.severity == CheckSeverity.ERROR } -> CompatibilityOverall.BLOCKED
            items.any { it.severity == CheckSeverity.WARNING } -> CompatibilityOverall.NEEDS_ATTENTION
            backend.coreLinked -> CompatibilityOverall.READY_FOR_BOOT_TEST
            else -> CompatibilityOverall.BLOCKED
        }
        if (bootVerified) {
            items += CheckItem(
                "FW-BOOT-VERIFIED", CheckSeverity.INFO,
                "This exact firmware (by SHA-256) previously booted under FireEmu and reported this version from inside the guest."
            )
        } else if (overall == CompatibilityOverall.READY_FOR_BOOT_TEST || overall == CompatibilityOverall.NEEDS_ATTENTION) {
            items += CheckItem(
                "FW-NOT-BOOT-VERIFIED", CheckSeverity.WARNING,
                "Static analysis only: this firmware has not yet been boot-verified in FireEmu. A successful boot test is required before it can be called compatible."
            )
        }

        return CompatibilityVerdict(items, overall)
    }

    private fun versionSortKey(version: String): Int {
        val parts = FxOsVersions.normalize(version).split(".").map { it.toIntOrNull() ?: 0 }
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        return major * 100 + minor
    }
}
