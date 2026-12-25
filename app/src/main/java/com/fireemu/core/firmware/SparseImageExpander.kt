package com.fireemu.core.firmware

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

class SparseExpansionException(message: String) : IOException(message)

/**
 * Expands an Android sparse image (e.g. a `system.img` in fastboot sparse
 * format) into its raw, expanded form.
 *
 * Format (little-endian): 28-byte header
 *   magic u32 = 0xED26FF3A, major u16, minor u16, file_hdr_sz u16,
 *   chunk_hdr_sz u16, blk_sz u32, total_blks u32, total_chunks u32,
 *   image_checksum u32
 * followed by chunks. Each chunk header is 12 bytes:
 *   chunk_type u16, reserved u16, chunk_sz u32 (in blocks),
 *   total_sz u32 (bytes in file incl. chunk header).
 * Chunk types: RAW 0xCAC1 (data follows), FILL 0xCAC2 (one u32 pattern),
 * DONT_CARE 0xCAC3 (zeroes), CRC32 0xCAC4 (CRC32 of all expanded data so
 * far — verified when present).
 *
 * Expansion refuses absurd outputs (overflow / over the caller's byte
 * cap), truncated files, unknown chunk types and CRC mismatches. On
 * failure the partial output file is deleted. This is pure format
 * conversion: nothing is executed, and the input is never modified.
 */
object SparseImageExpander {

    const val DEFAULT_MAX_EXPANDED_BYTES: Long = 8L * 1024 * 1024 * 1024

    private const val SPARSE_MAGIC: Long = 0xED26FF3A
    private const val CHUNK_RAW = 0xCAC1
    private const val CHUNK_FILL = 0xCAC2
    private const val CHUNK_DONT_CARE = 0xCAC3
    private const val CHUNK_CRC32 = 0xCAC4
    private const val FILE_HEADER_SIZE = 28
    private const val CHUNK_HEADER_SIZE = 12

    data class ExpansionResult(
        val expandedSizeBytes: Long,
        val totalChunks: Int,
        val rawChunks: Int,
        val fillChunks: Int,
        val dontCareChunks: Int,
        val crcChunksVerified: Int
    )

    fun expandFile(
        input: File,
        output: File,
        maxExpandedBytes: Long = DEFAULT_MAX_EXPANDED_BYTES,
        overwrite: Boolean = false
    ): ExpansionResult {
        if (output.exists() && !overwrite) {
            throw SparseExpansionException("Output file already exists: ${output.name} (refusing to overwrite).")
        }
        output.parentFile?.mkdirs()
        var created = false
        try {
            FileInputStream(input).use { inputStream ->
                FileOutputStream(output).use { outputStream ->
                    created = true
                    return expand(inputStream, outputStream, maxExpandedBytes)
                }
            }
        } catch (error: Exception) {
            if (created) output.delete()
            throw error
        }
    }

