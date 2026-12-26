/*
 * Freestanding smoke-test guest kernel for the FireEmu QEMU adapter.
 *
 * Built for QEMU's "virt" machine (ARMv7-A, cortex-a15): writes a marker
 * line to the PL011 UART0 at 0x09000000 (the adapter routes the guest
 * serial port to <userdata>/qemu-serial.log) and then drives the
 * adapter's virtio-gpu-pci device with a minimal polling driver: it
 * creates a 2D resource, attaches this RAM as backing, puts it on
 * scanout 0, transfers the pattern to the host and flushes. If every
 * control command answers OK the guest prints FIREEMU_SMOKE_FRAME_OK,
 * which (together with the host frame callback firing) proves the
 * display path end-to-end. The host driver (adapter_smoke.c) asserts
 * on the markers, which proves the whole path: adapter argv
 * construction -> qemu_init -> TCG boot of the wrapped boot.img kernel
 * -> guest execution.
 *
 * This is a test fixture, not a Firefox OS kernel; it must never be
 * booted as a "guest OS" by the app.
 */

#define UART0_DR (*(volatile unsigned int *)0x09000000u)
#define UART0_FR (*(volatile unsigned int *)0x09000018u)
#define FR_TXFF (1u << 5) /* transmit FIFO full */

static void uart_putc(char c)
{
    while (UART0_FR & FR_TXFF) {
    }
    UART0_DR = (unsigned char)c;
}

static void gpu_smoke_test(void);
static void input_smoke_test(void);

/* Entry point: set a stack inside RAM (virt RAM base is 0x40000000),
 * call the C code, then idle forever. */
__asm__(".section .text.start\n"
        ".global _start\n"
        ".type _start, %function\n"
        "_start:\n"
        "    ldr sp, =0x40800000\n"
        "    bl kernel_main\n"
        "1:  wfi\n"
        "    b 1b\n");

void kernel_main(void)
{
    const char *msg = "FIREEMU_SMOKE_OK\n";
    while (*msg) {
        uart_putc(*msg);
        msg++;
    }
    gpu_smoke_test();
    input_smoke_test();
}

/* ------------------------------------------------------------------ */
/* Minimal virtio-gpu driver: proves the adapter's display path       */
/* end-to-end (guest draws a pattern, host frame callback fires).     */
/* Freestanding, MMU off, identity-mapped physical addresses.         */
/* ------------------------------------------------------------------ */

static void uart_puts(const char *s)
{
    while (*s) {
        uart_putc(*s++);
    }
}

static void uart_puthex(unsigned int v)
{
    const char *digits = "0123456789abcdef";
    int started = 0;
    int i;
    for (i = 28; i >= 0; i -= 4) {
        unsigned int nib = (v >> i) & 0xFu;
        if (nib || started || i == 0) {
            uart_putc(digits[nib]);
            started = 1;
        }
    }
}

#define ECAM_BASE 0x3f000000u

static volatile unsigned int *pcicfg(unsigned int devfn, unsigned int off)
{
    return (volatile unsigned int *)(ECAM_BASE + (devfn << 12) + off);
}

/* Simple bump allocator over the 32-bit PCIe MMIO window (virt). */
static unsigned int mmio_cursor = 0x10000000u;
static unsigned int bar_sizes[6];
static unsigned int cur_bar_size;

static unsigned int align_up(unsigned int v, unsigned int a)
{
    return (v + a - 1) & ~(a - 1);
}

/* Program one BAR into the 32-bit MMIO window; returns its base and
 * reports via *is64_out whether the following slot is its high half. */
static unsigned int program_bar(unsigned int devfn, unsigned int bar_idx,
                                int *is64_out)
{
    volatile unsigned int *cfg = pcicfg(devfn, 0);
    unsigned int off = 0x10u + bar_idx * 4u;
    unsigned int orig = cfg[off / 4u];
    unsigned int orig_hi = cfg[(off + 4u) / 4u];
    unsigned int mask;
    unsigned int size;
    unsigned int base;
    int is64 = ((orig >> 1) & 0x3u) == 0x2u;

    *is64_out = is64;
    cfg[off / 4u] = 0xFFFFFFFFu;
    mask = cfg[off / 4u];
    if (is64) {
        unsigned int hi_mask;
        unsigned long long m64;
        cfg[(off + 4u) / 4u] = 0xFFFFFFFFu;
        hi_mask = cfg[(off + 4u) / 4u];
        m64 = ((unsigned long long)hi_mask << 32) | (mask & ~0xFu);
        size = (unsigned int)(~m64 + 1u);
        if (hi_mask != 0xFFFFFFFFu) {
            /* Larger than the 32-bit window: leave unprogrammed. */
            cfg[off / 4u] = orig;
            cfg[(off + 4u) / 4u] = orig_hi;
            *is64_out = 0;
            return 0;
        }
    } else {
        size = ~(mask & ~0xFu) + 1u;
    }
    if (size == 0) {
        cfg[off / 4u] = orig;
        if (is64) {
            cfg[(off + 4u) / 4u] = orig_hi;
        }
        return 0;
    }
    cur_bar_size = size;
    mmio_cursor = align_up(mmio_cursor, size < 0x1000u ? 0x1000u : size);
    base = mmio_cursor;
    mmio_cursor += size;
    cfg[off / 4u] = base | (orig & 0xFu);
    if (is64) {
        cfg[(off + 4u) / 4u] = 0;
    }
    return base;
}

