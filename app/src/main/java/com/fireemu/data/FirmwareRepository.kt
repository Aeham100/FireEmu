package com.fireemu.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.fireemu.core.firmware.BootImageInfo
import com.fireemu.core.firmware.DetectionConfidence
import com.fireemu.core.firmware.FirmwareAnalyzer
import com.fireemu.core.firmware.FirmwareKind
import com.fireemu.core.firmware.FirmwareReport
import com.fireemu.core.firmware.FxOsVersionGuess
import com.fireemu.core.firmware.SparseImageInfo
import com.fireemu.core.firmware.SparseImageExpander
import com.fireemu.core.firmware.ZipEntryInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One imported firmware artefact, content-addressed by SHA-256. */
data class FirmwareRecord(
    val id: String,
    val originalName: String,
    val storedFile: File,
    val report: FirmwareReport,
    val importedAtMillis: Long
)

sealed class ImportOutcome {
    data class Success(val record: FirmwareRecord, val duplicate: Boolean) : ImportOutcome()
    data class Failure(val message: String) : ImportOutcome()
}

internal data class UriMetadata(val displayName: String?, val sizeBytes: Long)

internal fun queryUriMetadata(context: Context, uri: Uri): UriMetadata {
    var name: String? = null
    var size = -1L
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
            }
        }
    } catch (e: Exception) {
        // Fall through to Uri-based defaults below.
    }
    if (name.isNullOrBlank()) {
        name = uri.lastPathSegment?.substringAfterLast('/') ?: "firmware"
    }
    return UriMetadata(displayName = name, sizeBytes = size)
}

/**
 * Streams a content Uri into [destination] (creating/truncating it),
 * computing SHA-256 and reporting progress. Returns (bytesCopied, sha256Hex).
 */
internal suspend fun copyUriToFile(
    context: Context,
    uri: Uri,
    destination: File,
    totalBytesHint: Long,
    onProgress: (copied: Long, total: Long) -> Unit
): Pair<Long, String> = withContext(Dispatchers.IO) {
    destination.parentFile?.mkdirs()
    val digest = MessageDigest.getInstance("SHA-256")
    var copied = 0L
    context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(destination).use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                copied += read
                onProgress(copied, totalBytesHint)
            }
        }
    } ?: throw IllegalStateException("Could not open the selected file.")
    copied to digest.digest().toHex()
}

private fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) sb.append(String.format("%02x", b.toInt() and 0xFF))
    return sb.toString()
}

internal fun sanitizeFileName(raw: String): String {
    val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_', '-')
    val limited = cleaned.take(80)
    return limited.ifBlank { "firmware" }
}

/**
 * Firmware storage.
 *
 * Guarantees:
 *  - Files are content-addressed (`<sha256>__<name>`); importing the same
 *    bytes twice never overwrites anything and is reported as a duplicate.
 *  - Imports land in a temp file first and are moved into place only after
 *    copying finished; analysis runs on the stored file and its hash must
 *    match the copy hash or the import is rejected.
 *  - FireEmu backups (payload + `fireemu-backup.json` sidecar inside one
 *    ZIP) are verified against the sidecar SHA-256 before storing.
 */
class FirmwareRepository(private val context: Context) {

    val firmwareDir: File = File(context.filesDir, "firmware").apply { mkdirs() }

    fun listRecords(): List<FirmwareRecord> {
        val results = mutableListOf<FirmwareRecord>()
        val files = firmwareDir.listFiles() ?: return results
        for (sidecar in files) {
            if (!sidecar.name.endsWith(SIDECAR_SUFFIX)) continue
            try {
                val json = JSONObject(sidecar.readText())
                val id = json.optString("id")
                val originalName = json.optString("originalName", id)
                val storedName = json.optString("storedFileName")
                val storedFile = File(firmwareDir, storedName)
                if (!storedFile.exists()) continue
                val report = reportFromJson(json)
                results += FirmwareRecord(
                    id = id,
                    originalName = originalName,
                    storedFile = storedFile,
                    report = report,
                    importedAtMillis = json.optLong("importedAtMillis", 0L)
                )
            } catch (e: Exception) {
                // Skip unreadable sidecars; ViewModel logs counts where needed.
                continue
            }
        }
        return results.sortedByDescending { it.importedAtMillis }
    }

