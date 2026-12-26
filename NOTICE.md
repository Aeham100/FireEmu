FireEmu — Notices and third-party attribution
=============================================

FireEmu application code in this repository is licensed under the
Apache License, Version 2.0 (see `LICENSE`), unless a file states
otherwise.

Mozilla / Boot to Gecko components
----------------------------------
Firefox OS, Boot to Gecko (B2G), the Gecko rendering engine and the
Gaia user interface are projects of the Mozilla Foundation and its
contributors, distributed under the Mozilla Public License 2.0 (MPL-2.0)
and other Mozilla licences. **No Mozilla firmware, Gecko binaries or Gaia
sources are bundled with FireEmu.** Users supply their own images,
obtained by their own lawful means. If Mozilla components are ever
vendored into this repository, their original copyright notices and the
MPL-2.0 must be preserved alongside them, and this file updated.

Firefox OS, Boot to Gecko, Gecko and Gaia are trademarks of the Mozilla
Foundation. FireEmu is an independent open-source project and is not
affiliated with, sponsored by, or endorsed by Mozilla.

QEMU (optional native core)
---------------------------
The optional native emulation core links QEMU (https://www.qemu.org),
which is licensed under the GNU General Public License v2 (with portions
under LGPL/BSD licences; see the QEMU source tree for per-file terms).
Building the core with `-DFIREEMU_WITH_QEMU=ON` produces a binary that
combines FireEmu code with QEMU. Correspondingly, the corresponding
source (this repository plus the QEMU revision used) must be made
available under the applicable terms. The default stub build does not
link QEMU.

The directory `app/src/main/assets/qemu-data/` contains QEMU pc-bios
data files (option ROMs: `efi-*.rom`, `pxe-*.rom`, `qboot.rom`, and
`kvmvapic.bin`) taken from the QEMU 9.0.2 source tree
(https://www.qemu.org). These files keep their upstream licences
(per-file terms in the QEMU tree; the EFI ROMs derive from EDK II,
the PXE ROMs from iPXE). They are extracted to the app's private
storage at runtime and handed to QEMU as its data directory; they are
data files for the emulator, not firmware images for any device.

libslirp (user-mode networking, linked core only)
-------------------------------------------------
The linked QEMU core includes libslirp 4.8.0
(https://gitlab.freedesktop.org/slirp/libslirp), built from source by
`native/build-qemu.sh`, for QEMU's user-mode networking backend.
libslirp is distributed under the BSD 3-Clause Licence (see the
libslirp source tree for the full text). The default stub build does
not link libslirp.

Android / Jetpack dependencies
------------------------------
FireEmu depends on AndroidX and Jetpack Compose libraries from Google,
distributed under the Apache License 2.0:
  - androidx.core:core-ktx
  - androidx.activity:activity-compose
  - androidx.lifecycle:lifecycle-runtime-ktx
  - androidx.datastore:datastore-preferences
  - androidx.compose.compose-bom / ui / material3 / material-icons-extended

Kotlin and Kotlinx Coroutines
-----------------------------
The Kotlin programming language, standard library and kotlinx-coroutines
are developed by JetBrains and contributors under the Apache License 2.0.

JUnit (tests)
-------------
JUnit 4 is distributed under the Eclipse Public License 1.0 / Eclipse
Distribution License 1.0.

All third-party components remain under their own licences; this notice
is informational and does not modify those licences.