struct virtio_cap {
    unsigned int bar_base;
    unsigned long long offset;
    unsigned int length;
    unsigned int cfg_pos;
};

static unsigned int find_virtio_cap(unsigned int devfn, unsigned char cfg_type,
                                    struct virtio_cap *out,
                                    unsigned int bar_bases[6])
{
    volatile unsigned int *cfg = pcicfg(devfn, 0);
    unsigned int pos = ((unsigned char *)cfg)[0x34];
    int guard = 0;
    while (pos && guard++ < 48) {
        volatile unsigned char *cap =
            (volatile unsigned char *)((unsigned char *)cfg + pos);
        unsigned char cap_id = cap[0];
        unsigned char next = cap[1];
        unsigned char type = cap[3];
        unsigned int bar = cap[4];
        if (cap_id == 0x09 && type == cfg_type && bar < 6u &&
            bar_bases[bar]) {
            /* QEMU virtio-pci cap layout (16 bytes, notify cap 20):
             * offset is le32 at +8, length is le32 at +12. The notify
             * cap carries notify_off_multiplier (le32) at +16. */
            out->bar_base = bar_bases[bar];
            out->offset = *(volatile unsigned int *)(cap + 8);
            out->length = *(volatile unsigned int *)(cap + 12);
            out->cfg_pos = pos;
            return 1;
        }
        pos = next;
    }
    return 0;
}

#define DESC_F_NEXT 1u
#define DESC_F_WRITE 2u

struct vq_desc {
    unsigned long long addr;
    unsigned int len;
    unsigned short flags;
    unsigned short next;
};

struct vq_avail {
    unsigned short flags;
    unsigned short idx;
    unsigned short ring[64];
    unsigned short used_event;
};

struct vq_used_elem {
    unsigned int id;
    unsigned int len;
};

struct vq_used {
    unsigned short flags;
    unsigned short idx;
    struct vq_used_elem ring[64];
    unsigned short avail_event;
};

static struct vq_desc gpu_desc[64];
static struct vq_avail gpu_avail;
static volatile struct vq_used gpu_used;
static unsigned char gpu_cmd[1024] __attribute__((aligned(8)));
static unsigned char gpu_resp[1024] __attribute__((aligned(8)));
static unsigned char gpu_pixels[1024 * 768 * 4] __attribute__((aligned(8)));

static volatile unsigned char *gpu_notify_base;
static unsigned int gpu_notify_off;
static unsigned int gpu_notify_multiplier = 1;
static unsigned int gpu_queue_size;
static unsigned short gpu_avail_idx;
static unsigned short gpu_used_seen;

static void gpu_submit(unsigned int cmd_len, unsigned int resp_len)
{
    unsigned int slot = gpu_avail_idx & (gpu_queue_size - 1u);
    unsigned int spins = 0;
    gpu_desc[0].addr = (unsigned long long)(unsigned int)gpu_cmd;
    gpu_desc[0].len = cmd_len;
    gpu_desc[0].flags = DESC_F_NEXT;
    gpu_desc[0].next = 1;
    gpu_desc[1].addr = (unsigned long long)(unsigned int)gpu_resp;
    gpu_desc[1].len = resp_len;
    gpu_desc[1].flags = DESC_F_WRITE;
    gpu_desc[1].next = 0;
    gpu_avail.ring[slot] = 0;
    __asm__ volatile("dsb" ::: "memory");
    gpu_avail.idx = (unsigned short)(gpu_avail_idx + 1u);
    gpu_avail_idx++;
    __asm__ volatile("dsb" ::: "memory");
    *(volatile unsigned short *)(gpu_notify_base +
                                 gpu_notify_off * gpu_notify_multiplier) = 0;
    while (gpu_used.idx == gpu_used_seen && spins < 20000000u) {
        spins++;
    }
    if (gpu_used.idx != gpu_used_seen) {
        gpu_used_seen = gpu_used.idx;
    }
    __asm__ volatile("dsb" ::: "memory");
}

/* QEMU 9.0 virtio-gpu response header: type first (verified
 * empirically: resp word0 = 0x1101/0x1100), fence_id follows. */
struct gpu_resp_hdr {
    unsigned int type;
    unsigned int padding;
    unsigned long long fence_id;
};

/* Start one control command: zero cmd/resp buffers and fill the
 * virtio_gpu_ctrl_hdr (type at 0, flags at 4, fence_id at 8,
 * ctx_id at 16). Caller then fills command fields at offset 24+. */
