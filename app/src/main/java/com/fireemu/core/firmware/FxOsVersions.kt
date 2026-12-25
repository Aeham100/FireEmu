package com.fireemu.core.firmware

/**
 * Firefox OS / B2G release lines FireEmu knows about.
 *
 * A version string matching one of these lines means "this artefact claims
 * to be release X". It is **not** a compatibility claim: per project policy
 * a release is only listed as supported after it has actually been boot
 * tested under FireEmu with a genuine image (see docs/COMPATIBILITY.md).
 */
object FxOsVersions {

    /** Official Firefox OS release lines targeted by FireEmu. */
    val KNOWN_LINES: List<String> = listOf(
        "1.0", "1.1", "1.2", "1.3", "1.4", "2.0", "2.1", "2.2", "2.5"
    )

    /**
     * Approximate Gecko-major -> Firefox OS release-line mapping, used only
     * for LOW-confidence identification when no explicit version exists.
     * Gecko majors were shared/reused across adjacent lines, so this table
     * must never be treated as exact.
     */
    private val GECKO_MAJOR_TO_LINE: Map<Int, String> = mapOf(
        18 to "1.1",
        23 to "1.2",
        26 to "1.3",
        28 to "1.4",
        32 to "2.0",
        33 to "2.1",
        37 to "2.2",
        44 to "2.5"
    )

    /** Normalises "2.2.0" / "2.2" to a known line when possible. */
    fun normalize(version: String): String {
        val trimmed = version.trim()
        for (line in KNOWN_LINES) {
            if (trimmed == line || trimmed.startsWith("$line.")) return line
        }
        // Collapse a trailing ".0" (e.g. "2.10" is not a thing, but "2.2.0" is).
        val parts = trimmed.split(".")
        return if (parts.size == 3 && parts[2] == "0") {
            "${parts[0]}.${parts[1]}"
        } else {
            trimmed
        }
    }

    fun isKnownLine(version: String): Boolean = normalize(version) in KNOWN_LINES

    fun fromGeckoVersion(geckoVersion: String): String? {
        val major = geckoVersion.trim().substringBefore('.').toIntOrNull() ?: return null
        return GECKO_MAJOR_TO_LINE[major]
    }

    fun describe(line: String): String = when (normalize(line)) {
        "1.0" -> "Firefox OS 1.0 (initial release, 2013)"
        "1.1" -> "Firefox OS 1.1 (2013)"
        "1.2" -> "Firefox OS 1.2 (2013/2014)"
        "1.3" -> "Firefox OS 1.3 (2014)"
        "1.4" -> "Firefox OS 1.4 (2014)"
        "2.0" -> "Firefox OS 2.0 (2014)"
        "2.1" -> "Firefox OS 2.1 (2014/2015)"
        "2.2" -> "Firefox OS 2.2 (2015)"
        "2.5" -> "Firefox OS 2.5 (2015, final major release)"
        else -> "Unknown / community Firefox OS build ($line)"
    }
}
