package com.fireemu.data

import android.content.Context
import android.net.Uri
import com.fireemu.core.firmware.FxOsAppAnalyzer
import com.fireemu.core.firmware.FxOsAppReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One stored Firefox OS application package, content-addressed by SHA-256. */
data class FxOsAppRecord(
    val id: String,
    val originalName: String,
    val storedFile: File,
    val report: FxOsAppReport,
    val importedAtMillis: Long
)

sealed class AppImportOutcome {
    data class Success(val record: FxOsAppRecord, val duplicate: Boolean) : AppImportOutcome()
    data class Failure(val message: String) : AppImportOutcome()
}

/**
 * Storage for Firefox OS packaged web apps.
 *
 * Packages are stored and statically checked on the host. Installation into
 * the guest's application manager happens inside the running guest; until
 * a linked backend can run, FireEmu says exactly that instead of faking
 * an install.
 */
class AppRepository(private val context: Context) {

    val appsDir: File = File(context.filesDir, "fxos-apps").apply { mkdirs() }

    fun listRecords(): List<FxOsAppRecord> {
        val results = mutableListOf<FxOsAppRecord>()
        val files = appsDir.listFiles() ?: return results
        for (sidecar in files) {
            if (!sidecar.name.endsWith(SIDECAR_SUFFIX)) continue
            try {
                val json = JSONObject(sidecar.readText())
                val storedFile = File(appsDir, json.optString("storedFileName"))
                if (!storedFile.exists()) continue
                results += FxOsAppRecord(
                    id = json.optString("id"),
                    originalName = json.optString("originalName"),
                    storedFile = storedFile,
                    report = reportFromJson(json),
                    importedAtMillis = json.optLong("importedAtMillis", 0L)
                )
            } catch (e: Exception) {
                continue
            }
        }
        return results.sortedByDescending { it.importedAtMillis }
    }

    suspend fun importFromUri(uri: Uri): AppImportOutcome = withContext(Dispatchers.IO) {
        val metadata = queryUriMetadata(context, uri)
        val temp = File(appsDir, ".import-${System.currentTimeMillis()}.part")
        try {
            val (copied, sha256) = copyUriToFile(context, uri, temp, metadata.sizeBytes) { _, _ -> }
            if (copied == 0L) {
                temp.delete()
                return@withContext AppImportOutcome.Failure("The selected file is empty (0 bytes).")
            }
            val sanitized = sanitizeFileName(metadata.displayName ?: "app.zip")
            val storedFile = File(appsDir, "${sha256}__$sanitized")
            if (storedFile.exists()) {
                temp.delete()
                val existing = listRecords().firstOrNull { it.id == sha256 }
                return@withContext if (existing != null) {
                    AppImportOutcome.Success(existing, duplicate = true)
                } else {
                    AppImportOutcome.Failure("This application package is already stored but its metadata is unreadable; nothing was replaced.")
                }
            }
            val moved = temp.renameTo(storedFile) || run {
                temp.copyTo(storedFile, overwrite = false)
                temp.delete()
                storedFile.exists()
            }
            if (!moved) {
                return@withContext AppImportOutcome.Failure("Could not store the application package.")
            }
            val report = FxOsAppAnalyzer.analyze(storedFile)
            val record = FxOsAppRecord(
                id = sha256,
                originalName = metadata.displayName ?: sanitized,
                storedFile = storedFile,
                report = report,
                importedAtMillis = System.currentTimeMillis()
            )
            writeSidecar(record)
            AppImportOutcome.Success(record, duplicate = false)
        } catch (e: Exception) {
            temp.delete()
            AppImportOutcome.Failure(e.message ?: "Import failed.")
        }
    }

    fun delete(record: FxOsAppRecord) {
        record.storedFile.delete()
        File(appsDir, "${record.id}$SIDECAR_SUFFIX").delete()
    }

    private fun writeSidecar(record: FxOsAppRecord) {
        val r = record.report
        val json = JSONObject()
            .put("id", record.id)
            .put("originalName", record.originalName)
            .put("storedFileName", record.storedFile.name)
            .put("importedAtMillis", record.importedAtMillis)
            .put("sizeBytes", r.sizeBytes)
            .put("sha256Hex", r.sha256Hex)
            .put("isZip", r.isZip)
            .put("manifestFound", r.manifestFound)
            .put("appName", r.appName ?: JSONObject.NULL)
            .put("appType", r.appType ?: JSONObject.NULL)
            .put("version", r.version ?: JSONObject.NULL)
            .put("launchPath", r.launchPath ?: JSONObject.NULL)
            .put("packageOrigin", r.packageOrigin ?: JSONObject.NULL)
            .put("iconPaths", JSONArray(r.iconPaths))
            .put("warnings", JSONArray(r.warnings))
            .put("errors", JSONArray(r.errors))
        File(appsDir, "${record.id}$SIDECAR_SUFFIX").writeText(json.toString())
    }

    private fun reportFromJson(json: JSONObject): FxOsAppReport {
        fun stringList(key: String): List<String> {
            val array = json.optJSONArray(key) ?: return emptyList()
            val result = mutableListOf<String>()
            for (i in 0 until array.length()) result += array.optString(i)
            return result
        }
        fun nullableString(key: String): String? =
            if (json.isNull(key)) null else json.optString(key).ifBlank { null }
        return FxOsAppReport(
            sourceName = json.optString("originalName"),
            sizeBytes = json.optLong("sizeBytes", 0L),
            sha256Hex = json.optString("sha256Hex"),
            isZip = json.optBoolean("isZip", false),
            manifestFound = json.optBoolean("manifestFound", false),
            appName = nullableString("appName"),
            appType = nullableString("appType"),
            version = nullableString("version"),
            launchPath = nullableString("launchPath"),
            packageOrigin = nullableString("packageOrigin"),
            iconPaths = stringList("iconPaths"),
            warnings = stringList("warnings"),
            errors = stringList("errors")
        )
    }

    companion object {
        const val SIDECAR_SUFFIX = ".fireemu-app.json"
    }
}
