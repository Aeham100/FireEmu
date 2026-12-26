/*
 * Host-side smoke driver for the FireEmu QEMU adapter.
 *
 * Links native/qemu_adapter.c against a host-built QEMU arm-softmmu and
 * drives the public contract exactly like the JNI bridge would:
 *   start (boot.img-wrapped freestanding ELF kernel on machine "virt")
 *   -> guest writes FIREEMU_SMOKE_OK to its serial port
 *   -> pause/resume state checks
 *   -> stop must reach the DEAD state
 *   -> a second start must be refused (one VM per process lifetime)
 *
 * Usage: adapter_smoke <boot.img> <workdir>
 * Exit code 0 iff every required check passes. Anything printed with a
 * "note:" prefix is informational only (e.g. pointer/key state when
 * running headless with -display none, where QEMU may have no console).
 *
 * This validates the embedding on a host build; it does NOT prove the
 * Android NDK cross-link (see native/build-qemu.sh). The same driver
 * is also cross-linked statically for aarch64-linux-android and run
 * under qemu-aarch64 by android-qemu.yml, which proves the cross-built
 * arm64 core actually executes (nested TCG is slow, hence the
 * FIREEMU_SMOKE_MARKER_TIMEOUT env override below).
 */

#include <errno.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "fireemu_qemu.h"

static int failures;

static void check(const char *name, bool ok)
{
    printf("CHECK %-28s %s\n", name, ok ? "PASS" : "FAIL");
    fflush(stdout);
    if (!ok) {
        failures++;
    }
}

static unsigned long frame_count;
static volatile int frame_width;
static volatile int frame_height;
static volatile int frame_bpp;
/* Set when any delivered 32bpp frame has all-white corners, which is
 * the border pattern the smoke guest draws into its virtio-gpu
 * resource (a blank initial scanout surface is black, so this cannot
 * false-positive on an undrawn console). */
static volatile int frame_has_pattern;

static bool corner_is_white(const uint8_t *pixels, int stride, int x, int y)
{
    uint32_t v = 0;
    memcpy(&v, pixels + (size_t)y * (size_t)stride + (size_t)x * 4u, 4);
    return (v & 0xFFFFFFu) == 0xFFFFFFu;
}

static void on_frame(void *ctx, const uint8_t *pixels, int width, int height,
                     int stride, int bpp)
{
    (void)ctx;
    frame_width = width;
    frame_height = height;
    frame_bpp = bpp;
    if (pixels && bpp == 32 && width >= 16 && height >= 16 &&
        stride >= width * 4) {
        if (corner_is_white(pixels, stride, 0, 0) &&
            corner_is_white(pixels, stride, width - 1, 0) &&
            corner_is_white(pixels, stride, 0, height - 1) &&
            corner_is_white(pixels, stride, width - 1, height - 1)) {
            frame_has_pattern = 1;
        }
    }
    __atomic_fetch_add(&frame_count, 1, __ATOMIC_RELAXED);
}

static bool file_contains(const char *path, const char *needle)
{
    FILE *f = fopen(path, "r");
    if (!f) {
        return false;
    }
    char buf[4096];
    bool found = false;
    while (!found && fgets(buf, sizeof(buf), f)) {
        if (strstr(buf, needle)) {
            found = true;
        }
    }
    fclose(f);
    return found;
}

static bool wait_for_marker(const char *path, const char *needle, int seconds)
{
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += seconds;
    for (;;) {
        if (file_contains(path, needle)) {
            return true;
        }
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        if (now.tv_sec > deadline.tv_sec ||
            (now.tv_sec == deadline.tv_sec && now.tv_nsec > deadline.tv_nsec)) {
            return false;
        }
        struct timespec nap = { .tv_sec = 0, .tv_nsec = 200 * 1000 * 1000 };
        nanosleep(&nap, NULL);
    }
}

static bool wait_for_frame_count(int seconds)
{
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += seconds;
    for (;;) {
        if (__atomic_load_n(&frame_count, __ATOMIC_RELAXED) > 0) {
            return true;
        }
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        if (now.tv_sec > deadline.tv_sec ||
            (now.tv_sec == deadline.tv_sec && now.tv_nsec > deadline.tv_nsec)) {
            return false;
        }
        struct timespec nap = { .tv_sec = 0, .tv_nsec = 200 * 1000 * 1000 };
        nanosleep(&nap, NULL);
    }
}

static bool wait_for_pattern(int seconds)
{
    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += seconds;
    for (;;) {
        if (frame_has_pattern) {
            return true;
        }
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        if (now.tv_sec > deadline.tv_sec ||
            (now.tv_sec == deadline.tv_sec && now.tv_nsec > deadline.tv_nsec)) {
            return false;
        }
        struct timespec nap = { .tv_sec = 0, .tv_nsec = 200 * 1000 * 1000 };
        nanosleep(&nap, NULL);
    }
}

/* Marker waits honor FIREEMU_SMOKE_MARKER_TIMEOUT (seconds) so the
 * nested qemu-aarch64 runs can allow more wall time; default 120s. */
static int marker_timeout_seconds(void)
{
    const char *env = getenv("FIREEMU_SMOKE_MARKER_TIMEOUT");
    if (env && *env) {
        int v = atoi(env);
        if (v > 0) {
            return v;
        }
    }
    return 120;
}

/* Signal-handler stack dump: runs ON the thread signalled via tgkill()
 * and writes its frames to fd 2 (backtrace_symbols_fd avoids malloc).
 * SIGSEGV is used because QEMU-created threads block every other
 * signal (qemu_thread_create masks all but SIGSEGV/SIGFPE/SIGILL). */
