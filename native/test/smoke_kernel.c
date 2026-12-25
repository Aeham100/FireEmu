/*
 * Freestanding smoke-test guest kernel for the FireEmu QEMU adapter.
 *
 * Built for QEMU's "virt" machine (ARMv7-A, cortex-a15): writes a marker
 * line to the PL011 UART0 at 0x09000000 (the adapter routes the guest
 * serial port to <userdata>/qemu-serial.log) and then idles in WFI.
 * The host driver (adapter_smoke.c) asserts on that marker, which proves
 * the whole path: adapter argv construction -> qemu_init -> TCG boot of
 * the wrapped boot.img kernel -> guest execution.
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
}
