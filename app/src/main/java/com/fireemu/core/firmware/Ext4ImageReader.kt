package com.fireemu.core.firmware

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Minimal read-only ext4/ext2 filesystem reader over a random-access
 * source. It exists for one job: letting the firmware analyser look
 * *inside* loose ext4 images (a separately imported `system.img`)
 * for `build.prop` and the Gecko `application.ini`, the same signals
 * it already extracts from ZIP packages.
 *
 * Extent-tree files only (the mkfs.ext4 default and what Android
 * images use); indirect-block files are reported as unreadable
 * rather than guessed at. Every read is bounds-checked and capped,
 * and corrupt metadata yields `null` instead of exceptions — an
 * analyser must never crash on a hostile image.
 */
interface Ext4Source {
    val sizeBytes: Long

    /** Reads up to [len] bytes at [offset] into [target]; returns bytes read, or -1 at EOF. */
    fun readAt(offset: Long, target: ByteArray, targetOff: Int, len: Int): Int
}

/** [Ext4Source] over a [RandomAccessFile] — the on-disk image case. */
class RandomAccessExt4Source(file: File) : Ext4Source, Closeable {
    private val raf = RandomAccessFile(file, "r")

    override val sizeBytes: Long get() = raf.length()

    override fun readAt(offset: Long, target: ByteArray, targetOff: Int, len: Int): Int =
        synchronized(raf) {
            if (offset < 0 || offset >= raf.length()) return -1
            raf.seek(offset)
            raf.read(target, targetOff, len)
        }

    override fun close() {
        raf.close()
    }
}

/** [Ext4Source] over an in-memory image — for tests and small fixtures. */
class ByteArrayExt4Source(private val data: ByteArray) : Ext4Source {
    override val sizeBytes: Long = data.size.toLong()

    override fun readAt(offset: Long, target: ByteArray, targetOff: Int, len: Int): Int {
        if (offset < 0 || offset >= data.size) return -1
        val available = (data.size - offset).toInt()
        val count = minOf(len, available)
        System.arraycopy(data, offset.toInt(), target, targetOff, count)
        return count
    }
}

class Ext4ImageReader(private val source: Ext4Source) {

    data class Geometry(
        val blockSize: Int,
        val inodeSize: Int,
        val inodesPerGroup: Long,
        val descriptorSize: Int,
        val inodeTableOffset: (group: Long) -> Long
    )

    private data class Inode(
        val number: Long,
        val mode: Int,
        val size: Long,
        val flags: Int,
        val blockField: ByteArray
    )

    private data class DirEntry(val name: String, val inode: Long, val fileType: Int)

    private var cachedGeometry: Geometry? = null
    private var geometryParsed = false

    /** Superblock geometry, or null when this is not a readable ext4 image. */
    fun geometry(): Geometry? {
        if (!geometryParsed) {
            geometryParsed = true
            cachedGeometry = parseGeometry()
        }
        return cachedGeometry
    }

    private fun parseGeometry(): Geometry? {
        val sb = ByteArray(1024)
        if (readFully(1024L, sb) < sb.size) return null
        if (u16(sb, 56) != 0xEF53) return null
        val logBlockSize = u32(sb, 24)
        if (logBlockSize > 6) return null
        val blockSize = (1024L shl logBlockSize.toInt()).toInt()
        if (blockSize < 1024 || blockSize > 65536) return null
        val inodeSizeRaw = u16(sb, 88)
        val inodeSize = if (inodeSizeRaw == 0) 128 else inodeSizeRaw
        if (inodeSize < 128 || inodeSize > 4096) return null
        val inodesPerGroup = u32(sb, 40)
        if (inodesPerGroup <= 0) return null
        val incompat = u32(sb, 96)
        val descriptorSize = if (incompat and 0x80L != 0L) {
            val declared = u16(sb, 254)
            if (declared in 32..64) declared else 32
        } else {
            32
        }
        val firstDataBlock = u32(sb, 20)
        val tableOffset = (firstDataBlock + 1) * blockSize
        return Geometry(blockSize, inodeSize, inodesPerGroup, descriptorSize) { group ->
            val desc = ByteArray(descriptorSize)
            if (readFully(tableOffset + group * descriptorSize, desc) < descriptorSize) {
                -1L
            } else {
                val lo = u32(desc, 8)
                val hi = if (descriptorSize >= 44) u32(desc, 40) else 0L
                (lo or (hi shl 32)) * blockSize
            }
        }
    }

