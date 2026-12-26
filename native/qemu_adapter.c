/*
 * FireEmu QEMU embedding adapter (arm-softmmu, TCG).
 *
 * Links upstream QEMU into libfireemu_core.so and drives it in-process,
 * mirroring upstream system/main.c:
 *   - an adapter thread calls qemu_init(argc, argv) (which returns holding
 *     the BQL + replay mutex), registers the display listener, then
 *     releases both locks;
 *   - a second thread re-acquires them and runs qemu_main_loop(), then
 *     qemu_cleanup() — intentionally WITHOUT exit(), so the host Android
 *     process survives a guest shutdown.
 *
 * Honest limitations of this first adapter (see native/README.md):
 *   - Only machine "virt" is wired. Requesting anything else returns an
 *     ERROR instead of starting: upstream QEMU has no goldfish/ranchu or
 *     retail-SoC (Flame/Nexus 4) machine models.
 *   - One guest VM per process lifetime. After stop, the engine is DEAD;
 *     QEMU's global state cannot be re-created in-process.
 *   - qemu_init() can exit() the process on fatal option/hardware errors.
 *     The adapter pre-validates machine and file existence to avoid the
 *     common paths, but a residual risk remains and is documented.
 *   - Sparse system images are rejected with guidance (expand them in
 *     Firmware Manager first) instead of being silently misbooted.
 *   - Snapshot/save-state are not wired yet (reported unsupported).
 *
 * Every QEMU entry point used here was verified against upstream QEMU
 * 9.0.2 headers (sysemu/sysemu.h, sysemu/runstate.h, sysemu/replay.h,
 * qemu/main-loop.h, ui/console.h, ui/surface.h, ui/input.h).
 */

#include "qemu/osdep.h"

#include <pthread.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "fireemu_qemu.h"

#include "sysemu/sysemu.h"
#include "sysemu/runstate.h"
#include "sysemu/replay.h"
#include "qemu/main-loop.h"
#include "qemu-version.h" /* generated at build root (QEMU_VERSION) */
#include "ui/console.h"
#include "ui/surface.h"
#include "ui/input.h"
#include "qapi/qapi-types-ui.h"
#include "qapi/qapi-types-run-state.h"

/* ------------------------------------------------------------------ state */

typedef enum {
    FE_IDLE = 0,     /* never started */
    FE_STARTING,     /* init thread working */
    FE_RUNNING,      /* main loop running */
    FE_PAUSED,       /* vm_stop applied */
    FE_STOPPING,     /* shutdown requested, waiting for loop exit */
    FE_DEAD          /* loop exited; process restart required to run again */
} FeState;

static pthread_mutex_t fe_lock = PTHREAD_MUTEX_INITIALIZER;
/* fe_cond must use CLOCK_MONOTONIC: all timedwait deadlines below are
 * computed with clock_gettime(CLOCK_MONOTONIC). With the default
 * CLOCK_REALTIME cond, a monotonic abstime is far in the past and
 * pthread_cond_timedwait returns ETIMEDOUT immediately. */
static pthread_cond_t fe_cond;
static pthread_once_t fe_cond_once = PTHREAD_ONCE_INIT;
static void fe_cond_init(void)
{
    pthread_condattr_t attr;
    pthread_condattr_init(&attr);
    pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
    pthread_cond_init(&fe_cond, &attr);
    pthread_condattr_destroy(&attr);
}
static void fe_ensure_cond(void)
{
    pthread_once(&fe_cond_once, fe_cond_init);
}
static FeState fe_state = FE_IDLE;
static QemuConsole *fe_console;
static DisplayChangeListener fe_dcl;
static fireemu_qemu_frame_callback fe_frame_cb;
static void *fe_frame_ctx;

/* FPS measurement: atomic frame counter + windowed computation. */
static unsigned long fe_frames_total;
static double fe_fps_window_start_seconds;
static unsigned long fe_fps_window_base;
static bool fe_fps_window_started;
static pthread_mutex_t fe_fps_lock = PTHREAD_MUTEX_INITIALIZER;

