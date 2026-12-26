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
 * Android NDK cross-link (see native/build-qemu.sh).
 */

#include <dirent.h>
#include <execinfo.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <sys/user.h>
#include <sys/wait.h>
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

static void on_frame(void *ctx, const uint8_t *pixels, int width, int height,
                     int stride, int bpp)
{
    (void)ctx;
    (void)pixels;
    (void)width;
    (void)height;
    (void)stride;
    (void)bpp;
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

/* Signal-handler stack dump: runs ON the thread signalled via tgkill()
 * and writes its frames to fd 2 (backtrace_symbols_fd avoids malloc).
 * SIGSEGV is used because QEMU-created threads block every other
 * signal (qemu_thread_create masks all but SIGSEGV/SIGFPE/SIGILL). */
static int diagfd = -1;

static void bt_handler(int sig)
{
    (void)sig;
    int out = diagfd >= 0 ? diagfd : STDERR_FILENO;
    const char hm[] = "HND\n";
    ssize_t hw = write(out, hm, sizeof(hm) - 1);
    (void)hw;
    void *frames[48];
    int n = backtrace(frames, 48);
    backtrace_symbols_fd(frames, n, out);
    const char msg[] = "BTEND\n";
    ssize_t ignored = write(out, msg, sizeof(msg) - 1);
    (void)ignored;
}

static void bt_install(void)
{
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = bt_handler;
    sa.sa_flags = 0;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGILL, &sa, NULL);
}

int main(int argc, char **argv)
{
    /* Diagnostics go to a dedicated fd (unbuffered dprintf): stdout is
     * fully buffered to a file and lost at _exit if not flushed. */
    diagfd = open("/tmp/diag.log", O_WRONLY | O_CREAT | O_TRUNC, 0644);
    bt_install();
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
        /* Diagnose a stalled engine start from inside the process:
         * per-thread name/state/CPU/current-syscall, sampled twice so a
         * spinning thread (R, growing utime) is distinguishable from a
         * sleeping one (S). /proc/self needs no ptrace privileges. */
        for (int sample = 0; sample < 2; sample++) {
            if (sample) {
                struct timespec nap = { .tv_sec = 2, .tv_nsec = 0 };
                nanosleep(&nap, NULL);
            }
            DIR *d = opendir("/proc/self/task");
            if (!d) break;
            struct dirent *e;
            while ((e = readdir(d)) != NULL) {
                if (e->d_name[0] == '.') continue;
                char path[512];
                snprintf(path, sizeof(path), "/proc/self/task/%s/stat", e->d_name);
                FILE *f = fopen(path, "r");
                if (!f) continue;
                char buf[1024];
                size_t n = fread(buf, 1, sizeof(buf) - 1, f);
                fclose(f);
                if (n == 0) continue;
                buf[n] = '\0';
                char *lp = strchr(buf, '(');
                char *rp = strrchr(buf, ')');
                if (!lp || !rp || rp <= lp) continue;
                char comm[128];
                size_t clen = (size_t)(rp - lp - 1);
                if (clen >= sizeof(comm)) clen = sizeof(comm) - 1;
                memcpy(comm, lp + 1, clen);
                comm[clen] = '\0';
                char state = '?';
                unsigned long utime = 0, stime = 0;
                sscanf(rp + 2, "%c %*s %*s %*s %*s %*s %*s %*s %*s %*s %*s %lu %lu",
                       &state, &utime, &stime);
                char syscall_buf[256] = "";
                snprintf(path, sizeof(path), "/proc/self/task/%s/syscall", e->d_name);
                f = fopen(path, "r");
                if (f) {
                    size_t m = fread(syscall_buf, 1, sizeof(syscall_buf) - 1, f);
                    syscall_buf[m] = '\0';
                    fclose(f);
                }
                dprintf(diagfd, "PROCSTATE s%d tid=%s comm=%s state=%c utime=%lu stime=%lu syscall=%s\n",
                        sample, e->d_name, comm, state, utime, stime, syscall_buf);
                /* Ask every other thread for a SIGSEGV stack dump
                 * (SIGSEGV is unblocked even in QEMU-created threads;
                 * interrupted syscalls resume or retry afterwards). */
                {
                    long tid = atol(e->d_name);
                    if (tid != (long)syscall(SYS_gettid)) {
                        dprintf(diagfd, "BTTARGET s%d tid=%ld comm=%s state=%c - asking for stack\n",
                                sample, tid, comm, state);
                        long rc1 = syscall(SYS_tgkill, getpid(), (int)tid, SIGSEGV);
                        struct timespec nap = { .tv_sec = 0, .tv_nsec = 250000000L };
                        nanosleep(&nap, NULL);
                        long rc2 = syscall(SYS_tgkill, getpid(), (int)tid, SIGILL);
                        nanosleep(&nap, NULL);
                        dprintf(diagfd, "TGRC s%d tid=%ld rc_segv=%ld errno=%d rc_ill=%ld\n",
                                sample, tid, rc1, errno, rc2);
                    }
                }
            }
            closedir(d);
            fflush(stdout);
        }
        fflush(stdout);
        _exit(1);
    }

    bool booted = wait_for_marker(serial_log, "FIREEMU_SMOKE_OK", 30);
    check("guest marker on serial", booted);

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
