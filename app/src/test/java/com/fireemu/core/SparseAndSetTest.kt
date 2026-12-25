package com.fireemu.core

import com.fireemu.core.firmware.DetectionConfidence
import com.fireemu.core.firmware.FirmwareKind
import com.fireemu.core.firmware.FirmwareReport
import com.fireemu.core.firmware.FirmwareSetResolver
import com.fireemu.core.firmware.FxOsVersionGuess
import com.fireemu.core.firmware.SparseExpansionException
import com.fireemu.core.firmware.SparseImageExpander
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

class SparseAndSetTest {

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun le32(v: Long) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
    )

    private fun sparseImage(
        blk: Int,
        totalBlocks: Int,
        chunks: List<Triple<Int, Int, ByteArray>>,
        crcValue: Long? = null
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le32(0xED26FF3A)); out.write(le16(1)); out.write(le16(0))
        out.write(le16(28)); out.write(le16(12)); out.write(le32(blk.toLong()))
        out.write(le32(totalBlocks.toLong()))
        out.write(le32((chunks.size + if (crcValue != null) 1 else 0).toLong()))
        out.write(le32(0))
        for ((type, blocks, payload) in chunks) {
            out.write(le16(type)); out.write(le16(0))
            out.write(le32(blocks.toLong())); out.write(le32((12 + payload.size).toLong()))
            out.write(payload)
        }
        if (crcValue != null) {
            out.write(le16(0xCAC4)); out.write(le16(0)); out.write(le32(0)); out.write(le32(16))
            out.write(le32(crcValue))
        }
        return out.toByteArray()
    }

    private val blk = 4096
    private val rawData = ByteArray(blk) { (it % 251).toByte() }
    private val fillPattern = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())

    private fun expected(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(rawData)
        val fillBlock = ByteArray(blk) { i -> fillPattern[i % 4] }
        out.write(fillBlock); out.write(fillBlock)
        out.write(ByteArray(blk))
        return out.toByteArray()
    }

    private fun chunks() = listOf(
        Triple(0xCAC1, 1, rawData),
        Triple(0xCAC2, 2, fillPattern),
        Triple(0xCAC3, 1, ByteArray(0))
    )

    @Test
    fun expandMatchesExpectedBytes() {
        val crc = CRC32(); crc.update(expected())
        val image = sparseImage(blk, 4, chunks(), crc.value)
        val out = ByteArrayOutputStream()
        val result = SparseImageExpander.expand(ByteArrayInputStream(image), out)
        assertTrue(out.toByteArray().contentEquals(expected()))
        assertEquals(1, result.rawChunks)
        assertEquals(1, result.fillChunks)
        assertEquals(1, result.dontCareChunks)
        assertEquals(1, result.crcChunksVerified)
        assertEquals(4L * blk, result.expandedSizeBytes)
    }

    @Test
    fun crcTamperIsRejected() {
        val crc = CRC32(); crc.update(expected())
        val image = sparseImage(blk, 4, chunks(), crc.value xor 0xFF)
        try {
            SparseImageExpander.expand(ByteArrayInputStream(image), ByteArrayOutputStream())
            fail("CRC mismatch must be rejected")
        } catch (expectedFailure: SparseExpansionException) {
            // expected
        }
    }

    @Test
    fun truncationIsRejected() {
        val crc = CRC32(); crc.update(expected())
        val image = sparseImage(blk, 4, chunks(), crc.value)
        val truncated = image.copyOf(image.size - 100)
        try {
            SparseImageExpander.expand(ByteArrayInputStream(truncated), ByteArrayOutputStream())
            fail("truncated image must be rejected")
        } catch (expectedFailure: SparseExpansionException) {
            // expected
        }
    }

    @Test
    fun expansionWithoutCrcChunkWorks() {
        val image = sparseImage(blk, 4, chunks())
        val out = ByteArrayOutputStream()
        val result = SparseImageExpander.expand(ByteArrayInputStream(image), out)
        assertTrue(out.toByteArray().contentEquals(expected()))
        assertEquals(0, result.crcChunksVerified)
    }

    private fun fakeReport(
        name: String,
        kind: FirmwareKind,
        hasBoot: Boolean = false,
        hasSystem: Boolean = false,
        hasUserdata: Boolean = false,
        codename: String? = "flame",
        version: String? = "2.2"
    ) = FirmwareReport(
        sourceName = name, kind = kind, sizeBytes = 10, sha256Hex = name,
        hasBootImage = hasBoot, hasSystemImage = hasSystem, hasUserdataImage = hasUserdata,
        fxOsGuess = FxOsVersionGuess(
            version,
            if (version != null) DetectionConfidence.HIGH else DetectionConfidence.NONE,
            emptyList(), null
        ),
        detectedDeviceCodename = codename
    )

    @Test
    fun resolverGroupsAndCompletesParts() {
        val boot = fakeReport("boot.img", FirmwareKind.BOOT_IMAGE, hasBoot = true)
        val system = fakeReport("system.img", FirmwareKind.EXT4_IMAGE, hasSystem = true)
        val userdata = fakeReport("userdata.img", FirmwareKind.EXT4_IMAGE, hasUserdata = true)
        val suggestions = FirmwareSetResolver.suggestSets(listOf(userdata, system, boot))
        assertEquals(1, suggestions.size)
        val suggestion = suggestions.single()
        assertTrue(FirmwareSetResolver.isComplete(suggestion.reports))
        assertEquals("boot.img", suggestion.reports.first().sourceName)
        assertTrue(suggestion.missingPieces.isEmpty())
    }

    @Test
    fun resolverReportsMissingPieces() {
        val boot = fakeReport("boot.img", FirmwareKind.BOOT_IMAGE, hasBoot = true)
        val missing = FirmwareSetResolver.missingPieces(listOf(boot))
        assertTrue(missing.any { it.contains("system") })
        assertFalse(FirmwareSetResolver.isComplete(listOf(boot)))
    }

    @Test
    fun lonelyUnknownIsNotSuggested() {
        val mystery = fakeReport(
            "mystery.bin", FirmwareKind.UNKNOWN, codename = null, version = null
        )
        assertTrue(FirmwareSetResolver.suggestSets(listOf(mystery)).isEmpty())
    }
}
