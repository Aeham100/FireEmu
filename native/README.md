# FireEmu native core (`libfireemu_core.so`)

FireEmu boots genuine Firefox OS guests with a **QEMU-based system
emulation core** cross-compiled for Android (TCG software emulation —
no root, no KVM, which Android apps cannot use anyway). This directory
contains everything needed to build and link that core.

## What ships by default

`app/src/main/cpp/fireemu_core.cpp` is compiled into `libfireemu_core.so`
for every ABI. By default it is an **interface stub**:

- `nativeVersion()` → `"fireemu-core 0.0.0.1-stub (QEMU not linked)"`
- `nativeSupportedMachines()` → empty
- `nativeStart(...)` → an `ERROR:` string explaining the guest was not started
- pause/resume/stop/snapshot/save/restore → `false`, FPS → `-1` (unknown)

The Kotlin side (`NativeCoreBridge`) treats any version containing
`stub` or `not linked` as *not linked*. The UI then shows precise build
instructions. **FireEmu never draws a fake Firefox OS screen**, pauses a
picture, or reports FPS for a guest that is not running.

## Building the real core

```bash
# 1. Cross-compile everything for Android arm64-v8a with the NDK
#    (libffi, libiconv, PCRE2, glib, pixman, libslirp, then QEMU arm-softmmu;
#    all from pinned sources — no prebuilt sysroot needed):
native/build-qemu.sh "$ANDROID_NDK_HOME" /tmp/fireemu-qemu arm64-v8a

# 2. Build the app with the core linked (arm64-v8a only, see ABI notes):
./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=/tmp/fireemu-qemu
```

`build-qemu.sh` fails fast with an actionable message at every missing
prerequisite (NDK clang, meson/ninja, downloads).

**Status: the full linked build works in CI, and the cross-built
arm64 core is executed in CI — statically and dynamically.**
The `android-qemu.yml` workflow cross-compiles the entire stack,
links `libfireemu_core.so` against it (standalone CMake
link-check), then statically links the adapter + smoke driver
against the same staged arm64 archives and *runs* that binary
under `qemu-aarch64` user-mode emulation with the bundled pc-bios
assets. It then loads the **shipped `libfireemu_core.so` through
the real Android Bionic `linker64`** (extracted from an API 28
arm64 system image) under `qemu-aarch64`. In both executions —
and in the host-side `adapter-smoke.yml` run — the freestanding
smoke guest boots to its serial marker, honors
pause/resume/stop/second-start refusal, and drives the attached
`virtio-gpu-pci` device (create/attach/scanout/transfer/flush)
to draw a pattern that the host frame callback verifiably
receives, and a minimal guest virtio-input driver observes
host-injected key and absolute-pointer events delivered through
the attached `virtio-keyboard-pci`/`virtio-tablet-pci` devices
(`FIREEMU_REQUIRE_INPUT` gate in all three executions). The
workflow then builds the real APK with
`-PfireemuWithQemu=true` and verifies the package contains the
QEMU core plus the bundled pc-bios ROM assets.

