package com.fireemu.core.firmware

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** SHA-256 helpers shared by the analyzer and the Android storage layer. */
object Hashing {
    fun sha256Hex(file: File): String {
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

    fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).toHex()

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) sb.append(String.format("%02x", b.toInt() and 0xFF))
        return sb.toString()
    }
}

/** InputStream wrapper that computes SHA-256 (and byte count) while data is consumed. */
private class HashingInputStream(private val delegate: InputStream) : InputStream() {
    private val digest = MessageDigest.getInstance("SHA-256")
    var count: Long = 0
        private set

    fun sha256Hex(): String = digest.digest().toHex()

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) sb.append(String.format("%02x", b.toInt() and 0xFF))
        return sb.toString()
    }

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) {
            digest.update(value.toByte())
            count++
        }
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = delegate.read(buffer, offset, length)
        if (read > 0) {
            digest.update(buffer, offset, read)
            count += read
        }
        return read
    }

    override fun close() = delegate.close()
}

enum class FirmwareKind {
    ZIP_PACKAGE,
    BOOT_IMAGE,
    SPARSE_IMAGE,
    EXT4_IMAGE,
    RAW_KERNEL,
    UNKNOWN
}

enum class DetectionConfidence { HIGH, MEDIUM, LOW, NONE }

data class BootImageInfo(
    val headerVersion: Int,
    val pageSize: Int,
    val kernelSize: Long,
    val ramdiskSize: Long,
    val secondSize: Long,
    val kernelAddress: Long,
    val ramdiskAddress: Long,
    val osVersion: String?,
    val cmdlineHints: List<String>
)

data class SparseImageInfo(
    val majorVersion: Int,
    val minorVersion: Int,
    val blockSize: Int,
    val totalBlocks: Long,
    val totalChunks: Int
)

data class ZipEntryInfo(
    val name: String,
    /** Uncompressed size as reported by the archive; -1 when unknown (streamed ZIP). */
    val size: Long,
    val isDirectory: Boolean
)

data class FxOsVersionGuess(
    val version: String?,
    val confidence: DetectionConfidence,
    val evidence: List<String>,
    val geckoVersion: String?
)

/**
 * Static analysis result for one firmware artefact (file or package).
 *
 * This is a *detection* report only. It never claims the image boots:
 * boot verification is only possible by actually starting the guest
 * under the native backend and observing its own version strings/logs.
 */
data class FirmwareReport(
    val sourceName: String,
    val kind: FirmwareKind,
    val sizeBytes: Long,
    val sha256Hex: String,
    val entries: List<ZipEntryInfo> = emptyList(),
    val bootImage: BootImageInfo? = null,
    val sparseImage: SparseImageInfo? = null,
    val isExt4: Boolean = false,
    val isArmKernel: Boolean = false,
    val innerImages: List<String> = emptyList(),
    val hasBootImage: Boolean = false,
    val hasSystemImage: Boolean = false,
    val hasUserdataImage: Boolean = false,
    val hasRecoveryImage: Boolean = false,
    val hasSystemTree: Boolean = false,
    val hasB2gTree: Boolean = false,
    val buildProps: Map<String, String> = emptyMap(),
    val fxOsGuess: FxOsVersionGuess = FxOsVersionGuess(null, DetectionConfidence.NONE, emptyList(), null),
    val detectedDeviceCodename: String? = null,
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList()
)

/**
 * Firmware detection for genuine Firefox OS / B2G artefacts:
 *
 *  - ZIP packages (`b2g-*.zip`, OTA `update.zip`, full flash packages):
 *    entries, inner `*.img` files, `build.prop`, Gecko `application.ini`.
 *  - Android boot images (`ANDROID!` header, versions 0-2).
 *  - Android sparse images (magic `0xED26FF3A`).
 *  - ext4 filesystem images (superblock magic at offset 1080).
 *  - ARM `zImage` kernels (magic `0x016F2818` at offset 0x24).
 *
 * Detection is bounded (entry count, bytes read for metadata files) so a
 * hostile or corrupt archive cannot make analysis hang or exhaust memory.
 * Nothing in the analysed file is ever executed or extracted to disk.
 */
object FirmwareAnalyzer {

    private const val HEADER_PEEK_BYTES = 8192
    private const val MAX_ZIP_ENTRIES = 20000
    private const val MAX_STORED_ENTRIES = 5000
    private const val MAX_TEXT_ENTRY_BYTES = 1024 * 1024

    private val TEXT_ENTRY_NAMES = setOf(
        "build.prop", "application.ini", "platform.ini", "distribution.ini"
    )

    /** Upper bound for a boot-image ramdisk we are willing to read for probing. */
    private const val MAX_RAMDISK_BYTES = 64L * 1024 * 1024

