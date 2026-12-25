#!/usr/bin/env python3
"""Extract QEMU's exact link inputs for qemu-system-arm from build.ninja.

Meson links large executables via a response file captured with
`meson --internal exe --capture qemu-system-arm.rsp -- <args...>`; the
args (objects + libraries) are recorded in the `build qemu-system-arm.rsp:`
stanza of build.ninja. Some meson libraries (link_whole ones such as
libcommon) exist only as loose objects in `<name>.fa.p/` directories
with no archive file at all. This extractor, in order:
  1. parses the rsp-capture command (exact emulator inputs), else
  2. `rspfile_content` of the `build qemu-system-arm:` stanza, else
  3. harvests every .fa/.a/.so archive plus the loose objects of any
     `.fa.p`/`.a.p` directory that has no sibling archive file
     (skipping test-only subprojects whose symbols duplicate real ones).
The smoke workflow links the adapter against the result inside a
--start-group, mirroring how the emulator itself was linked.

Usage: extract_qemu_libs.py <build-dir> <output-list-file>
Prints DIAG lines (workflow failure annotations grep for them) and
writes the newline-separated input list (paths relative to build dir).
"""
import pathlib
import re
import sys

SKIP_PARTS = {"tests", "berkeley-testfloat-3", "contrib"}
LIB_SUFFIXES = (".fa", ".a", ".so")


def _ninja_lines(bdir: pathlib.Path):
    bn = bdir / "build.ninja"
    if not bn.exists():
        print("DIAG build.ninja missing")
        return []
    return bn.read_text(errors="replace").replace("\\\n", " ").splitlines()


def _stanza(lines, header_re):
    """Yield lines of the stanza whose build line matches header_re."""
    for i, line in enumerate(lines):
        if re.match(header_re, line):
            for stanza_line in lines[i + 1:i + 500]:
                if stanza_line.startswith("build "):
                    break
                yield stanza_line
            return


def _inputs_from_tokens(tokens):
    out = []
    for t in tokens:
        t = t.strip('"')
        if t.endswith((".o",) + LIB_SUFFIXES):
            out.append(t)
    return out


def from_rsp_capture(lines):
    for stanza_line in _stanza(lines, r"^build qemu-system-arm\.rsp:"):
        if "command" in stanza_line and "--capture" in stanza_line:
            val = stanza_line.split("command", 1)[1]
            val = val.split("=", 1)[1] if "=" in val else val
            toks = val.split()
            if "--" in toks:
                toks = toks[toks.index("--") + 1:]
            inputs = _inputs_from_tokens(toks)
            print(f"DIAG rsp-capture tokens={len(toks)} inputs={len(inputs)}")
            return inputs
    print("DIAG no rsp-capture stanza")
    return []


def from_rspfile_content(lines):
    rsp_lines = [l for l in lines if "rspfile_content" in l]
    print("DIAG rspfile_content-lines:", len(rsp_lines))
    if rsp_lines:
        print("DIAG rspfile_content-head:", rsp_lines[0].strip()[:250])
    stanza = list(_stanza(lines, r"^build qemu-system-arm:"))
    print("DIAG stanza-lines:", len(stanza))
    if stanza:
        print("DIAG stanza-head:", " ".join(s.strip() for s in stanza)[:900])
    for stanza_line in stanza:
        if "rspfile_content" in stanza_line:
            val = stanza_line.split("rspfile_content", 1)[1]
            val = val.split("=", 1)[1] if "=" in val else val
            inputs = _inputs_from_tokens(val.split())
            print(f"DIAG rspfile_content inputs={len(inputs)}")
            return inputs
    print("DIAG no rspfile_content in stanza")
    return []


def stanza_syslibs(lines):
    libs = []
    for stanza_line in _stanza(lines, r"^build qemu-system-arm:"):
        for tok in stanza_line.split():
            if re.match(r"^-l[\w.+-]+$", tok):
                libs.append(tok)
    print("DIAG stanza-syslibs:", " ".join(sorted(set(libs)))[:400])
    return libs


def from_tree(bdir: pathlib.Path):
    inputs = set()
    for pat in ("*.fa", "*.a", "*.so"):
        for p in bdir.rglob(pat):
            if SKIP_PARTS & set(p.parts):
                continue
            inputs.add(str(p.relative_to(bdir)))
    # Loose-object libraries: <name>.fa.p / <name>.a.p dirs whose archive
    # file does not exist (meson link_whole libraries such as libcommon).
    for pdir in list(bdir.rglob("*.fa.p")) + list(bdir.rglob("*.a.p")):
        if SKIP_PARTS & set(pdir.parts):
            continue
        archive = pdir.parent / pdir.name[:-2]  # strip .p -> .fa/.a file
        if archive.exists():
            continue
        objs = list(pdir.rglob("*.o"))
        for o in objs:
            inputs.add(str(o.relative_to(bdir)))
        print(f"DIAG loose-objects {pdir}: {len(objs)} objects "
              f"(no {archive.name})")
    return sorted(inputs)


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"
    bdir = pathlib.Path(build)
    lines = _ninja_lines(bdir)

    stanza_syslibs(lines)
    inputs = from_rsp_capture(lines)
    source = "rsp-capture"
    if not inputs:
        inputs = from_rspfile_content(lines)
        source = "rspfile_content"
    if not inputs:
        inputs = from_tree(bdir)
        source = "tree-scan"
    print("DIAG source:", source)

    counts = {s: sum(1 for t in inputs if t.endswith(s))
              for s in (".o", ".fa", ".a", ".so")}
    print("DIAG input-counts:", counts)
    print("DIAG inputs-head:", " ".join(inputs[:14])[:600])
    pathlib.Path(out_path).write_text(
        "\n".join(inputs) + ("\n" if inputs else ""))


if __name__ == "__main__":
    main()
