package com.fireemu.core.firmware

/**
 * A bootable *set* of firmware artefacts. Firefox OS is normally shipped
 * and flashed as matching parts (boot image + system image + userdata),
 * and users often import those parts as separate files. A set groups the
 * exact artefacts (referenced by SHA-256 id) that belong to one boot
 * attempt, so the compatibility checker and backend always see the
 * complete picture instead of one file at a time.
 */
data class FirmwareSet(
    val id: String,
    val name: String,
    /** Firmware record ids (SHA-256 hex) in the order they should be handed to the backend. */
    val recordIds: List<String>,
    val createdAtMillis: Long
)

/**
 * Pure grouping logic for firmware records.
 *
 * Suggestions group artefacts by (detected device codename, detected
 * Firefox OS version); a group is only suggested as a boot set when it
 * plausibly forms one (a boot/kernel piece **and** a system piece, or a
 * single self-contained ZIP package). Nothing is ever executed or
 * modified here — grouping is metadata only.
 */
object FirmwareSetResolver {

    data class SuggestedSet(
        val name: String,
        val reports: List<FirmwareReport>,
        val missingPieces: List<String>
    )

    /** Human-readable pieces still needed for [reports] to form a complete set. */
    fun missingPieces(reports: List<FirmwareReport>): List<String> {
        val missing = mutableListOf<String>()
        val hasBoot = reports.any { it.hasBootImage || it.kind == FirmwareKind.BOOT_IMAGE || it.kind == FirmwareKind.RAW_KERNEL }
        val hasSystem = reports.any { it.hasSystemImage || it.hasB2gTree }
        val hasUserdata = reports.any { it.hasUserdataImage }
        if (!hasBoot) missing += "boot image / kernel"
        if (!hasSystem) missing += "system image"
        if (!hasUserdata) missing += "userdata image (optional — guest creates one on first boot)"
        return missing
    }

    /** True when [reports] contain everything a boot attempt needs. */
    fun isComplete(reports: List<FirmwareReport>): Boolean {
        val hasBoot = reports.any { it.hasBootImage || it.kind == FirmwareKind.BOOT_IMAGE || it.kind == FirmwareKind.RAW_KERNEL }
        val hasSystem = reports.any { it.hasSystemImage || it.hasB2gTree }
        return hasBoot && hasSystem
    }

    /**
     * Suggests boot sets from a flat list of reports (one per imported
     * file). Groups are keyed by detected (codename, version); groups
     * without either signal fall back to a single "unknown" group so
     * still-usable combinations are not lost. Results are sorted with
     * complete sets first.
     */
    fun suggestSets(reports: List<FirmwareReport>): List<SuggestedSet> {
        if (reports.isEmpty()) return emptyList()
        val groups = LinkedHashMap<String, MutableList<FirmwareReport>>()
        for (report in reports) {
            val key = groupKey(report)
            groups.getOrPut(key) { mutableListOf() } += report
        }

        val suggestions = mutableListOf<SuggestedSet>()
        for ((key, group) in groups) {
            // A single ZIP package that already carries boot+system is a
            // complete set on its own; still merge same-group loose images
            // into it rather than suggesting duplicates.
            val ordered = orderForBoot(group)
            if (!isComplete(ordered) && ordered.size < 2) continue
            val codename = group.firstOrNull { it.detectedDeviceCodename != null }?.let { it.detectedDeviceCodename }
            val version = group.firstOrNull { it.fxOsGuess.version != null }?.let { it.fxOsGuess.version }
            val nameParts = mutableListOf<String>()
            if (codename != null) nameParts += codename
            if (version != null) nameParts += "Firefox OS $version"
            val name = if (nameParts.isNotEmpty()) {
                nameParts.joinToString(" · ")
            } else {
                "Firmware set (${ordered.size} file(s))"
            }
            @Suppress("UNUSED_EXPRESSION") key
            suggestions += SuggestedSet(
                name = name,
                reports = ordered,
                missingPieces = missingPieces(ordered)
            )
        }
        return suggestions.sortedByDescending { isComplete(it.reports) }
    }

    /**
     * Orders artefacts for the backend: boot/kernel first, then recovery
     * (kept aside — backends usually ignore it), system, userdata last.
     * ZIP packages keep their relative position within their class.
     */
    fun orderForBoot(reports: List<FirmwareReport>): List<FirmwareReport> {
        fun rank(report: FirmwareReport): Int = when {
            report.kind == FirmwareKind.BOOT_IMAGE -> 0
            report.kind == FirmwareKind.RAW_KERNEL -> 0
            report.hasBootImage && report.kind == FirmwareKind.ZIP_PACKAGE -> 1
            report.kind == FirmwareKind.ZIP_PACKAGE -> 2
            report.hasSystemImage -> 3
            report.hasUserdataImage -> 4
            else -> 5
        }
        return reports.sortedBy { rank(it) }
    }

    private fun groupKey(report: FirmwareReport): String {
        val codename = report.detectedDeviceCodename ?: "unknown-device"
        val version = report.fxOsGuess.version ?: "unknown-version"
        return "$codename|$version"
    }
}
