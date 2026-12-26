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

/* Print STACKOFF lines for return-address candidates found in the
 * stack at [sp, sp+0x3000) (same process, target thread quiescent or
 * ptrace-stopped). */
static void dump_stack_offs(const char *tidname, unsigned long sp)
{
    unsigned long mstart[64], mend[64], moff[64];
    char mtag[64][8];
    int nmap = 0;
    FILE *mf = fopen("/proc/self/maps", "r");
    if (mf) {
        char mline[1024];
        while (fgets(mline, sizeof(mline), mf) && nmap < 64) {
            unsigned long st = 0, en = 0, fo = 0;
            char *path = strchr(mline, '/');
            const char *tag = NULL;
            if (path) {
                if (strstr(path, "adapter_smoke")) tag = "exe";
                else if (strstr(path, "libc.so")) tag = "libc";
            }
            if (!tag) continue;
            if (sscanf(mline, "%lx-%lx %*4s %lx", &st, &en, &fo) != 3) continue;
            mstart[nmap] = st; mend[nmap] = en; moff[nmap] = fo;
            snprintf(mtag[nmap], sizeof(mtag[nmap]), "%s", tag);
            nmap++;
        }
        fclose(mf);
    }
    int memfd = open("/proc/self/mem", O_RDONLY);
    if (memfd < 0) return;
    int printed = 0;
    for (unsigned long off = 0; off < 0x3000 && printed < 40; off += 8) {
        unsigned long v = 0;
        if (pread(memfd, &v, 8, (off_t)(sp + off)) != 8) continue;
        for (int m = 0; m < nmap; m++) {
            if (v >= mstart[m] && v < mend[m]) {
                printf("STACKOFF tid=%s map=%s off=0x%lx depth=%lu\n",
                       tidname, mtag[m], moff[m] + (v - mstart[m]), off / 8);
                printed++;
                break;
            }
        }
    }
    close(memfd);
}

/* Signal-handler stack dump: runs ON the thread signalled via tgkill()
 * and writes its frames to fd 2 (backtrace_symbols_fd avoids malloc).
 * Only works on threads with SIGUSR1 unblocked: the adapter-created
 * init thread qualifies; QEMU's own threads inherit a blocked mask. */
static void bt_handler(int sig)
{
    (void)sig;
    void *frames[48];
    int n = backtrace(frames, 48);
    backtrace_symbols_fd(frames, n, 2);
    const char msg[] = "BTEND\n";
    ssize_t ignored = write(STDERR_FILENO, msg, sizeof(msg) - 1);
    (void)ignored;
}

static void bt_install(void)
{
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = bt_handler;
    sa.sa_flags = 0;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGUSR1, &sa, NULL);
    /* QEMU-created threads block every signal except SIGSEGV/SIGFPE/
     * SIGILL (qemu_thread_create mask), so SIGSEGV is the one signal
     * that reaches them for a stack dump. */
    sigaction(SIGSEGV, &sa, NULL);
}

/* Diagnostic sampler: a forked child (independent of the main thread,
 * which blocks in fireemu_qemu_start) that every 5s prints each parent
 * thread's state/syscall and asks it for a SIGSEGV stack dump. Writes
 * via dprintf() to avoid duplicating the parent's buffered stdout. */