    /** True when [path] resolves to an existing inode (file, dir or link). */
    fun exists(path: String): Boolean = resolve(path) != null

    /** Entry names of the directory at [path] (root when blank), or null if unreadable. */
    fun listDirectory(path: String): List<String>? {
        val inode = resolve(path) ?: return null
        if (!isDirectory(inode.mode)) return null
        return readDirectory(inode)?.map { it.name }
    }

    /**
     * Reads a regular file, capped at [maxBytes]. Returns null when the
     * path does not exist, is not a regular file, uses indirect blocks,
     * or the image metadata is corrupt.
     */
    fun readFile(path: String, maxBytes: Long): ByteArray? {
        val inode = resolve(path) ?: return null
        if (!isRegularFile(inode.mode)) return null
        return readFileData(inode, maxBytes)
    }

    // ------------------------------------------------------------------ paths

    private fun resolve(path: String): Inode? {
        val geometry = geometry() ?: return null
        var components = ArrayDeque(path.split('/').filter { it.isNotEmpty() })
        var dirStack = mutableListOf(inodeAt(ROOT_INODE, geometry) ?: return null)
        var symlinksFollowed = 0
        while (components.isNotEmpty()) {
            val component = components.removeFirst()
            when (component) {
                "." -> continue
                ".." -> {
                    if (dirStack.size > 1) dirStack.removeAt(dirStack.lastIndex)
                    continue
                }
            }
            val currentDir = dirStack.last()
            if (!isDirectory(currentDir.mode)) return null
            val entries = readDirectory(currentDir) ?: return null
            val entry = entries.firstOrNull { it.name == component } ?: return null
            val target = inodeAt(entry.inode, geometry) ?: return null
            when {
                isSymlink(target.mode) -> {
                    if (++symlinksFollowed > MAX_SYMLINKS) return null
                    val linkTarget = readSymlinkTarget(target, geometry) ?: return null
                    val targetComponents = linkTarget.split('/').filter { it.isNotEmpty() }
                    if (linkTarget.startsWith("/")) {
                        dirStack = mutableListOf(dirStack.first())
                    }
                    val merged = ArrayDeque<String>()
                    merged.addAll(targetComponents)
                    merged.addAll(components)
                    components = merged
                }
                isDirectory(target.mode) -> dirStack.add(target)
                else -> {
                    if (components.isNotEmpty()) return null
                    return target
                }
            }
        }
        return dirStack.lastOrNull()
    }

    private fun readSymlinkTarget(inode: Inode, geometry: Geometry): String? {
        // Fast symlink: target text stored in the 60-byte i_block field.
        if ((inode.flags and EXTENTS_FLAG) == 0 && inode.size in 1..60) {
            return String(inode.blockField, 0, inode.size.toInt(), Charsets.UTF_8)
        }
        val data = readFileData(inode, 4096) ?: return null
        return String(data, Charsets.UTF_8)
    }

    // ------------------------------------------------------------- directories

    private fun readDirectory(dir: Inode): List<DirEntry>? {
        val geometry = geometry() ?: return null
        if (dir.size > MAX_DIRECTORY_BYTES) return null
        val data = readFileData(dir, MAX_DIRECTORY_BYTES) ?: return null
        val entries = mutableListOf<DirEntry>()
        var offset = 0
        while (offset + 8 <= data.size) {
            val childInode = u32(data, offset)
            val recLen = u16(data, offset + 4)
            val nameLen = data[offset + 6].toInt() and 0xFF
            val fileType = data[offset + 7].toInt() and 0xFF
            if (recLen < 8 || recLen % 4 != 0 || offset + recLen > data.size + geometry.blockSize) break
            if (childInode != 0L && offset + 8 + nameLen <= data.size) {
                val name = String(data, offset + 8, nameLen, Charsets.UTF_8)
                if (name.isNotEmpty()) entries += DirEntry(name, childInode, fileType)
            }
            offset += recLen
        }
        return entries
    }

    // ------------------------------------------------------------------ inodes

    private fun inodeAt(number: Long, geometry: Geometry): Inode? {
        if (number <= 0) return null
        val group = (number - 1) / geometry.inodesPerGroup
        val index = (number - 1) % geometry.inodesPerGroup
        val tableOffset = geometry.inodeTableOffset(group)
        if (tableOffset < 0) return null
        val raw = ByteArray(minOf(geometry.inodeSize, 1024))
        if (readFully(tableOffset + index * geometry.inodeSize, raw) < raw.size) return null
        val mode = u16(raw, 0)
        val sizeLo = u32(raw, 4)
        val isRegular = (mode and S_IFMT) == S_IFREG
        val sizeHigh = if (isRegular && raw.size >= 112) u32(raw, 108) else 0L
        val size = sizeLo or (sizeHigh shl 32)
        val flags = u32(raw, 32).toInt()
        val blockField = raw.copyOfRange(40, minOf(100, raw.size))
        return Inode(number, mode, size, flags, blockField)
    }