/* Machine types the adapter actually wires up (device model included). */
static const char *const fe_supported_machines[] = {
    "virt",
    NULL,
};

static double now_seconds(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec / 1e9;
}

static FeState fe_get_state(void)
{
    FeState state;
    pthread_mutex_lock(&fe_lock);
    state = fe_state;
    pthread_mutex_unlock(&fe_lock);
    return state;
}

static void fe_set_state(FeState state)
{
    pthread_mutex_lock(&fe_lock);
    fe_state = state;
    pthread_cond_broadcast(&fe_cond);
    pthread_mutex_unlock(&fe_lock);
}

/* ------------------------------------------------------------ small utils */

static char *xstrdup(const char *s)
{
    return s ? strdup(s) : NULL;
}

static const char *base_name(const char *path)
{
    const char *slash = strrchr(path, '/');
    return slash ? slash + 1 : path;
}

static bool file_exists(const char *path)
{
    struct stat st;
    return path && stat(path, &st) == 0 && S_ISREG(st.st_mode);
}

/* Reads up to `len` bytes from `path` at `offset`; returns bytes read. */
static ssize_t read_at(const char *path, uint64_t offset, void *buf, size_t len)
{
    int fd = open(path, O_RDONLY);
    if (fd < 0) {
        return -1;
    }
    ssize_t done = 0;
    if (lseek(fd, offset, SEEK_SET) < 0) {
        close(fd);
        return -1;
    }
    while ((size_t)done < len) {
        ssize_t n = read(fd, (char *)buf + done, len - done);
        if (n <= 0) {
            break;
        }
        done += n;
    }
    close(fd);
    return done;
}

static uint32_t get_le32(const uint8_t *p)
{
    return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24);
}

/* Creates/truncates a sparse file of `size` bytes (disk image placeholder;
 * the guest formats it on first boot). No-op when the file already exists
 * with a non-zero size. */
static bool ensure_sparse_image(const char *path, uint64_t size)
{
    struct stat st;
    if (stat(path, &st) == 0 && st.st_size > 0) {
        return true;
    }
    int fd = open(path, O_CREAT | O_RDWR, 0644);
    if (fd < 0) {
        return false;
    }
    bool ok = ftruncate(fd, (off_t)size) == 0;
    close(fd);
    return ok;
}

static char *join_path(const char *dir, const char *name)
{
    size_t need = strlen(dir) + 1 + strlen(name) + 1;
    char *out = g_malloc(need);
    snprintf(out, need, "%s/%s", dir, name);
    return out;
}

/* -------------------------------------------------------- boot.img split */

/*
 * Splits an Android boot image into kernel/ramdisk temp files next to
 * `workDir`, and extracts the kernel command line. Returns false on any
 * inconsistency. Caller owns the returned strings (free with g_free) and
 * must delete temp files once QEMU has consumed them (after qemu_init).
 */
typedef struct {
    char *kernel_path;   /* temp file with raw kernel bytes */
    char *ramdisk_path;  /* temp file or NULL when ramdisk_size == 0 */
    char *cmdline;       /* may be NULL */
} BootSplit;

