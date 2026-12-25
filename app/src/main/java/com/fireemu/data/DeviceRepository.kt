package com.fireemu.data

import android.content.Context
import com.fireemu.core.device.DeviceProfile
import com.fireemu.core.device.DeviceType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DeviceState(
    val devices: List<DeviceProfile>,
    val selectedDeviceId: String
)

/**
 * Persists virtual device profiles as a small JSON document in app storage.
 * Presets are merged in on load so newly added presets always appear;
 * user edits to presets are kept as copies with the same ID.
 */
class DeviceRepository(private val context: Context) {

    private val file: File = File(context.filesDir, "devices.json")

    fun load(): DeviceState {
        val presets = DeviceProfile.presets()
        if (!file.exists()) {
            val state = DeviceState(presets, presets.first().id)
            save(state)
            return state
        }
        return try {
            val json = JSONObject(file.readText())
            val array = json.optJSONArray("devices") ?: JSONArray()
            val stored = mutableListOf<DeviceProfile>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                stored += profileFromJson(obj)
            }
            // Merge: stored entries win, missing presets are appended.
            val merged = stored.toMutableList()
            val ids = merged.map { it.id }.toSet()
            for (preset in presets) {
                if (preset.id !in ids) merged += preset
            }
            val selected = json.optString("selectedDeviceId")
            DeviceState(
                devices = merged,
                selectedDeviceId = if (merged.any { it.id == selected }) selected else merged.firstOrNull()?.id ?: presets.first().id
            )
        } catch (e: Exception) {
            DeviceState(presets, presets.first().id)
        }
    }

    fun save(state: DeviceState) {
        val array = JSONArray()
        for (profile in state.devices) array.put(profileToJson(profile))
        val json = JSONObject()
            .put("version", 1)
            .put("selectedDeviceId", state.selectedDeviceId)
            .put("devices", array)
        val tmp = File(file.parentFile, "devices.json.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun profileToJson(p: DeviceProfile): JSONObject = JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("deviceType", p.deviceType.name)
        .put("codename", p.codename ?: JSONObject.NULL)
        .put("cpuCores", p.cpuCores)
        .put("ramMb", p.ramMb)
        .put("storageMb", p.storageMb)
        .put("screenWidth", p.screenWidth)
        .put("screenHeight", p.screenHeight)
        .put("dpi", p.dpi)
        .put("isPreset", p.isPreset)

    private fun profileFromJson(o: JSONObject): DeviceProfile {
        val type = try {
            DeviceType.valueOf(o.optString("deviceType", "PHONE"))
        } catch (e: IllegalArgumentException) {
            DeviceType.PHONE
        }
        return DeviceProfile(
            id = o.optString("id", "custom-${o.optString("name")}"),
            name = o.optString("name", "Device"),
            deviceType = type,
            codename = if (o.isNull("codename")) null else o.optString("codename").ifBlank { null },
            cpuCores = o.optInt("cpuCores", 2),
            ramMb = o.optInt("ramMb", 1024),
            storageMb = o.optInt("storageMb", 4096),
            screenWidth = o.optInt("screenWidth", 480),
            screenHeight = o.optInt("screenHeight", 854),
            dpi = o.optInt("dpi", 240),
            isPreset = o.optBoolean("isPreset", false)
        )
    }
}
