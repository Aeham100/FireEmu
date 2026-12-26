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
 * contribute only 8-aligned TLS; this dummy 64-aligned TLS object
 * forces PT_TLS alignment to 64 in the final link.
 */
__attribute__((used)) __thread char fireemu_tls_alignment_pad[64] __attribute__((aligned(64)));

void *dlopen(const char *filename, int flag)
{
    (void)filename;
    (void)flag;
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
