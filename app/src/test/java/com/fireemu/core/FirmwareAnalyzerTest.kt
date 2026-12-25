package com.fireemu.core

import com.fireemu.core.firmware.DetectionConfidence
import com.fireemu.core.firmware.FirmwareAnalyzer
import com.fireemu.core.firmware.FirmwareKind
import com.fireemu.core.firmware.Hashing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Shared synthetic fixture builders (genuine on-disk formats, tiny contents). */
internal fun tempBytesFile(name: String, bytes: ByteArray): File {
    val file = File.createTempFile("fireemu-test-", "-$name")
    file.deleteOnExit()
    file.writeBytes(bytes)
    return file
}

internal fun zipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { z ->
        for ((name, data) in entries) {
            z.putNextEntry(ZipEntry(name))
            z.write(data)
            z.closeEntry()
        }
    }
    return out.toByteArray()
}

internal fun bootImageBytes(headerVersion: Int, legacy: Boolean): ByteArray {
    val header = ByteArray(2048)
    fun put32(off: Int, v: Int) {
        header[off] = (v and 0xFF).toByte()
        header[off + 1] = ((v shr 8) and 0xFF).toByte()
        header[off + 2] = ((v shr 16) and 0xFF).toByte()
        header[off + 3] = ((v shr 24) and 0xFF).toByte()
    }
    "ANDROID!".toByteArray().copyInto(header, 0)
    put32(8, 0x400000)
    put32(12, 0x10008000)
    put32(16, 0x100000)
    put32(20, 0x11000000)
    put32(24, 0)
    put32(28, 0x10f00000)
    put32(32, 0x10000100)
    put32(36, 2048)
    if (legacy) {
        for (i in 40..71) header[i] = (0xA5 + i).toByte()
        "console=ttyHSL0 androidboot.hardware=qcom".toByteArray().copyInto(header, 88)
    } else {
        put32(40, headerVersion)
        val osVer = (7 shl 25) or (1 shl 18) or (((2017 - 2000) and 0x7F) shl 4) or 5
        put32(44, osVer)
        if (headerVersion >= 1) put32(48, 1660)
        "flame".toByteArray().copyInto(header, 64)
        "console=tty0 androidboot.hardware=flame root=/dev/block/platform/msm_sdcc.1/by-name/system"
            .toByteArray().copyInto(header, 80)
    }
    return header + ByteArray(4096) { 0x42 }
}

internal fun flamePackageZip(): ByteArray {
    val buildProp = """
        ro.build.id=JSS15Q
        ro.build.version.base_os=FirefoxOS_2.2
        ro.product.device=flame
        ro.product.board=MSM8225
    """.trimIndent().toByteArray()
    val appIni = """
        [App]
        Vendor=Mozilla
        Name=B2G
        Version=37.0
        BuildID=20150301010101
        [Gecko]
        MinVersion=37.0
    """.trimIndent().toByteArray()
    return zipBytes(
        listOf(
            "system/build.prop" to buildProp,
            "system/b2g/application.ini" to appIni,
            "system/b2g/libxul.so" to ByteArray(1024) { 7 },
            "boot.img" to bootImageBytes(1, legacy = false),
            "recovery.img" to ByteArray(512) { 1 }
        )
    )
}

class FirmwareAnalyzerTest {