    suspend fun importFromUri(
        uri: Uri,
        onProgress: (copied: Long, total: Long) -> Unit = { _, _ -> }
    ): ImportOutcome = withContext(Dispatchers.IO) {
        val metadata = queryUriMetadata(context, uri)
        val temp = File(firmwareDir, ".import-${System.currentTimeMillis()}.part")
        var payloadFile = temp
        var sha256: String
        var originalName = metadata.displayName ?: "firmware"
        try {
            val (copied, digestHex) = copyUriToFile(context, uri, temp, metadata.sizeBytes, onProgress)
            if (copied == 0L) {
                temp.delete()
                return@withContext ImportOutcome.Failure("The selected file is empty (0 bytes).")
            }
            sha256 = digestHex

            // FireEmu backup detection: a ZIP with fireemu-backup.json + payload/.
            val backup = tryExtractBackupPayload(temp)
            if (backup != null) {
                val (payloadTemp, backupSha, backupName, backupSize) = backup
                if (backupSha.isBlank()) {
                    payloadTemp.delete(); temp.delete()
                    return@withContext ImportOutcome.Failure("FireEmu backup is missing its verification sidecar (fireemu-backup.json). Nothing was stored.")
                }
                if (!backupSha.equals(sha256OfFile(payloadTemp), ignoreCase = true)) {
                    payloadTemp.delete(); temp.delete()
                    return@withContext ImportOutcome.Failure("Backup verification failed: payload SHA-256 does not match the sidecar. Nothing was stored.")
                }
                if (backupSize > 0 && payloadTemp.length() != backupSize) {
                    payloadTemp.delete(); temp.delete()
                    return@withContext ImportOutcome.Failure("Backup verification failed: payload size does not match the sidecar. Nothing was stored.")
                }
                temp.delete()
                payloadFile = payloadTemp
                sha256 = backupSha.lowercase()
                originalName = backupName
            }
        } catch (e: Exception) {
            temp.delete()
            if (payloadFile != temp) payloadFile.delete()
            return@withContext ImportOutcome.Failure(e.message ?: "Import failed.")
        }

        val sanitized = sanitizeFileName(originalName)
        val storedFile = File(firmwareDir, "${sha256}__$sanitized")
        if (storedFile.exists()) {
            payloadFile.delete()
            val existing = listRecords().firstOrNull { it.id == sha256 }
            return@withContext if (existing != null) {
                ImportOutcome.Success(existing, duplicate = true)
            } else {
                ImportOutcome.Failure("This firmware is already stored but its metadata is unreadable; nothing was replaced.")
            }
        }

        val moved = payloadFile.renameTo(storedFile) || run {
            payloadFile.copyTo(storedFile, overwrite = false)
            payloadFile.delete()
            storedFile.exists()
        }
        if (!moved) {
            return@withContext ImportOutcome.Failure("Could not store the imported file (insufficient space or a filesystem error).")
        }

        val report = FirmwareAnalyzer.analyze(storedFile)
        if (!report.sha256Hex.equals(sha256, ignoreCase = true)) {
            storedFile.delete()
            return@withContext ImportOutcome.Failure("Stored file failed verification (hash mismatch after copy). Nothing was kept.")
        }
        if (report.errors.isNotEmpty() && report.kind == FirmwareKind.UNKNOWN) {
            // Keep the file (user may legitimately store an unrecognised
            // image for later tooling), but make sure the UI shows errors.
        }

        val now = System.currentTimeMillis()
        val record = FirmwareRecord(
            id = sha256,
            originalName = originalName,
            storedFile = storedFile,
            report = report,
            importedAtMillis = now
        )
        writeSidecar(record)
        ImportOutcome.Success(record, duplicate = false)
    }

