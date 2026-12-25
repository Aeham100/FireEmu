package com.fireemu.core.settings

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * User-facing emulator/host settings persisted by FireEmu.
 * Defaults are validated the same way device profiles are.
 */
data class EmulatorSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val defaultCpuCores: Int = 2,
    val defaultRamMb: Int = 1024,
    val defaultScreenWidth: Int = 480,
    val defaultScreenHeight: Int = 854,
    val showFpsOverlay: Boolean = false,
    val startFullscreen: Boolean = false,
    val keepScreenOnWhileRunning: Boolean = true,
    /** Simulated battery percentage shown to the guest, or -1 to follow the host battery. */
    val simulatedBatteryPercent: Int = -1
) {
    fun validationErrors(): List<String> {
        val errors = mutableListOf<String>()
        if (defaultCpuCores !in 1..8) errors += "Default CPU cores must be between 1 and 8."
        if (defaultRamMb !in 128..8192) errors += "Default RAM must be between 128 MB and 8192 MB."
        if (defaultScreenWidth !in 240..2560) errors += "Default screen width must be between 240 and 2560 px."
        if (defaultScreenHeight !in 320..2560) errors += "Default screen height must be between 320 and 2560 px."
        if (simulatedBatteryPercent != -1 && simulatedBatteryPercent !in 0..100) {
            errors += "Simulated battery must be -1 (follow host) or 0..100."
        }
        return errors
    }

    fun isValid(): Boolean = validationErrors().isEmpty()
}
