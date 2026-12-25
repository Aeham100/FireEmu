#!/usr/bin/env python3
"""Extract QEMU's exact link inputs for qemu-system-arm.

Meson links the emulator via a response file (`cc ... @qemu-system-arm.rsp`);
the rsp file itself is deleted after the build, but its full content is
recorded in build.ninja as the `rspfile_content` variable of the
`build qemu-system-arm:` stanza. That content lists every object file
and library the emulator was linked from — ground truth regardless of
whether the build produced .a archives, .so files, or loose objects.

Fallback (older meson without rsp links): every .o under the build dir
outside test-only subprojects, plus all .a/.so files.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated input list (paths relative to build dir
when they live under it).
"""
import pathlib
import re
import sys


def from_build_ninja(bdir: pathlib.Path):
    bn = bdir / "build.ninja"
    if not bn.exists():
        print("DIAG build.ninja missing")
        return []
    text = bn.read_text(errors="replace").replace("\\\n", " ")
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if re.match(r"^build qemu-system-arm:", line):
            for stanza_line in lines[i:i + 60]:
                if "rspfile_content" in stanza_line:
                    val = stanza_line.split("rspfile_content", 1)[1]
                    val = val.split("=", 1)[1] if "=" in val else val
                    toks = [t.strip('"') for t in val.split()]
                    inputs = [t for t in toks
                              if t.endswith((".o", ".a", ".so"))]
                    print(f"DIAG rspfile_content tokens={len(toks)} "
                          f"inputs={len(inputs)}")
                    return inputs
            print("DIAG qemu-system-arm stanza without rspfile_content")
            return []
    print("DIAG no qemu-system-arm stanza in build.ninja")
    return []


def fallback_all_objects(bdir: pathlib.Path):
    skip_parts = {"tests", "berkeley-testfloat-3"}
    inputs = []
    for pat in ("*.o", "*.a", "*.so"):
        for p in bdir.rglob(pat):
            if skip_parts & set(p.parts):
                continue
            inputs.append(str(p.relative_to(bdir)))
    print("DIAG fallback inputs:", len(inputs))
    return sorted(inputs)


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"
    bdir = pathlib.Path(build)

    inputs = from_build_ninja(bdir)
    if not inputs:
        inputs = fallback_all_objects(bdir)

    counts = {s: sum(1 for t in inputs if t.endswith(s))
              for s in (".o", ".a", ".so")}
    print("DIAG input-counts:", counts)
    print("DIAG inputs-head:", " ".join(inputs[:12])[:500])
    pathlib.Path(out_path).write_text(
        "\n".join(inputs) + ("\n" if inputs else ""))


if __name__ == "__main__":
    main()