static bool split_boot_image(const char *boot_path, const char *work_dir,
                             BootSplit *out)
{
    memset(out, 0, sizeof(*out));
    uint8_t header[1664];
    if (read_at(boot_path, 0, header, sizeof(header)) < 48) {
        return false;
    }
    if (memcmp(header, "ANDROID!", 8) != 0) {
        return false;
    }
    uint32_t kernel_size = get_le32(header + 8);
    uint32_t ramdisk_size = get_le32(header + 16);
    uint32_t page_size = get_le32(header + 36);
    if (page_size == 0 || (page_size & (page_size - 1)) != 0 || page_size > 65536) {
        return false;
    }
    uint64_t kernel_off = page_size;
    uint64_t ramdisk_off = kernel_off +
        ((uint64_t)kernel_size + page_size - 1) / page_size * page_size;

    struct stat st;
    if (stat(boot_path, &st) != 0 ||
        st.st_size < (off_t)(ramdisk_off + ramdisk_size)) {
        return false;
    }

    out->kernel_path = join_path(work_dir, "fireemu-kernel.tmp");
    int fd = open(out->kernel_path, O_CREAT | O_WRONLY | O_TRUNC, 0644);
    if (fd < 0) {
        return false;
    }
    bool ok = true;
    {
        int src = open(boot_path, O_RDONLY);
        if (src < 0) {
            ok = false;
        } else {
            if (lseek(src, kernel_off, SEEK_SET) < 0) {
                ok = false;
            }
            uint64_t remaining = kernel_size;
            uint8_t buf[8192];
            while (ok && remaining > 0) {
                size_t chunk = remaining > sizeof(buf) ? sizeof(buf) : (size_t)remaining;
                ssize_t n = read(src, buf, chunk);
                if (n <= 0) {
                    ok = false;
                    break;
                }
                if (write(fd, buf, n) != n) {
                    ok = false;
                    break;
                }
                remaining -= n;
            }
            close(src);
        }
    }
    close(fd);
    if (!ok) {
        return false;
    }

    if (ramdisk_size > 0) {
        out->ramdisk_path = join_path(work_dir, "fireemu-ramdisk.tmp");
        int rfd = open(out->ramdisk_path, O_CREAT | O_WRONLY | O_TRUNC, 0644);
        if (rfd < 0) {
            return false;
        }
        ok = true;
        int src = open(boot_path, O_RDONLY);
        if (src < 0 || lseek(src, ramdisk_off, SEEK_SET) < 0) {
            ok = false;
        } else {
            uint64_t remaining = ramdisk_size;
            uint8_t buf[8192];
            while (ok && remaining > 0) {
                size_t chunk = remaining > sizeof(buf) ? sizeof(buf) : (size_t)remaining;
                ssize_t n = read(src, buf, chunk);
                if (n <= 0) {
                    ok = false;
                    break;
                }
                if (write(rfd, buf, n) != n) {
                    ok = false;
                    break;
                }
                remaining -= n;
            }
            close(src);
        }
        close(rfd);
        if (!ok) {
            return false;
        }
    }

    /* cmdline at offset 64 (512 bytes), extra_cmdline at 608 (1024 bytes). */
    char cmd[512 + 1];
    memcpy(cmd, header + 64, 512);
    cmd[512] = '\0';
    if (strlen(cmd) > 0) {
        out->cmdline = xstrdup(cmd);
    }
    return true;
}

static void boot_split_free(BootSplit *split, bool delete_files)
{
    if (split->kernel_path) {
        if (delete_files) {
            unlink(split->kernel_path);
        }
        g_free(split->kernel_path);
    }
    if (split->ramdisk_path) {
        if (delete_files) {
            unlink(split->ramdisk_path);
        }
        g_free(split->ramdisk_path);
    }
    g_free(split->cmdline);
    memset(split, 0, sizeof(*split));
}

/* ------------------------------------------------------- display listener */

static void fe_dpy_refresh(DisplayChangeListener *dcl)
{
    (void)dcl;
    /* Guest-driven updates arrive via dpy_gfx_update; nothing to poll. */
}

/* Current guest surface, updated by dpy_gfx_switch. Only ever touched
 * inside display callbacks (which QEMU invokes with the BQL held), so
 * no extra synchronisation is needed. */
static DisplaySurface *fe_surface;

static void fe_push_frame(DisplaySurface *surface)
{
    if (fe_frame_cb && surface) {
        fe_frame_cb(fe_frame_ctx,
                    surface_data(surface),
                    surface_width(surface),
                    surface_height(surface),
                    surface_stride(surface),
                    surface_bits_per_pixel(surface));
    }
}

static void fe_dpy_gfx_update(DisplayChangeListener *dcl,
                              int x, int y, int w, int h)
{
    (void)dcl;
    (void)x;
    (void)y;
    (void)w;
    (void)h;
    __atomic_add_fetch(&fe_frames_total, 1, __ATOMIC_RELAXED);
    fe_push_frame(fe_surface);
}