    private fun readFileData(inode: Inode, maxBytes: Long): ByteArray? {
        val geometry = geometry() ?: return null
        if ((inode.flags and EXTENTS_FLAG) == 0) return null // indirect blocks unsupported
        val wanted = minOf(inode.size, maxBytes)
        if (wanted < 0 || wanted > Int.MAX_VALUE) return null
        val out = ByteArray(wanted.toInt())
        if (wanted == 0L) return out
        val extents = collectExtents(inode.blockField, geometry) ?: return null
        val blockSize = geometry.blockSize.toLong()
        // The output position always equals the logical file position:
        // holes between extents stay zero-filled in [out].
        var pos = 0L
        for (extent in extents) {
            if (pos >= wanted) break
            val extentStart = extent.logicalStart * blockSize
            val extentEnd = extentStart + extent.lengthBlocks * blockSize
            if (extentEnd <= pos) continue
            pos = maxOf(pos, extentStart) // skip over any hole
            var cursor = pos
            while (cursor < minOf(extentEnd, wanted)) {
                val withinExtent = cursor - extentStart
                val physicalOffset = extent.physicalStart * blockSize + withinExtent
                val chunk = minOf(
                    blockSize - (withinExtent % blockSize),
                    minOf(extentEnd, wanted) - cursor
                ).toInt()
                val read = readInto(physicalOffset, out, cursor.toInt(), chunk)
                if (read < chunk) return null
                cursor += chunk
            }
            pos = cursor
        }
        return out
    }

    private data class Extent(val logicalStart: Long, val physicalStart: Long, val lengthBlocks: Long)

    private fun collectExtents(
        nodeBytes: ByteArray,
        geometry: Geometry,
        depthGuard: Int = 0
    ): List<Extent>? {
        if (depthGuard > 5) return null
        if (nodeBytes.size < 12) return null
        if (u16(nodeBytes, 0) != 0xF30A) return null
        val entries = u16(nodeBytes, 2)
        val depth = u16(nodeBytes, 6)
        if (entries > (nodeBytes.size - 12) / 12) return null
        val result = mutableListOf<Extent>()
        if (depth == 0) {
            for (i in 0 until entries) {
                val off = 12 + i * 12
                val logical = u32(nodeBytes, off)
                val length = u16(nodeBytes, off + 4).toLong()
                val physical = u32(nodeBytes, off + 8) or (u16(nodeBytes, off + 6).toLong() shl 32)
                if (length > 0) result += Extent(logical, physical, length)
            }
        } else {
            for (i in 0 until entries) {
                val off = 12 + i * 12
                val leaf = u32(nodeBytes, off + 4) or (u16(nodeBytes, off + 8).toLong() shl 32)
                val block = ByteArray(geometry.blockSize)
                if (readFully(leaf * geometry.blockSize, block) < block.size) return null
                val child = collectExtents(block, geometry, depthGuard + 1) ?: return null
                result += child
            }
        }
        return result.sortedBy { it.logicalStart }
    }

    // ------------------------------------------------------------------- misc

    private fun readInto(offset: Long, target: ByteArray, targetOff: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val read = source.readAt(offset + total, target, targetOff + total, len - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun readFully(offset: Long, target: ByteArray): Int {
        var total = 0
        while (total < target.size) {
            val read = source.readAt(offset + total, target, total, target.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun isRegularFile(mode: Int) = (mode and S_IFMT) == S_IFREG
    private fun isDirectory(mode: Int) = (mode and S_IFMT) == S_IFDIR
    private fun isSymlink(mode: Int) = (mode and S_IFMT) == S_IFLNK

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private companion object {
        const val ROOT_INODE = 2L
        const val S_IFMT = 0xF000
        const val S_IFREG = 0x8000
        const val S_IFDIR = 0x4000
        const val S_IFLNK = 0xA000
        const val EXTENTS_FLAG = 0x00080000
        const val MAX_DIRECTORY_BYTES = 16L * 1024 * 1024
        const val MAX_SYMLINKS = 8
    }
}
