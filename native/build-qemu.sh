#!/usr/bin/env bash
# FireEmu — build the QEMU-based native emulation core for Android.
#
# This script cross-compiles QEMU (arm-softmmu, TCG) for Android ABIs using
# the NDK. The adapter (native/qemu_adapter.c) embeds QEMU in-process
# (qemu_init + qemu_main_loop on adapter threads) — no root/KVM, and no
# subprocess binary (modern Android forbids exec-ing app-dir binaries).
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
# Status: EXPERIMENTAL. The adapter currently wires QEMU's generic
# "virt" machine. Mozilla goldfish/ranchu emulator builds and retail
# Firefox OS devices (Flame, Nexus 4, ...) need machine models that
# upstream QEMU does not ship; those stay blocked (see native/README.md).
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

echo "==> Staging archives and headers into $BUILD_DIR"
mkdir -p "$BUILD_DIR/lib" "$BUILD_DIR/include"
# All static archives from the QEMU build tree (meson layout varies by
# version; CMake links them as a group, so order does not matter).
find . -name '*.a' -exec cp {} "$BUILD_DIR/lib/" \;
count="$(find "$BUILD_DIR/lib" -name '*.a' | wc -l)"
if [ "$count" -eq 0 ]; then
  echo "error: no static archives were produced by the QEMU build" >&2
  exit 1
fi
echo "    staged $count archives"
# Headers: upstream include/ tree plus build-generated headers
# (config-host.h, qapi/*.h, qemu/version.h) — the adapter compiles
# against exactly this set.
cp -r "$QEMU_SRC/include/." "$BUILD_DIR/include/"
cp -f config-host.h "$BUILD_DIR/include/" 2>/dev/null || true
cp -f qemu/version.h "$BUILD_DIR/include/qemu/" 2>/dev/null || true
cp -f qapi/*.h "$BUILD_DIR/include/qapi/" 2>/dev/null || true
popd >/dev/null

if [ ! -f "$WORK_DIR/native/qemu_adapter.c" ]; then
  echo "error: $WORK_DIR/native/qemu_adapter.c is missing" >&2
  exit 1
fi
echo "==> Adapter present (native/qemu_adapter.c); contract header is the checked-in app/src/main/cpp/fireemu_qemu.h"

echo "==> Done. Build FireEmu with:"
echo "    ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=$BUILD_DIR"
