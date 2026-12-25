#!/usr/bin/env python3
"""Wrap a kernel ELF in an Android boot image (header v0).

The FireEmu adapter classifies firmware files by magic: a raw zImage or
an ANDROID! boot image. Our smoke kernel is a plain ELF, so we wrap it
in a minimal v0 boot.img; the adapter's boot-image split then extracts
it back out and passes it to QEMU as -kernel, exercising exactly the
same code path a real boot.img takes.

Usage: make_smoke_bootimg.py <kernel-elf> <output-boot.img>
"""
import struct
import sys

PAGE_SIZE = 2048


def page_pad(data: bytes) -> bytes:
    return data + b"\0" * ((-len(data)) % PAGE_SIZE)


def main() -> None:
    if len(sys.argv) != 3:
        raise SystemExit("usage: make_smoke_bootimg.py <kernel-elf> <output-boot.img>")
    with open(sys.argv[1], "rb") as f:
        kernel = f.read()

    # boot_img_hdr v0: magic, kernel_size/addr, ramdisk_size/addr,
    # second_size/addr, tags_addr, page_size, dt_size, os_version,
    # name[16], cmdline[512], id[8], extra_cmdline[1024] == 1632 bytes.
    header = struct.pack(
        "<8s10I16s512s8I1024s",
        b"ANDROID!",
        len(kernel), 0x40008000,  # kernel_size, kernel_addr (advisory)
        0, 0x40800000,            # ramdisk_size, ramdisk_addr
        0, 0,                     # second_size, second_addr
        0x40000100,               # tags_addr
        PAGE_SIZE, 0, 0,          # page_size, dt_size, os_version
        b"",
        b"",
        0, 0, 0, 0, 0, 0, 0, 0,
        b"",
    )
    assert len(header) == 1632, len(header)

    with open(sys.argv[2], "wb") as f:
        f.write(page_pad(header))
        f.write(page_pad(kernel))
    print(f"wrote {sys.argv[2]} (kernel {len(kernel)} bytes, page {PAGE_SIZE})")


if __name__ == "__main__":
    main()
