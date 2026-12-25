#!/usr/bin/env python3
"""Extract QEMU's library files from a meson build tree for linking.

Meson 1.4 names first-party static libraries with a `.fa` extension
(e.g. libqom.fa, libcommon.fa) whose object dirs are `libqom.fa.p/`;
subproject libraries keep `.a`/`.so`. A naive `find -name '*.a'`
therefore misses almost all of QEMU. This extractor harvests every
library file (.fa/.a/.so) under the build dir (excluding test-only
subprojects whose symbols duplicate the real ones), or — when present —
the exact input list from the emulator link's `rspfile_content` in
build.ninja. The smoke workflow links the adapter against the result
inside a --start-group, mirroring how the emulator itself was linked.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated library list (paths relative to build dir).
"""
import pathlib
import re
import sys

SKIP_PARTS = {"tests", "berkeley-testfloat-3"}


def from_build_ninja(bdir: pathlib.Path):
    bn = bdir / "build.ninja"
    if not bn.exists():
        return []
    lines = bn.read_text(errors="replace").replace("\\\n", " ").splitlines()
    for i, line in enumerate(lines):
        if not re.match(r"^build qemu-system-arm:", line):
            continue
        for stanza_line in lines[i + 1:i + 500]:
            if stanza_line.startswith("build "):
                break
            if "rspfile_content" in stanza_line:
                val = stanza_line.split("rspfile_content", 1)[1]
                val = val.split("=", 1)[1] if "=" in val else val
                toks = [t.strip('"') for t in val.split()]
                inputs = [t for t in toks
                          if t.endswith((".fa", ".a", ".so"))]
                print(f"DIAG rspfile_content tokens={len(toks)} "
                      f"libs={len(inputs)}")
                return inputs
        print("DIAG stanza without rspfile_content")
        return []
    print("DIAG no qemu-system-arm stanza")
    return []


def from_tree(bdir: pathlib.Path):
    inputs = []
    for pat in ("*.fa", "*.a", "*.so"):
        for p in bdir.rglob(pat):
            if SKIP_PARTS & set(p.parts):
                continue
            inputs.append(str(p.relative_to(bdir)))
    return sorted(set(inputs))


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"
    bdir = pathlib.Path(build)

    inputs = from_build_ninja(bdir)
    source = "rspfile_content"
    if not inputs:
        inputs = from_tree(bdir)
        source = "tree-scan"
    print("DIAG source:", source)

    counts = {s: sum(1 for t in inputs if t.endswith(s))
              for s in (".fa", ".a", ".so")}
    print("DIAG input-counts:", counts)
    print("DIAG inputs-head:", " ".join(inputs[:14])[:600])
    pathlib.Path(out_path).write_text(
        "\n".join(inputs) + ("\n" if inputs else ""))


if __name__ == "__main__":
    main()
