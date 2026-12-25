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
# 1. Build QEMU arm-softmmu for Android (needs NDK + glib/pixman cross builds):
native/build-qemu.sh "$ANDROID_NDK_HOME" /tmp/fireemu-qemu arm64-v8a

# 2. Build the app with the core linked:
./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=/tmp/fireemu-qemu
```

`build-qemu.sh` fails fast with an actionable message at every missing
prerequisite (NDK clang, meson/ninja, glib/pixman pkg-config files).
The machine adapter `native/qemu_adapter.c` is checked in and compiles
against upstream QEMU 9.0.2 headers — the `native-check.yml` workflow
is green, syntax-checking the adapter against a pinned QEMU 9.0.2 tree
whose QAPI headers are generated exactly as upstream does (from the
master `qapi-schema.json`). That proves the adapter matches the 9.0.2
embedding APIs (`qemu_init`/`qemu_main_loop`, display-change listener,
input events); it is **not** yet proof of a full Android cross-link,
which still needs `build-qemu.sh` + `-PfireemuWithQemu=true` with an
NDK clang and glib/pixman cross sysroots.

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
2. **Display handover** — 🔵 adapter registers a display-change
   listener and invokes the host frame callback with the guest surface
   (called with the BQL held; the host must copy pixels). Wiring that
   callback into an Android `Surface` is verified only once the core
   is linked on-device; nothing is drawn until a real guest produces
   frames.
3. **Input injection** — 🔵 adapter sends absolute-pointer and key
   events through QEMU's input API (clamped to the 0..0x7FFF range);
   on-device verification pending a linked core and a bootable guest.
4. **Sensor forwarding** — `SensorManager` → guest Goldfish sensors pipe.
5. **Audio** — guest audio → `AudioTrack`; microphone → `AudioRecord`
   (runtime permissions already declared).
6. **Storage** — 🔵 adapter attaches system (read-mostly,
   `snapshot=on`), per-device `userdata`, and the virtual SD directory
   as virtio-blk drives; a still-sparse `system.img` is rejected with
   expand-first guidance instead of being handed to QEMU raw.
7. **Network** — user-mode NAT via the host connection.

Until the adapter lands and a Mozilla emulator build actually reaches
Gaia under it, no Firefox OS version is claimed as supported — see
[`docs/COMPATIBILITY.md`](../docs/COMPATIBILITY.md) and
[`docs/TESTING.md`](../docs/TESTING.md).

## ABI notes

- `arm64-v8a` — modern phones (primary target).
- `armeabi-v7a` — older 32-bit devices; QEMU TCG ARM-on-ARM works but is
  slow; Firefox OS 1.x/2.x guests are themselves ARMv7.
- `x86_64` — emulators/Chromebooks; the guest is still emulated as ARM
  (TCG), matching how Mozilla's x86 emulator builds could also be used
  once a machine model for them is wired.
