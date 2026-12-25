# FireEmu native core (`libfireemu_core.so`)

FireEmu boots genuine Firefox OS guests with a **QEMU-based system
emulation core** cross-compiled for Android (TCG, no root, no KVM — the
same approach as the Limbo emulator). This directory contains everything
needed to build and link that core.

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
prerequisite (NDK clang, meson/ninja, glib/pixman pkg-config files, and —
until it lands — the machine adapter `native/qemu_adapter.c`).

## Remaining adapter work (tracked, not faked)

Linking QEMU archives is only half the job. The adapter must wire:

1. **Machine selection** — `goldfish`/`ranchu` for Mozilla emulator
   builds; retail devices (Flame `flame`, Nexus 4 `mako`, …) need exact
   SoC machine models and are reported blocked by the compatibility
   checker until those exist.
2. **Display handover** — guest framebuffer → Android `Surface`
   (the Emulator screen reserves the surface; nothing is drawn until a
   real guest produces frames).
3. **Input injection** — touch/keyboard events from the host view.
4. **Sensor forwarding** — `SensorManager` → guest Goldfish sensors pipe.
5. **Audio** — guest audio → `AudioTrack`; microphone → `AudioRecord`
   (runtime permissions already declared).
6. **Storage** — `system.img` (unsparsed if needed) as a read-mostly
   drive, per-device `userdata` image, and the virtual SD directory
   managed by FireEmu's File Manager.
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