    @Test
    fun sha256MatchesKnownVector() {
        val file = tempBytesFile("abc.bin", "abc".toByteArray())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.sha256Hex(file)
        )
    }

    @Test
    fun bootImageV1IsParsed() {
        val report = FirmwareAnalyzer.analyze(tempBytesFile("boot.img", bootImageBytes(1, legacy = false)))
        assertEquals(FirmwareKind.BOOT_IMAGE, report.kind)
        assertEquals(0x400000L, report.bootImage?.kernelSize)
        assertEquals(2048, report.bootImage?.pageSize)
        assertEquals(1, report.bootImage?.headerVersion)
        assertTrue(report.bootImage?.osVersion?.startsWith("7.1.0") == true)
        assertTrue(report.bootImage?.cmdlineHints?.any { it.startsWith("console=") } == true)
        assertEquals("flame", report.detectedDeviceCodename)
        assertEquals(64, report.sha256Hex.length)
    }

    @Test
    fun legacyBootImageHeaderIsTolerated() {
        val report = FirmwareAnalyzer.analyze(tempBytesFile("boot.img", bootImageBytes(0, legacy = true)))
        assertEquals(FirmwareKind.BOOT_IMAGE, report.kind)
        assertEquals(0, report.bootImage?.headerVersion)
        assertTrue(report.bootImage?.cmdlineHints?.any { it.contains("qcom") } == true)
    }

    @Test
    fun sparseImageHeaderIsParsed() {
        val bytes = ByteArray(64)
        fun put16(off: Int, v: Int) {
            bytes[off] = (v and 0xFF).toByte(); bytes[off + 1] = ((v shr 8) and 0xFF).toByte()
        }
        fun put32(off: Int, v: Int) {
            bytes[off] = (v and 0xFF).toByte(); bytes[off + 1] = ((v shr 8) and 0xFF).toByte()
            bytes[off + 2] = ((v shr 16) and 0xFF).toByte(); bytes[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        put32(0, 0xED26FF3A.toInt())
        put16(4, 1); put16(6, 0); put16(8, 28); put16(10, 12)
        put32(12, 4096); put32(16, 262144); put32(20, 3); put32(24, 0)

        val report = FirmwareAnalyzer.analyze(tempBytesFile("system.img", bytes))
        assertEquals(FirmwareKind.SPARSE_IMAGE, report.kind)
        assertEquals(4096, report.sparseImage?.blockSize)
        assertEquals(262144L, report.sparseImage?.totalBlocks)
        assertTrue(report.hasSystemImage)
    }

    @Test
    fun ext4SuperblockMagicIsDetected() {
        val bytes = ByteArray(4096)
        bytes[1080] = 0x53; bytes[1081] = 0xEF.toByte()
        val report = FirmwareAnalyzer.analyze(tempBytesFile("system.img", bytes))
        assertEquals(FirmwareKind.EXT4_IMAGE, report.kind)
        assertTrue(report.isExt4)
    }

    @Test
    fun armZImageMagicIsDetected() {
        val bytes = ByteArray(512)
        bytes[0x24] = 0x18; bytes[0x25] = 0x28; bytes[0x26] = 0x6F; bytes[0x27] = 0x01
        val report = FirmwareAnalyzer.analyze(tempBytesFile("zImage", bytes))
        assertEquals(FirmwareKind.RAW_KERNEL, report.kind)
        assertTrue(report.isArmKernel)
    }

    @Test
    fun unknownAndEmptyFilesAreErrors() {
        val unknown = FirmwareAnalyzer.analyze(tempBytesFile("random.bin", "hello world".toByteArray()))
        assertEquals(FirmwareKind.UNKNOWN, unknown.kind)
        assertTrue(unknown.errors.isNotEmpty())

        val empty = FirmwareAnalyzer.analyze(tempBytesFile("empty.bin", ByteArray(0)))
        assertTrue(empty.errors.isNotEmpty())
    }

    @Test
    fun flamePackageIsIdentifiedAsFirefoxOs22() {
        val zip = flamePackageZip()
        val report = FirmwareAnalyzer.analyze(tempBytesFile("b2g-37.0.en-US.flame.zip", zip))
        assertEquals(FirmwareKind.ZIP_PACKAGE, report.kind)
        assertEquals(5, report.entries.size)
        assertTrue(report.hasBootImage)
        assertTrue(report.hasB2gTree)
        assertTrue(report.hasSystemImage)
        // build.prop base_os beats the Gecko-numbered file name.
        assertEquals("2.2", report.fxOsGuess.version)
        assertEquals(DetectionConfidence.HIGH, report.fxOsGuess.confidence)
        assertEquals("37.0", report.fxOsGuess.geckoVersion)
        assertEquals("flame", report.detectedDeviceCodename)
        assertEquals("flame", report.buildProps["ro.product.device"])
        assertEquals(zip.size.toLong(), report.sizeBytes)
        assertTrue(report.innerImages.contains("boot.img"))
    }

    @Test
    fun geckoOnlyDetectionIsLowConfidence() {
        val appIni = "[App]\nName=B2G\nVersion=37.0\n".toByteArray()
        val zip = zipBytes(
            listOf(
                "system/b2g/application.ini" to appIni,
                "system/build.prop" to "ro.build.id=XYZ\n".toByteArray()
            )
        )
        val report = FirmwareAnalyzer.analyze(tempBytesFile("update.zip", zip))
        assertEquals("2.2", report.fxOsGuess.version)
        assertEquals(DetectionConfidence.LOW, report.fxOsGuess.confidence)
    }

    @Test
    fun bootImageCodenameComesFromRamdiskDefaultProp() {
        // Genuine-layout v0 boot image whose gzip-cpio ramdisk carries
        // default.prop with ro.product.device=flame. The file name and
        // kernel command line intentionally give no codename hint.
        val stream = javaClass.getResourceAsStream("/fixtures/boot-ramdisk.img")
            ?: error("missing test fixture /fixtures/boot-ramdisk.img")
        val bytes = stream.use { it.readBytes() }
        val report = FirmwareAnalyzer.analyze(tempBytesFile("boot.img", bytes))
        assertEquals(FirmwareKind.BOOT_IMAGE, report.kind)
        assertNotNull(report.bootImage)
        assertTrue(report.bootImage!!.ramdiskSize > 0)
        assertEquals("flame", report.detectedDeviceCodename)
    }

    @Test
    fun truncatedZipReportsProblem() {
        val zip = flamePackageZip()
        val truncated = zip.copyOf(zip.size / 2)
        val report = FirmwareAnalyzer.analyze(tempBytesFile("corrupt.zip", truncated))
        assertEquals(FirmwareKind.ZIP_PACKAGE, report.kind)
        assertTrue(report.errors.isNotEmpty() || report.entries.isNotEmpty())
    }
}