static void fe_dpy_gfx_switch(DisplayChangeListener *dcl,
                              DisplaySurface *new_surface)
{
    (void)dcl;
    fe_surface = new_surface;
    fe_push_frame(fe_surface);
}

static const DisplayChangeListenerOps fe_dcl_ops = {
    .dpy_refresh = fe_dpy_refresh,
    .dpy_gfx_update = fe_dpy_gfx_update,
    .dpy_gfx_switch = fe_dpy_gfx_switch,
    .dpy_gfx_check_format = NULL,
};


/* ------------------------------------------------------------ engine main */

typedef struct {
    int argc;
    char **argv;          /* owned strings; freed by loop thread at exit */
    BootSplit split;      /* temp files deleted by init thread post-init */
} EngineConfig;

static void *engine_thread(void *opaque)
{
    EngineConfig *cfg = opaque;
    /* Mirror upstream system/main.c on ONE thread: qemu_init leaves the
     * BQL held by this thread (bql_lock_impl asserts if re-locked), so
     * registration, the main loop and cleanup must all run here --
     * handing BQL ownership to a second thread aborts (134) or stalls. */
    qemu_init(cfg->argc, cfg->argv);

    /* Register the display listener before the main loop starts. */
    fe_console = qemu_console_lookup_by_index(0);
    if (fe_console) {
        memset(&fe_dcl, 0, sizeof(fe_dcl));
        fe_dcl.ops = &fe_dcl_ops;
        fe_dcl.con = fe_console;
        if (!bql_locked()) {
            bql_lock();
            register_displaychangelistener(&fe_dcl);
            bql_unlock();
        } else {
            register_displaychangelistener(&fe_dcl);
        }
    }

    /* QEMU consumed kernel/ramdisk files during init; remove temps. */
    if (cfg->split.kernel_path) {
        unlink(cfg->split.kernel_path);
    }
    if (cfg->split.ramdisk_path) {
        unlink(cfg->split.ramdisk_path);
    }
    g_free(cfg->split.kernel_path);
    g_free(cfg->split.ramdisk_path);
    cfg->split.kernel_path = NULL;
    cfg->split.ramdisk_path = NULL;

    fe_set_state(FE_RUNNING);

    int status = qemu_main_loop();
    if (fe_console) {
        unregister_displaychangelistener(&fe_dcl);
    }
    qemu_cleanup(status);

    for (int i = 0; i < cfg->argc; i++) {
        g_free(cfg->argv[i]);
    }
    g_free(cfg->argv);
    boot_split_free(&cfg->split, true);
    g_free(cfg);

    fe_set_state(FE_DEAD);
    return NULL;
}

/* ------------------------------------------------------------- public API */

const char *fireemu_qemu_version(void)
{
    return "fireemu-core-qemu-" QEMU_VERSION;
}

const char *const *fireemu_qemu_supported_machines(void)
{
    return fe_supported_machines;
}

bool fireemu_qemu_supports_save_states(void)
{
    return false;
}

bool fireemu_qemu_supports_snapshots(void)
{
    return false;
}

static bool machine_supported(const char *machine)
{
    if (!machine) {
        return false;
    }
    for (int i = 0; fe_supported_machines[i]; i++) {
        if (strcmp(machine, fe_supported_machines[i]) == 0) {
            return true;
        }
    }
    return false;
}

