#!/usr/bin/env python3
"""Extract QEMU's own library list for qemu-system-arm from ninja.

Meson's library output layout (which .a/.so files a build produces, and
whether the link line uses a response file) varies by version and
options, so instead of guessing paths we ask ninja for the exact link
command of the built emulator and pull out its library inputs. The
smoke workflow then links the adapter against precisely those files,
in a --start-group, mirroring how the emulator itself was linked.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated library list (build-dir-relative paths).
"""
import pathlib
import re
import subprocess
import sys


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"

    out = subprocess.run(
        ["ninja", "-C", build, "-t", "commands", "qemu-system-arm"],
        capture_output=True, text=True, check=False,
    ).stdout
    lines = [l for l in out.splitlines()
             if re.search(r" -o qemu-system-arm( |$)", l)]
    print("DIAG linklines:", len(lines))
    line = lines[-1] if lines else ""
    print("DIAG linkcmd-head:", line[:300])

    tokens = []
    for tok in line.split():
        if tok.startswith("@"):
            rp = pathlib.Path(build) / tok[1:]
            print("DIAG rsp:", tok)
            tokens += rp.read_text().split()
        else:
            tokens.append(tok)

    libs = [x for x in tokens if x.endswith((".a", ".so"))]
    print("DIAG libs-count:", len(libs))
    print("DIAG libs:", " ".join(libs)[:900])
    pathlib.Path(out_path).write_text("\n".join(libs) + "\n")


if __name__ == "__main__":
    main()
