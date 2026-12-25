/* Linker script for the smoke-test guest kernel: load at the base of
 * the virt machine's RAM (0x40000000) where QEMU's ELF loader places a
 * -kernel ELF and jumps to its entry point. */
ENTRY(_start)
SECTIONS
{
  . = 0x40000000;
  .text : {
    *(.text.start)
    *(.text*)
    *(.rodata*)
  }
  .data : { *(.data*) }
  .bss : {
    *(.bss*)
    *(COMMON)
  }
  /DISCARD/ : {
    *(.eh_frame*)
    *(.comment*)
    *(.note*)
  }
}