const char *fireemu_qemu_start(const char *firmwareCsv,
                               const char *sdcardPath,
                               const char *userdataPath,
                               const char *machine,
                               int width, int height,
                               int ramMb, int cpuCores)
{
    fe_ensure_cond();
    static __thread char logbuf[2048];
    (void)width;
    (void)height;

    FeState current = fe_get_state();
    if (current == FE_DEAD) {
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:A guest already ran and stopped in this process. QEMU "
                 "state cannot be re-created in-process; restart FireEmu to "
                 "run another guest.");
        return logbuf;
    }
    if (current != FE_IDLE) {
        snprintf(logbuf, sizeof(logbuf), "ERROR:Emulation engine is busy.");
        return logbuf;
    }
    if (!machine_supported(machine)) {
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:Machine '%s' is not available in this build. Supported: virt. "
                 "Retail-device and goldfish/ranchu machine models are not part of "
                 "upstream QEMU; see native/README.md.",
                 machine ? machine : "(null)");
        return logbuf;
    }
    if (!sdcardPath || !userdataPath) {
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:Missing sdcard/userdata directories.");
        return logbuf;
    }

    int cores = cpuCores < 1 ? 1 : (cpuCores > 8 ? 8 : cpuCores);
    int ram = ramMb < 128 ? 128 : (ramMb > 8192 ? 8192 : ramMb);

    /* ---- classify firmware files ---- */
    char *kernel_file = NULL;     /* boot.img or raw kernel path */
    char *system_file = NULL;
    char *userdata_file = NULL;
    bool kernel_is_boot_image = false;
    char *csv_copy = xstrdup(firmwareCsv ? firmwareCsv : "");
    char *saveptr = NULL;
    for (char *tok = strtok_r(csv_copy, ";", &saveptr); tok;
         tok = strtok_r(NULL, ";", &saveptr)) {
        while (*tok == ' ') {
            tok++;
        }
        if (*tok == '\0' || !file_exists(tok)) {
            continue;
        }
        uint8_t head[40];
        ssize_t got = read_at(tok, 0, head, sizeof(head));
        const char *base = base_name(tok);
        bool is_sparse = got >= 4 &&
            head[0] == 0x3A && head[1] == 0xFF && head[2] == 0x26 && head[3] == 0xED;
        if (is_sparse) {
            if (strstr(base, "system")) {
                g_free(csv_copy);
                snprintf(logbuf, sizeof(logbuf),
                         "ERROR:System image '%s' is in Android sparse format. "
                         "Export the expanded image in Firmware Manager "
                         "(Export expanded image) and boot from that file.",
                         base);
                return logbuf;
            }
            continue;
        }
        bool is_boot = got >= 8 && memcmp(head, "ANDROID!", 8) == 0;
        bool is_zimage = got >= 40 &&
            head[36] == 0x18 && head[37] == 0x28 && head[38] == 0x6F && head[39] == 0x01;
        if ((is_boot || is_zimage) && !kernel_file) {
            kernel_file = xstrdup(tok);
            kernel_is_boot_image = is_boot;
        } else if (strstr(base, "userdata") || strstr(base, "user")) {
            if (!userdata_file) {
                userdata_file = xstrdup(tok);
            }
        } else if (strstr(base, "system")) {
            if (!system_file) {
                system_file = xstrdup(tok);
            }
        }
        /* Anything else (dtb, recovery, ...) is ignored for now. */
    }
    g_free(csv_copy);

    if (!kernel_file) {
        g_free(system_file);
        g_free(userdata_file);
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:No boot image or ARM kernel found in the firmware set. "
                 "A bootable set needs boot.img (or a raw zImage) plus a system image.");
        return logbuf;
    }

    /* ---- prepare writable images ---- */
    char *userdata_img = userdata_file
        ? xstrdup(userdata_file)
        : join_path(userdataPath, "userdata.img");
    char *sdcard_img = join_path(sdcardPath, "sdcard.img");
    if (!userdata_file && !ensure_sparse_image(userdata_img, 2ULL * 1024 * 1024 * 1024)) {
        g_free(kernel_file); g_free(system_file); g_free(userdata_file);
        g_free(userdata_img); g_free(sdcard_img);
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:Could not create userdata image in %s.", userdataPath);
        return logbuf;
    }
    if (!ensure_sparse_image(sdcard_img, 4ULL * 1024 * 1024 * 1024)) {
        g_free(kernel_file); g_free(system_file); g_free(userdata_file);
        g_free(userdata_img); g_free(sdcard_img);
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:Could not create SD-card image in %s.", sdcardPath);
        return logbuf;
    }

    /* ---- kernel/ramdisk handling ---- */
    BootSplit split;
    memset(&split, 0, sizeof(split));
    const char *kernel_arg;
    const char *ramdisk_arg = NULL;
    const char *cmdline_arg = NULL;
    if (kernel_is_boot_image) {
        if (!split_boot_image(kernel_file, userdataPath, &split)) {
            g_free(kernel_file); g_free(system_file); g_free(userdata_file);
            g_free(userdata_img); g_free(sdcard_img);
            snprintf(logbuf, sizeof(logbuf),
                     "ERROR:Boot image '%s' could not be split into kernel/ramdisk "
                     "(corrupt or unsupported layout).", base_name(kernel_file));
            return logbuf;
        }
        kernel_arg = split.kernel_path;
        ramdisk_arg = split.ramdisk_path;
        cmdline_arg = split.cmdline;
    } else {
        kernel_arg = kernel_file;
    }

    /* ---- build argv ---- */
    EngineConfig *cfg = g_new0(EngineConfig, 1);
    cfg->split = split;
    char **argv = NULL;
    int argc = 0;