What that does **not** yet prove: execution under ART on a
physical device (CI uses `qemu-aarch64` user-mode emulation with
the real Bionic linker and libraries, not Android's app process),
and booting genuine Firefox OS firmware (needs a
retail/emulator machine model — see below). No Firefox OS
version is claimed as supported until a real image reaches Gaia.

## Embedding strategy

Two QEMU-on-Android shapes exist; only one is viable for FireEmu:

- **Subprocess binary** (`qemu-system-arm` executed as a child process,
  as older ports like Limbo did): modern Android (10+) forbids executing
  binaries from app-owned writable directories (W^X policy + SELinux),
  so this cannot ship in a Play-compatible, no-root app.
- **In-process library** (chosen): QEMU's `arm-softmmu` objects are
  linked into `libfireemu_core.so` and driven from a dedicated native
  thread inside FireEmu's own process. Display frames come from QEMU's
  graphical console surface, copied into the host `Surface`; touch and
  keyboard input go back through QEMU's input API
  (`qemu_input_event_send`-style absolute-pointer/key events).

Consequences the adapter must respect:

- QEMU assumes a `main()`-style process environment (glib main loop,
  signals, threads). The adapter owns that loop on its thread and the
  Kotlin side only sends commands (start/pause/resume/stop) across JNI.
- **One guest VM per process lifetime.** QEMU's global state does not
  support cleanly tearing down and re-creating a second machine in the
  same process. Switching firmware therefore means stopping the engine
  thread and, in the worst case, restarting the process (Android makes
  this cheap via a dedicated `:emulator` process) — the app must never
  silently reuse a half-torn-down VM.
- TCG JIT needs executable anonymous mappings; that is permitted for
  in-process JITs on Android (unlike file execution above).

## Machine models: the hard constraint

Linking QEMU is necessary but not sufficient — a guest also needs a
*machine* that matches its kernel and drivers:

- Upstream QEMU (9.x) has **no** MSM8225 (Flame), APQ8064 (Nexus 4) or
  other retail Firefox OS SoC models, and no `goldfish`/`ranchu` machine
  (those live in Google's Android Emulator fork). Retail B2G images are
  therefore blocked by design until exact SoC models exist; the
  compatibility checker says so instead of failing obscurely at boot.
- Mozilla's *emulator* builds target goldfish/ranchu. Booting one under
  upstream QEMU needs either porting that machine + devices from the
  AOSP emulator fork (large, GPLv2 — licence-compatible with this
  project, but a major piece of work), or building B2G kernels for
  QEMU's generic `virt` machine (no such official kernels exist).
- Until one of those paths produces a genuine image reaching Gaia,
  **no Firefox OS version is claimed as supported**, regardless of how
  well the adapter links. `docs/COMPATIBILITY.md` tracks this honestly.

## Remaining adapter work (tracked, not faked)

Linking QEMU archives is only half the job. The adapter must wire:

1. **Machine selection** — 🔵 done in adapter: only `virt` starts;
   anything else returns an `ERROR:` string instead of crashing (see
   "Machine models" above for why goldfish/ranchu/retail stay blocked).
   The adapter requests `virt,highmem=off`: with QEMU's default
   `highmem=on` the PCIe ECAM/MMIO windows sit above 4GB, unreachable
   for 32-bit guests (Firefox OS kernels included); `highmem=off`
   keeps ECAM at `0x3f000000` and the MMIO window at `0x10000000`.
2. **Display handover** — 🔵 adapter registers a display-change
   listener and invokes the host frame callback with the guest surface
   (called with the BQL held; the host must copy pixels). The JNI
   bridge copies frames into a native store exposed to Kotlin as
   `EmulatorBackend.latestFrame()` (real guest pixels only). The
   emulator UI now presents them (polled `latestFrame()` → Bitmap in
   `EmulatorScreen`, converted off the main thread) and nothing is
   drawn until a real guest produces frames. The smoke guest's
   virtio-gpu-drawn pattern is asserted end-to-end in CI (host and
   both arm64 executions). Remaining: on-device verification with a
   real guest.
3. **Input injection** — 🔵 adapter attaches `virtio-keyboard-pci`
   + `virtio-tablet-pci` and sends absolute-pointer and key events
   through QEMU's input API (clamped to the 0..0x7FFF range),
   exposed over JNI (`sendPointer`/`sendKey`). The UI wires touch
   (letterbox-mapped to QEMU absolute coordinates) and hardware
   keyboard (`KeyEvent` → QKeyCode table in core) to those calls.
   Proven end-to-end in CI: the smoke guest's virtio-input driver
   observes the harness-injected key press and pointer position in
   all three executions (host, static arm64, Bionic-linker64 arm64).
   Remaining: on-device verification with a bootable guest.
4. **Sensor forwarding** — `SensorManager` → guest Goldfish sensors pipe.
5. **Audio** — 🔵 adapter attaches `intel-hda` + `hda-duplex` backed
   by a `none` audiodev (device present for the guest; deliberately
   silent until host forwarding exists). Remaining: guest audio →
   `AudioTrack`; microphone → `AudioRecord` (runtime permissions
   already declared), plus a guest-visible audio driver.
6. **Storage** — 🔵 adapter attaches system (read-mostly,
   `snapshot=on`), per-device `userdata`, and the virtual SD directory
   as virtio-blk drives; a still-sparse `system.img` is rejected with
   expand-first guidance instead of being handed to QEMU raw.
7. **Network** — 🔵 slirp user-mode networking is built into both
   the host and Android cores and a `virtio-net-pci` device is
   attached (`-netdev user,id=net0`). A guest still needs its own
   virtio-net driver before any of this is usable.

Until the adapter lands and a Mozilla emulator build actually reaches
Gaia under it, no Firefox OS version is claimed as supported — see
[`docs/COMPATIBILITY.md`](../docs/COMPATIBILITY.md) and
[`docs/TESTING.md`](../docs/TESTING.md).

## ABI notes

- `arm64-v8a` — modern phones (primary target). **The linked build
  currently targets arm64-v8a only**: `build-qemu.sh` staging is
  per-ABI, so Gradle restricts `abiFilters` to `arm64-v8a` when
  `fireemuWithQemu=true` (the script accepts other ABIs, but CMake
  would need matching per-ABI staging dirs).
- `armeabi-v7a` — stub builds ship for it; the linked core does not
  (32-bit ARM has no `__int128_t`, which QEMU's headers assume when
  configured for a 64-bit host).
- `x86_64` — stub builds ship for it; the linked core does not yet
  (same per-ABI staging limitation). The guest is still emulated as
  ARM (TCG) regardless of host ABI.
