package com.fireemu.core.firmware

import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Static analysis of a Firefox OS *application* package.
 *
 * Supports packaged web apps: a ZIP whose root contains `manifest.webapp`.
 * Hosted apps (a manifest URL served from a web server) have no local
 * package to inspect; FireEmu reports them distinctly instead of guessing.
 */
data class FxOsAppReport(
    val sourceName: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val isZip: Boolean,
    val manifestFound: Boolean,
    val appName: String?,
    val appType: String?,
    val version: String?,
    val launchPath: String?,
    val packageOrigin: String?,
    val iconPaths: List<String>,
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList()
)

object FxOsAppAnalyzer {

    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_ENTRIES = 5000

    fun analyze(file: File): FxOsAppReport {
        if (!file.exists()) {
            return FxOsAppReport(
                sourceName = file.name, sizeBytes = 0, sha256Hex = "",
                isZip = false, manifestFound = false, appName = null, appType = null,
                version = null, launchPath = null, packageOrigin = null, iconPaths = emptyList(),
                errors = listOf("File does not exist: ${file.absolutePath}")
            )
        }
        val sha = Hashing.sha256Hex(file)
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        var isZip = false
        var manifestText: String? = null
        val iconPaths = mutableListOf<String>()

        try {
            FileInputStream(file).use { input ->
                val zip = ZipInputStream(input)
                var entry = zip.nextEntry
                var count = 0
                while (entry != null) {
                    count++
                    if (count > MAX_ENTRIES) {
                        warnings += "Package has more than $MAX_ENTRIES entries; inspection stopped early."
                        break
                    }
                    isZip = true
                    val name = entry.name ?: ""
                    val lower = name.lowercase()
                    val depth = name.count { it == '/' }
                    if (!entry.isDirectory && depth == 0 && lower == "manifest.webapp") {
                        manifestText = readBounded(zip, warnings, name)
                    } else if (!entry.isDirectory && (lower.endsWith(".png") || lower.endsWith(".jpg")) && iconPaths.size < 20) {
                        iconPaths += name
                    }
                    entry = zip.nextEntry
                }
                zip.close()
            }
        } catch (e: ZipException) {
            errors += "Not a valid ZIP package: ${e.message}"
        } catch (e: Exception) {
            errors += "Failed to inspect package: ${e.message}"
        }

        if (!isZip && errors.isEmpty()) {
            errors += "File is not a ZIP package. Firefox OS packaged applications are ZIP archives containing a manifest.webapp at the archive root."
        }
        if (isZip && manifestText == null && errors.isEmpty()) {
            errors += "No manifest.webapp at the archive root. This is not a Firefox OS packaged application (it may be a firmware package instead)."
        }

        val manifest = manifestText?.let { parseManifest(it, warnings) }
        return FxOsAppReport(
            sourceName = file.name,
            sizeBytes = file.length(),
            sha256Hex = sha,
            isZip = isZip,
            manifestFound = manifestText != null,
            appName = manifest?.name,
            appType = manifest?.type,
            version = manifest?.version,
            launchPath = manifest?.launchPath,
            packageOrigin = manifest?.origin,
            iconPaths = iconPaths,
            warnings = warnings,
            errors = errors
        )
    }