int main(int argc, char **argv)
{
    if (argc != 3) {
        fprintf(stderr, "usage: %s <boot.img> <workdir>\n", argv[0]);
        return 2;
    }
    const char *boot_img = argv[1];
    const char *workdir = argv[2];

    char sdcard_dir[1024], userdata_dir[1024], serial_log[1024], csv[1024];
    snprintf(sdcard_dir, sizeof(sdcard_dir), "%s/sdcard", workdir);
    snprintf(userdata_dir, sizeof(userdata_dir), "%s/userdata", workdir);
    snprintf(serial_log, sizeof(serial_log), "%s/qemu-serial.log", userdata_dir);
    snprintf(csv, sizeof(csv), "%s", boot_img);
    mkdir(sdcard_dir, 0755);
    mkdir(userdata_dir, 0755);

    printf("engine version : %s\n", fireemu_qemu_version());
    const char *const *machines = fireemu_qemu_supported_machines();
    printf("machines       :");
    for (int i = 0; machines[i]; i++) {
        printf(" %s", machines[i]);
    }
    printf("\n");
    printf("save supported : %d\n", fireemu_qemu_supports_save_states());
    printf("snap supported : %d\n", fireemu_qemu_supports_snapshots());
    fflush(stdout);

    check("save-states unsupported", fireemu_qemu_supports_save_states() == false);
    check("snapshots unsupported", fireemu_qemu_supports_snapshots() == false);

    fireemu_qemu_set_frame_callback(on_frame, NULL);

    const char *started = fireemu_qemu_start(csv, sdcard_dir, userdata_dir,
                                             "virt", 800, 480, 256, 1);
    char started_copy[2048];
    snprintf(started_copy, sizeof(started_copy), "%s", started ? started : "");
    printf("start          : %s\n", started_copy);
    fflush(stdout);
    check("start returns OK", strncmp(started_copy, "OK:", 3) == 0);
    if (failures) {
        _exit(1);
    }

    bool booted = wait_for_marker(serial_log, "FIREEMU_SMOKE_OK",
                                  marker_timeout_seconds());
    check("guest marker on serial", booted);

    if (getenv("FIREEMU_REQUIRE_FRAME")) {
        check("guest frame marker on serial",
              wait_for_marker(serial_log, "FIREEMU_SMOKE_FRAME_OK",
                              marker_timeout_seconds()));
        check("frame callback fired", wait_for_frame_count(30));
        check("guest-drawn frame delivered",
              wait_for_pattern(marker_timeout_seconds()));
        printf("note: last frame %dx%d @%dbpp, frames=%lu, pattern=%d\n",
               frame_width, frame_height, frame_bpp,
               __atomic_load_n(&frame_count, __ATOMIC_RELAXED),
               (int)frame_has_pattern);
        fflush(stdout);
    }

    if (getenv("FIREEMU_REQUIRE_INPUT")) {
        check("guest input waiting",
              wait_for_marker(serial_log, "INPUT: waiting",
                              marker_timeout_seconds()));
        bool input_ok = false;
        struct timespec deadline;
        clock_gettime(CLOCK_MONOTONIC, &deadline);
        deadline.tv_sec += marker_timeout_seconds();
        for (;;) {
            /* QKeyCode 'a' == 36; pointer = absolute coords. */
            fireemu_qemu_send_key(36, true);
            fireemu_qemu_send_key(36, false);
            fireemu_qemu_send_pointer(0x1000, 0x2000, true);
            fireemu_qemu_send_pointer(0x1000, 0x2000, false);
            if (file_contains(serial_log, "FIREEMU_SMOKE_INPUT_OK")) {
                input_ok = true;
                break;
            }
            struct timespec now;
            clock_gettime(CLOCK_MONOTONIC, &now);
            if (now.tv_sec > deadline.tv_sec ||
                (now.tv_sec == deadline.tv_sec &&
                 now.tv_nsec > deadline.tv_nsec)) {
                break;
            }
            struct timespec nap = { .tv_sec = 0, .tv_nsec = 150 * 1000 * 1000 };
            nanosleep(&nap, NULL);
        }
        check("guest received key+pointer input", input_ok);
    }

    check("pause", fireemu_qemu_pause());
    check("double pause refused", fireemu_qemu_pause() == false);
    check("resume", fireemu_qemu_resume());
    check("double resume refused", fireemu_qemu_resume() == false);

    /* Headless (-display none): QEMU may legitimately have no console, in
     * which case the adapter honestly returns false. Print, do not fail. */
    printf("note: pointer accepted = %d, key accepted = %d\n",
           fireemu_qemu_send_pointer(0x1000, 0x2000, true),
           fireemu_qemu_send_key(0, true));
    printf("note: fps = %f, frames delivered = %lu\n",
           fireemu_qemu_get_fps(),
           __atomic_load_n(&frame_count, __ATOMIC_RELAXED));
    fflush(stdout);

    check("stop reaches DEAD", fireemu_qemu_stop());

    const char *restarted = fireemu_qemu_start(csv, sdcard_dir, userdata_dir,
                                               "virt", 800, 480, 256, 1);
    char restarted_copy[2048];
    snprintf(restarted_copy, sizeof(restarted_copy), "%s", restarted ? restarted : "");
    printf("restart        : %s\n", restarted_copy);
    fflush(stdout);
    check("second start refused",
          strncmp(restarted_copy, "ERROR:", 6) == 0 &&
          strstr(restarted_copy, "restart FireEmu") != NULL);

    printf("SMOKE %s (%d failures)\n", failures ? "FAIL" : "PASS", failures);
    fflush(stdout);
    _exit(failures ? 1 : 0);
}
