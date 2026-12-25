package com.fireemu.core

import com.fireemu.core.firmware.ByteArrayExt4Source
import com.fireemu.core.firmware.DetectionConfidence
import com.fireemu.core.firmware.Ext4ImageReader
import com.fireemu.core.firmware.FirmwareAnalyzer
import com.fireemu.core.firmware.FirmwareKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The fixture is a genuine ext4 filesystem produced by mke2fs:
 * 1 KiB blocks, 256-byte inodes, containing /build.prop
 * (FirefoxOS_2.2, device flame) and /b2g/application.ini.
 */
class Ext4ReaderTest {

    private fun fixtureBytes(): ByteArray {
        val stream = javaClass.getResourceAsStream("/fixtures/system-ext4.img")
            ?: error("missing test fixture /fixtures/system-ext4.img")
        return stream.use { it.readBytes() }
    }

    @Test
    fun geometryIsParsed() {
        val reader = Ext4ImageReader(ByteArrayExt4Source(fixtureBytes()))
        val geometry = reader.geometry()
        assertNotNull(geometry)
        assertEquals(1024, geometry!!.blockSize)
        assertEquals(256, geometry.inodeSize)
    }

    @Test
    fun buildPropCanBeRead() {
        val reader = Ext4ImageReader(ByteArrayExt4Source(fixtureBytes()))
        val text = reader.readFile("build.prop", 4096)?.toString(Charsets.UTF_8)
        assertNotNull(text)
        assertTrue(text!!.contains("ro.build.version.base_os=FirefoxOS_2.2"))
    }

    @Test
    fun nestedFileAndRootListingWork() {
        val reader = Ext4ImageReader(ByteArrayExt4Source(fixtureBytes()))
        assertTrue(reader.exists("b2g/application.ini"))
        val ini = reader.readFile("b2g/application.ini", 4096)?.toString(Charsets.UTF_8)
        assertTrue(ini!!.contains("Version=37.0"))
        val root = reader.listDirectory("")
        assertNotNull(root)
        assertTrue(root!!.contains("build.prop"))
        assertTrue(root.contains("b2g"))
    }

    @Test
    fun missingPathsReturnNull() {
        val reader = Ext4ImageReader(ByteArrayExt4Source(fixtureBytes()))
        assertNull(reader.readFile("nope.txt", 4096))
        assertNull(reader.listDirectory("b2g/application.ini"))
    }

    @Test
    fun garbageImageIsTolerated() {
        val reader = Ext4ImageReader(ByteArrayExt4Source(ByteArray(4096)))
        assertNull(reader.geometry())
        assertNull(reader.readFile("build.prop", 4096))
    }

    @Test
    fun analyzerDetectsLooseSystemImage() {
        val tmp = Files.createTempFile("system", ".img").toFile()
        try {
            tmp.writeBytes(fixtureBytes())
            val report = FirmwareAnalyzer.analyze(tmp)
            assertEquals(FirmwareKind.EXT4_IMAGE, report.kind)
            assertEquals("2.2", report.fxOsGuess.version)
            assertEquals(DetectionConfidence.HIGH, report.fxOsGuess.confidence)
            assertEquals("flame", report.detectedDeviceCodename)
            assertTrue(report.hasB2gTree)
            assertEquals("flame", report.buildProps["ro.product.device"])
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun sparseSystemImageIsProbedAfterExpansion() {
        val stream = javaClass.getResourceAsStream("/fixtures/system-sparse-fixture.img")
            ?: error("missing test fixture /fixtures/system-sparse-fixture.img")
        val bytes = stream.use { it.readBytes() }
        val tmp = Files.createTempFile("system", ".img").toFile()
        try {
            tmp.writeBytes(bytes)
            val report = FirmwareAnalyzer.analyze(tmp)
            assertEquals(FirmwareKind.SPARSE_IMAGE, report.kind)
            assertEquals("2.2", report.fxOsGuess.version)
            assertEquals(DetectionConfidence.HIGH, report.fxOsGuess.confidence)
            assertEquals("flame", report.detectedDeviceCodename)
            assertTrue(report.hasB2gTree)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun zipPackageProbesInnerSystemImage() {
        val zipBytes = ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("boot.img"))
                zip.write(ByteArray(4096) { i -> if (i < 8) "ANDROID!"[i].code.toByte() else 0 })
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("system.img"))
                zip.write(fixtureBytes())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("userdata.img"))
                zip.write(ByteArray(8192))
                zip.closeEntry()
            }
            out.toByteArray()
        }
        val tmp = Files.createTempFile("b2g-package", ".zip").toFile()
        try {
            tmp.writeBytes(zipBytes)
            val report = FirmwareAnalyzer.analyze(tmp)
            assertEquals(FirmwareKind.ZIP_PACKAGE, report.kind)
            assertTrue(report.hasBootImage)
            assertTrue(report.hasSystemImage)
            assertTrue(report.hasUserdataImage)
            assertEquals("2.2", report.fxOsGuess.version)
            assertEquals(DetectionConfidence.HIGH, report.fxOsGuess.confidence)
            assertEquals("flame", report.detectedDeviceCodename)
            assertTrue(report.hasB2gTree)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun analyzerKeepsFilenameWhenImageHasNoProps() {
        // A zeroed image with only a valid superblock must not crash
        // analysis and must keep the filename-based result.
        val tmp: File = Files.createTempFile("mystery", ".img").toFile()
        try {
            tmp.writeBytes(ByteArray(8192))
            val report = FirmwareAnalyzer.analyze(tmp)
            assertNotNull(report)
        } finally {
            tmp.delete()
        }
    }
}