static void gpu_begin(unsigned int cmd_type)
{
    unsigned int *hdr = (unsigned int *)gpu_cmd;
    unsigned int i;
    for (i = 0; i < sizeof(gpu_cmd); i += 4) {
        *(unsigned int *)(gpu_cmd + i) = 0;
    }
    for (i = 0; i < sizeof(gpu_resp); i += 4) {
        *(unsigned int *)(gpu_resp + i) = 0;
    }
    hdr[0] = cmd_type;
    hdr[1] = 0;
}

/* Submit the prepared command and return the response header type
 * (offset 0 in QEMU's virtio_gpu_resp_hdr). */
static unsigned int gpu_finish(unsigned int cmd_len, unsigned int resp_len)
{
    unsigned int type;
    gpu_submit(cmd_len, resp_len);
    type = ((struct gpu_resp_hdr *)gpu_resp)->type;
    uart_puts("GPU: submit usedidx=");
    uart_puthex(gpu_used.idx);
    uart_puts(" type=");
    uart_puthex(type);
    uart_puts("\n");
    return type;
}

static int gpu_resp_ok(unsigned int resp)
{
    return resp >= 0x1100u && resp <= 0x11FFu;
}

static void gpu_smoke_test(void)
{
    unsigned int devfn;
    unsigned int found = 0;
    unsigned int bar_bases[6];
    struct virtio_cap common, notify, device_cfg;
    volatile unsigned char *ccfg;
    unsigned int f0, f1;
    unsigned int width = 800, height = 480;
    unsigned int resp;
    unsigned int x, y;
    int i;

    /* Do not trust .bss zeroing by the loader: print initial queue
     * state, then explicitly clear all queue structures. */
    uart_puts("GPU: usedidx=");
    uart_puthex(gpu_used.idx);
    uart_puts(" availidx=");
    uart_puthex(gpu_avail.idx);
    uart_puts(" availflags=");
    uart_puthex(gpu_avail.flags);
    uart_puts("\n");
    {
        unsigned int zi;
        unsigned int *wp;
        wp = (unsigned int *)gpu_desc;
        for (zi = 0; zi < sizeof(gpu_desc) / 4u; zi++) {
            wp[zi] = 0;
        }
        wp = (unsigned int *)&gpu_avail;
        for (zi = 0; zi < sizeof(gpu_avail) / 4u; zi++) {
            wp[zi] = 0;
        }
        wp = (unsigned int *)&gpu_used;
        for (zi = 0; zi < sizeof(gpu_used) / 4u; zi++) {
            wp[zi] = 0;
        }
    }

    uart_puts("GPU: desc=");
    uart_puthex((unsigned int)gpu_desc);
    uart_puts(" cmd=");
    uart_puthex((unsigned int)gpu_cmd);
    uart_puts(" resp=");
    uart_puthex((unsigned int)gpu_resp);
    uart_puts(" avail=");
    uart_puthex((unsigned int)&gpu_avail);
    uart_puts(" used=");
    uart_puthex((unsigned int)&gpu_used);
    uart_puts("\n");
    uart_puts("GPU: scanning PCI\n");
    for (devfn = 0; devfn < 0x100u && !found; devfn++) {
        volatile unsigned int *cfg = pcicfg(devfn, 0);
        unsigned int id = cfg[0];
        unsigned int vendor = id & 0xFFFFu;
        unsigned int device = id >> 16;
        if ((devfn & 63u) == 0) {
            uart_puts("GPU: scan ");
            uart_puthex(devfn);
            uart_puts("\n");
        }
        if (vendor == 0x1AF4u && device != 0x1050u && device != 0x1010u) {
            uart_puts("GPU: other virtio ");
            uart_puthex(device);
            uart_puts(" at ");
            uart_puthex(devfn);
            uart_puts("\n");
        }
        /* Modern virtio-gpu PCI id 0x1050 (transitional 0x1010).
         * Do not accept other virtio device types here. */
        if (vendor == 0x1AF4u && (device == 0x1050u || device == 0x1010u)) {
            found = devfn + 1u; /* devfn+1 so 0 stays "not found" */
            uart_puts("GPU: virtio-gpu device ");
            uart_puthex(device);
            uart_puts(" at devfn ");
            uart_puthex(devfn);
            uart_puts("\n");
        }
    }
    uart_puts("GPU: scan loop done\n");
    if (!found) {
        uart_puts("GPUFAIL: no virtio-gpu-pci found\n");
        return;
    }
    devfn = found - 1u;

    for (i = 0; i < 6; i++) {
        bar_bases[i] = 0;
    }
    /* Program every BAR (skipping high halves of 64-bit BARs) into
     * the MMIO window; virtio caps then resolve to real bases. */
    {
        int prev64 = 0;
        for (i = 0; i < 6; i++) {
            int is64 = 0;
            if (prev64) {
                prev64 = 0;
                continue;
            }
            cur_bar_size = 0;
            bar_bases[i] = program_bar(devfn, (unsigned int)i, &is64);
            bar_sizes[i] = cur_bar_size;
            prev64 = is64;
        }
    }
    uart_puts("GPU: bars ");
    for (i = 0; i < 6; i++) {
        uart_puthex(bar_bases[i]);
        uart_putc('/');
        uart_puthex(bar_sizes[i]);
        uart_putc(' ');
    }
    uart_puts("\n");
    uart_puts("GPU: bars programmed\n");
    /* Enable MEM + BUSMASTER in the PCI command register. */
    pcicfg(devfn, 0)[1] |= 0x6u;

    if (!find_virtio_cap(devfn, 1, &common, bar_bases) ||
        !find_virtio_cap(devfn, 2, &notify, bar_bases) ||
        !find_virtio_cap(devfn, 4, &device_cfg, bar_bases)) {
        uart_puts("GPUFAIL: virtio caps missing\n");
        return;
    }
    uart_puts("GPU: caps ok\n");
    uart_puts("GPU: common bar=");
    uart_puthex(common.bar_base);
    uart_puts(" off=");
    uart_puthex((unsigned int)common.offset);
    uart_puts(" len=");
    uart_puthex(common.length);
    uart_puts("\nGPU: notify bar=");
    uart_puthex(notify.bar_base);
    uart_puts(" off=");
    uart_puthex((unsigned int)notify.offset);
    uart_puts(" len=");
    uart_puthex(notify.length);
    uart_puts("\nGPU: device bar=");
    uart_puthex(device_cfg.bar_base);
    uart_puts(" off=");
    uart_puthex((unsigned int)device_cfg.offset);
    uart_puts(" len=");
    uart_puthex(device_cfg.length);
    uart_puts("\n");
    {
        volatile unsigned char *ncap =
            (volatile unsigned char *)(ECAM_BASE + (devfn << 12) +
                                       notify.cfg_pos);
        if (ncap[2] >= 20) {
            unsigned int mult = *(volatile unsigned int *)(ncap + 16);
            if (mult != 0) {
                gpu_notify_multiplier = mult;
            }
        }
        uart_puts("GPU: notify_mult=");
        uart_puthex(gpu_notify_multiplier);
        uart_puts("\n");
    }
    ccfg = (volatile unsigned char *)common.bar_base + common.offset;

#define CC32(off) (*(volatile unsigned int *)(ccfg + (off)))
#define CC16(off) (*(volatile unsigned short *)(ccfg + (off)))
#define CC8(off) (*(volatile unsigned char *)(ccfg + (off)))

    uart_puts("GPU: resetting\n");
    CC8(0x14) = 0;
    {
        unsigned int spins = 0;
        while (CC8(0x14) != 0 && spins < 1000000u) {
            spins++;
        }
        if (CC8(0x14) != 0) {
            uart_puts("GPUFAIL: reset stuck status=");
            uart_puthex(CC8(0x14));
            uart_puts("\n");
            return;
        }
    }
    uart_puts("GPU: reset done\n");
    CC8(0x14) = 1; /* ACKNOWLEDGE */
    CC8(0x14) |= 2; /* DRIVER */
    CC32(0x00) = 0;
    f0 = CC32(0x04);
    CC32(0x00) = 1;
    f1 = CC32(0x04);
    uart_puts("GPU: features f0=");
    uart_puthex(f0);
    uart_puts(" f1=");
    uart_puthex(f1);
    uart_puts("\n");
    /* Offer no optional features (no VIRGL/EDID): plain 2D only.
     * But VIRTIO_F_VERSION_1 (feature 32, select=1 bit 0) is
     * mandatory for modern virtio devices. */
    CC32(0x08) = 0;
    CC32(0x0C) = 0;
    CC32(0x08) = 1;
    CC32(0x0C) = f1 & 1u;
    CC8(0x14) |= 4; /* FEATURES_OK */
    if ((CC8(0x14) & 4) == 0) {
        uart_puts("GPUFAIL: FEATURES_OK rejected\n");
        return;
    }

    CC16(0x16) = 0; /* queue_select = controlq */
    gpu_queue_size = CC16(0x18);
    if (gpu_queue_size < 2u || gpu_queue_size > 64u) {
        uart_puts("GPUFAIL: controlq size ");
        uart_puthex(gpu_queue_size);
        uart_puts("\n");
        return;
    }
    /* Queue addresses are 64-bit fields. Try single 8-byte stores,
     * read back, then rewrite as two 32-bit halves (covers devices
     * that only combine sub-8-byte accesses). */
    *(volatile unsigned long long *)(ccfg + 0x20) =
        (unsigned long long)(unsigned int)gpu_desc;
    *(volatile unsigned long long *)(ccfg + 0x28) =
        (unsigned long long)(unsigned int)&gpu_avail;
    *(volatile unsigned long long *)(ccfg + 0x30) =
        (unsigned long long)(unsigned int)&gpu_used;
    uart_puts("GPU: qdesc ");
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x20));
    uart_putc('/');
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x24));
    uart_puts(" qavail ");
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x28));
    uart_putc('/');
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x2C));
    uart_puts(" qused ");
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x30));
    uart_putc('/');
    uart_puthex(*(volatile unsigned int *)(ccfg + 0x34));
    uart_puts("\n");
    CC32(0x20) = (unsigned int)gpu_desc;
    CC32(0x24) = 0;
    CC32(0x28) = (unsigned int)&gpu_avail;
    CC32(0x2C) = 0;
    CC32(0x30) = (unsigned int)&gpu_used;
    CC32(0x34) = 0;
    CC16(0x1C) = 1; /* queue_enable */
    uart_puts("GPU: qenable=");
    uart_puthex(CC16(0x1C));
    uart_puts("\n");
    gpu_notify_base = (volatile unsigned char *)notify.bar_base +
                      notify.offset;
    gpu_notify_off = CC16(0x1E);
    uart_puts("GPU: qsize=");
    uart_puthex(gpu_queue_size);
    uart_puts(" notify_off=");
    uart_puthex(gpu_notify_off);
    uart_puts("\n");
    gpu_avail_idx = 0;
    gpu_used_seen = 0;
    CC8(0x14) |= 8; /* DRIVER_OK */
    uart_puts("GPU: queue ok\n");

    {
        volatile unsigned int *dcfg = (volatile unsigned int *)(
            (volatile unsigned char *)device_cfg.bar_base +
            device_cfg.offset);
        uart_puts("GPU: devcfg ");
        uart_puthex(dcfg[0]);
        uart_putc(' ');
        uart_puthex(dcfg[1]);
        uart_putc(' ');
        uart_puthex(dcfg[2]);
        uart_putc(' ');
        uart_puthex(dcfg[3]);
        uart_puts("\nGPU: scanouts=");
        uart_puthex(dcfg[2]);
        uart_puts("\n");
        if (dcfg[2] == 0) {
            uart_puts("GPUFAIL: no scanouts\n");
            return;
        }
    }

    /* GET_DISPLAY_INFO (0x0100): header only. Response modes[0] is a
     * virtio_gpu_rect (x,y,w,h) + enabled + flags at resp+16. */
    gpu_begin(0x0100u);
    resp = gpu_finish(24u, 1024u);
    uart_puts("GPU: display_info resp=");
    uart_puthex(resp);
    uart_puts("\n");
    {
        /* resp_display_info: ctrl_hdr (24 bytes) then pmodes[]. */
        unsigned int *mode = (unsigned int *)(gpu_resp + 24);
        if (gpu_resp_ok(resp) && mode[4] != 0) {
            width = mode[2];
            height = mode[3];
        }
    }
    if (width == 0 || width > 1024u) {
        width = 800;
    }
    if (height == 0 || height > 768u) {
        height = 480;
    }
    uart_puts("GPU: mode ");
    uart_puthex(width);
    uart_puts("x");
    uart_puthex(height);
    uart_puts("\n");

    /* RESOURCE_CREATE_2D (0x0101): resource_id@24, format@28,
     * width@32, height@36 (40 bytes total; no stride/size fields).
     * Format 1 = B8G8R8A8_UNORM. */
    gpu_begin(0x0101u);
    {
        unsigned int *c = (unsigned int *)gpu_cmd;
        c[6] = 1;
        c[7] = 1;
        c[8] = width;
        c[9] = height;
    }
    resp = gpu_finish(40u, 64u);
    uart_puts("GPU: create_2d resp=");
    uart_puthex(resp);
    uart_puts("\n");
    if (!gpu_resp_ok(resp)) {
        uart_puts("GPUFAIL: create_2d\n");
        return;
    }

    /* Fill the backing store with a border+gradient pattern.
     * No division anywhere in this file: -nostdlib has no libgcc, so
     * / and % would pull in __aeabi_uidiv and fail the link. */
    for (y = 0; y < height; y++) {
        unsigned int gv = 0x40u + ((y >> 1) & 0x7Fu);
        for (x = 0; x < width; x++) {
            unsigned char *p = gpu_pixels + (y * width + x) * 4u;
            if (x < 8u || y < 8u || x >= width - 8u || y >= height - 8u) {
                p[0] = 0xFF;
                p[1] = 0xFF;
                p[2] = 0xFF;
                p[3] = 0xFF;
            } else {
                p[0] = (unsigned char)(0x40u + ((x >> 2) & 0x7Fu));
                p[1] = (unsigned char)gv;
                p[2] = 0x80;
                p[3] = 0xFF;
            }
        }
    }

    /* RESOURCE_ATTACH_BACKING (0x0106): resource_id@24, nr_entries@28,
     * entry {addr u64@32, length u32@40, padding@44}. */
    gpu_begin(0x0106u);
    {
        unsigned int *c = (unsigned int *)gpu_cmd;
        unsigned long long *addr =
            (unsigned long long *)(gpu_cmd + 32);
        unsigned int *len = (unsigned int *)(gpu_cmd + 40);
        c[6] = 1; /* resource_id */
        c[7] = 1; /* nr_entries */
        *addr = (unsigned long long)(unsigned int)gpu_pixels;
        *len = width * height * 4u;
    }
    resp = gpu_finish(48u, 64u);
    uart_puts("GPU: attach resp=");
    uart_puthex(resp);
    uart_puts("\n");
    if (!gpu_resp_ok(resp)) {
        uart_puts("GPUFAIL: attach\n");
        return;
    }

    /* SET_SCANOUT (0x0103): rect@24 (x,y,w,h), scanout_id@40,
     * resource_id@44 (per QEMU's virtio_gpu.h). */
    gpu_begin(0x0103u);
    {
        unsigned int *c = (unsigned int *)(gpu_cmd + 24);
        c[0] = 0;
        c[1] = 0;
        c[2] = width;
        c[3] = height;
        c[4] = 0;
        c[5] = 1;
    }
    resp = gpu_finish(48u, 64u);
    uart_puts("GPU: scanout resp=");
    uart_puthex(resp);
    uart_puts("\n");
    if (!gpu_resp_ok(resp)) {
        uart_puts("GPUFAIL: scanout\n");
        return;
    }

    /* TRANSFER_TO_HOST_2D (0x0105): rect@24, offset u64@40,
     * resource_id@48. */
    gpu_begin(0x0105u);
    {
        unsigned int *c = (unsigned int *)(gpu_cmd + 24);
        unsigned long long *off = (unsigned long long *)(gpu_cmd + 40);
        c[0] = 0;
        c[1] = 0;
        c[2] = width;
        c[3] = height;
        *off = 0;
        c[6] = 1;
    }
    resp = gpu_finish(56u, 64u);
    uart_puts("GPU: transfer resp=");
    uart_puthex(resp);
    uart_puts("\n");
    if (!gpu_resp_ok(resp)) {
        uart_puts("GPUFAIL: transfer\n");
        return;
    }

    /* RESOURCE_FLUSH (0x0104): rect@24, resource_id@40. */
    gpu_begin(0x0104u);
    {
        unsigned int *c = (unsigned int *)(gpu_cmd + 24);
        c[0] = 0;
        c[1] = 0;
        c[2] = width;
        c[3] = height;
        c[4] = 1;
    }
    resp = gpu_finish(48u, 64u);
    uart_puts("GPU: flush resp=");
    uart_puthex(resp);
    uart_puts("\n");
    if (!gpu_resp_ok(resp)) {
        uart_puts("GPUFAIL: flush\n");
        return;
    }

    uart_puts("FIREEMU_SMOKE_FRAME_OK\n");
}

