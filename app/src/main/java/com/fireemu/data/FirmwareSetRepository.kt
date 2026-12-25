package com.fireemu.data

import android.content.Context
import com.fireemu.core.firmware.FirmwareSet
import com.fireemu.core.firmware.Hashing
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists boot sets (groupings of firmware record ids) as JSON.
 * A set is metadata only — deleting it never deletes firmware files.
 */
class FirmwareSetRepository(private val context: Context) {

    private val file: File = File(context.filesDir, "firmware-sets.json")

    fun list(): List<FirmwareSet> {
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONObject(file.readText()).optJSONArray("sets") ?: JSONArray()
            val result = mutableListOf<FirmwareSet>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val ids = mutableListOf<String>()
                val idsArray = obj.optJSONArray("recordIds") ?: JSONArray()
                for (j in 0 until idsArray.length()) ids += idsArray.optString(j)
                if (ids.isEmpty()) continue
                result += FirmwareSet(
                    id = obj.optString("id"),
                    name = obj.optString("name", "Firmware set"),
                    recordIds = ids,
                    createdAtMillis = obj.optLong("createdAtMillis", 0L)
                )
            }
            result.sortedByDescending { it.createdAtMillis }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(sets: List<FirmwareSet>) {
        val array = JSONArray()
        for (set in sets) {
            array.put(
                JSONObject()
                    .put("id", set.id)
                    .put("name", set.name)
                    .put("recordIds", JSONArray(set.recordIds))
                    .put("createdAtMillis", set.createdAtMillis)
            )
        }
        val json = JSONObject().put("version", 1).put("sets", array)
        val tmp = File(file.parentFile, "firmware-sets.json.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    /** Deterministic id from the member set, so duplicates are detectable. */
    fun deterministicId(recordIds: List<String>): String {
        val material = recordIds.sorted().joinToString(",")
        return "set-" + Hashing.sha256Hex(material.toByteArray(Charsets.UTF_8)).take(16)
    }
}
