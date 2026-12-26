/*
 * dl* stubs for the statically linked arm64 smoke harness.
 *
 * Bionic implements dlopen/dlsym/... in the dynamic linker, so a
 * statically linked executable has no dl* symbols at all. glib's
 * gmodule (pulled in via the staged archives) references them, which
 * fails the static link. These stubs fail gracefully: the smoke path
 * (machine "virt", no loadable modules) never needs a successful
 * dlopen, and honest failure beats a link error. Linked before the
 * archives; if a future NDK libc.a provides real ones, the link's
 * --allow-multiple-definition makes these win, which remains safe
 * for the smoke path.
 */

#include <stddef.h>

#include <dlfcn.h>

/*
 * Static Bionic requires the executable's TLS segment to be at least
 * 64-byte aligned on arm64 and aborts at startup otherwise
 * ("executable's TLS segment is underaligned"). Some staged objects
 * contribute only 8-aligned TLS, and the NDK compiler was observed to
 * drop a plain C __thread variable from this TU entirely, so the pad
 * is emitted with top-level assembly instead: it unconditionally
 * contributes a 64-aligned .tbss block, forcing PT_TLS alignment 64.
 */
extern char fireemu_tls_alignment_pad[];

__asm__(".pushsection .tbss,\"awT\",@nobits\n"
        ".balign 64\n"
        ".globl fireemu_tls_alignment_pad\n"
        ".type fireemu_tls_alignment_pad, @object\n"
        ".size fireemu_tls_alignment_pad, 64\n"
        "fireemu_tls_alignment_pad:\n"
        ".zero 64\n"
        ".popsection\n");

void *dlopen(const char *filename, int flag)
{
    (void)filename;
    (void)flag;
    /* Reference the TLS pad so it can never be optimized/GC'd away. */
    volatile char *pad = fireemu_tls_alignment_pad;
    (void)pad;
    return NULL;
}

void *dlsym(void *handle, const char *symbol)
{
    (void)handle;
    (void)symbol;
    return NULL;
}

void *dlvsym(void *handle, const char *symbol, const char *version)
{
    (void)handle;
    (void)symbol;
    (void)version;
    return NULL;
}

int dlclose(void *handle)
{
    (void)handle;
    return -1;
}

char *dlerror(void)
{
    return "dlopen is unavailable in statically linked Bionic binaries";
}

int dladdr(const void *address, Dl_info *info)
{
    (void)address;
    (void)info;
    return 0;
}