    /** Upper bound for spooling one ZIP entry to a temp file for probing. */
    private const val MAX_SPOOL_BYTES = 2L * 1024 * 1024 * 1024

    fun analyze(file: File): FirmwareReport {
        if (!file.exists()) {
            return FirmwareReport(
                sourceName = file.name,
                kind = FirmwareKind.UNKNOWN,
                sizeBytes = 0,
                sha256Hex = "",
                errors = listOf("File does not exist: ${file.absolutePath}")
            )
        }
        val report = FileInputStream(file).use { input -> analyze(input, file.name) }
        // Loose ext4/sparse images carry their identity inside the
        // filesystem (build.prop / application.ini); probe it the same
        // way ZIP packages are probed so separately imported system
        // images get real version/device detection instead of a
        // filename guess. Sparse images are expanded to a temp file
        // for probing and the temp file is always deleted afterwards.
        return when (report.kind) {
            FirmwareKind.EXT4_IMAGE, FirmwareKind.SPARSE_IMAGE -> applyProbe(
                report,
                probeImageFile(file),
                "Read 'build.prop' from inside the image for version/device detection."
            )
            FirmwareKind.BOOT_IMAGE -> applyBootRamdiskProbe(report, file)
            else -> report
        }
    }

    /**
     * Boot-image ramdisks carry `default.prop` with device identity
     * (e.g. `ro.product.device`). When the file name and kernel
     * command line gave no codename, read it from the ramdisk.
     */
    private fun applyBootRamdiskProbe(report: FirmwareReport, file: File): FirmwareReport {
        if (report.detectedDeviceCodename != null) return report
        val boot = report.bootImage ?: return report
        val props = probeBootRamdisk(file, boot)
        if (props.isEmpty()) return report
        val codename = detectDeviceCodename(report.sourceName, emptyList(), emptyList(), props)
            ?: return report
        return report.copy(
            detectedDeviceCodename = codename,
            warnings = report.warnings +
                "Read device codename from the boot image ramdisk (default.prop/build.prop)."
        )
    }