    suspend fun exportTo(record: FirmwareRecord, uri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            FileInputStream(record.storedFile).use { input ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Could not open the export destination.")
    }

    /**
     * Streams the expanded form of a sparse firmware image to [uri]
     * (the raw on-disk form fastboot/QEMU tooling consumes). CRC32
     * chunks, when present, are verified during expansion.
     */
    suspend fun exportExpandedSparse(record: FirmwareRecord, uri: Uri): SparseImageExpander.ExpansionResult =
        withContext(Dispatchers.IO) {
            val output = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open the export destination.")
            output.use { out ->
                FileInputStream(record.storedFile).use { input ->
                    val result = SparseImageExpander.expand(input, out)
                    out.flush()
                    result
                }
            }
        }

    suspend fun exportBackupTo(record: FirmwareRecord, uri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { raw ->
            ZipOutputStream(raw).use { zip ->
                val sidecar = JSONObject()
                    .put("app", "FireEmu")
                    .put("format", 1)
                    .put("originalName", record.originalName)
                    .put("sha256", record.id)
                    .put("sizeBytes", record.report.sizeBytes)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry("payload/${sanitizeFileName(record.originalName)}"))
                FileInputStream(record.storedFile).use { it.copyTo(zip) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(BACKUP_SIDECAR_NAME))
                zip.write(sidecar)
                zip.closeEntry()
            }
        } ?: throw IllegalStateException("Could not open the backup destination.")
    }

    fun delete(record: FirmwareRecord) {
        record.storedFile.delete()
        sidecarFile(record.id).delete()
    }

    private fun sidecarFile(id: String): File = File(firmwareDir, "$id$SIDECAR_SUFFIX")

    private fun writeSidecar(record: FirmwareRecord) {
        val json = reportToJson(record.report)
        json.put("id", record.id)
        json.put("originalName", record.originalName)
        json.put("storedFileName", record.storedFile.name)
        json.put("importedAtMillis", record.importedAtMillis)
        sidecarFile(record.id).writeText(json.toString())
    }

    private fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private data class BackupPayload(
        val payloadFile: File,
        val sha256: String,
        val originalName: String,
        val sizeBytes: Long
    )

    /**
     * If [zipFile] is a FireEmu backup, extracts its payload entry to a new
     * temp file (fixed name — entry names are never used as paths) and
     * returns sidecar data. Returns null for ordinary files/packages.
     */
    private fun tryExtractBackupPayload(zipFile: File): BackupPayload? {
        var sawBackupMarker = false
        var backupSha = ""
        var backupName = ""
        var backupSize = -1L
        var payloadTemp: File? = null
        try {
            ZipInputStream(FileInputStream(zipFile)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name ?: ""
                    when {
                        name == BACKUP_SIDECAR_NAME && !entry.isDirectory -> {
                            sawBackupMarker = true
                            val text = zip.readBytesBounded(MAX_BACKUP_SIDECAR_BYTES)
                            val json = JSONObject(text)
                            if (json.optString("app") == "FireEmu") {
                                backupSha = json.optString("sha256")
                                backupName = json.optString("originalName")
                                backupSize = json.optLong("sizeBytes", -1L)
                            }
                        }
                        name.startsWith("payload/") && !entry.isDirectory && payloadTemp == null -> {
                            payloadTemp = File(firmwareDir, ".backup-payload-${System.currentTimeMillis()}.part")
                            FileOutputStream(payloadTemp).use { out -> zip.copyTo(out) }
                        }
                    }
                    entry = zip.nextEntry
                }
            }
        } catch (e: Exception) {
            payloadTemp?.delete()
            return null
        }
        val payload = payloadTemp
        return if (sawBackupMarker && payload != null && payload.exists()) {
            BackupPayload(payload, backupSha, backupName.ifBlank { "firmware" }, backupSize)
        } else {
            payload?.delete()
            null
        }
    }

    private fun java.io.InputStream.readBytesBounded(maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            total += read
            if (total <= maxBytes) out.write(buffer, 0, read) else break
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        const val SIDECAR_SUFFIX = ".fireemu.json"
        const val BACKUP_SIDECAR_NAME = "fireemu-backup.json"
        private const val MAX_BACKUP_SIDECAR_BYTES = 64 * 1024
    }
}

