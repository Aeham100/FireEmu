#!/usr/bin/env bash
# FireEmu — build the QEMU-based native emulation core for Android.
#
# This script cross-compiles QEMU (arm-softmmu, TCG) for Android ABIs using
# the NDK, following the approach proven by the Limbo emulator: full-system
# ARM emulation inside a normal app, no root and no KVM required.
#
# It is intentionally explicit and fail-fast: every missing prerequisite
# stops the build with a message instead of producing a half-linked core.
#
# Usage:
#   native/build-qemu.sh <ndk-dir> <build-dir> [abi]
#     abi: arm64-v8a (default) | x86_64 | armeabi-v7a
#
# After a successful run, build FireEmu with the core linked:
#   ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=<build-dir>
#
# Status: EXPERIMENTAL. The script targets Mozilla's goldfish/ranchu
# emulator builds. Retail Firefox OS device images (Flame, Nexus 4, ...)
# additionally require an exact hardware machine model and will not boot
# under a generic machine — FireEmu's compatibility checker says so.
set -euo pipefail

NDK_DIR="${1:?usage: build-qemu.sh <ndk-dir> <build-dir> [abi]}"
BUILD_DIR="${2:?usage: build-qemu.sh <ndk-dir> <build-dir> [abi]}"
ABI="${3:-arm64-v8a}"
QEMU_VERSION="${QEMU_VERSION:-9.0.2}"
WORK_DIR="$(cd "$(dirname "$0")/.." && pwd)"

case "$ABI" in
  arm64-v8a)   TRIPLE="aarch64-linux-android"; API=26 ;;
  x86_64)      TRIPLE="x86_64-linux-android"; API=26 ;;
  armeabi-v7a) TRIPLE="armv7a-linux-androideabi"; API=26 ;;
  *) echo "error: unsupported ABI '$ABI'" >&2; exit 1 ;;
esac

TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"
CC="$TOOLCHAIN/bin/${TRIPLE}${API}-clang"
CXX="$TOOLCHAIN/bin/${TRIPLE}${API}-clang++"
if [ ! -x "$CC" ]; then
  echo "error: NDK clang not found at $CC" >&2
  echo "Install the NDK (ndkVersion in app/build.gradle.kts) or pass the right <ndk-dir>." >&2
  exit 1
fi

for tool in git meson ninja pkg-config python3; do
  command -v "$tool" >/dev/null 2>&1 || { echo "error: required tool '$tool' not found" >&2; exit 1; }
done

mkdir -p "$BUILD_DIR"
QEMU_SRC="$BUILD_DIR/qemu-$QEMU_VERSION"
if [ ! -d "$QEMU_SRC" ]; then
  echo "==> Cloning QEMU $QEMU_VERSION (github.com/qemu/qemu)"
  git clone --depth 1 --branch "v$QEMU_VERSION" \
    https://github.com/qemu/qemu.git "$QEMU_SRC"
fi

# glib and pixman are not shipped by the NDK; they must be cross-compiled
# first and their .pc files exposed via PKG_CONFIG_PATH. Building them is
# out of scope for this script's defaults — set PKG_CONFIG_PATH (and
# CFLAGS/LDFLAGS if needed) to a sysroot that provides them, e.g. a
# Termux-style cross sysroot or your own glib/pixman builds.
if ! pkg-config --exists glib-2.0 pixman-1 2>/dev/null; then
  echo "error: glib-2.0 and pixman-1 .pc files not found for the Android target." >&2
  echo "Cross-compile glib and pixman for $TRIPLE and point PKG_CONFIG_PATH at them, then re-run." >&2
  exit 1
fi

echo "==> Configuring QEMU for $ABI ($TRIPLE, API $API)"
mkdir -p "$BUILD_DIR/qemu-out-$ABI"
pushd "$BUILD_DIR/qemu-out-$ABI" >/dev/null
"$QEMU_SRC/configure" \
  --target-list=arm-softmmu \
  --cross-prefix="$TOOLCHAIN/bin/${TRIPLE}${API}-" \
  --cc="$CC" --cxx="$CXX" \
  --disable-kvm --disable-werror --disable-docs --disable-gtk --disable-sdl \
  --disable-slirp --disable-curses --disable-vnc --disable-spice \
  --enable-tcg --static-pie=no 2>&1 | tee configure.log || {
    echo "error: QEMU configure failed; see configure.log" >&2; exit 1; }

echo "==> Building QEMU (this takes a while)"
ninja -j"$(nproc 2>/dev/null || echo 4)"

echo "==> Staging archives into $BUILD_DIR"
for lib in arm-softmmu/libqemu-arm-softmmu.a libcommon.a libblock.a libui.a \
           libchardev.a libhw.a libmigration.a libio.a libauthz.a libcrypto.a \
           libmonitor.a; do
  src="arm-softmmu/$lib"
  [ -f "$src" ] || src="$lib"
  if [ -f "$src" ]; then
    cp "$src" "$BUILD_DIR/$(basename "$lib")"
  else
    echo "warning: expected archive $lib not produced; check the QEMU build layout" >&2
  fi
done
cp "$QEMU_SRC/include/qapi/qapi-types-block-core.h" "$BUILD_DIR/include/" 2>/dev/null || true
popd >/dev/null

# Generate the small adapter header the JNI bridge compiles against. The
# adapter implementation (ARM machine wiring: goldfish/ranchu, display
# surface handover to Android, input injection, sensor forwarding) lives
# in native/qemu_adapter.c in this repository's roadmap; the build fails
# loudly until that file exists so nobody ships a stub pretending to be
# a linked core.
ADAPTER_SRC="$WORK_DIR/native/qemu_adapter.c"
if [ ! -f "$ADAPTER_SRC" ]; then
  echo "error: $ADAPTER_SRC does not exist yet." >&2
  echo "The QEMU archives are built, but the FireEmu machine adapter (system wiring" >&2
  echo "for goldfish/ranchu, display/input/sensor glue) is the remaining piece of" >&2
  echo "work tracked in docs/COMPATIBILITY.md. Until it lands, builds must use the" >&2
  echo "interface stub, and FireEmu will (correctly) report the core as not linked." >&2
  exit 2
fi

cat > "$WORK_DIR/app/src/main/cpp/fireemu_qemu.h" <<'EOF'
#pragma once
// GENERATED by native/build-qemu.sh — do not edit by hand.
#ifdef __cplusplus
extern "C" {
#endif
const char* fireemu_qemu_version(void);
const char* const* fireemu_qemu_supported_machines(void);
int fireemu_qemu_supports_save_states(void);
int fireemu_qemu_supports_snapshots(void);
char* fireemu_qemu_start(const char* firmware_csv, const char* sdcard_path,
                         const char* userdata_path, const char* machine,
                         int width, int height, int ram_mb, int cpu_cores);
int fireemu_qemu_pause(void);
int fireemu_qemu_resume(void);
int fireemu_qemu_stop(void);
int fireemu_qemu_snapshot(const char* output_path);
int fireemu_qemu_save_state(const char* output_path);
int fireemu_qemu_restore_state(const char* input_path);
double fireemu_qemu_get_fps(void);
#ifdef __cplusplus
}
#endif
EOF

echo "==> Done. Build FireEmu with:"
echo "    ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=$BUILD_DIR"
