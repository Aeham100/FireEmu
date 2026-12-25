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


def find_link_line(build: str) -> str:
    """Return the ninja command line that links qemu-system-arm (or '')."""
    attempts = []

    def run(args):
        r = subprocess.run(args, capture_output=True, text=True, check=False)
        print(f"DIAG ninja {' '.join(args[2:])} rc={r.returncode} "
              f"out={len(r.stdout)} err={r.stderr.strip()[:160]!r}")
        return r.stdout

    # 1) Commands for the emulator target only.
    out = run(["ninja", "-C", build, "-t", "commands", "qemu-system-arm"])
    cands = [l for l in out.splitlines()
             if re.search(r" -o qemu-system-arm( |$)", l)]
    attempts.append(("target", cands))

    # 2) All commands; look for the link line among them.
    if not cands:
        out = run(["ninja", "-C", build, "-t", "commands"])
        pats = [
            ("out", r" -o qemu-system-arm( |$)"),
            ("rsp", r"qemu-system-arm.*\.rsp"),
            ("libs", r" -o .*qemu-system-arm.*\.(a|so)\b"),
        ]
        for name, pat in pats:
            hits = [l for l in out.splitlines() if re.search(pat, l)]
            attempts.append((f"all-{name}", hits))
            if hits:
                cands = hits
                break

    print("DIAG attempts:", ", ".join(f"{n}={len(h)}" for n, h in attempts))
    return cands[-1] if cands else ""


def main() -> None:
    build = sys.argv[1] if len(sys.argv) > 1 else "qemu-build"
    out_path = sys.argv[2] if len(sys.argv) > 2 else "/tmp/qemu-libs.txt"
    bdir = pathlib.Path(build)

    print("DIAG exe exists:", (bdir / "qemu-system-arm").exists())
    print("DIAG root entries:", ", ".join(sorted(p.name for p in bdir.iterdir())[:40]))
    objs = list(bdir.rglob("object*.o"))
    print("DIAG object-objs:", len(objs), [str(p) for p in objs[:3]])
    print("DIAG a-files:", len(list(bdir.rglob("*.a"))),
          "so-files:", len(list(bdir.rglob("*.so"))))

    line = find_link_line(build)
    print("DIAG linkcmd-head:", line[:300])

    tokens = []
    for tok in line.split():
        if tok.startswith("@"):
            rp = bdir / tok[1:]
            print("DIAG rsp:", tok)
            tokens += rp.read_text().split()
        else:
            tokens.append(tok)

    libs = [x for x in tokens if x.endswith((".a", ".so"))]
    print("DIAG libs-count:", len(libs))
    print("DIAG libs:", " ".join(libs)[:900])
    pathlib.Path(out_path).write_text("\n".join(libs) + ("\n" if libs else ""))


if __name__ == "__main__":
    main()
