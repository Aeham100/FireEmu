#!/usr/bin/env python3
"""Extract QEMU's exact link inputs for qemu-system-arm from its rsp file.

Meson's link command for the emulator is a response file
(`cc ... @qemu-system-arm.rsp`) containing every object file and
library. Depending on meson version/options the build tree holds .a
archives, .so files, loose objects, or a mix — but the rsp is always
ground truth for what the emulator was linked from. The smoke workflow
links the adapter + driver against exactly those inputs.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated input list (.o/.a/.so paths, relative to
the build dir when they live under it).
"""
import pathlib
import re
import subprocess
import sys


def rsp_candidates(bdir: pathlib.Path):
    rsps = sorted(bdir.rglob("*.rsp"))
    # Prefer the emulator's own response file.
    rsps.sort(key=lambda p: (0 if "qemu-system-arm" in p.name else 1, str(p)))
    return rsps


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"
    bdir = pathlib.Path(build)

    inputs = []

    # Preferred source: the emulator link response file.
    rsps = rsp_candidates(bdir)
    print("DIAG rsp-files:", [str(p) for p in rsps[:5]])
    for rp in rsps:
        if "qemu-system-arm" not in rp.name:
            continue
        try:
            toks = rp.read_text().split()
        except OSError as e:
            print(f"DIAG rsp-read-error: {rp}: {e}")
            continue
        inputs = [t for t in toks if t.endswith((".o", ".a", ".so"))]
        print(f"DIAG rsp {rp}: tokens={len(toks)} inputs={len(inputs)}")
        break

    # Fallback: ninja commands (older meson without rsp link lines).
    if not inputs:
        out = subprocess.run(
            ["ninja", "-C", build, "-t", "commands", "qemu-system-arm"],
            capture_output=True, text=True, check=False,
        ).stdout
        lines = [l for l in out.splitlines()
                 if re.search(r" -o qemu-system-arm( |$)", l)]
        print("DIAG fallback linklines:", len(lines))
        if lines:
            inputs = [t for t in lines[-1].split()
                      if t.endswith((".o", ".a", ".so"))]

    counts = {s: sum(1 for t in inputs if t.endswith(s)) for s in (".o", ".a", ".so")}
    print("DIAG input-counts:", counts)
    print("DIAG inputs-head:", " ".join(inputs[:12])[:500])
    pathlib.Path(out_path).write_text(
        "\n".join(inputs) + ("\n" if inputs else ""))


if __name__ == "__main__":
    main()
