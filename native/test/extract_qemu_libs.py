#!/usr/bin/env python3
"""Extract QEMU's library files from a meson build tree for linking.

Meson 1.4 names first-party static libraries with a `.fa` extension
(e.g. libqom.fa, libcommon.fa); subproject libraries keep `.a`/`.so`;
some components may exist only as loose object files. Rather than
guessing the layout, this extractor:
  1. tries the exact emulator link inputs from build.ninja's
     `rspfile_content` (when present), else
  2. harvests every .fa/.a/.so under the build dir (skipping test-only
     subprojects whose symbols duplicate the real ones), then
  3. nm-probes for core system symbols (qemu_init, vm_stop, ...) and
     adds any providing archive — or, if the provider is a loose .o,
     every .o from that provider's object directory.
The smoke workflow links the adapter against the result inside a
--start-group, mirroring how the emulator itself was linked.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated library list (paths relative to build dir).
"""
import pathlib
import re
import subprocess
import sys

SKIP_PARTS = {"tests", "berkeley-testfloat-3"}
CORE_SYMBOLS = ["qemu_init", "qemu_main_loop", "vm_stop",
                "qemu_console_lookup_by_index"]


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


def nm_defines(path: pathlib.Path, symbol: str) -> bool:
    try:
        out = subprocess.run(["nm", str(path)], capture_output=True,
                             text=True, check=False).stdout
    except OSError:
        return False
    return re.search(rf" T {re.escape(symbol)}\b", out) is not None


def probe_providers(bdir: pathlib.Path, inputs):
    """Ensure core system symbols have a providing file in inputs."""
    have = {str(p) for p in inputs}
    extra = []
    candidates = []
    for pat in ("*.fa", "*.a", "*.so", "*.o"):
        for p in bdir.rglob(pat):
            if SKIP_PARTS & set(p.parts):
                continue
            candidates.append(p)
    for sym in CORE_SYMBOLS:
        providers = [p for p in candidates
                     if str(p.relative_to(bdir)) not in have
                     and nm_defines(p, sym)]
        # Also check files already in inputs (for the DIAG record).
        in_inputs = [p for p in candidates
                     if str(p.relative_to(bdir)) in have
                     and nm_defines(p, sym)]
        print(f"DIAG symbol {sym}: in-inputs={[str(p) for p in in_inputs[:2]]} "
              f"extra={[str(p) for p in providers[:3]]}")
        for p in providers:
            rel = str(p.relative_to(bdir))
            if p.suffix == ".o":
                # Loose object: take its whole object directory.
                sibs = sorted(str(x.relative_to(bdir))
                              for x in p.parent.glob("*.o"))
                print(f"DIAG loose-object dir {p.parent}: {len(sibs)} objects")
                extra.extend(sibs)
            else:
                extra.append(rel)
    return extra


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

    extra = probe_providers(bdir, inputs)
    if extra:
        print("DIAG adding", len(extra), "provider files")
        inputs = sorted(set(inputs) | set(extra))

    counts = {s: sum(1 for t in inputs if t.endswith(s))
              for s in (".fa", ".a", ".so", ".o")}
    print("DIAG input-counts:", counts)
    print("DIAG inputs-head:", " ".join(inputs[:14])[:600])
    pathlib.Path(out_path).write_text(
        "\n".join(inputs) + ("\n" if inputs else ""))


if __name__ == "__main__":
    main()