/* ------------------------------------------------------------------ */
/* Minimal virtio-input driver: posts event buffers on queue 0 and   */
/* polls for host-injected key/absolute-pointer events. Proves the   */
/* adapter's input path (console -> virtio-input) end-to-end.        */
/* ------------------------------------------------------------------ */

struct inp_event {
    unsigned short type;
    unsigned short code;
    unsigned int value;
};

static struct vq_desc inp_desc[64];
static struct vq_avail inp_avail;
static volatile struct vq_used inp_used;
static struct inp_event inp_events[16];
static volatile unsigned char *inp_notify_base;
static unsigned int inp_notify_off;
static unsigned int inp_notify_mult = 1;
static unsigned int inp_qsize;
static unsigned short inp_avail_tail;

static void inp_notify(void)
{
    __asm__ volatile("dsb" ::: "memory");
    *(volatile unsigned short *)(inp_notify_base +
                                 inp_notify_off * inp_notify_mult) = 0;
}

/* Set up one virtio-input device (keyboard or tablet subtype) at
 * devfn, post event buffers and poll until a key and/or abs-pointer
 * event arrives or the idle-spin cap expires. Returns flags:
 * 1 = KEY_A seen, 2 = ABS_X+ABS_Y seen. */
static int input_run_one(unsigned int devfn)
{
    unsigned int bar_bases[6];
    struct virtio_cap common, notify, device_cfg;
    volatile unsigned char *ccfg;
    unsigned int f1;
    unsigned int zi;
    unsigned int nbuf;
    unsigned short seen = 0;
    unsigned int spins = 0;
    unsigned int ev_prints = 0;
    int key_ok = 0, seen_x = 0, seen_y = 0, ptr_ok = 0;
    int flags = 0;
    int i;

    inp_notify_mult = 1;
    uart_puts("INPUT: device at devfn ");
    uart_puthex(devfn);
    uart_puts("\n");

    for (i = 0; i < 6; i++) {
        bar_bases[i] = 0;
    }
    {
        int prev64 = 0;
        for (i = 0; i < 6; i++) {
            int is64 = 0;
            if (prev64) {
                prev64 = 0;
                continue;
            }
            bar_bases[i] = program_bar(devfn, (unsigned int)i, &is64);
            prev64 = is64;
        }
    }
    pcicfg(devfn, 0)[1] |= 0x6u;

    if (!find_virtio_cap(devfn, 1, &common, bar_bases) ||
        !find_virtio_cap(devfn, 2, &notify, bar_bases) ||
        !find_virtio_cap(devfn, 4, &device_cfg, bar_bases)) {
        uart_puts("INPUTFAIL: virtio caps missing\n");
        return 0;
    }
    {
        volatile unsigned char *ncap =
            (volatile unsigned char *)(ECAM_BASE + (devfn << 12) +
                                       notify.cfg_pos);
        if (ncap[2] >= 20) {
            unsigned int mult = *(volatile unsigned int *)(ncap + 16);
            if (mult != 0) {
                inp_notify_mult = mult;
            }
        }
    }
    ccfg = (volatile unsigned char *)common.bar_base + common.offset;

#define ICC32(off) (*(volatile unsigned int *)(ccfg + (off)))
#define ICC16(off) (*(volatile unsigned short *)(ccfg + (off)))
#define ICC8(off) (*(volatile unsigned char *)(ccfg + (off)))

    ICC8(0x14) = 0;
    {
        unsigned int spins2 = 0;
        while (ICC8(0x14) != 0 && spins2 < 1000000u) {
            spins2++;
        }
        if (ICC8(0x14) != 0) {
            uart_puts("INPUTFAIL: reset stuck\n");
            return 0;
        }
    }
    ICC8(0x14) = 1;
    ICC8(0x14) |= 2;
    ICC32(0x00) = 1;
    f1 = ICC32(0x04);
    ICC32(0x08) = 0;
    ICC32(0x0C) = 0;
    ICC32(0x08) = 1;
    ICC32(0x0C) = f1 & 1u; /* VIRTIO_F_VERSION_1 */
    ICC8(0x14) |= 4;
    if ((ICC8(0x14) & 4) == 0) {
        uart_puts("INPUTFAIL: FEATURES_OK rejected\n");
        return 0;
    }

    {
        unsigned int *wp;
        wp = (unsigned int *)inp_desc;
        for (zi = 0; zi < sizeof(inp_desc) / 4u; zi++) { wp[zi] = 0; }
        wp = (unsigned int *)&inp_avail;
        for (zi = 0; zi < sizeof(inp_avail) / 4u; zi++) { wp[zi] = 0; }
        wp = (unsigned int *)&inp_used;
        for (zi = 0; zi < sizeof(inp_used) / 4u; zi++) { wp[zi] = 0; }
        for (zi = 0; zi < sizeof(inp_events) / 4u; zi++) {
            ((unsigned int *)inp_events)[zi] = 0;
        }
    }

    ICC16(0x16) = 0;
    inp_qsize = ICC16(0x18);
    if (inp_qsize < 2u || inp_qsize > 64u) {
        uart_puts("INPUTFAIL: eventq size ");
        uart_puthex(inp_qsize);
        uart_puts("\n");
        return 0;
    }
    *(volatile unsigned long long *)(ccfg + 0x20) =
        (unsigned long long)(unsigned int)inp_desc;
    *(volatile unsigned long long *)(ccfg + 0x28) =
        (unsigned long long)(unsigned int)&inp_avail;
    *(volatile unsigned long long *)(ccfg + 0x30) =
        (unsigned long long)(unsigned int)&inp_used;
    ICC32(0x20) = (unsigned int)inp_desc;
    ICC32(0x24) = 0;
    ICC32(0x28) = (unsigned int)&inp_avail;
    ICC32(0x2C) = 0;
    ICC32(0x30) = (unsigned int)&inp_used;
    ICC32(0x34) = 0;
    ICC16(0x1C) = 1;
    inp_notify_base = (volatile unsigned char *)notify.bar_base +
                      notify.offset;
    inp_notify_off = ICC16(0x1E);
    ICC8(0x14) |= 8; /* DRIVER_OK */
    uart_puts("INPUT: status=");
    uart_puthex(ICC8(0x14));
    uart_puts("\n");

    {
        /* NB: byte-wise reads only — device-config MMIO faults on
         * misaligned accesses (the earlier u32 @dcfg+6 probe hung
         * the guest before any buffer was posted). virtio_input_
         * config: select@0 subsel@1 size@2, union @8; absinfo
         * max is the second u32 of the union (@12). */
        volatile unsigned char *dcfg = (volatile unsigned char *)(
            (volatile unsigned char *)device_cfg.bar_base +
            device_cfg.offset);
        unsigned int xmax;
        dcfg[0] = 0;
        dcfg[1] = 1; /* EV_KEY */
        __asm__ volatile("dsb" ::: "memory");
        uart_puts("INPUT: evkey size=");
        uart_puthex(dcfg[2]);
        dcfg[0] = 0;
        dcfg[1] = 3; /* EV_ABS */
        __asm__ volatile("dsb" ::: "memory");
        xmax = (unsigned int)dcfg[12] |
               ((unsigned int)dcfg[13] << 8) |
               ((unsigned int)dcfg[14] << 16) |
               ((unsigned int)dcfg[15] << 24);
        uart_puts(" abs size=");
        uart_puthex(dcfg[2]);
        uart_puts(" absmax=");
        uart_puthex(xmax);
        uart_puts("\n");
    }

    nbuf = inp_qsize < 16u ? inp_qsize : 16u;
    for (zi = 0; zi < nbuf; zi++) {
        inp_desc[zi].addr =
            (unsigned long long)(unsigned int)&inp_events[zi];
        inp_desc[zi].len = 8;
        inp_desc[zi].flags = DESC_F_WRITE;
        inp_desc[zi].next = 0;
        inp_avail.ring[zi] = (unsigned short)zi;
    }
    __asm__ volatile("dsb" ::: "memory");
    inp_avail.idx = (unsigned short)nbuf;
    inp_avail_tail = (unsigned short)nbuf;
    inp_notify();

    /* Break on either event type: a keyboard device can only
     * produce EV_KEY, a tablet only EV_ABS. Flags accumulate
     * across devices in input_smoke_test(). */
    while (!key_ok && !ptr_ok) {
        if (inp_used.idx != seen) {
            unsigned int id =
                inp_used.ring[seen & (inp_qsize - 1u)].id;
            struct inp_event *ev = &inp_events[id & 15u];
            seen++;
            if (ev->type != 0 && ev_prints < 80u) {
                ev_prints++;
                uart_puts("INPUT: ev t=");
                uart_puthex(ev->type);
                uart_puts(" c=");
                uart_puthex(ev->code);
                uart_puts(" v=");
                uart_puthex(ev->value);
                uart_puts("\n");
            }
            if (ev->type == 1 && ev->code == 30u && ev->value >= 1u &&
                !key_ok) {
                key_ok = 1;
                uart_puts("FIREEMU_SMOKE_INPUT_KEY_OK\n");
            }
            if (ev->type == 3) {
                if (ev->code == 0u) { seen_x = 1; }
                if (ev->code == 1u) { seen_y = 1; }
                if (seen_x && seen_y && !ptr_ok) {
                    ptr_ok = 1;
                    uart_puts("FIREEMU_SMOKE_INPUT_PTR_OK\n");
                }
            }
            inp_avail.ring[inp_avail_tail & (inp_qsize - 1u)] =
                (unsigned short)id;
            inp_avail_tail++;
            __asm__ volatile("dsb" ::: "memory");
            inp_avail.idx = inp_avail_tail;
            /* NB: do NOT kick here — add-backs are not read until
             * the next queue kick (split-queue semantics); the
             * harness re-notifies on each injected event, which
             * is what makes this repost visible to QEMU. */
        } else if (++spins > 400000000u) {
            /* Poll budget: must span many harness injection rounds
             * (150 ms cadence) even on a fast native-TCG host where
             * 20M spins elapse in well under a second; on nested
             * TCG the loop breaks on the first delivered event. */
            break;
        }
    }

    if (key_ok) { flags |= 1; }
    if (ptr_ok) { flags |= 2; }
    uart_puts("INPUT: devfn done key=");
    uart_puthex((unsigned int)key_ok);
    uart_puts(" ptr=");
    uart_puthex((unsigned int)ptr_ok);
    uart_puts("\n");
    return flags;
}

