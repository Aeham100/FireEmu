# FireEmu — Firefox OS Emulator for Android

[![Android CI](https://github.com/Aeham100/FireEmu/actions/workflows/android.yml/badge.svg)](https://github.com/Aeham100/FireEmu/actions/workflows/android.yml)

FireEmu (`com.fireemu`, version `0.0.0.1`) is an open-source emulator for
**Firefox OS / Boot to Gecko (B2G)** for Android. Its goal is to run
genuine Firefox OS system images — the real kernel, Gecko runtime and
Gaia interface — inside a normal, no-root Android app, wrapped in a
modern Material 3 Expressive host interface.

> **Honest status (read this first).** FireEmu does **not** simulate the
> Firefox OS interface, and it will never draw a fake boot screen. The
> firmware manager, device profiles, compatibility checker, settings,
> virtual-hardware catalogue, file-manager host side and logging are
> implemented and unit-tested. Actually *executing* a guest requires the
> QEMU-based native core (`libfireemu_core.so`); the default build links
> an interface stub that reports itself as not linked, so the app shows
> precise build instructions instead of pretending to boot. No Firefox
> OS version is listed as supported until a genuine image has passed a
> real boot test — see [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md).
> Remaining native work is tracked in [native/README.md](native/README.md).

## What FireEmu does today

| Area | Status |
|---|---|
| Native Android app, Material 3 Expressive, light/dark themes | ✅ Implemented |
| Multilingual UI (en + es/de/fr/pt/ar, follows system locale, RTL) | ✅ Implemented |
| Firmware Manager: SAF import, streaming SHA-256, content-addressed storage, duplicates never overwrite | ✅ Implemented + unit-tested |
| Firmware detection: ZIP packages, Android boot images (v0–v2), sparse images, ext4, ARM zImage, inner images, `build.prop`/Gecko version identification | ✅ Implemented + unit-tested |
| Compatibility checker (device-image vs emulator-build rules, backend gating, never claims boot-verified from static analysis) | ✅ Implemented + unit-tested |
| Sparse-image expansion (streaming RAW/FILL/DONT_CARE, CRC32 chunk verification, no silent overwrite) | ✅ Implemented + unit-tested |
| Boot sets: grouping separately imported boot/system/userdata parts into one bootable set | ✅ Implemented + unit-tested |
| FireEmu backup/restore with SHA-256 sidecar verification | ✅ Implemented |
| My Devices: genuine-hardware presets (Flame, Nexus S, Nexus 4, Galaxy S II, emulator, tablet) + custom profiles with validation | ✅ Implemented + unit-tested |
| Firefox OS packaged-app import + manifest analysis (web/privileged/certified rules) | ✅ Implemented + unit-tested |
| Virtual-hardware catalogue, honestly labelled Emulated / Host passthrough / Simulated / Unsupported, with permission-gated toggles | ✅ Implemented (host side) |
| File Manager over the per-device virtual SD card (host side) | ✅ Implemented |
| Logs & diagnostics with export | ✅ Implemented |
| Emulator lifecycle state machine + controller (start/pause/resume/restart/stop/snapshot/save-state) | ✅ Implemented + unit-tested |
| Floating-ball emulator controls, FPS/perf surface | ✅ UI implemented; values are real or `—`, never fabricated |
| Booting a guest with the linked QEMU core | 🟡 **Linked APK builds in CI; arm64 core executes in CI — including dynamic loading and guest-drawn frames**: embedded QEMU 9.0.2 (`virt`, 32-bit guests via `highmem=off`) boots a freestanding guest kernel through the adapter on the host (`adapter-smoke.yml` ✅); the Android cross-build (`android-qemu.yml` ✅) links the full core into the app APK (arm64-v8a), executes it statically under `qemu-aarch64`, **and loads the shipped `libfireemu_core.so` through the real Bionic `linker64`** under `qemu-aarch64`. In all three executions the guest drives the attached `virtio-gpu-pci` device and draws a pattern that the host frame callback verifiably receives (asserted in CI), and the guest also observes host-injected key/pointer events through the attached `virtio-keyboard-pci`/`virtio-tablet-pci` devices (guest virtio-input driver; asserted in CI). The adapter also attaches slirp user-net + `virtio-net-pci` and `intel-hda`/`hda-duplex` audio (with a `none` audiodev) — attached is not the same as working: a real guest still needs its own GPU/network/audio/input drivers. The emulator UI renders real guest frames and forwards touch/keyboard input. Still missing: execution under ART on a physical device + a retail-device machine model (see native/README.md) |
| Retail-device images (Flame/Nexus 4/…) booting | ⛔ Requires exact hardware machine models |

Architecture details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) ·
Compatibility matrix: [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) ·
Test plan & status: [docs/TESTING.md](docs/TESTING.md)

## Project identity

- **Application name:** FireEmu
- **Application ID:** `com.fireemu`
- **Version:** `0.0.0.1` (versionCode 1)
- **Platform:** Android (minSdk 26, targetSdk/compileSdk 35)
- **Guest technology:** original Firefox OS / B2G (kernel + Gecko + Gaia), executed by a QEMU ARM system-emulation core (TCG; no root, no KVM)
- **Host UI:** Kotlin + Jetpack Compose, Material 3 Expressive, light/dark
- **Licence:** Apache-2.0 for FireEmu code; Mozilla components (when used) remain MPL-2.0 — see [NOTICE.md](NOTICE.md). No Mozilla firmware is bundled.

## Supported firmware formats (detection)

- ZIP packages (`b2g-*.zip`, OTA `update.zip`, full flash packages):
  entries, inner `boot.img`/`system.img`/`userdata.img`/`recovery.img`,
  `system/build.prop`, Gecko `system/b2g/application.ini`, `system/` and
  `system/b2g/` trees.
- Android boot images (`ANDROID!`, header v0/v1/v2 — including pre-v1
  Firefox OS-era images): kernel/ramdisk sizes, page size, OS version,
  kernel command-line hints.
- Android sparse images (magic `0xED26FF3A`).
- Raw ext4 images (superblock magic).
- ARM `zImage` kernels (magic `0x016F2818`).
- Firefox OS **application** packages: ZIP with root `manifest.webapp`.

Version identification uses explicit Firefox OS strings
(`FirefoxOS_2.2` in build props, `fxos-…` file names) at high confidence,
and Gecko-version mapping (`b2g-37.0.…` file names, `application.ini`)
only at low confidence — Mozilla's `b2g-<gecko>.zip` names
deliberately do **not** masquerade as Firefox OS versions. Target
release lines: 1.0, 1.1, 1.2, 1.3, 1.4, 2.0, 2.1, 2.2, 2.5. *Detected*
is not *supported*: support requires a boot test (see COMPATIBILITY.md).

## Building

Requirements: JDK 17, Android SDK platform 35 + build-tools 35.0.0,
NDK 27.1.12297006 (r27b), CMake 3.22.1 (Android Studio installs these,
or use `sdkmanager`).

```bash
./gradlew :app:testDebugUnitTest   # pure-Kotlin core tests (JVM)
./gradlew :app:assembleDebug       # debug APK with the native stub core
./gradlew :app:installDebug        # install on a connected device/emulator
```

GitHub Actions (`.github/workflows/android.yml`) runs the same commands
on every push: the unit tests and `assembleDebug` build (including the
native stub core for arm64-v8a/armeabi-v7a/x86_64), and uploads the
resulting `fireemu-debug-apk` artifact (~17 MB) to the run page, from
where it can be downloaded and installed directly.

### Releases

Tagged builds are published on the
[Releases page](https://github.com/Aeham100/FireEmu/releases) by
`.github/workflows/release.yml` (push a `v*` tag, or dispatch manually
on the default branch). Each release attaches:

- `FireEmu-<version>-arm64-linked.apk` — full build with the linked
  QEMU core (arm64-v8a);
- `FireEmu-<version>-stub.apk` — UI + stub core (all ABIs);
- `SHA256SUMS.txt`.

Release notes state the honest capability status (see the table above):
genuine Firefox OS firmware does not boot yet, and no version claims
firmware support.

### Linking the real emulation core (experimental)

```bash
native/build-qemu.sh "$ANDROID_NDK_HOME" /tmp/fireemu-qemu arm64-v8a
./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=/tmp/fireemu-qemu
```

See [native/README.md](native/README.md) for prerequisites and the
remaining adapter work. The script fails loudly at every missing piece
instead of producing a core that pretends to work.

## Using FireEmu

1. **Firmware Manager → Import**: pick a genuine Firefox OS image/package
   with the system file picker. FireEmu copies it into app storage,
   hashes it (SHA-256), analyses it and stores metadata. Identical
   re-imports are reported as duplicates; nothing is ever silently
   replaced or corrupted.
2. Open a firmware to see detection details and the compatibility
   verdict for the selected device + backend.
3. **My Devices**: pick a preset (Flame, Nexus 4, …) or create a custom
   profile (CPU/RAM/storage/resolution are validated).
4. **Run** opens the emulator screen with the floating-ball controls.
   With no linked native core, FireEmu explains exactly why the guest
   cannot start and where the logs/build instructions are.
5. **Backup** exports a firmware plus a verification sidecar; importing
   a FireEmu backup verifies SHA-256 before storing.
6. **Applications** imports Firefox OS packaged apps and checks them
   (certified system apps are correctly refused as user-installable).

## Repository layout

```
app/src/main/java/com/fireemu/
  core/        Pure Kotlin (no Android imports): firmware analysis,
               compatibility rules, device profiles, emulator state
               machine/backend interfaces, JNI bridge, logs, settings,
               virtual-hardware catalogue. JVM-unit-tested.
  data/        Android layer: SAF import/export, repositories,
               DataStore settings, FireEmuViewModel.
  ui/          Compose Material 3 Expressive screens (9 sections +
               emulator screen with floating ball).
app/src/main/cpp/   JNI stub core (+ QEMU-linked build glue).
app/src/test/       JUnit tests for the core.
app/src/main/res/   Strings in en/es/de/fr/pt/ar, adaptive icon, themes.
native/             QEMU cross-build script + adapter documentation.
docs/               ARCHITECTURE / COMPATIBILITY / TESTING.
```

## Testing

- `testDebugUnitTest` runs the core suite (firmware parsing for all
  supported formats, version identification, compatibility rules,
  lifecycle state machine, controller behaviour incl. the
  "never fake a running guest" rule, app-manifest analysis, log store).
- Manual/device testing checklist mapped to the project requirements:
  [docs/TESTING.md](docs/TESTING.md). Items that need a booted guest are
  marked blocked until the native core is linked and boot-tested; they
  are **not** checked off on faith.

## Licence & attribution

FireEmu code: Apache License 2.0 (`LICENSE`). Firefox OS, Boot to
Gecko, Gecko and Gaia are Mozilla projects under the Mozilla Public
License 2.0; FireEmu is not affiliated with or endorsed by Mozilla and
bundles no Mozilla firmware. Third-party notices: `NOTICE.md`.
