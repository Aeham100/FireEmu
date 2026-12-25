# FireEmu architecture

## Layers

```
┌──────────────────────────────────────────────────────────────┐
│ UI (Compose, Material 3 Expressive)                          │
│   Home · My Devices · Firmware · Applications · Settings     │
│   Virtual Hardware · File Manager · Logs · About · Emulator  │
├──────────────────────────────────────────────────────────────┤
│ ViewModel (FireEmuViewModel)                                 │
│   repositories · log store · emulator controller · state     │
├──────────────────────────────┬───────────────────────────────┤
│ Android data layer (data/)   │ Pure Kotlin core (core/)      │
│   SAF import/export          │   firmware analysis           │
│   DataStore settings         │   compatibility checker       │
│   JSON sidecars/devices      │   device profiles             │
│                              │   emulator state machine      │
│                              │   backend abstraction + JNI   │
│                              │   logs, settings, hardware    │
├──────────────────────────────┴───────────────────────────────┤
│ Native core (app/src/main/cpp, libfireemu_core.so)           │
│   JNI stub (default)  →  QEMU arm-softmmu adapter (linked)   │
└──────────────────────────────────────────────────────────────┘
```

The `core/` package has **no Android imports**. It compiles and is
unit-tested on a desktop JVM (`testDebugUnitTest`), and the same code
ships in the APK. Android-specific work (SAF, DataStore, files) lives
in `data/`; screens in `ui/` only render ViewModel state.

## Firmware pipeline

1. **Import** (`FirmwareRepository.importFromUri`): stream-copy from a
   `content://` Uri to a temp file while computing SHA-256. FireEmu
   backups (`payload/…` + `fireemu-backup.json` in one ZIP) are detected
   and verified against their sidecar hash/size before anything is kept.
2. **Store**: content-addressed as `<sha256>__<sanitized-name>` under
   `filesDir/firmware/`. An existing identical hash ⇒ duplicate report;
   the stored bytes are never overwritten. A `<sha256>.fireemu.json`
   sidecar records the analysis report + import metadata.
3. **Analyse** (`FirmwareAnalyzer`): bounded, execution-free inspection —
   ZIP entries (≤20k, metadata text ≤1 MiB/entry), boot-image header
   (v0/v1/v2 incl. legacy FxOS-era layout), sparse header, ext4 magic,
   ARM zImage magic. Produces a `FirmwareReport`.
4. **Identify** (`FxOsVersions`, `detectFxOsVersion`): explicit FxOS
   strings (high confidence) → Mozilla/Gaia props (medium) →
   Gecko-version mapping (low). `b2g-<gecko>.zip` file names are treated
   as Gecko versions, matching Mozilla's naming.
5. **Check** (`CompatibilityChecker`): pure rules over
   (reports × device profile × backend capabilities) → itemised verdict.
   Overall can be `BLOCKED`, `NEEDS_ATTENTION`, `READY_FOR_BOOT_TEST`,
   or `BOOT_VERIFIED` — the last is **only** reachable with an explicit
   `bootVerified=true` supplied by a real post-boot observation.
6. **Run** (`EmulatorController`): state-machine-guarded delegation to
   the backend. With no linked core it fails honestly (see below).

## Emulation backend contract

`core/emu/EmulatorBackend.kt` defines the only execution interface:

- `start(EmulatorConfig)` — profile + verified firmware files + SD/userdata dirs + machine model.
- `pause/resume/restart/stop`, `snapshot`, `saveState/restoreState`, `currentFps` (null until a backend measures real frames).
- `capabilities`: library loaded? core linked? version, machine models,
  snapshot/save-state support, human-readable unavailable reason.

`NativeCoreBridge` probes `libfireemu_core.so` through the
`NativeCore` JNI class and exposes a backend accordingly:

- library missing / load failure → `UnavailableBackend` with the cause;
- library present but version string contains `stub`/`not linked` →
  `UnavailableBackend` describing the stub build;
- version mentions QEMU and machines are advertised → `JniBackend`.

The default CMake build compiles the stub in `app/src/main/cpp/`
implementing the identical JNI surface with honest negative answers.
The linked build (`-DFIREEMU_WITH_QEMU=ON`, see `native/`) swaps the
implementations for QEMU calls without changing Kotlin code.

`EmulatorStateMachine` (`STOPPED → STARTING → RUNNING ⇄ PAUSED`,
`RESTART`, `FAIL`, `STOP`) rejects invalid transitions without changing
state; the controller only enters `RUNNING` after the backend reports a
successful start. If pause/resume is refused by the backend, the
controller rolls the machine back / marks `FAILED` rather than lying.

## Virtual hardware honesty model

`core/hardware/VirtualHardware.kt` labels every device
`EMULATED`, `HOST_PASSTHROUGH` (with its Android permission),
`SIMULATED` (virtual SIM/telephony/SMS — never touches real networks),
or `UNSUPPORTED` (NFC, FM radio). Toggles are persisted user intent
passed to the backend at guest start; passthrough items request their
runtime permission when enabled. Nothing is faked before a backend
exists: the emulator screen shows an empty display area until a linked
core produces real frames.

## Storage layout (app-private)

```
filesDir/
  firmware/<sha256>__<name>            imported firmware (content-addressed)
  firmware/<sha256>.fireemu.json       analysis sidecars
  fxos-apps/<sha256>__<name>           Firefox OS app packages
  fxos-apps/<sha256>.fireemu-app.json  app sidecars
  devices.json                         device profiles + selection
  virtual-sd/<deviceId>/sdcard/        guest SD card contents (File Manager)
  virtual-sd/<deviceId>/userdata/      guest userdata partition area
  states/                              save-state files
datastore: fireemu_settings            theme, defaults, toggles, hardware
```

Firmware images are excluded from Android Auto Backup / device transfer
(multi-megabyte; restore via FireEmu backup export instead).

## Threading

Imports, analysis, backup/restore and backend calls run on
`Dispatchers.IO`; UI state is exposed via `StateFlow`. Progress during
import is reported back to the Firmware screen. The log store is a
bounded (2000-entry) ring buffer, safepublication via copy-on-read.

## Why QEMU (and its limits)

Booting B2G means booting an ARM Linux kernel plus an Android-derived
userspace (init, vold, rild, …) plus Gecko/Gaia. The only realistic
no-root execution vehicle inside an Android app is userspace full-system
emulation (QEMU TCG, as proven by Limbo). Two hard limits shape the
compatibility rules:

1. **Emulator builds** (goldfish/ranchu/generic) target a generic
   virtual machine — a QEMU backend can plausibly boot them.
2. **Retail device images** (Flame, Nexus 4, Galaxy S II, …) assume
   exact SoC hardware (display controller, modem, sensors, partition
   layout). A generic machine cannot boot them; each needs its own
   machine model. The checker blocks these explicitly instead of
   letting users discover a hang.