static void input_smoke_test(void)
{
    unsigned int devfns[2];
    int nfound = 0;
    int flags = 0;
    unsigned int devfn;
    int i;

    uart_puts("INPUT: scanning PCI\n");
    for (devfn = 0; devfn < 0x100u && nfound < 2; devfn++) {
        volatile unsigned int *cfg = pcicfg(devfn, 0);
        unsigned int id = cfg[0];
        unsigned int vendor = id & 0xFFFFu;
        unsigned int device = id >> 16;
        /* virtio-input subtypes (keyboard/tablet) share type 18:
         * PCI id 0x1052 modern (0x1012 transitional). */
        if (vendor == 0x1AF4u && (device == 0x1052u || device == 0x1012u)) {
            devfns[nfound++] = devfn;
            uart_puts("INPUT: virtio-input devfn ");
            uart_puthex(devfn);
            uart_puts("\n");
        }
    }
    if (!nfound) {
        uart_puts("INPUTFAIL: no virtio keyboard/tablet found\n");
        return;
    }

    uart_puts("INPUT: waiting\n");
    for (i = 0; i < nfound; i++) {
        flags |= input_run_one(devfns[i]);
    }

    if (flags == 3) {
        uart_puts("FIREEMU_SMOKE_INPUT_OK\n");
    } else {
        uart_puts("INPUTFAIL: flags=");
        uart_puthex((unsigned int)flags);
        uart_puts("\n");
    }
}