#define PUSH(s) do { argv = g_renew(char *, argv, argc + 1); argv[argc++] = xstrdup(s); } while (0)
#define PUSHF(...) do { char tmp_[1024]; snprintf(tmp_, sizeof(tmp_), __VA_ARGS__); \
                        argv = g_renew(char *, argv, argc + 1); argv[argc++] = xstrdup(tmp_); } while (0)
    PUSH("qemu-system-arm");
    PUSH("-machine");
    if (strcmp(machine, "virt") == 0) {
        /* 32-bit guests (our smoke kernel, and Firefox OS kernels)
         * cannot address the PCIe ECAM/MMIO windows that QEMU's
         * virt machine places above 4GB when highmem=on (the QEMU
         * >= 7.1 default). highmem=off keeps ECAM at 0x3f000000 and
         * the MMIO window at 0x10000000, inside the low 4GB. */
        PUSH("virt,highmem=off");
    } else {
        PUSH(machine);
    }
    /* Embedded QEMU has no installed datadir (no pc-bios/ roms), so
     * option-ROM loads (e.g. efi-virtio.rom) fail fatally during device
     * realize. Allow the host to point QEMU at a roms directory.
     * TODO: replace env with a proper start-config parameter. */
    {
        const char *data_dir = getenv("FIREEMU_QEMU_DATA_DIR");
        if (data_dir && data_dir[0]) {
            PUSH("-L"); PUSH(data_dir);
        }
    }
    PUSH("-cpu"); PUSH("cortex-a15");
    PUSH("-m"); PUSHF("%d", ram);
    PUSH("-smp"); PUSHF("%d", cores);
    PUSH("-accel"); PUSH(cores > 1 ? "tcg,thread=multi" : "tcg");
    PUSH("-kernel"); PUSH(kernel_arg);
    if (ramdisk_arg) { PUSH("-initrd"); PUSH(ramdisk_arg); }
    if (cmdline_arg && cmdline_arg[0]) { PUSH("-append"); PUSH(cmdline_arg); }
    if (system_file) {
        PUSH("-drive"); PUSHF("file=%s,format=raw,if=none,id=hd-system,snapshot=on", system_file);
        PUSH("-device"); PUSH("virtio-blk-device,drive=hd-system");
    }
    PUSH("-drive"); PUSHF("file=%s,format=raw,if=none,id=hd-userdata%s",
                          userdata_img, userdata_file ? ",snapshot=on" : "");
    PUSH("-device"); PUSH("virtio-blk-device,drive=hd-userdata");
    PUSH("-drive"); PUSHF("file=%s,format=raw,if=none,id=hd-sdcard", sdcard_img);
    PUSH("-device"); PUSH("virtio-blk-device,drive=hd-sdcard");
    /* Display: give the guest a real GPU so QEMU creates a graphical
     * console surface for the frame-callback/input path to bind to,
     * even headless. A guest still needs its own virtio-gpu driver to
     * draw anything; until then no frames are produced (honestly). */
    PUSH("-device"); PUSH("virtio-gpu-pci");
    /* Input: virtio keyboard + tablet devices so the console input
     * path (touch/keyboard injection) has real guest-visible
     * endpoints, instead of events going to a display with no
     * handler. (NB: "virtio-input-pci" itself is abstract in QEMU
     * and must not be instantiated directly.) */
    PUSH("-device"); PUSH("virtio-keyboard-pci");
    PUSH("-device"); PUSH("virtio-tablet-pci");
    /* Network: user-mode NAT (slirp is built into both the host smoke
     * core and the Android cross-build). Guests need a virtio-net
     * driver to use it. */
    PUSH("-netdev"); PUSH("user,id=net0");
    PUSH("-device"); PUSH("virtio-net-pci,netdev=net0");
    /* Audio: HDA controller on the "none" audiodev backend (an
     * embedded library must not grab host audio devices). Guests
     * need an HDA driver to produce sound. */
    PUSH("-audiodev"); PUSH("none,id=audio0");
    PUSH("-device"); PUSH("intel-hda");
    PUSH("-device"); PUSH("hda-duplex,audiodev=audio0");
    PUSH("-display"); PUSH("none");
    PUSH("-no-reboot");
    PUSH("-serial"); PUSHF("file:%s/qemu-serial.log", userdataPath);