    fun expand(
        input: InputStream,
        output: OutputStream,
        maxExpandedBytes: Long = DEFAULT_MAX_EXPANDED_BYTES
    ): ExpansionResult {
        val header = readFully(input, FILE_HEADER_SIZE, "sparse header")
        val magic = u32le(header, 0)
        if (magic != SPARSE_MAGIC) {
            throw SparseExpansionException(
                "Not an Android sparse image (magic 0x${magic.toString(16)} != 0xED26FF3A)."
            )
        }
        val major = u16le(header, 4)
        val fileHeaderSize = u16le(header, 8)
        val chunkHeaderSize = u16le(header, 10)
        val blockSize = u32le(header, 12)
        val totalBlocks = u32le(header, 16)
        val totalChunks = u32le(header, 20).toInt()
        val headerChecksum = u32le(header, 24)

        if (major != 1) {
            throw SparseExpansionException("Unsupported sparse image major version $major (expected 1).")
        }
        if (fileHeaderSize < FILE_HEADER_SIZE) {
            throw SparseExpansionException("Invalid sparse file header size $fileHeaderSize (< $FILE_HEADER_SIZE).")
        }
        if (chunkHeaderSize < CHUNK_HEADER_SIZE) {
            throw SparseExpansionException("Invalid sparse chunk header size $chunkHeaderSize (< $CHUNK_HEADER_SIZE).")
        }
        if (blockSize <= 0L || blockSize > 64L * 1024 * 1024) {
            throw SparseExpansionException("Invalid sparse block size $blockSize.")
        }
        if (totalChunks < 0) {
            throw SparseExpansionException("Invalid sparse chunk count $totalChunks.")
        }
        // Skip any trailing header extension bytes beyond the 28 we parsed.
        if (fileHeaderSize > FILE_HEADER_SIZE) {
            skipFully(input, (fileHeaderSize - FILE_HEADER_SIZE).toLong(), "file header extension")
        }
        // NOTE: headerChecksum is the legacy header CRC; Android does not
        // require verifying it, and many images carry 0. Chunk CRC32
        // values (when present) ARE verified below.
        @Suppress("UNUSED_EXPRESSION") headerChecksum

        val expandedSize = totalBlocks * blockSize
        if (expandedSize < 0 || expandedSize > maxExpandedBytes) {
            throw SparseExpansionException(
                "Expanded size $expandedSize bytes exceeds the limit of $maxExpandedBytes bytes; refusing to expand."
            )
        }

        val crc = CRC32()
        val writer = CountingCrcWriter(output, crc)
        var rawChunks = 0
        var fillChunks = 0
        var dontCareChunks = 0
        var crcChunksVerified = 0

        val chunkHeader = ByteArray(chunkHeaderSize)
        val buffer = ByteArray(1024 * 1024)
        val zeroBlock = ByteArray(minOf(blockSize, 65536L).toInt())

        for (chunkIndex in 0 until totalChunks) {
            readFullyInto(input, chunkHeader, "chunk $chunkIndex header")
            val chunkType = u16le(chunkHeader, 0)
            val chunkBlocks = u32le(chunkHeader, 4)
            val totalSize = u32le(chunkHeader, 8)
            val dataBytesInFile = totalSize - chunkHeaderSize
            val dataBytesExpected = chunkBlocks * blockSize

            when (chunkType) {
                CHUNK_RAW -> {
                    rawChunks++
                    if (dataBytesInFile != dataBytesExpected) {
                        throw SparseExpansionException(
                            "RAW chunk $chunkIndex declares ${dataBytesExpected} data bytes but the file carries $dataBytesInFile."
                        )
                    }
                    copyFully(input, writer, dataBytesExpected, buffer, "RAW chunk $chunkIndex data")
                }
                CHUNK_FILL -> {
                    fillChunks++
                    if (dataBytesInFile != 4L) {
                        throw SparseExpansionException(
                            "FILL chunk $chunkIndex must carry exactly 4 data bytes, carries $dataBytesInFile."
                        )
                    }
                    val fillBytes = readFully(input, 4, "FILL chunk $chunkIndex pattern")
                    val blockBuffer = ByteArray(blockSize.toInt())
                    var offset = 0
                    while (offset < blockBuffer.size) {
                        val n = minOf(4, blockBuffer.size - offset)
                        System.arraycopy(fillBytes, 0, blockBuffer, offset, n)
                        offset += n
                    }
                    var remaining = dataBytesExpected
                    while (remaining > 0) {
                        val toWrite = minOf(remaining, blockBuffer.size.toLong())
                        writer.write(blockBuffer, 0, toWrite.toInt())
                        remaining -= toWrite
                    }
                }
                CHUNK_DONT_CARE -> {
                    dontCareChunks++
                    if (dataBytesInFile != 0L) {
                        throw SparseExpansionException(
                            "DONT_CARE chunk $chunkIndex must carry no data, carries $dataBytesInFile bytes."
                        )
                    }
                    var remaining = dataBytesExpected
                    while (remaining > 0) {
                        val toWrite = minOf(remaining, zeroBlock.size.toLong())
                        writer.write(zeroBlock, 0, toWrite.toInt())
                        remaining -= toWrite
                    }
                }
                CHUNK_CRC32 -> {
                    if (dataBytesInFile != 4L) {
                        throw SparseExpansionException(
                            "CRC32 chunk $chunkIndex must carry exactly 4 data bytes, carries $dataBytesInFile."
                        )
                    }
                    val expectedCrc = u32le(readFully(input, 4, "CRC32 chunk $chunkIndex value"), 0)
                    val actualCrc = crc.value
                    if (expectedCrc != actualCrc) {
                        throw SparseExpansionException(
                            "CRC32 mismatch at chunk $chunkIndex: image declares 0x${expectedCrc.toString(16)}, expanded data is 0x${actualCrc.toString(16)}."
                        )
                    }
                    crcChunksVerified++
                }
                else -> throw SparseExpansionException(
                    "Unknown sparse chunk type 0x${chunkType.toString(16)} at chunk $chunkIndex."
                )
            }
        }

        writer.flush()
        if (writer.count != expandedSize) {
            throw SparseExpansionException(
                "Expanded size mismatch: wrote ${writer.count} bytes, header declares $expandedSize."
            )
        }
        return ExpansionResult(
            expandedSizeBytes = expandedSize,
            totalChunks = totalChunks,
            rawChunks = rawChunks,
            fillChunks = fillChunks,
            dontCareChunks = dontCareChunks,
            crcChunksVerified = crcChunksVerified
        )
    }

    /** OutputStream that feeds everything written into a CRC32 and counts bytes. */
    private class CountingCrcWriter(
        private val delegate: OutputStream,
        private val crc: CRC32
    ) : OutputStream() {
        var count: Long = 0
            private set

        override fun write(b: Int) {
            delegate.write(b)
            crc.update(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            crc.update(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()
    }

    private fun readFully(input: InputStream, size: Int, what: String): ByteArray {
        val buffer = ByteArray(size)
        readFullyInto(input, buffer, what)
        return buffer
    }

    private fun readFullyInto(input: InputStream, buffer: ByteArray, what: String) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) {
                throw SparseExpansionException("Truncated sparse image while reading $what ($offset of ${buffer.size} bytes).")
            }
            offset += read
        }
    }

    private fun skipFully(input: InputStream, bytes: Long, what: String) {
        var remaining = bytes
        val scratch = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (read < 0) throw SparseExpansionException("Truncated sparse image while reading $what.")
            remaining -= read
        }
    }

    private fun copyFully(
        input: InputStream,
        output: OutputStream,
        bytes: Long,
        buffer: ByteArray,
        what: String
    ) {
        var remaining = bytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw SparseExpansionException("Truncated sparse image while reading $what.")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    internal fun u16le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    internal fun u32le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
}