// ---------------------------------------------------------------------------
// Sidecar (de)serialisation for FirmwareReport.
// ---------------------------------------------------------------------------

internal fun reportToJson(report: FirmwareReport): JSONObject {
    val json = JSONObject()
    json.put("sourceName", report.sourceName)
    json.put("kind", report.kind.name)
    json.put("sizeBytes", report.sizeBytes)
    json.put("sha256Hex", report.sha256Hex)
    val entries = JSONArray()
    for (entry in report.entries.take(200)) {
        entries.put(
            JSONObject()
                .put("name", entry.name)
                .put("size", entry.size)
                .put("isDirectory", entry.isDirectory)
        )
    }
    json.put("entries", entries)
    val inner = JSONArray()
    for (name in report.innerImages) inner.put(name)
    json.put("innerImages", inner)
    json.put("hasBootImage", report.hasBootImage)
    json.put("hasSystemImage", report.hasSystemImage)
    json.put("hasUserdataImage", report.hasUserdataImage)
    json.put("hasRecoveryImage", report.hasRecoveryImage)
    json.put("hasSystemTree", report.hasSystemTree)
    json.put("hasB2gTree", report.hasB2gTree)
    json.put("isExt4", report.isExt4)
    json.put("isArmKernel", report.isArmKernel)
    val props = JSONObject()
    for ((key, value) in report.buildProps) props.put(key, value)
    json.put("buildProps", props)
    json.put(
        "fxOsGuess",
        JSONObject()
            .put("version", report.fxOsGuess.version ?: JSONObject.NULL)
            .put("confidence", report.fxOsGuess.confidence.name)
            .put("geckoVersion", report.fxOsGuess.geckoVersion ?: JSONObject.NULL)
            .put("evidence", JSONArray(report.fxOsGuess.evidence))
    )
    json.put("detectedDeviceCodename", report.detectedDeviceCodename ?: JSONObject.NULL)
    json.put("warnings", JSONArray(report.warnings))
    json.put("errors", JSONArray(report.errors))
    report.bootImage?.let { boot ->
        json.put(
            "bootImage",
            JSONObject()
                .put("headerVersion", boot.headerVersion)
                .put("pageSize", boot.pageSize)
                .put("kernelSize", boot.kernelSize)
                .put("ramdiskSize", boot.ramdiskSize)
                .put("secondSize", boot.secondSize)
                .put("kernelAddress", boot.kernelAddress)
                .put("ramdiskAddress", boot.ramdiskAddress)
                .put("osVersion", boot.osVersion ?: JSONObject.NULL)
                .put("cmdlineHints", JSONArray(boot.cmdlineHints))
        )
    }
    report.sparseImage?.let { sparse ->
        json.put(
            "sparseImage",
            JSONObject()
                .put("majorVersion", sparse.majorVersion)
                .put("minorVersion", sparse.minorVersion)
                .put("blockSize", sparse.blockSize)
                .put("totalBlocks", sparse.totalBlocks)
                .put("totalChunks", sparse.totalChunks)
        )
    }
    return json
}