#undef PUSH
#undef PUSHF
    /* g_renew may move the array; PushF above used it while building. */
    cfg->argc = argc;
    cfg->argv = argv;

    g_free(kernel_file);
    g_free(system_file);
    g_free(userdata_file);
    g_free(userdata_img);
    g_free(sdcard_img);

    fe_set_state(FE_STARTING);
    pthread_t init_thread;
    if (pthread_create(&init_thread, NULL, engine_thread, cfg) != 0) {
        /* free config (threads never started) */
        for (int i = 0; i < cfg->argc; i++) {
            g_free(cfg->argv[i]);
        }
        g_free(cfg->argv);
        boot_split_free(&cfg->split, true);
        g_free(cfg);
        fe_set_state(FE_IDLE);
        snprintf(logbuf, sizeof(logbuf), "ERROR:Could not create emulation thread.");
        return logbuf;
    }
    pthread_detach(init_thread);

    /* Wait until RUNNING (or DEAD/timeout). */
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += 60; /* embedded init incl. device realize can be slow */
    pthread_mutex_lock(&fe_lock);
    while (fe_state == FE_STARTING) {
        if (pthread_cond_timedwait(&fe_cond, &fe_lock, &deadline) != 0) {
            break;
        }
    }
    FeState result_state = fe_state;
    pthread_mutex_unlock(&fe_lock);

    if (result_state == FE_RUNNING) {
        snprintf(logbuf, sizeof(logbuf),
                 "OK:Guest started (machine=%s, ram=%dMiB, cores=%d, TCG).",
                 machine, ram, cores);
    } else {
        snprintf(logbuf, sizeof(logbuf),
                 "ERROR:Guest engine did not reach running state (state=%d). "
                 "See the serial log in the device folder for details.",
                 (int)result_state);
    }
    return logbuf;
}

bool fireemu_qemu_pause(void)
{
    pthread_mutex_lock(&fe_lock);
    if (fe_state != FE_RUNNING) {
        pthread_mutex_unlock(&fe_lock);
        return false;
    }
    fe_state = FE_PAUSED;
    pthread_cond_broadcast(&fe_cond);
    pthread_mutex_unlock(&fe_lock);

    bql_lock();
    vm_stop(RUN_STATE_PAUSED);
    bql_unlock();
    return true;
}

bool fireemu_qemu_resume(void)
{
    pthread_mutex_lock(&fe_lock);
    if (fe_state != FE_PAUSED) {
        pthread_mutex_unlock(&fe_lock);
        return false;
    }
    fe_state = FE_RUNNING;
    pthread_cond_broadcast(&fe_cond);
    pthread_mutex_unlock(&fe_lock);

    bql_lock();
    vm_start();
    bql_unlock();
    return true;
}

