# FireEmu testing plan & status

Legend: ✅ automated · 🔵 implemented, manual verification pending ·
⛔ blocked on linked native core · ❌ not implemented

## Automated (runs in CI via `:app:testDebugUnitTest`)

| # | Area | Coverage |
|---|---|---|
| A1 | SHA-256 known-vector | ✅ |
| A2 | Boot image v0/v1 parsing incl. legacy FxOS-era header, OS-version decoding, cmdline hints | ✅ synthetic fixtures |
| A3 | Sparse image header parse | ✅ |
| A4 | ext4 magic, ARM zImage magic, unknown/empty rejection | ✅ |
| A5 | ZIP package analysis: entries, inner images, `build.prop`, Gecko `application.ini`, b2g tree | ✅ |
| A6 | Version identification: explicit (HIGH), Gecko-mapping (LOW), `b2g-<gecko>.zip` not misread as FxOS version | ✅ |
| A7 | Corrupt/truncated ZIP handling | ✅ |
| A8 | Compatibility rules: retail-device block, missing-backend block, missing system/boot, ready-for-boot-test, never BOOT_VERIFIED statically | ✅ |
| A9 | Emulator state machine transitions incl. invalid events; controller refuses to fake RUNNING; FPS null until backend reports | ✅ |
| A10 | Native bridge probe on JVM (unlinked path + stub/real version contract) | ✅ |
| A11 | Device profile validation, presets sane | ✅ |
| A12 | FxOS app manifest analysis: web/privileged/certified, missing manifest | ✅ |
| A13 | LogStore ring-buffer eviction + export | ✅ |
| A14 | Settings validation; hardware catalogue labelling | ✅ |
| A15 | Native adapter compiles against genuine QEMU 9.0.2 headers (`gcc -fsyntax-only` in CI `native-check.yml`) | ✅ |

Synthetic fixtures use genuine on-disk formats with tiny payloads; the
analyzer never executes any of it. Real-image fixtures (with redistribution
rights) should be added to CI as SHA-256-pinned downloads from Mozilla's
archive where licences permit.

## Manual / device checklist (project requirements §10)

| # | Requirement | Status | How to verify |
|---|---|---|---|
| 1 | Android installation & startup | 🔵 | CI builds debug APK; install on device, cold-start timing, no crash on first frame |
| 2 | Firmware import & detection | 🔵 | Import real 1.0–2.5 images/packages; check report vs `fastboot` listing/`build.prop` |
| 3 | Firefox OS booting | ⛔ | Needs linked core; pass criteria in COMPATIBILITY.md |
| 4 | Home screen / Gaia | ⛔ | Observe real Gaia after boot |
| 5 | System navigation | 🔵 adapter path implemented; ⛔ on-device | Touch injection through adapter; needs linked core + guest |
| 6 | Applications install/uninstall | ⛔ guest-side; 🔵 host-side check | Host checker ✅; in-guest install after boot |
| 7 | Touchscreen & keyboard | 🔵 adapter path implemented; ⛔ on-device | Pointer/key injection in adapter; needs linked core + guest |
| 8 | Audio & graphics | 🔵 display/FPS path in adapter; ⛔ on-device | Adapter frame callback + FPS counter; needs linked core + guest |
| 9 | Virtual hardware | 🔵 catalogue/UI; ⛔ guest effect | Toggle each item, boot, verify guest view matches label |
| 10 | File management | 🔵 | Host-side SD browsing ✅; verify guest sees same files after boot |
| 11 | Firmware backup & restore | 🔵 | Export backup, delete, re-import, hash equality (logic unit-tested) |
| 12 | Emulator controls (floating ball) | 🔵 | UI present; actions verified against real backend once linked |
| 13 | Save/restore states | ⛔ | Capability-gated; QEMU savevm path |
| 14 | Performance & memory | 🔵 | Host heap shown live; measure guest FPS + APK memory on device |
| 15 | Long-duration stability | ⛔ | 2h+ session per supported version once bootable |
| 16 | Android compatibility | 🔵 | minSdk 26 / target 35; test on oldest supported + latest Android |
| 17 | Multilingual support | 🔵 | Switch system locale (en/es/de/fr/pt/ar), incl. RTL layout check for ar |
| 18 | Every FxOS version individually | ⛔ | One genuine image per release line (see COMPATIBILITY.md) |

## Regression rule

Any change to `core/`, the native adapter, or build configuration
re-runs: A1–A14 automatically, plus the manual rows it touches. A
previously boot-verified version that stops booting is immediately
demoted in COMPATIBILITY.md — the app must not keep claiming it.
