package com.fireemu.core.device

enum class DeviceType { PHONE, TABLET }

/**
 * A virtual Firefox OS device definition.
 *
 * Presets describe genuine Firefox OS hardware (screen, memory) plus the
 * emulator resources FireEmu would allocate to the guest. A preset existing
 * here does *not* mean a retail device image can boot: retail images need a
 * machine model for that exact hardware (see CompatibilityChecker).
 */
data class DeviceProfile(
    val id: String,
    val name: String,
    val deviceType: DeviceType = DeviceType.PHONE,
    /** Hardware codename this profile models, e.g. "flame". Null for generic profiles. */
    val codename: String? = null,
    val cpuCores: Int = 2,
    val ramMb: Int = 1024,
    val storageMb: Int = 4096,
    val screenWidth: Int = 480,
    val screenHeight: Int = 854,
    val dpi: Int = 240,
    val isPreset: Boolean = false
) {
    /** Returns human-readable validation errors; empty list means valid. */
    fun validationErrors(): List<String> {
        val errors = mutableListOf<String>()
        if (id.isBlank()) errors += "Device ID must not be blank."
        if (name.isBlank()) errors += "Device name must not be blank."
        if (cpuCores !in 1..8) errors += "CPU cores must be between 1 and 8 (was $cpuCores)."
        if (ramMb !in 128..8192) errors += "RAM must be between 128 MB and 8192 MB (was $ramMb MB)."
        if (storageMb !in 256..65536) errors += "Storage must be between 256 MB and 65536 MB (was $storageMb MB)."
        if (screenWidth !in 240..2560) errors += "Screen width must be between 240 and 2560 px (was $screenWidth)."
        if (screenHeight !in 320..2560) errors += "Screen height must be between 320 and 2560 px (was $screenHeight)."
        if (dpi !in 120..640) errors += "Density must be between 120 and 640 dpi (was $dpi)."
        return errors
    }

    fun isValid(): Boolean = validationErrors().isEmpty()

    companion object {
        /** Mozilla's reference Firefox OS device (Flame). */
        fun flame() = DeviceProfile(
            id = "preset-flame",
            name = "Mozilla Flame",
            deviceType = DeviceType.PHONE,
            codename = "flame",
            cpuCores = 2,
            ramMb = 512,
            storageMb = 4096,
            screenWidth = 480,
            screenHeight = 854,
            dpi = 240,
            isPreset = true
        )

        /** Samsung Nexus S (B2G codename "otoro"/"crespo"). */
        fun nexusS() = DeviceProfile(
            id = "preset-nexus-s",
            name = "Nexus S",
            deviceType = DeviceType.PHONE,
            codename = "otoro",
            cpuCores = 1,
            ramMb = 512,
            storageMb = 2048,
            screenWidth = 480,
            screenHeight = 800,
            dpi = 240,
            isPreset = true
        )

        /** LG Nexus 4 (B2G codename "mako"). */
        fun nexus4() = DeviceProfile(
            id = "preset-nexus-4",
            name = "Nexus 4",
            deviceType = DeviceType.PHONE,
            codename = "mako",
            cpuCores = 4,
            ramMb = 2048,
            storageMb = 8192,
            screenWidth = 768,
            screenHeight = 1280,
            dpi = 320,
            isPreset = true
        )

        /** Samsung Galaxy S II (B2G codename "i9100"). */
        fun galaxyS2() = DeviceProfile(
            id = "preset-galaxy-s2",
            name = "Galaxy S II",
            deviceType = DeviceType.PHONE,
            codename = "i9100",
            cpuCores = 2,
            ramMb = 1024,
            storageMb = 8192,
            screenWidth = 480,
            screenHeight = 800,
            dpi = 240,
            isPreset = true
        )

        /** Small generic profile matching Mozilla's emulator builds (320x480). */
        fun emulatorSmall() = DeviceProfile(
            id = "preset-emulator-small",
            name = "Emulator (small)",
            deviceType = DeviceType.PHONE,
            codename = "emulator",
            cpuCores = 1,
            ramMb = 256,
            storageMb = 1024,
            screenWidth = 320,
            screenHeight = 480,
            dpi = 160,
            isPreset = true
        )

        /** Generic tablet profile. */
        fun tabletReference() = DeviceProfile(
            id = "preset-tablet",
            name = "Tablet reference",
            deviceType = DeviceType.TABLET,
            codename = null,
            cpuCores = 2,
            ramMb = 1024,
            storageMb = 8192,
            screenWidth = 1280,
            screenHeight = 800,
            dpi = 160,
            isPreset = true
        )

        fun presets(): List<DeviceProfile> = listOf(
            flame(), nexusS(), nexus4(), galaxyS2(), emulatorSmall(), tabletReference()
        )

        fun newCustomProfile(): DeviceProfile = DeviceProfile(
            id = "custom-" + System.currentTimeMillis(),
            name = "My Firefox OS device",
            deviceType = DeviceType.PHONE,
            codename = null,
            cpuCores = 2,
            ramMb = 1024,
            storageMb = 4096,
            screenWidth = 480,
            screenHeight = 854,
            dpi = 240,
            isPreset = false
        )
    }
}
