/*
 * FireEmu <-> QEMU adapter contract.
 *
 * This header is FireEmu's own interface between the JNI bridge
 * (fireemu_core.cpp) and the QEMU embedding adapter (native/qemu_adapter.c).
 * It is checked in, not generated: the function set mirrors the JNI entry
 * points of com.fireemu.core.emu.NativeCore. The adapter implementation is
 * only compiled in linked builds (-DFIREEMU_WITH_QEMU=ON); the default
 * build uses the honest stub in fireemu_core.cpp and never includes this
 * file's implementation.
 *
 * The adapter embeds upstream QEMU (arm-softmmu, TCG) in-process:
 * qemu_init() + qemu_main_loop() driven from adapter-owned threads,
 * mirroring upstream system/main.c. Only machine models listed by
 * fireemu_qemu_supported_machines() are wired up; requesting any other
 * machine makes fireemu_qemu_start() return an "ERROR:..." string instead
 * of starting (or crashing inside QEMU's option parsing).
 */
#ifndef FIREEMU_QEMU_H
#define FIREEMU_QEMU_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Human-readable engine identification, e.g. "fireemu-core-qemu 9.0.0". */
const char *fireemu_qemu_version(void);

/* NULL-terminated list of machine names the adapter can drive.
 * The array and strings are statically owned; do not free. */
const char *const *fireemu_qemu_supported_machines(void);

/* Capability probes. Snapshot/save-state support is reported honestly:
 * false until the monitor-command transport is wired (see native/README.md). */
bool fireemu_qemu_supports_save_states(void);
bool fireemu_qemu_supports_snapshots(void);

/*
 * Starts a guest. Returns a human-readable log string:
 *   "OK:..."        guest engine started (result is a thread-local buffer;
 *                   copy it before the next adapter call)
 *   "ERROR:..."     guest was NOT started, with the reason
 *
 * firmwareCsv: ';'-separated paths classified by the adapter as boot image
 * (ANDROID! magic -> kernel/ramdisk split), raw kernel (zImage), system
 * image (ext4) or userdata image (ext4). Android sparse images are
 * rejected with guidance (expand them in Firmware Manager first) rather
 * than silently misbooted.
 * sdcardPath/userdataPath: app-owned directories; adapter-created disk
 * images (userdata.img / sdcard.img) live inside them and persist.
 * machine: QEMU machine type, must be in fireemu_qemu_supported_machines().
 * width/height: requested guest display size (advisory; the guest machine
 * picks the real mode — frames are delivered at whatever size arrives).
 * ramMb/cpuCores: guest -m / -smp values (clamped to sane bounds).
 */
const char *fireemu_qemu_start(const char *firmwareCsv,
                               const char *sdcardPath,
                               const char *userdataPath,
                               const char *machine,
                               int width, int height,
                               int ramMb, int cpuCores);

/* Pause/resume/stop the running guest. Return false when no guest is in
 * the required state. After a successful stop the engine is DEAD for the
 * rest of the process lifetime (QEMU global state cannot be re-created
 * in-process); a new start then returns an ERROR explaining that the
 * process must be restarted. */
bool fireemu_qemu_pause(void);
bool fireemu_qemu_resume(void);
bool fireemu_qemu_stop(void);

/* Snapshot / save-state / restore. Currently always false (unsupported) —
 * see fireemu_qemu_supports_*. */
bool fireemu_qemu_snapshot(const char *outputPath);
bool fireemu_qemu_save_state(const char *outputPath);
bool fireemu_qemu_restore_state(const char *inputPath);

/* Measured frames-per-second over the last window, or -1 when no guest
 * is producing frames. Never fabricated. */
double fireemu_qemu_get_fps(void);

/*
 * Frame delivery hook (host side). The adapter invokes the callback from
 * the QEMU display path (with the big QEMU lock held — copy the pixels,
 * do not block): pixels are packed rows, `stride` bytes apart, `bpp`
 * bits per pixel (32 for the usual guest framebuffers). Passing NULL
 * unregisters. JNI/Kotlin plumbing that forwards these frames to an
 * Android Surface is layered on top in fireemu_core.cpp builds that
 * register a callback.
 */
typedef void (*fireemu_qemu_frame_callback)(void *ctx,
                                            const uint8_t *pixels,
                                            int width, int height,
                                            int stride, int bpp);
void fireemu_qemu_set_frame_callback(fireemu_qemu_frame_callback cb, void *ctx);

/*
 * Input injection (host -> guest), values in QEMU's absolute coordinate
 * space (0..0x7FFF) for pointer axes; key is a QKeyCode value.
 * Return false when no guest is running.
 */
bool fireemu_qemu_send_pointer(int xAbs, int yAbs, bool down);
bool fireemu_qemu_send_key(int qKeyCode, bool down);

#ifdef __cplusplus
}
#endif

#endif /* FIREEMU_QEMU_H */
