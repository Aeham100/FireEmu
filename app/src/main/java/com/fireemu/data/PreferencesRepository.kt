package com.fireemu.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fireemu.core.hardware.VirtualHardwareCatalog
import com.fireemu.core.settings.EmulatorSettings
import com.fireemu.core.settings.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.fireEmuDataStore: DataStore<Preferences> by preferencesDataStore(name = "fireemu_settings")

/** DataStore-backed user settings and virtual-hardware toggles. */
class PreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_CPU = intPreferencesKey("default_cpu_cores")
        val DEFAULT_RAM = intPreferencesKey("default_ram_mb")
        val DEFAULT_WIDTH = intPreferencesKey("default_screen_width")
        val DEFAULT_HEIGHT = intPreferencesKey("default_screen_height")
        val SHOW_FPS = booleanPreferencesKey("show_fps_overlay")
        val FULLSCREEN = booleanPreferencesKey("start_fullscreen")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val BATTERY_PERCENT = intPreferencesKey("simulated_battery_percent")
        val HARDWARE_ENABLED = stringSetPreferencesKey("hardware_enabled_ids")
    }

    val settings: Flow<EmulatorSettings> = context.fireEmuDataStore.data.map { prefs ->
        val defaults = EmulatorSettings()
        EmulatorSettings(
            themeMode = try {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: defaults.themeMode.name)
            } catch (e: IllegalArgumentException) {
                defaults.themeMode
            },
            defaultCpuCores = prefs[Keys.DEFAULT_CPU] ?: defaults.defaultCpuCores,
            defaultRamMb = prefs[Keys.DEFAULT_RAM] ?: defaults.defaultRamMb,
            defaultScreenWidth = prefs[Keys.DEFAULT_WIDTH] ?: defaults.defaultScreenWidth,
            defaultScreenHeight = prefs[Keys.DEFAULT_HEIGHT] ?: defaults.defaultScreenHeight,
            showFpsOverlay = prefs[Keys.SHOW_FPS] ?: defaults.showFpsOverlay,
            startFullscreen = prefs[Keys.FULLSCREEN] ?: defaults.startFullscreen,
            keepScreenOnWhileRunning = prefs[Keys.KEEP_SCREEN_ON] ?: defaults.keepScreenOnWhileRunning,
            simulatedBatteryPercent = prefs[Keys.BATTERY_PERCENT] ?: defaults.simulatedBatteryPercent
        )
    }

    val hardwareEnabled: Flow<Set<String>> = context.fireEmuDataStore.data.map { prefs ->
        prefs[Keys.HARDWARE_ENABLED] ?: VirtualHardwareCatalog.defaultEnabledIds()
    }

    suspend fun updateSettings(transform: (EmulatorSettings) -> EmulatorSettings) {
        context.fireEmuDataStore.edit { prefs ->
            val current = EmulatorSettings(
                themeMode = try {
                    ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
                } catch (e: IllegalArgumentException) {
                    ThemeMode.SYSTEM
                },
                defaultCpuCores = prefs[Keys.DEFAULT_CPU] ?: 2,
                defaultRamMb = prefs[Keys.DEFAULT_RAM] ?: 1024,
                defaultScreenWidth = prefs[Keys.DEFAULT_WIDTH] ?: 480,
                defaultScreenHeight = prefs[Keys.DEFAULT_HEIGHT] ?: 854,
                showFpsOverlay = prefs[Keys.SHOW_FPS] ?: false,
                startFullscreen = prefs[Keys.FULLSCREEN] ?: false,
                keepScreenOnWhileRunning = prefs[Keys.KEEP_SCREEN_ON] ?: true,
                simulatedBatteryPercent = prefs[Keys.BATTERY_PERCENT] ?: -1
            )
            val updated = transform(current)
            prefs[Keys.THEME_MODE] = updated.themeMode.name
            prefs[Keys.DEFAULT_CPU] = updated.defaultCpuCores
            prefs[Keys.DEFAULT_RAM] = updated.defaultRamMb
            prefs[Keys.DEFAULT_WIDTH] = updated.defaultScreenWidth
            prefs[Keys.DEFAULT_HEIGHT] = updated.defaultScreenHeight
            prefs[Keys.SHOW_FPS] = updated.showFpsOverlay
            prefs[Keys.FULLSCREEN] = updated.startFullscreen
            prefs[Keys.KEEP_SCREEN_ON] = updated.keepScreenOnWhileRunning
            prefs[Keys.BATTERY_PERCENT] = updated.simulatedBatteryPercent
        }
    }

    suspend fun setHardwareEnabled(id: String, enabled: Boolean) {
        context.fireEmuDataStore.edit { prefs ->
            val current = (prefs[Keys.HARDWARE_ENABLED] ?: VirtualHardwareCatalog.defaultEnabledIds()).toMutableSet()
            if (enabled) current.add(id) else current.remove(id)
            prefs[Keys.HARDWARE_ENABLED] = current
        }
    }
}