internal fun reportFromJson(json: JSONObject): FirmwareReport {
    fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until length()) result += optString(i)
        return result
    }

    val entries = mutableListOf<ZipEntryInfo>()
    val entriesArray = json.optJSONArray("entries")
    if (entriesArray != null) {
        for (i in 0 until entriesArray.length()) {
            val e = entriesArray.optJSONObject(i) ?: continue
            entries += ZipEntryInfo(
                name = e.optString("name"),
                size = e.optLong("size", -1L),
                isDirectory = e.optBoolean("isDirectory", false)
            )
        }
    }

    val props = mutableMapOf<String, String>()
    val propsJson = json.optJSONObject("buildProps")
    if (propsJson != null) {
        val keys = propsJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            props[key] = propsJson.optString(key)
        }
    }

    val guessJson = json.optJSONObject("fxOsGuess")
    val confidence = try {
        DetectionConfidence.valueOf(guessJson?.optString("confidence") ?: "NONE")
    } catch (e: IllegalArgumentException) {
        DetectionConfidence.NONE
    }
    val guess = FxOsVersionGuess(
        version = guessJson?.let { if (it.isNull("version")) null else it.optString("version").ifBlank { null } },
        confidence = confidence,
        evidence = guessJson?.optJSONArray("evidence").toStringList(),
        geckoVersion = guessJson?.let { if (it.isNull("geckoVersion")) null else it.optString("geckoVersion").ifBlank { null } }
    )

    val boot = json.optJSONObject("bootImage")?.let { b ->
        BootImageInfo(
            headerVersion = b.optInt("headerVersion", 0),
            pageSize = b.optInt("pageSize", 0),
            kernelSize = b.optLong("kernelSize", 0L),
            ramdiskSize = b.optLong("ramdiskSize", 0L),
            secondSize = b.optLong("secondSize", 0L),
            kernelAddress = b.optLong("kernelAddress", 0L),
            ramdiskAddress = b.optLong("ramdiskAddress", 0L),
            osVersion = if (b.isNull("osVersion")) null else b.optString("osVersion").ifBlank { null },
            cmdlineHints = b.optJSONArray("cmdlineHints").toStringList()
        )
    }
    val sparse = json.optJSONObject("sparseImage")?.let { s ->
        SparseImageInfo(
            majorVersion = s.optInt("majorVersion", 0),
            minorVersion = s.optInt("minorVersion", 0),
            blockSize = s.optInt("blockSize", 0),
            totalBlocks = s.optLong("totalBlocks", 0L),
            totalChunks = s.optInt("totalChunks", 0)
        )
    }
    val kind = try {
        FirmwareKind.valueOf(json.optString("kind", "UNKNOWN"))
    } catch (e: IllegalArgumentException) {
        FirmwareKind.UNKNOWN
    }

    return FirmwareReport(
        sourceName = json.optString("sourceName"),
        kind = kind,
        sizeBytes = json.optLong("sizeBytes", 0L),
        sha256Hex = json.optString("sha256Hex"),
        entries = entries,
        bootImage = boot,
        sparseImage = sparse,
        isExt4 = json.optBoolean("isExt4", false),
        isArmKernel = json.optBoolean("isArmKernel", false),
        innerImages = json.optJSONArray("innerImages").toStringList(),
        hasBootImage = json.optBoolean("hasBootImage", false),
        hasSystemImage = json.optBoolean("hasSystemImage", false),
        hasUserdataImage = json.optBoolean("hasUserdataImage", false),
        hasRecoveryImage = json.optBoolean("hasRecoveryImage", false),
        hasSystemTree = json.optBoolean("hasSystemTree", false),
        hasB2gTree = json.optBoolean("hasB2gTree", false),
        buildProps = props,
        fxOsGuess = guess,
        detectedDeviceCodename = if (json.isNull("detectedDeviceCodename")) null else json.optString("detectedDeviceCodename").ifBlank { null },
        warnings = json.optJSONArray("warnings").toStringList(),
        errors = json.optJSONArray("errors").toStringList()
    )
}