    private fun probeBootRamdisk(file: File, boot: BootImageInfo): Map<String, String> {
        if (boot.ramdiskSize <= 0 || boot.ramdiskSize > MAX_RAMDISK_BYTES) return emptyMap()
        val pageSize = boot.pageSize
        if (pageSize <= 0) return emptyMap()
        // Android boot image layout: header page, kernel pages, ramdisk.
        val kernelPages = (boot.kernelSize + pageSize - 1) / pageSize
        val offset = (1 + kernelPages) * pageSize
        val ramdisk = try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < offset + boot.ramdiskSize) return emptyMap()
                raf.seek(offset)
                val bytes = ByteArray(boot.ramdiskSize.toInt())
                var total = 0
                while (total < bytes.size) {
                    val read = raf.read(bytes, total, bytes.size - total)
                    if (read < 0) return emptyMap()
                    total += read
                }
                bytes
            }
        } catch (e: Exception) {
            return emptyMap()
        }
        val texts = RamdiskReader.readTexts(ramdisk, setOf("default.prop", "build.prop"))
        val props = mutableMapOf<String, String>()
        for ((_, text) in texts) {
            for ((key, value) in parseProperties(text)) {
                if (!props.containsKey(key)) props[key] = value
            }
        }
        return props
    }

    /** Signals probed from inside an ext4 filesystem image. */
    private data class Ext4Probe(
        val props: Map<String, String>,
        val propsPath: String?,
        val geckoVersion: String?,
        val hasB2gTree: Boolean
    )

    /**
     * Probes one on-disk image file (ext4 directly, or Android sparse
     * via a temporary expanded copy). Returns null when nothing useful
     * was found or anything goes wrong — probing must never break
     * analysis of an otherwise readable file.
     */
    private fun probeImageFile(file: File): Ext4Probe? {
        val head = ByteArray(1082)
        val filled = try {
            FileInputStream(file).use { input ->
                var total = 0
                while (total < head.size) {
                    val read = input.read(head, total, head.size - total)
                    if (read < 0) break
                    total += read
                }
                total
            }
        } catch (e: Exception) {
            return null
        }
        fun at(index: Int): Int = if (index < filled) head[index].toInt() and 0xFF else -1
        val isSparse = at(0) == 0x3A && at(1) == 0xFF && at(2) == 0x26 && at(3) == 0xED
        val isExt4 = filled > 1081 && at(1080) == 0x53 && at(1081) == 0xEF
        return when {
            isSparse -> {
                val expanded = try {
                    File.createTempFile("fireemu-expanded-", ".img").also { it.delete() }
                } catch (e: Exception) {
                    return null
                }
                try {
                    SparseImageExpander.expandFile(file, expanded)
                    probeExt4File(expanded)
                } catch (e: Exception) {
                    null
                } finally {
                    expanded.delete()
                }
            }
            isExt4 -> probeExt4File(file)
            else -> null
        }
    }

    private fun probeExt4File(file: File): Ext4Probe? {
        val source = try {
            RandomAccessExt4Source(file)
        } catch (e: Exception) {
            return null
        }
        return try {
            val ext4 = Ext4ImageReader(source)
            var props: Map<String, String> = emptyMap()
            var propsPath: String? = null
            for (candidate in listOf("build.prop", "system/build.prop")) {
                val bytes = ext4.readFile(candidate, MAX_TEXT_ENTRY_BYTES.toLong()) ?: continue
                val parsed = parseProperties(bytes.toString(Charsets.UTF_8))
                if (parsed.isNotEmpty()) {
                    props = parsed
                    propsPath = candidate
                    break
                }
            }
            val iniBytes = ext4.readFile("b2g/application.ini", MAX_TEXT_ENTRY_BYTES.toLong())
                ?: ext4.readFile("system/b2g/application.ini", MAX_TEXT_ENTRY_BYTES.toLong())
            val geckoVersion = iniBytes?.let { parseGeckoVersion(it.toString(Charsets.UTF_8)) }
            val hasB2g = iniBytes != null
            if (props.isEmpty() && geckoVersion == null && !hasB2g) {
                null
            } else {
                Ext4Probe(props, propsPath, geckoVersion, hasB2g)
            }
        } catch (e: Exception) {
            null
        } finally {
            source.close()
        }
    }

    /**
     * Merges [probe] signals into [report]: existing report values win
     * on conflicts, the probe fills gaps (version guess, codename,
     * build props, b2g tree). Returns [report] unchanged when null.
     */
    private fun applyProbe(report: FirmwareReport, probe: Ext4Probe?, warning: String): FirmwareReport {
        if (probe == null) return report
        val mergedProps = probe.props + report.buildProps
        val guess = detectFxOsVersion(
            sourceName = report.sourceName,
            buildProps = mergedProps,
            geckoVersion = probe.geckoVersion,
            extraHaystacks = listOfNotNull(probe.geckoVersion?.let { "Version=$it" })
        )
        val codename = report.detectedDeviceCodename
            ?: detectDeviceCodename(report.sourceName, emptyList(), emptyList(), mergedProps)
        return report.copy(
            buildProps = mergedProps,
            hasB2gTree = report.hasB2gTree || probe.hasB2gTree,
            fxOsGuess = if (guess.version != null) guess else report.fxOsGuess,
            detectedDeviceCodename = codename,
            warnings = if (probe.propsPath != null) report.warnings + warning else report.warnings
        )
    }

    fun analyze(input: InputStream, sourceName: String): FirmwareReport {
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        val pushback = PushbackInputStream(BufferedInputStream(input), HEADER_PEEK_BYTES)
        val header = ByteArray(HEADER_PEEK_BYTES)
        var headerLen = 0
        try {
            while (headerLen < HEADER_PEEK_BYTES) {
                val read = pushback.read(header, headerLen, HEADER_PEEK_BYTES - headerLen)
                if (read < 0) break
                headerLen += read
            }
        } catch (e: IOException) {
            errors += "Failed to read start of file: ${e.message}"
        }
        if (headerLen > 0) pushback.unread(header, 0, headerLen)

        val hashing = HashingInputStream(pushback)
        val kind = detectKind(header, headerLen)
        val effectiveHeader = if (headerLen < HEADER_PEEK_BYTES) header.copyOf(headerLen) else header

        return when (kind) {
            FirmwareKind.ZIP_PACKAGE -> analyzeZip(hashing, sourceName, effectiveHeader, warnings, errors)
            else -> {
                // Non-ZIP artefacts: drain the stream once to complete the hash.
                try {
                    val sink = ByteArray(1024 * 1024)
                    while (hashing.read(sink) >= 0) { /* drain */ }
                } catch (e: IOException) {
                    errors += "Failed to read file contents: ${e.message}"
                }
                analyzeNonZip(
                    kind = kind,
                    header = effectiveHeader,
                    sourceName = sourceName,
                    sha256Hex = hashing.sha256Hex(),
                    sizeBytes = hashing.count,
                    warnings = warnings,
                    errors = errors
                )
            }
        }
    }

    private fun detectKind(header: ByteArray, length: Int): FirmwareKind {
        fun byteAt(index: Int): Int = if (index < length) header[index].toInt() and 0xFF else -1
        // ZIP: PK\x03\x04 (local file), PK\x05\x06 (empty), PK\x07\x08 (spanned)
        if (byteAt(0) == 'P'.code && byteAt(1) == 'K'.code &&
            (byteAt(2) == 0x03 || byteAt(2) == 0x05 || byteAt(2) == 0x07)
        ) {
            return FirmwareKind.ZIP_PACKAGE
        }
        // Android sparse image: magic 0xED26FF3A stored little-endian.
        if (byteAt(0) == 0x3A && byteAt(1) == 0xFF && byteAt(2) == 0x26 && byteAt(3) == 0xED) {
            return FirmwareKind.SPARSE_IMAGE
        }
        // Android boot image: "ANDROID!"
        val bootMagic = byteArrayOf('A'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(), 'O'.code.toByte(), 'I'.code.toByte(), 'D'.code.toByte(), '!'.code.toByte())
        if (length >= 8 && bootMagic.indices.all { header[it] == bootMagic[it] }) {
            return FirmwareKind.BOOT_IMAGE
        }
        // ext4 superblock: magic 0xEF53 at offset 1024 + 56 = 1080 (stored 0x53, 0xEF).
        if (length > 1081 && byteAt(1080) == 0x53 && byteAt(1081) == 0xEF) {
            return FirmwareKind.EXT4_IMAGE
        }
        // ARM zImage: magic 0x016F2818 little-endian at offset 0x24.
        if (length >= 0x28 &&
            byteAt(0x24) == 0x18 && byteAt(0x25) == 0x28 && byteAt(0x26) == 0x6F && byteAt(0x27) == 0x01
        ) {
            return FirmwareKind.RAW_KERNEL
        }
        return FirmwareKind.UNKNOWN
    }

    private fun analyzeNonZip(
        kind: FirmwareKind,
        header: ByteArray,
        sourceName: String,
        sha256Hex: String,
        sizeBytes: Long,
        warnings: MutableList<String>,
        errors: MutableList<String>
    ): FirmwareReport {
        var bootImage: BootImageInfo? = null
        var sparseImage: SparseImageInfo? = null
        val isExt4 = kind == FirmwareKind.EXT4_IMAGE
        val isArmKernel = kind == FirmwareKind.RAW_KERNEL

        when (kind) {
            FirmwareKind.BOOT_IMAGE -> {
                bootImage = parseBootImage(header, warnings, errors)
                if (sizeBytes == 0L) errors += "Boot image is empty."
            }
            FirmwareKind.SPARSE_IMAGE -> {
                sparseImage = parseSparseImage(header, warnings, errors)
            }
            FirmwareKind.EXT4_IMAGE -> {
                warnings += "Raw ext4 image. FireEmu cannot tell whether this is a system, userdata or recovery partition without its file name or a surrounding package."
            }
            FirmwareKind.RAW_KERNEL -> {
                warnings += "Raw ARM kernel (zImage). A ramdisk/boot image and a matching system image are also required to boot Firefox OS."
            }
            FirmwareKind.UNKNOWN -> {
                errors += "Unrecognised file format. FireEmu currently detects ZIP packages, Android boot images, sparse images, ext4 images and ARM zImage kernels."
            }
            FirmwareKind.ZIP_PACKAGE -> {
                // Unreachable: ZIP artefacts are analysed in analyzeZip().
                errors += "Internal error: ZIP package reached non-ZIP analysis."
            }
        }
        if (sizeBytes == 0L && kind != FirmwareKind.UNKNOWN) {
            errors += "File is empty (0 bytes)."
        }

        val lowerName = sourceName.lowercase()
        val hasSystemImage = kind == FirmwareKind.EXT4_IMAGE || kind == FirmwareKind.SPARSE_IMAGE ||
            lowerName.contains("system.img")
        val hasBootImage = kind == FirmwareKind.BOOT_IMAGE
        val hasUserdataImage = lowerName.contains("userdata.img") || lowerName.contains("user.img")
        val hasRecoveryImage = lowerName.contains("recovery.img")

        val guess = detectFxOsVersion(
            sourceName = sourceName,
            buildProps = emptyMap(),
            geckoVersion = null,
            extraHaystacks = listOf(sourceName)
        )
        val codename = detectDeviceCodename(
            sourceName = sourceName,
            cmdlineHints = bootImage?.cmdlineHints.orEmpty(),
            entryNames = emptyList(),
            buildProps = emptyMap()
        )

        return FirmwareReport(
            sourceName = sourceName,
            kind = kind,
            sizeBytes = sizeBytes,
            sha256Hex = sha256Hex,
            bootImage = bootImage,
            sparseImage = sparseImage,
            isExt4 = isExt4,
            isArmKernel = isArmKernel,
            innerImages = if (kind == FirmwareKind.UNKNOWN) emptyList() else listOf(sourceName),
            hasBootImage = hasBootImage,
            hasSystemImage = hasSystemImage,
            hasUserdataImage = hasUserdataImage,
            hasRecoveryImage = hasRecoveryImage,
            fxOsGuess = guess,
            detectedDeviceCodename = codename,
            warnings = warnings,
            errors = errors
        )
    }

    private fun analyzeZip(
        hashing: HashingInputStream,
        sourceName: String,
        header: ByteArray,
        warnings: MutableList<String>,
        errors: MutableList<String>
    ): FirmwareReport {
        val entries = mutableListOf<ZipEntryInfo>()
        val innerImages = mutableListOf<String>()
        val texts = mutableMapOf<String, String>()
        var hasBootImage = false
        var hasSystemImage = false
        var hasUserdataImage = false
        var hasRecoveryImage = false
        var hasSystemTree = false
        var hasB2gTree = false
        var entryCount = 0
        var truncated = false
        var spoolFile: File? = null
        var spoolEntryName: String? = null
        var spoolFailed = false

        try {
            val zip = ZipInputStream(hashing)
            var entry = zip.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    truncated = true
                    warnings += "Package contains more than $MAX_ZIP_ENTRIES entries; listing was truncated. The package may be unusual for a Firefox OS image."
                    break
                }
                val name = entry.name ?: ""
                val lower = name.lowercase()
                val base = lower.substringAfterLast('/')
                if (entries.size < MAX_STORED_ENTRIES) {
                    entries += ZipEntryInfo(name = name, size = entry.size, isDirectory = entry.isDirectory)
                }
                if (lower.startsWith("system/")) hasSystemTree = true
                if (lower.contains("system/b2g/") || lower.contains("/b2g/")) hasB2gTree = true
                if (!entry.isDirectory) {
                    when (base) {
                        "boot.img" -> { hasBootImage = true; innerImages += name }
                        "system.img" -> { hasSystemImage = true; innerImages += name }
                        "userdata.img", "user.img" -> { hasUserdataImage = true; innerImages += name }
                        "recovery.img" -> { hasRecoveryImage = true; innerImages += name }
                        "kernel.img", "zimage", "zimage.img" -> innerImages += name
                    }
                    val depth = name.count { it == '/' }
                    val interesting = base in TEXT_ENTRY_NAMES ||
                        (base == "manifest.webapp" && depth <= 1) ||
                        lower.endsWith("updater-script")
                    if (interesting) {
                        val bytes = readEntryBounded(zip, warnings, name)
                        if (bytes != null) {
                            texts[name] = String(bytes, charset("UTF-8"))
                        }
                    }
                    // Fastboot-style packages carry system.img as a file
                    // entry. Spool just that entry (bounded) so its inner
                    // build.prop/application.ini can be probed afterwards,
                    // exactly like a separately imported loose image.
                    if (spoolFile == null && !spoolFailed && base.contains("system") && base.endsWith(".img")) {
                        spoolFile = spoolEntry(zip)
                        if (spoolFile == null) spoolFailed = true else spoolEntryName = name
                    }
                }
                entry = zip.nextEntry
            }
            zip.close()
        } catch (e: ZipException) {
            errors += "Corrupt ZIP package: ${e.message}"
        } catch (e: IOException) {
            errors += "Failed to read ZIP package: ${e.message}"
        }

        if (entryCount == 0 && errors.isEmpty()) {
            errors += "ZIP package contains no entries."
        }
        if (truncated) {
            // Drain the rest so the SHA-256 covers the complete file.
            try {
                val sink = ByteArray(1024 * 1024)
                while (hashing.read(sink) >= 0) { /* drain */ }
            } catch (e: IOException) {
                errors += "Failed to read remaining package bytes: ${e.message}"
            }
        }

        val buildProps = mutableMapOf<String, String>()
        for ((path, text) in texts) {
            if (path.lowercase().endsWith("build.prop")) {
                for ((key, value) in parseProperties(text)) {
                    if (!buildProps.containsKey(key)) buildProps[key] = value
                }
            }
        }
        val innerProbe = spoolFile?.let { spool ->
            try {
                probeImageFile(spool)
            } finally {
                spool.delete()
            }
        }
        if (innerProbe != null) {
            for ((key, value) in innerProbe.props) {
                if (!buildProps.containsKey(key)) buildProps[key] = value
            }
            if (innerProbe.hasB2gTree) hasB2gTree = true
        }

        val geckoVersion = texts.values.firstNotNullOfOrNull { parseGeckoVersion(it) }
            ?: innerProbe?.geckoVersion

        // An OTA-style package (unpacked system/ tree) counts as having a system image.
        val effectiveHasSystem = hasSystemImage || hasSystemTree

        val guess = detectFxOsVersion(
            sourceName = sourceName,
            buildProps = buildProps,
            geckoVersion = geckoVersion,
            extraHaystacks = texts.values.toList() + listOfNotNull(
                geckoVersion?.let { "Version=$it" }
            )
        )
        val codename = detectDeviceCodename(
            sourceName = sourceName,
            cmdlineHints = emptyList(),
            entryNames = entries.map { it.name },
            buildProps = buildProps
        )

        if (innerProbe?.propsPath != null) {
            warnings += "Read '${innerProbe.propsPath}' from '$spoolEntryName' inside the package for version/device detection."
        }
        if (hasB2gTree) {
            warnings += "Package contains a system/b2g tree (Gecko runtime). Version identification still requires boot verification."
        }
        if (header.isNotEmpty() && entries.isEmpty() && errors.isEmpty()) {
            warnings += "No readable entries were found in this ZIP package."
        }

        return FirmwareReport(
            sourceName = sourceName,
            kind = FirmwareKind.ZIP_PACKAGE,
            sizeBytes = hashing.count,
            sha256Hex = hashing.sha256Hex(),
            entries = entries,
            innerImages = innerImages,
            hasBootImage = hasBootImage,
            hasSystemImage = effectiveHasSystem,
            hasUserdataImage = hasUserdataImage,
            hasRecoveryImage = hasRecoveryImage,
            hasSystemTree = hasSystemTree,
            hasB2gTree = hasB2gTree,
            buildProps = buildProps,
            fxOsGuess = guess,
            detectedDeviceCodename = codename,
            warnings = warnings,
            errors = errors
        )
    }

    /** Reads one ZIP entry fully, but never more than [MAX_TEXT_ENTRY_BYTES]. */
    /**
     * Copies the current ZIP entry to a temp file (bounded by
     * [MAX_SPOOL_BYTES]) so it can be probed with random access.
     * Returns null on any failure or oversize; the temp file is the
     * caller's responsibility to delete.
     */
    private fun spoolEntry(zip: ZipInputStream): File? {
        val tmp = try {
            File.createTempFile("fireemu-inner-", ".img")
        } catch (e: Exception) {
            return null
        }
        var total = 0L
        try {
            FileOutputStream(tmp).use { out ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_SPOOL_BYTES) {
                        tmp.delete()
                        return null
                    }
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            return null
        }
        return tmp
    }

    private fun readEntryBounded(zip: ZipInputStream, warnings: MutableList<String>, entryName: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var overflow = false
        try {
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                total += read
                if (total <= MAX_TEXT_ENTRY_BYTES) {
                    out.write(buffer, 0, read)
                } else {
                    overflow = true
                }
            }
        } catch (e: IOException) {
            warnings += "Could not fully read ZIP entry '$entryName': ${e.message}"
            return null
        }
        if (overflow) {
            warnings += "ZIP entry '$entryName' exceeds the $MAX_TEXT_ENTRY_BYTES byte metadata limit and was only partially inspected."
            return out.toByteArray()
        }
        return out.toByteArray()
    }

    internal fun parseProperties(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    internal fun parseGeckoVersion(iniText: String): String? {
        var inAppSection = false
        var fallback: String? = null
        for (raw in iniText.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("[") -> inAppSection = line.equals("[App]", ignoreCase = true) ||
                    line.equals("[Gecko]", ignoreCase = true)
                inAppSection && line.startsWith("Version=", ignoreCase = true) -> {
                    val value = line.substringAfter('=').trim()
                    if (value.isNotEmpty()) return value
                }
                fallback == null && line.startsWith("Version=", ignoreCase = true) -> {
                    fallback = line.substringAfter('=').trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        return fallback
    }

    /**
     * Version identification, in decreasing reliability:
     *  1. Explicit Firefox OS/B2G version strings (file name or build props) — HIGH.
     *  2. Version-bearing Mozilla/Gaia properties — MEDIUM.
     *  3. Gecko version mapped to a release line — LOW (approximate by design).
     */
    internal fun detectFxOsVersion(
        sourceName: String,
        buildProps: Map<String, String>,
        geckoVersion: String?,
        extraHaystacks: List<String>
    ): FxOsVersionGuess {
        val evidence = mutableListOf<String>()

        // NOTE: Mozilla's historical file names ("b2g-37.0.en-US.flame.zip")
        // carry a *Gecko* version, not a Firefox OS version, so "b2g" is
        // deliberately not an explicit-version pattern here; it is handled
        // by the low-confidence Gecko mapping below.
        val explicitRegex = Regex("""(?i)(?:firefoxos|firefox-os|fxos)[-_\s]?v?(\d+\.\d+(?:\.\d+)?)""")
        val explicitInName = explicitRegex.find(sourceName)
        if (explicitInName != null) {
            evidence += "File name '${sourceName}' contains version ${explicitInName.groupValues[1]}."
            return FxOsVersionGuess(
                version = FxOsVersions.normalize(explicitInName.groupValues[1]),
                confidence = DetectionConfidence.HIGH,
                evidence = evidence,
                geckoVersion = geckoVersion
            )
        }

        for ((key, value) in buildProps) {
            val lowerKey = key.lowercase()
            if (lowerKey.contains("base_os") || lowerKey.contains("moz") || lowerKey.contains("gaia")) {
                val explicit = Regex("""(?i)(\d+\.\d+(?:\.\d+)?)""").find(value)
                if (explicit != null && FxOsVersions.isKnownLine(explicit.groupValues[1])) {
                    evidence += "Property $key=$value indicates Firefox OS ${explicit.groupValues[1]}."
                    return FxOsVersionGuess(
                        version = FxOsVersions.normalize(explicit.groupValues[1]),
                        confidence = DetectionConfidence.HIGH,
                        evidence = evidence,
                        geckoVersion = geckoVersion
                    )
                }
            }
        }

        for ((key, value) in buildProps) {
            val lowerKey = key.lowercase()
            if (lowerKey.contains("version") && (lowerKey.startsWith("ro.") || lowerKey.contains("build"))) {
                val explicit = Regex("""(\d+\.\d+)\b""").find(value)
                if (explicit != null && FxOsVersions.isKnownLine(explicit.groupValues[1])) {
                    evidence += "Property $key=$value suggests Firefox OS ${explicit.groupValues[1]}."
                    return FxOsVersionGuess(
                        version = FxOsVersions.normalize(explicit.groupValues[1]),
                        confidence = DetectionConfidence.MEDIUM,
                        evidence = evidence,
                        geckoVersion = geckoVersion
                    )
                }
            }
        }

        val geckoFromName = Regex("""(?i)b2g[-_]?v?(\d+)(?:\.(\d+))?""").find(sourceName)
        val geckoCandidate = geckoVersion
            ?: geckoFromName?.let { g ->
                if (g.groupValues[2].isNotEmpty()) "${g.groupValues[1]}.${g.groupValues[2]}" else g.groupValues[1]
            }
        if (geckoCandidate != null) {
            val mapped = FxOsVersions.fromGeckoVersion(geckoCandidate)
            if (mapped != null) {
                evidence += "Gecko version $geckoCandidate corresponds approximately to the Firefox OS $mapped release line. This mapping is inferred, not proof of the exact release."
                return FxOsVersionGuess(
                    version = mapped,
                    confidence = DetectionConfidence.LOW,
                    evidence = evidence,
                    geckoVersion = geckoCandidate
                )
            }
            evidence += "Gecko version $geckoCandidate does not map to a known Firefox OS release line in FireEmu's table."
            return FxOsVersionGuess(null, DetectionConfidence.LOW, evidence, geckoCandidate)
        }

        for (haystack in extraHaystacks) {
            val match = explicitRegex.find(haystack)
            if (match != null) {
                evidence += "Metadata indicates Firefox OS ${match.groupValues[1]}."
                return FxOsVersionGuess(
                    version = FxOsVersions.normalize(match.groupValues[1]),
                    confidence = DetectionConfidence.MEDIUM,
                    evidence = evidence,
                    geckoVersion = geckoVersion
                )
            }
        }

        return FxOsVersionGuess(null, DetectionConfidence.NONE, evidence, geckoVersion)
    }

    /**
     * Best-effort device identification from file name, kernel command line
     * hints and package contents. Returns a FireEmu device-preset codename
     * ("flame", "mako", "otoro", "i9100", "emulator", ...) or null.
     */
    internal fun detectDeviceCodename(
        sourceName: String,
        cmdlineHints: List<String>,
        entryNames: List<String>,
        buildProps: Map<String, String>
    ): String? {
        val haystacks = mutableListOf<String>()
        haystacks += sourceName.lowercase()
        haystacks += cmdlineHints.map { it.lowercase() }
        haystacks += entryNames.take(500).map { it.lowercase() }
        for ((key, value) in buildProps) {
            if (key.lowercase().contains("product") || key.lowercase().contains("device") ||
                key.lowercase().contains("board") || key.lowercase().contains("hardware")
            ) {
                haystacks += value.lowercase()
            }
        }
        val joined = haystacks.joinToString(" ")
        // Order matters: emulator builds first (they are the ones a generic
        // system-emulation backend can plausibly boot), then retail devices.
        val tokens: List<Pair<String, List<String>>> = listOf(
            "emulator" to listOf("emulator", "goldfish", "ranchu", "generic_x86", "generic_arm", "vbox_x86", "qemu"),
            "flame" to listOf("flame"),
            "mako" to listOf("mako", "nexus-4", "nexus4", "nexus_4"),
            "otoro" to listOf("otoro", "crespo", "nexus-s", "nexuss"),
            "i9100" to listOf("i9100", "galaxy-s2", "galaxys2", "galaxy_s2"),
            "unagi" to listOf("unagi"),
            "keon" to listOf("keon"),
            "hamachi" to listOf("hamachi"),
            "inari" to listOf("inari")
        )
        for ((codename, needles) in tokens) {
            if (needles.any { joined.contains(it) }) return codename
        }
        return null
    }

    private fun parseBootImage(
        header: ByteArray,
        warnings: MutableList<String>,
        errors: MutableList<String>
    ): BootImageInfo? {
        if (header.size < 48) {
            errors += "Boot image header is truncated (${header.size} bytes available, at least 48 required)."
            return null
        }
        val kernelSize = u32le(header, 8)
        val kernelAddress = u32le(header, 12)
        val ramdiskSize = u32le(header, 16)
        val ramdiskAddress = u32le(header, 20)
        val secondSize = u32le(header, 24)
        val pageSize = u32le(header, 36).toInt()
        var headerVersion = u32le(header, 40).toInt()
        if (headerVersion !in 0..3) {
            // Pre-v1 images (including Firefox OS era boot images) contain a
            // SHA-1 digest where header_version/os_version live in newer headers.
            warnings += "Boot header version field is not plausible ($headerVersion); treating this as a legacy (v0) boot image."
            headerVersion = 0
        }
        val osVersionRaw = u32le(header, 44)
        val osVersion = decodeOsVersion(osVersionRaw, headerVersion, warnings)
        if (pageSize <= 0 || (pageSize and (pageSize - 1)) != 0 || pageSize > 65536) {
            warnings += "Boot image page size looks invalid ($pageSize)."
        }
        if (kernelSize == 0L) {
            warnings += "Boot image declares a kernel size of 0 bytes."
        }
        val hints = extractCmdlineHints(header)

        return BootImageInfo(
            headerVersion = headerVersion,
            pageSize = pageSize,
            kernelSize = kernelSize,
            ramdiskSize = ramdiskSize,
            secondSize = secondSize,
            kernelAddress = kernelAddress,
            ramdiskAddress = ramdiskAddress,
            osVersion = osVersion,
            cmdlineHints = hints
        )
    }

    internal fun decodeOsVersion(raw: Long, headerVersion: Int, warnings: MutableList<String>): String? {
        if (raw == 0L) return null
        val a = (raw shr 25) and 0x7F
        val b = (raw shr 18) and 0x7F
        val c = (raw shr 11) and 0x7F
        val year = ((raw shr 4) and 0x7F) + 2000
        val month = raw and 0xF
        val plausible = a in 1..30 && b <= 99 && c <= 99 && month in 1..12 && year in 2000..2099
        if (!plausible) {
            if (headerVersion >= 1) {
                warnings += "Boot image OS version field could not be decoded."
            }
            return null
        }
        val base = "$a.$b.$c"
        return if (year > 2000) "$base ($year-${month.toString().padStart(2, '0')})" else base
    }

    /** Extracts kernel-command-line-like tokens from the boot header area. */
    internal fun extractCmdlineHints(header: ByteArray): List<String> {
        if (header.isEmpty()) return emptyList()
        // Decode the header area leniently; non-printable bytes become '.'.
        val text = buildString {
            for (byte in header) {
                val v = byte.toInt() and 0xFF
                append(if (v in 32..126) v.toChar() else '.')
            }
        }
        val pattern = Regex("""(console=[A-Za-z0-9_,.\-]+|androidboot\.[^\s.]{1,80}|root=[^\s.]{1,80}|earlyprintk[^\s.]{0,40}|ramdisk_size=\d+|skip_initramfs)""")
        return pattern.findAll(text).map { it.value }.distinct().take(12).toList()
    }

    private fun parseSparseImage(
        header: ByteArray,
        warnings: MutableList<String>,
        errors: MutableList<String>
    ): SparseImageInfo? {
        if (header.size < 28) {
            errors += "Sparse image header is truncated (${header.size} bytes available, 28 required)."
            return null
        }
        val major = u16le(header, 4)
        val minor = u16le(header, 6)
        val blockSize = u32le(header, 12).toInt()
        val totalBlocks = u32le(header, 16)
        val totalChunks = u32le(header, 20).toInt()
        if (major != 1) {
            warnings += "Sparse image major version is $major (expected 1); the image may not be a standard Android sparse image."
        }
        if (blockSize <= 0) {
            warnings += "Sparse image block size is invalid ($blockSize)."
        }
        warnings += "Sparse image: contents must be expanded to ${totalBlocks * blockSize.coerceAtLeast(0)} bytes before flashing or booting."
        return SparseImageInfo(
            majorVersion = major,
            minorVersion = minor,
            blockSize = blockSize,
            totalBlocks = totalBlocks,
            totalChunks = totalChunks
        )
    }

    internal fun u16le(bytes: ByteArray, offset: Int): Int {
        if (offset + 1 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    internal fun u32le(bytes: ByteArray, offset: Int): Long {
        if (offset + 3 >= bytes.size) return 0
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }
}