    /**
     * Compatibility of a packaged app with the guest app manager.
     * Web apps install normally; privileged apps need a matching signature;
     * certified (system) apps can never be sideloaded by users.
     */
    fun check(report: FxOsAppReport): CompatibilityVerdict {
        val items = mutableListOf<CheckItem>()
        if (report.errors.isNotEmpty()) {
            items += CheckItem("APP-INVALID", CheckSeverity.ERROR, report.errors.joinToString("; "))
            return CompatibilityVerdict(items, CompatibilityOverall.BLOCKED)
        }
        if (!report.manifestFound) {
            items += CheckItem("APP-NO-MANIFEST", CheckSeverity.ERROR, "No manifest.webapp was found at the package root.")
            return CompatibilityVerdict(items, CompatibilityOverall.BLOCKED)
        }
        if (report.appName.isNullOrBlank()) {
            items += CheckItem(
                "APP-NO-NAME", CheckSeverity.WARNING,
                "The manifest does not declare a readable application name; the guest will fall back to a generated name."
            )
        }
        when (report.appType?.lowercase()) {
            "certified" -> items += CheckItem(
                "APP-CERTIFIED", CheckSeverity.ERROR,
                "This is a certified/system application. Certified apps must be signed with the system key and shipped in the firmware; they cannot be installed by users into a guest."
            )
            "privileged" -> items += CheckItem(
                "APP-PRIVILEGED", CheckSeverity.WARNING,
                "This is a privileged application and must be signed with a privileged key matching the guest build. Installation will fail on a user build unless the signature is accepted."
            )
            "web", null -> items += CheckItem(
                "APP-WEB", CheckSeverity.INFO,
                "Standard web application. It can be installed into a running guest's application manager once a bootable backend is available."
            )
            else -> items += CheckItem(
                "APP-TYPE-UNKNOWN", CheckSeverity.WARNING,
                "Manifest declares unknown type '${report.appType}'. The guest may reject this package."
            )
        }
        if (report.launchPath.isNullOrBlank()) {
            items += CheckItem(
                "APP-NO-LAUNCH", CheckSeverity.WARNING,
                "The manifest declares no launch_path; the guest will use /index.html by convention if present."
            )
        }
        if (report.packageOrigin != null) {
            items += CheckItem(
                "APP-ORIGIN", CheckSeverity.INFO,
                "Manifest declares origin '${report.packageOrigin}'. Packaged apps with an explicit origin need that origin served by the guest for privileged APIs."
            )
        }
        if (report.iconPaths.isEmpty()) {
            items += CheckItem(
                "APP-NO-ICONS", CheckSeverity.WARNING,
                "No icon images were found in the package; the guest will show a placeholder icon."
            )
        }
        val overall = if (items.any { it.severity == CheckSeverity.ERROR }) {
            CompatibilityOverall.BLOCKED
        } else {
            CompatibilityOverall.NEEDS_ATTENTION
        }
        return CompatibilityVerdict(items, overall)
    }

    private data class ManifestFields(
        val name: String?,
        val type: String?,
        val version: String?,
        val launchPath: String?,
        val origin: String?
    )

    /**
     * Minimal, dependency-free manifest extraction. This intentionally does
     * not attempt full JSON parsing: it pulls the few top-level string
     * fields FireEmu displays, and reports anything ambiguous as absent.
     */
    private fun parseManifest(text: String, warnings: MutableList<String>): ManifestFields {
        fun field(fieldName: String): String? {
            val regex = Regex("\"$fieldName\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            val match = regex.find(text) ?: return null
            return unescapeJsonString(match.groupValues[1])
        }
        val name = field("name")
        if (name == null && !text.contains("\"name\"")) {
            warnings += "Manifest has no string \"name\" field (it may use a localised name object)."
        }
        return ManifestFields(
            name = name,
            type = field("type") ?: "web",
            version = field("version"),
            launchPath = field("launch_path"),
            origin = field("origin")
        )
    }

    internal fun unescapeJsonString(value: String): String {
        if (!value.contains('\\')) return value
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '/', '\\', '"' -> sb.append(next)
                    'u' -> {
                        if (i + 5 < value.length) {
                            val hex = value.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                    }
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun readBounded(zip: ZipInputStream, warnings: MutableList<String>, entryName: String): String? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var overflow = false
        try {
            while (true) {
                val read = zip.read(buffer)
                if (read < 0) break
                total += read
                if (total <= MAX_MANIFEST_BYTES) {
                    out.write(buffer, 0, read)
                } else {
                    overflow = true
                }
            }
        } catch (e: Exception) {
            warnings += "Could not read manifest.webapp fully: ${e.message}"
            return null
        }
        if (overflow) {
            warnings += "manifest.webapp exceeds $MAX_MANIFEST_BYTES bytes and was truncated for inspection."
        }
        return String(out.toByteArray(), charset("UTF-8"))
    }
}