static void sampler_child(pid_t target)
{
    for (int round = 0; round < 34; round++) {
        struct timespec nap = { .tv_sec = 5, .tv_nsec = 0 };
        nanosleep(&nap, NULL);
        if (kill(target, 0) != 0) {
            break;
        }
        char taskdir[128];
        snprintf(taskdir, sizeof(taskdir), "/proc/%d/task", (int)target);
        DIR *d = opendir(taskdir);
        if (!d) continue;
        struct dirent *e;
        while ((e = readdir(d)) != NULL) {
            if (e->d_name[0] == '.') continue;
            long tid = atol(e->d_name);
            if (tid == (long)target) continue;
            char path[512];
            snprintf(path, sizeof(path), "%s/%s/stat", taskdir, e->d_name);
            FILE *f = fopen(path, "r");
            if (!f) continue;
            char buf[1024];
            size_t n = fread(buf, 1, sizeof(buf) - 1, f);
            fclose(f);
            if (!n) continue;
            buf[n] = '\0';
            char *rp = strrchr(buf, ')');
            if (!rp) continue;
            char state = '?';
            sscanf(rp + 2, "%c", &state);
            char sysbuf[64] = "";
            snprintf(path, sizeof(path), "%s/%s/syscall", taskdir, e->d_name);
            f = fopen(path, "r");
            if (f) {
                char tmp[64];
                if (fgets(tmp, sizeof(tmp), f)) {
                    size_t m = strcspn(tmp, " \n");
                    memcpy(sysbuf, tmp, m);
                    sysbuf[m] = '\0';
                }
                fclose(f);
            }
            dprintf(STDOUT_FILENO, "WD t=%ds tid=%ld state=%c sys=%s\n",
                    (round + 1) * 5, tid, state, sysbuf);
            if (state == 'R' || state == 'S') {
                dprintf(STDOUT_FILENO, "WDASK t=%ds tid=%ld state=%c\n",
                        (round + 1) * 5, tid, state);
                syscall(SYS_tgkill, target, (int)tid, SIGSEGV);
                struct timespec shortn = { .tv_sec = 0, .tv_nsec = 250000000L };
                nanosleep(&shortn, NULL);
            }
        }
        closedir(d);
    }
    _exit(0);
}

int main(int argc, char **argv)
{
    bt_install();
    {
        pid_t par = fork();
        if (par == 0) {
            sampler_child(getppid());
        }
    }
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
                printf("PROCSTATE s%d tid=%s comm=%s state=%c utime=%lu stime=%lu syscall=%s\n",
                       sample, e->d_name, comm, state, utime, stime, syscall_buf);
                /* The sleeper is parked inside a syscall, so its user
                 * stack is quiescent: scan it directly from our own
                 * address space. Qwords pointing into exe/libc mappings
                 * are candidate return addresses; the workflow resolves
                 * them via addr2line (the binary only exists in CI).
                 * (SIGSTOP is process-wide on Linux -- never use it.) */
                if (sample == 0 && state == 'S') {
                    long tid = atol(e->d_name);
                    if (tid != (long)syscall(SYS_gettid)) {
                        unsigned long sp = 0, pc = 0;
                        char spath[512];
                        snprintf(spath, sizeof(spath),
                                 "/proc/self/task/%s/syscall", e->d_name);
                        FILE *sf = fopen(spath, "r");
                        if (sf) {
                            char sbuf[256];
                            if (fgets(sbuf, sizeof(sbuf), sf)) {
                                sscanf(sbuf, "%*s %*s %*s %*s %*s %*s %*s %lx %lx",
                                       &sp, &pc);
                            }
                            fclose(sf);
                        }
                        printf("STACKSCAN tid=%ld comm=%s sp=0x%lx pc=0x%lx\n",
                               tid, comm, sp, pc);
                        fflush(stdout);
                        if (sp) dump_stack_offs(e->d_name, sp);
                        fflush(stdout);
                    }
                }

                /* Running thread (likely the spinning init thread,
                 * SIGSEGV is unblocked even in QEMU-created threads):
                 * ask it to dump its own stack. */
                if (state == 'R') {
                    long tid = atol(e->d_name);
                    if (tid != (long)syscall(SYS_gettid)) {
                        printf("BTTARGET s%d tid=%ld comm=%s state=%c - asking for stack\n",
                               sample, tid, comm, state);
                        fflush(stdout);
                        syscall(SYS_tgkill, getpid(), (int)tid, SIGSEGV);
                        struct timespec nap = { .tv_sec = 0, .tv_nsec = 300000000L };
                        nanosleep(&nap, NULL);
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