bool fireemu_qemu_stop(void)
{
    pthread_mutex_lock(&fe_lock);
    if (fe_state != FE_RUNNING && fe_state != FE_PAUSED) {
        pthread_mutex_unlock(&fe_lock);
        return false;
    }
    fe_state = FE_STOPPING;
    pthread_mutex_unlock(&fe_lock);

    bql_lock();
    qemu_system_shutdown_request(SHUTDOWN_CAUSE_HOST_QMP_QUIT);
    bql_unlock();

    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += 15;
    pthread_mutex_lock(&fe_lock);
    while (fe_state != FE_DEAD) {
        if (pthread_cond_timedwait(&fe_cond, &fe_lock, &deadline) != 0) {
            break;
        }
    }
    bool dead = fe_state == FE_DEAD;
    pthread_mutex_unlock(&fe_lock);
    return dead;
}

bool fireemu_qemu_snapshot(const char *outputPath)
{
    (void)outputPath;
    return false; /* Not wired yet; see native/README.md. */
}

bool fireemu_qemu_save_state(const char *outputPath)
{
    (void)outputPath;
    return false; /* Not wired yet; see native/README.md. */
}

bool fireemu_qemu_restore_state(const char *inputPath)
{
    (void)inputPath;
    return false; /* Not wired yet; see native/README.md. */
}

double fireemu_qemu_get_fps(void)
{
    if (fe_get_state() != FE_RUNNING && fe_get_state() != FE_PAUSED) {
        return -1.0;
    }
    double now = now_seconds();
    unsigned long total = __atomic_load_n(&fe_frames_total, __ATOMIC_RELAXED);
    pthread_mutex_lock(&fe_fps_lock);
    if (!fe_fps_window_started) {
        fe_fps_window_started = true;
        fe_fps_window_start_seconds = now;
        fe_fps_window_base = total;
        pthread_mutex_unlock(&fe_fps_lock);
        return -1.0; /* no full window measured yet */
    }
    double elapsed = now - fe_fps_window_start_seconds;
    double fps = -1.0;
    if (elapsed >= 1.0) {
        fps = (double)(total - fe_fps_window_base) / elapsed;
        fe_fps_window_base = total;
        fe_fps_window_start_seconds = now;
    }
    pthread_mutex_unlock(&fe_fps_lock);
    return fps;
}

void fireemu_qemu_set_frame_callback(fireemu_qemu_frame_callback cb, void *ctx)
{
    fe_frame_cb = cb;
    fe_frame_ctx = ctx;
}

bool fireemu_qemu_send_pointer(int xAbs, int yAbs, bool down)
{
    FeState state = fe_get_state();
    if (state != FE_RUNNING && state != FE_PAUSED) {
        return false;
    }
    QemuConsole *con = fe_console;
    if (!con) {
        return false;
    }
    if (xAbs < 0) xAbs = 0;
    if (xAbs > 0x7FFF) xAbs = 0x7FFF;
    if (yAbs < 0) yAbs = 0;
    if (yAbs > 0x7FFF) yAbs = 0x7FFF;

    bql_lock();
    /* QEMU 9.0 QAPI unions box payloads in *Wrapper structs. */
    InputMoveEvent move_x = { .axis = INPUT_AXIS_X, .value = xAbs };
    InputEvent evt = { .type = INPUT_EVENT_KIND_ABS, .u.abs.data = &move_x };
    qemu_input_event_send(con, &evt);
    InputMoveEvent move_y = { .axis = INPUT_AXIS_Y, .value = yAbs };
    evt.u.abs.data = &move_y;
    qemu_input_event_send(con, &evt);
    qemu_input_queue_btn(con, INPUT_BUTTON_LEFT, down);
    qemu_input_event_sync();
    bql_unlock();
    return true;
}

bool fireemu_qemu_send_key(int qKeyCode, bool down)
{
    FeState state = fe_get_state();
    if (state != FE_RUNNING && state != FE_PAUSED) {
        return false;
    }
    QemuConsole *con = fe_console;
    if (!con) {
        return false;
    }
    bql_lock();
    qemu_input_event_send_key_qcode(con, (QKeyCode)qKeyCode, down);
    qemu_input_event_sync();
    bql_unlock();
    return true;
}
