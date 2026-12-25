package com.fireemu.core.firmware

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Reads selected text files out of an Android boot-image ramdisk.
 *
 * Ramdisks are cpio ("newc" / "crc" variants) archives, usually
 * gzip-compressed. This reader supports gzip and uncompressed cpio;
 * LZ4-compressed ramdisks (newer Android) are not parsed and simply
 * yield no entries. Parsing is strictly bounded (entry count, bytes
 * consumed, per-file size) and never throws on corrupt input — it
 * returns whatever was collected before the corruption.
 *
 * Nothing extracted here is ever executed; the caller only scans the
 * texts for device/version hints.
 */
object RamdiskReader {

    private const val MAX_TOTAL_DECOMPRESSED_BYTES = 256L * 1024 * 1024
    private const val CPIO_HEADER_BYTES = 110

    /**
     * Returns `{ basename -> text }` for entries whose basename is in
     * [wantedNames] (so `./default.prop` and `default.prop` both match).
     */
    fun readTexts(
        ramdisk: ByteArray,
        wantedNames: Set<String>,
        maxPerFileBytes: Int = 256 * 1024,
        maxEntries: Int = 4096
    ): Map<String, String> {
        if (ramdisk.isEmpty() || wantedNames.isEmpty()) return emptyMap()
        val stream: InputStream = try {
            val isGzip = ramdisk.size >= 2 &&
                ramdisk[0] == 0x1F.toByte() && ramdisk[1] == 0x8B.toByte()
            if (isGzip) GZIPInputStream(ByteArrayInputStream(ramdisk))
            else ByteArrayInputStream(ramdisk)
        } catch (e: Exception) {
            return emptyMap()
        }
        return try {
            stream.use { parseCpioNewc(it, wantedNames, maxPerFileBytes, maxEntries) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun parseCpioNewc(
        input: InputStream,
        wantedNames: Set<String>,
        maxPerFileBytes: Int,
        maxEntries: Int
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val header = ByteArray(CPIO_HEADER_BYTES)
        var consumed = 0L
        var entries = 0
        while (entries++ < maxEntries) {
            if (consumed > MAX_TOTAL_DECOMPRESSED_BYTES) break
            val headerRead = readUpTo(input, header)
            consumed += headerRead
            if (headerRead < header.size) break
            val magic = String(header, 0, 6, Charsets.US_ASCII)
            if (magic != "070701" && magic != "070702") break
            val filesize = headerHex(header, 54) ?: break
            val namesize = headerHex(header, 94) ?: break
            if (namesize <= 0 || namesize > 4096) break
            val nameBytes = ByteArray(namesize.toInt())
            val nameRead = readUpTo(input, nameBytes)
            consumed += nameRead
            if (nameRead < nameBytes.size) break
            val name = String(nameBytes, 0, (namesize - 1).toInt(), Charsets.UTF_8)
            consumed += skipPadding(input, CPIO_HEADER_BYTES + namesize)
            val base = name.substringAfterLast('/').trimEnd('\u0000')
            val wanted = base in wantedNames
            if (wanted && filesize in 0..maxPerFileBytes) {
                val data = ByteArray(filesize.toInt())
                val dataRead = readUpTo(input, data)
                consumed += dataRead
                if (dataRead < data.size) break
                result[base] = String(data, Charsets.UTF_8)
            } else {
                consumed += skipFullyOrZero(input, filesize)
            }
            consumed += skipPadding(input, filesize)
            if (name == "TRAILER!!!" || base == "TRAILER!!!") break
        }
        return result
    }

    /** Reads until [buffer] is full or EOF; returns the number of bytes read. */
    private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    /** Consumes and discards up to [bytes]; returns how many were actually skipped. */
    private fun skipFullyOrZero(input: InputStream, bytes: Long): Long {
        var remaining = bytes
        val scratch = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (read < 0) break
            remaining -= read
        }
        return bytes - remaining
    }

    /** Consumes the 0–3 padding bytes that align [entryBytesSoFar] to a 4-byte boundary. */
    private fun skipPadding(input: InputStream, entryBytesSoFar: Long): Long {
        val padding = (4 - (entryBytesSoFar % 4)) % 4
        if (padding == 0L) return 0
        return skipFullyOrZero(input, padding)
    }

    private fun headerHex(header: ByteArray, offset: Int): Long? {
        // cpio numeric fields are 8 ASCII hex digits.
        if (offset + 8 > header.size) return null
        var value = 0L
        for (i in 0 until 8) {
            val c = header[offset + i].toInt().toChar()
            val digit = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> return null
            }
            value = (value shl 4) or digit.toLong()
        }
        return value
    }

}
