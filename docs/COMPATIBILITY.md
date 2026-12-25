# FireEmu compatibility — truth table

Project rule: **a Firefox OS version or device is only "supported" after
a genuine image of it has boot-tested successfully in FireEmu** (guest
reaches Gaia, version confirmed from inside the guest, logged). Until
then every entry below is a *target*, not a claim.

## Firefox OS release lines

| Release | Detected by analyzer | Boot-verified in FireEmu | Notes |
|---|---|---|---|
| 1.0 | ✅ (explicit strings / Gecko 18) | ❌ Not yet | Needs ARM emulator build + QEMU machine; low-RAM profiles may be required by the guest |
| 1.1 | ✅ | ❌ Not yet | Gecko 18 shared with 1.0 — detection is low-confidence without explicit strings |
| 1.2 | ✅ | ❌ Not yet | |
| 1.3 | ✅ | ❌ Not yet | Flame's first releases |
| 1.4 | ✅ | ❌ Not yet | |
| 2.0 | ✅ | ❌ Not yet | |
| 2.1 | ✅ | ❌ Not yet | |
| 2.2 | ✅ (e.g. `FirefoxOS_2.2` base_os prop on Flame builds) | ❌ Not yet | |
| 2.5 | ✅ | ❌ Not yet | Final major release; Gecko-44-based builds map low-confidence |

Community/other builds are detected when they expose the same metadata
and are reported as untested (checker warning), never silently
upgraded to "compatible".

## Image kinds × backend

| Artefact | Detected | Executable today |
|---|---|---|
| Mozilla emulator build package / images (goldfish, ranchu, generic) | ✅ | ⛔ Blocked: adapter exists and is CI-verified against QEMU 9.0.2 headers; needs the Android cross-linked core + a machine model these kernels can drive (native/README.md) |
| Retail device images — Flame, Nexus 4 (mako), Nexus S (otoro), Galaxy S II (i9100), others | ✅ (codename detection) | ⛔ Blocked: needs exact per-device machine models; checker blocks with explanation |
| OTA `update.zip` (unpacked `system/` tree) | ✅ | ⛔ Same backend gating; also needs matching boot/kernel from the same build |
| Sparse `system.img` / `boot.img` | ✅ (header parsed) | ⛔ Needs unsparse step in backend loader |
| Firefox OS packaged apps (`manifest.webapp`) | ✅ checked (web/privileged/certified) | ⛔ Installation happens in-guest once a guest can run; certified apps refused by design |

## Backend capability matrix

| Capability | Stub build (default) | Linked QEMU build (target) |
|---|---|---|
| Library loads | ✅ (`libfireemu_core.so` present) | ✅ |
| Executes guest | ❌ Reports stub version; UI explains | 🔵 Adapter implemented (`qemu_init`/`qemu_main_loop`, `virt` only); Android cross-link not yet CI-proven |
| Pause/resume/restart/stop | ❌ Honest failures | 🔵 Implemented in adapter (`vm_stop`/`vm_resume`/shutdown request); unverified on-device |
| Snapshots | ❌ `supportsSnapshots=false` | ❌ Adapter returns false until a monitor transport is wired |
| Save/restore states | ❌ `supportsSaveStates=false` | ❌ Adapter returns false until a monitor transport is wired |
| FPS reporting | ❌ `null` (shown as `—`) | 🔵 Frame counter in adapter display callback; unverified on-device |

## How to move an entry to "supported"

1. Link the QEMU core for the ABI being tested (`native/build-qemu.sh`).
2. Boot a *genuine* image of that exact release/device (SHA-256 recorded).
3. Confirm from inside the guest: Settings → Device Information version,
   Gecko version, and that Gaia home screen/apps actually respond.
4. Record the boot log export + screenshot hashes in this file, set the
   firmware's boot-verified flag, flip the table row, and only then
   describe the release as supported in the UI/README.
5. Re-run after every backend or image change; a single regression
   moves the entry back to untested.
