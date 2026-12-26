package com.fireemu.data

import android.content.Context
import java.io.File

/**
 * Extracts the QEMU data files bundled under `assets/qemu-data/` (option
 * ROMs such as `efi-virtio.rom`) into the app's private files directory
 * and returns that directory.
 *
 * The linked QEMU core is built without a system install prefix, so at
 * runtime it cannot find ROM files under `/usr/share/qemu` (which does
 * not exist on Android anyway). The adapter accepts the directory via
 * the `FIREEMU_QEMU_DATA_DIR` environment variable (bridge:
 * `nativeSetQemuDataDir`) and passes it to QEMU as `-L`. This matters
 * beyond finding files: when a required ROM is missing, QEMU device
 * realise calls `exit(1)` in-process, which would kill the host app.
 *
 * Extraction is idempotent: files that already exist with a non-zero
 * size are kept. The bundled set is intentionally minimal (the ROMs
 * the `virt` machine touches); add files under `assets/qemu-data/` to
 * extend it — no code change needed.
 */
object QemuRuntimeFiles {

    private const val ASSET_DIR = "qemu-data"
    private const val TARGET_DIR = "qemu-data"

    /** Returns the extracted QEMU data directory, creating it if needed. */
    fun ensureDataDir(context: Context): File {
        val dir = File(context.filesDir, TARGET_DIR)
        dir.mkdirs()
        val names = try {
            context.assets.list(ASSET_DIR)
        } catch (error: Exception) {
            null
        }
        if (names != null) {
            for (name in names) {
                val out = File(dir, name)
                if (out.isFile && out.length() > 0L) continue
                try {
                    context.assets.open("$ASSET_DIR/$name").use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (error: Exception) {
                    // A missing optional ROM must not crash the app before
                    // the guest even starts; the core reports what it needs.
                    out.delete()
                }
            }
        }
        return dir
    }
}
