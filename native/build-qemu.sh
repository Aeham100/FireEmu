#!/usr/bin/env bash
# FireEmu — build the QEMU-based native emulation core for Android.
#
# This script cross-compiles, for one Android ABI:
#   1. libffi   (only if the NDK sysroot does not ship it)
#   2. glib     (meson; static)
#   3. pixman   (meson; static)
#   4. QEMU     (arm-softmmu, TCG; static archives)
# and stages the archives + headers into <build-dir>/{lib,include} where
# app/src/main/cpp/CMakeLists.txt links them (see native/README.md).
#
# The embedding adapter (native/qemu_adapter.c) drives QEMU in-process
# (qemu_init + qemu_main_loop on adapter threads) — no root/KVM, and no
# subprocess binary (modern Android forbids exec-ing app-dir binaries).
#
# QEMU data files (option ROMs such as efi-virtio.rom): the app bundles
# the pc-bios ROMs under app/src/main/assets/qemu-data/ and extracts
# them to private storage at runtime (QemuRuntimeFiles). When QEMU is
# built without an install prefix it cannot find ROMs by itself, and a
# missing ROM makes device realise exit(1) in-process — the bundled
# assets exist precisely to prevent that.
#
# Usage:
#   native/build-qemu.sh <ndk-dir> <build-dir> [abi]
#     abi: arm64-v8a (default) | x86_64 | armeabi-v7a
#
# Fast path: set FIREEMU_GLIB_PREFIX=<prefix> to use prebuilt cross
# glib/pixman (with lib/pkgconfig/*.pc) instead of building them.
#
# After a successful run, build FireEmu with the core linked:
#   ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=<build-dir>
#
# Status: EXPERIMENTAL. The adapter currently wires QEMU's generic
# "virt" machine. Retail Firefox OS devices (Flame, Nexus 4, ...) need
# machine models that upstream QEMU does not ship; those stay blocked
# (see native/README.md).
set -euo pipefail

NDK_DIR="${1:?usage: build-qemu.sh <ndk-dir> <build-dir> [abi]}"
BUILD_DIR="${2:?usage: build-qemu.sh <ndk-dir> <build-dir> [abi]}"
ABI="${3:-arm64-v8a}"
QEMU_VERSION="${QEMU_VERSION:-9.0.2}"
GLIB_VERSION="${GLIB_VERSION:-2.80.5}"
PIXMAN_VERSION="${PIXMAN_VERSION:-0.43.2}"
LIBFFI_VERSION="${LIBFFI_VERSION:-3.4.6}"
WORK_DIR="$(cd "$(dirname "$0")/.." && pwd)"

case "$ABI" in
  arm64-v8a)   TRIPLE="aarch64-linux-android";    API=26; MESON_CPU_FAMILY="aarch64"; MESON_CPU="aarch64" ;;
  x86_64)      TRIPLE="x86_64-linux-android";     API=26; MESON_CPU_FAMILY="x86_64";  MESON_CPU="x86_64" ;;
  armeabi-v7a) TRIPLE="armv7a-linux-androideabi"; API=26; MESON_CPU_FAMILY="arm";     MESON_CPU="armv7a" ;;
  *) echo "error: unsupported ABI '$ABI'" >&2; exit 1 ;;
esac

TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"
CC="$TOOLCHAIN/bin/${TRIPLE}${API}-clang"
CXX="$TOOLCHAIN/bin/${TRIPLE}${API}-clang++"
AR="$TOOLCHAIN/bin/llvm-ar"
STRIP="$TOOLCHAIN/bin/llvm-strip"
SYSROOT_NDK="$TOOLCHAIN/sysroot"
if [ ! -x "$CC" ]; then
  echo "error: NDK clang not found at $CC" >&2
  echo "Install the NDK (ndkVersion in app/build.gradle.kts) or pass the right <ndk-dir>." >&2
  exit 1
fi

for tool in git meson ninja pkg-config python3 curl tar; do
  command -v "$tool" >/dev/null 2>&1 || { echo "error: required tool '$tool' not found" >&2; exit 1; }
done

mkdir -p "$BUILD_DIR"
STAGE="$BUILD_DIR/sysroot-$ABI"          # staged glib/pixman/libffi prefix
PKGDIR="$STAGE/lib/pkgconfig"
mkdir -p "$STAGE/lib" "$STAGE/include" "$PKGDIR" "$BUILD_DIR/lib" "$BUILD_DIR/include"

# Cross pkg-config must ONLY see our staged .pc files (+ the ones we
# write for NDK-provided zlib below), never the host's. LIBDIR replaces
# the default search path; PATH is set as well because meson rewrites
# one of the two when invoking pkg-config for the cross machine — with
# both set, our staged dir is found either way and host .pc files stay
# invisible (LIBDIR suppresses the default path when present).
export PKG_CONFIG_LIBDIR="$PKGDIR"
export PKG_CONFIG_PATH="$PKGDIR"

fetch_tarball() {
  # fetch_tarball <url> <destdir> — returns non-zero on download failure
  # so callers can try a mirror with ||.
  local url="$1" dest="$2"
  if [ ! -d "$dest" ]; then
    echo "==> Downloading $url"
    local tmp
    tmp="$(mktemp -d)"
    curl -fsSL -o "$tmp/pkg.tarball" "$url" || { echo "error: download failed: $url" >&2; rm -rf "$tmp"; return 1; }
    tar -xf "$tmp/pkg.tarball" -C "$tmp"
    # tarball top-level dir may be nested once (gitlab archives)
    local top
    top="$(find "$tmp" -mindepth 1 -maxdepth 2 -name meson.build -printf '%h\n' | head -1)"
    [ -n "$top" ] || top="$(find "$tmp" -mindepth 1 -maxdepth 1 -type d | head -1)"
    mkdir -p "$dest"
    # -p is load-bearing: plain cp rewrites mtimes, which makes
    # autotools tarballs (pcre2) try to regenerate aclocal.m4/configure
    # via aclocal/autoconf — not installed, and version-sensitive.
    cp -rp "$top"/. "$dest"/
    # Belt and braces: generated files newest, in dependency order.
    for f in aclocal.m4 configure config.h.in Makefile.in; do
      [ -f "$dest/$f" ] && touch "$dest/$f"
    done
    rm -rf "$tmp"
  fi
}

# ---------------------------------------------------------------- zlib.pc
# The NDK ships zlib for the target but no .pc file; write one so meson
# and QEMU's pkg-config probes find it deterministically.
cat > "$PKGDIR/zlib.pc" <<EOF
prefix=$SYSROOT_NDK/usr
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib/$TRIPLE
includedir=\${prefix}/include

Name: zlib
Description: zlib compression library (NDK sysroot)
Version: 1.3
Libs: -L\${libdir} -lz
Cflags: -I\${includedir}
EOF

# ------------------------------------------------------------ libffi check
have_libffi() {
  [ -f "$SYSROOT_NDK/usr/lib/$TRIPLE/libffi.a" ] || [ -f "$SYSROOT_NDK/usr/lib/$TRIPLE/libffi.so" ]
}
if have_libffi && [ -f "$SYSROOT_NDK/usr/include/ffi.h" ]; then
  cat > "$PKGDIR/libffi.pc" <<EOF
prefix=$SYSROOT_NDK/usr
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib/$TRIPLE
includedir=\${prefix}/include

Name: libffi
Description: Foreign Function Interface (NDK sysroot)
Version: 3.4
Libs: -L\${libdir} -lffi
Cflags: -I\${includedir}
EOF
  echo "==> Using libffi from the NDK sysroot"
else
  echo "==> Building libffi $LIBFFI_VERSION for $ABI (NDK sysroot has none)"
  LIBFFI_SRC="$BUILD_DIR/src/libffi-$LIBFFI_VERSION"
  fetch_tarball "https://github.com/libffi/libffi/releases/download/v$LIBFFI_VERSION/libffi-$LIBFFI_VERSION.tar.gz" "$LIBFFI_SRC" || { echo "error: libffi download failed" >&2; exit 1; }
  mkdir -p "$BUILD_DIR/libffi-out-$ABI" && pushd "$BUILD_DIR/libffi-out-$ABI" >/dev/null
  "$LIBFFI_SRC/configure" \
    --host="$TRIPLE" --prefix="$STAGE" \
    --enable-static --disable-shared --disable-docs \
    CC="$CC" AR="$AR" RANLIB="$TOOLCHAIN/bin/llvm-ranlib" \
    CFLAGS="-O2 -fPIC" 2>&1 | tee configure.log || { echo "error: libffi configure failed; see configure.log" >&2; exit 1; }
  make -j"$(nproc 2>/dev/null || echo 4)" 2>&1 | tail -5
  make install 2>&1 | tail -3
  popd >/dev/null
  # libffi installs its pc file under lib/<triple>/pkgconfig; normalise.
  find "$STAGE" -name 'libffi.pc' -exec cp {} "$PKGDIR/libffi.pc" \; 2>/dev/null || true
  if [ ! -f "$PKGDIR/libffi.pc" ]; then
    cat > "$PKGDIR/libffi.pc" <<EOF
prefix=$STAGE
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: libffi
Description: Foreign Function Interface
Version: $LIBFFI_VERSION
Libs: -L\${libdir} -lffi
Cflags: -I\${includedir}
EOF
  fi
fi

# --------------------------------------------------------------- libiconv
# glib 2.80 requires iconv (meson.build: dependency('iconv')) and Bionic
# at API 26 does not provide it, so build GNU libiconv (static) into the
# staged sysroot. libglib's g_convert then works for real.
LIBICONV_VERSION="${LIBICONV_VERSION:-1.18}"
echo "==> Building libiconv $LIBICONV_VERSION for $ABI"
LIBICONV_SRC="$BUILD_DIR/src/libiconv-$LIBICONV_VERSION"
fetch_tarball "https://ftp.gnu.org/pub/gnu/libiconv/libiconv-$LIBICONV_VERSION.tar.gz" "$LIBICONV_SRC" \
  || fetch_tarball "https://mirrors.kernel.org/gnu/libiconv/libiconv-$LIBICONV_VERSION.tar.gz" "$LIBICONV_SRC" || { echo "error: libiconv download failed (gnu.org + mirror)" >&2; exit 1; }
mkdir -p "$BUILD_DIR/libiconv-out-$ABI" && pushd "$BUILD_DIR/libiconv-out-$ABI" >/dev/null
"$LIBICONV_SRC/configure" \
  --host="$TRIPLE" --prefix="$STAGE" \
  --enable-static --disable-shared \
  CC="$CC" AR="$AR" RANLIB="$TOOLCHAIN/bin/llvm-ranlib" \
  CFLAGS="-O2 -fPIC" 2>&1 | tee configure.log || { echo "error: libiconv configure failed; see configure.log" >&2; exit 1; }
make -j"$(nproc 2>/dev/null || echo 4)" 2>&1 | tail -3
make install 2>&1 | tail -3
popd >/dev/null
find "$STAGE" -name 'iconv.pc' -exec cp {} "$PKGDIR/iconv.pc" \; 2>/dev/null || true
if [ ! -f "$PKGDIR/iconv.pc" ]; then
  cat > "$PKGDIR/iconv.pc" <<EOF
prefix=$STAGE
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: iconv
Description: GNU libiconv
Version: $LIBICONV_VERSION
Libs: -L\${libdir} -liconv
Cflags: -I\${includedir}
EOF
fi
pkg-config --exists iconv || { echo "error: staged iconv not visible via pkg-config" >&2; exit 1; }

# ------------------------------------------------------------------ PCRE2
# Built from source like libiconv: glib needs libpcre2-8, and letting
# meson fall back to its wrap download (or worse, a host .pc) makes the
# cross build nondeterministic. Static, no JIT.
PCRE2_VERSION="${PCRE2_VERSION:-10.44}"
echo "==> Building PCRE2 $PCRE2_VERSION for $ABI"
PCRE2_SRC="$BUILD_DIR/src/pcre2-$PCRE2_VERSION"
fetch_tarball "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-$PCRE2_VERSION/pcre2-$PCRE2_VERSION.tar.gz" "$PCRE2_SRC" || { echo "error: pcre2 download failed" >&2; exit 1; }
mkdir -p "$BUILD_DIR/pcre2-out-$ABI" && pushd "$BUILD_DIR/pcre2-out-$ABI" >/dev/null
"$PCRE2_SRC/configure" \
  --host="$TRIPLE" --prefix="$STAGE" \
  --enable-static --disable-shared --disable-jit \
  CC="$CC" AR="$AR" RANLIB="$TOOLCHAIN/bin/llvm-ranlib" \
  CFLAGS="-O2 -fPIC" 2>&1 | tee configure.log || { echo "error: pcre2 configure failed; see configure.log" >&2; exit 1; }
make -j"$(nproc 2>/dev/null || echo 4)" 2>&1 | tail -3
make install 2>&1 | tail -3
popd >/dev/null
find "$STAGE" -name 'libpcre2-8.pc' -exec cp {} "$PKGDIR/libpcre2-8.pc" \; 2>/dev/null || true
pkg-config --exists libpcre2-8 || { echo "error: staged libpcre2-8 not visible via pkg-config" >&2; exit 1; }

# ------------------------------------------------------------- meson setup
CROSS_FILE="$BUILD_DIR/cross-$ABI.txt"
cat > "$CROSS_FILE" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
pkg-config = 'pkg-config'

[built-in options]
c_args = ['-I$STAGE/include']
cpp_args = ['-I$STAGE/include']
c_link_args = ['-L$STAGE/lib']
cpp_link_args = ['-L$STAGE/lib']

[properties]
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = '$MESON_CPU_FAMILY'
cpu = '$MESON_CPU'
endian = 'little'
EOF

run_meson_build() {
  # run_meson_build <name> <srcdir> <builddir> [extra meson args...]
  local name="$1" src="$2" bld="$3"; shift 3
  echo "==> Configuring $name for $ABI"
  rm -rf "$bld"
  meson setup "$bld" "$src" \
    --cross-file "$CROSS_FILE" \
    --prefix="$STAGE" --buildtype=release --default-library=static \
    -Db_staticpic=true \
    "$@" 2>&1 | tee "$bld.configure.log" || {
      echo "error: $name meson setup failed; see $bld.configure.log" >&2; exit 1; }
  echo "==> Building $name"
  ninja -C "$bld" -j"$(nproc 2>/dev/null || echo 4)" 2>&1 | tee "$bld.build.log" | tail -5 || {
      echo "error: $name build failed; see $bld.build.log" >&2; exit 1; }
  ninja -C "$bld" install 2>&1 | tail -3
}

if [ -n "${FIREEMU_GLIB_PREFIX:-}" ]; then
  echo "==> Using prebuilt glib/pixman from FIREEMU_GLIB_PREFIX=$FIREEMU_GLIB_PREFIX"
  export PKG_CONFIG_LIBDIR="$FIREEMU_GLIB_PREFIX/lib/pkgconfig:$PKGDIR"
else
  # ------------------------------------------------------------------ glib
  GLIB_SRC="$BUILD_DIR/src/glib-$GLIB_VERSION"
  fetch_tarball "https://download.gnome.org/sources/glib/${GLIB_VERSION%.*}/glib-$GLIB_VERSION.tar.xz" "$GLIB_SRC" || { echo "error: glib download failed" >&2; exit 1; }
  # Option types verified against glib 2.80.5 meson_options.txt:
  # xattr/tests/documentation/dtrace/systemtap are boolean; the rest
  # feature. (fam/bootloader/iconv options do not exist in glib 2.80.)
  run_meson_build glib "$GLIB_SRC" "$BUILD_DIR/glib-out-$ABI" \
    -Dtests=false -Dinstalled_tests=false -Ddocumentation=false \
    -Dman-pages=disabled -Dnls=disabled -Dintrospection=disabled \
    -Dlibmount=disabled -Dselinux=disabled -Dxattr=false \
    -Ddtrace=false -Dsystemtap=false -Dsysprof=disabled \
    -Dlibelf=disabled
  # ---------------------------------------------------------------- pixman
  PIXMAN_SRC="$BUILD_DIR/src/pixman-$PIXMAN_VERSION"
  # gitlab.freedesktop.org bot-walls plain HTTP tarball fetches now;
  # try a shallow git clone first, then known tarball mirrors.
  if [ ! -f "$PIXMAN_SRC/meson.build" ]; then
    rm -rf "$PIXMAN_SRC"
    for tag in "$PIXMAN_VERSION" "pixman-$PIXMAN_VERSION"; do
      echo "==> Cloning pixman $tag (gitlab.freedesktop.org)"
      git clone --depth 1 --branch "$tag" \
        https://gitlab.freedesktop.org/pixman/pixman.git "$PIXMAN_SRC" 2>&1 | tail -2 && break || rm -rf "$PIXMAN_SRC"
    done
  fi
  if [ ! -f "$PIXMAN_SRC/meson.build" ]; then
    fetch_tarball "https://gitlab.freedesktop.org/pixman/pixman/-/archive/$PIXMAN_VERSION/pixman-$PIXMAN_VERSION.tar.gz" "$PIXMAN_SRC" \
      || fetch_tarball "https://www.freedesktop.org/software/pixman/releases/pixman-$PIXMAN_VERSION.tar.gz" "$PIXMAN_SRC" \
      || fetch_tarball "https://deb.debian.org/debian/pool/main/p/pixman/pixman_${PIXMAN_VERSION}.orig.tar.gz" "$PIXMAN_SRC" \
      || { echo "error: pixman download failed (clone + 3 tarball mirrors)" >&2; exit 1; }
  fi
  run_meson_build pixman "$PIXMAN_SRC" "$BUILD_DIR/pixman-out-$ABI" \
    -Dtests=disabled -Dgtk=disabled -Dlibpng=disabled -Ddemos=disabled \
    -Dopenmp=disabled -Darm-simd=disabled -Diwmmxt=disabled -Dvmx=disabled \
    -Dmips-dspr2=disabled
fi

# ---------------------------------------------------------------- libslirp
# QEMU's user-mode networking backend ("-netdev user"). Built from
# source: the cross pkg-config stage has no system libslirp, and
# QEMU's meson subproject fallback would need a wrap download at
# configure time (auto feature then silently disables slirp and the
# "user" backend vanishes at runtime).
SLIRP_VERSION="4.8.0"
SLIRP_SRC="$BUILD_DIR/src/libslirp-$SLIRP_VERSION"
if [ ! -f "$SLIRP_SRC/meson.build" ]; then
  rm -rf "$SLIRP_SRC"
  for tag in "v$SLIRP_VERSION" "$SLIRP_VERSION"; do
    echo "==> Cloning libslirp $tag (gitlab.freedesktop.org)"
    git clone --depth 1 --branch "$tag" \
      https://gitlab.freedesktop.org/slirp/libslirp.git "$SLIRP_SRC" 2>&1 | tail -2 && break || rm -rf "$SLIRP_SRC"
  done
fi
if [ ! -f "$SLIRP_SRC/meson.build" ]; then
  echo "error: libslirp download failed (clone)" >&2; exit 1
fi
run_meson_build libslirp "$SLIRP_SRC" "$BUILD_DIR/libslirp-out-$ABI" \
  -Dtests=disabled -Dman-pages=disabled
# QEMU probes the pkg-config name "slirp"; libslirp installs libslirp.pc.
if [ -f "$PKGDIR/libslirp.pc" ] && [ ! -f "$PKGDIR/slirp.pc" ]; then
  cp "$PKGDIR/libslirp.pc" "$PKGDIR/slirp.pc"
fi
pkg-config --exists slirp || pkg-config --exists libslirp || {
  echo "error: staged slirp not visible via pkg-config (PKG_CONFIG_LIBDIR=$PKG_CONFIG_LIBDIR)" >&2
  exit 1
}
echo "==> Staged libslirp: $(pkg-config --modversion slirp 2>/dev/null || pkg-config --modversion libslirp)"

pkg-config --exists glib-2.0 pixman-1 || {
  echo "error: staged glib-2.0/pixman-1 not visible via pkg-config (PKG_CONFIG_LIBDIR=$PKG_CONFIG_LIBDIR)" >&2
  exit 1
}
echo "==> Staged sysroot: $(pkg-config --modversion glib-2.0 pixman-1 | tr '\n' ' ')"

# -------------------------------------------------------------------- QEMU
QEMU_SRC="$BUILD_DIR/qemu-$QEMU_VERSION"
if [ ! -d "$QEMU_SRC" ]; then
  echo "==> Cloning QEMU $QEMU_VERSION (github.com/qemu/qemu)"
  git clone --depth 1 --branch "v$QEMU_VERSION" \
    https://github.com/qemu/qemu.git "$QEMU_SRC"
fi

echo "==> Configuring QEMU for $ABI ($TRIPLE, API $API)"
# QEMU's configure looks for ${cross_prefix}pkg-config; the NDK has none.
# Shim the host pkg-config under that name (our PKG_CONFIG_LIBDIR/PATH
# env, exported above, keeps it pointed at the staged sysroot).
mkdir -p "$BUILD_DIR/bin"
ln -sf "$(command -v pkg-config)" "$BUILD_DIR/bin/${TRIPLE}${API}-pkg-config"
export PATH="$BUILD_DIR/bin:$PATH"
mkdir -p "$BUILD_DIR/qemu-out-$ABI"
pushd "$BUILD_DIR/qemu-out-$ABI" >/dev/null
# Force the real llvm-* binutils: QEMU's configure would otherwise pick
# the NDK per-API wrappers (aarch64-linux-android26-ar), which meson's
# linker detection does not recognise ("Unknown linker(s)").
# PKG_CONFIG: QEMU's configure writes ${PKG_CONFIG-<prefix>pkg-config}
# into the meson cross file; give it the absolute host pkg-config path
# (our exported PKG_CONFIG_LIBDIR/PATH keep it on the staged sysroot).
AR="$AR" RANLIB="$TOOLCHAIN/bin/llvm-ranlib" STRIP="$STRIP" \
NM="$TOOLCHAIN/bin/llvm-nm" \
PKG_CONFIG="$(command -v pkg-config)" \
"$QEMU_SRC/configure" \
  --target-list=arm-softmmu \
  --cross-prefix="$TOOLCHAIN/bin/${TRIPLE}${API}-" \
  --cc="$CC" --cxx="$CXX" \
  --disable-kvm --disable-werror --disable-docs --disable-gtk --disable-sdl \
  --disable-curses --disable-vnc --disable-spice \
  --disable-dbus-display \
  --disable-curl --disable-libiscsi --disable-smartcard \
  -Dvhost_user=disabled -Dvhost_kernel=disabled -Dvhost_net=disabled \
  -Dvhost_crypto=disabled -Dvhost_vdpa=disabled \
  -Dvirtfs=disabled -Dvirtfs_proxy_helper=disabled -Dplugins=false \
  -Dtools=disabled -Db_staticpic=true \
  --enable-tcg 2>&1 | tee configure.log || {
    echo "error: QEMU configure failed; see configure.log" >&2; exit 1; }

echo "==> Building QEMU (this takes a while)"
ninja -j"$(nproc 2>/dev/null || echo 4)" 2>&1 | tee build.log | tail -5 || {
  echo "error: QEMU build failed; first errors from build.log:" >&2
  grep -E '^FAILED:' build.log | head -5 >&2 || true
  grep -E 'error:' build.log | head -12 >&2 || true
  echo "error: (full log: build.log in the QEMU build dir)" >&2
  exit 1; }
popd >/dev/null

# ------------------------------------------------------------ stage outputs
echo "==> Staging archives and headers into $BUILD_DIR"
# Meson emits THIN archives: members are stored as paths relative to
# the archive's build-tree location, so a flat copy unlinks them
# (ld.lld: "could not get the buffer for a child of the archive").
# Repack thin archives as normal ones from their member objects;
# normal archives are copied unchanged.
#
# Staging layout (consumed by app/src/main/cpp/CMakeLists.txt):
#   lib/         QEMU archives — linked --whole-archive (constructor-
#                only registration objects must not be dropped)
#   lib-sysroot/ glib/pixman/libffi/libiconv/pcre2 archives — linked as
#                plain group archives (whole-archiving them causes
#                duplicate symbols, e.g. locale_charset in both glib's
#                bundled copy and libcharset.a)
stage_archive() {
  local src="$1" destdir="$2" name dest
  name="$(basename "$src")"
  dest="$(realpath -m "$BUILD_DIR/$destdir/$name")"
  mkdir -p "$BUILD_DIR/$destdir"
  if [ -e "$dest" ]; then echo "LINKDIAG staging collision (overwrite): $dest <- $src"; fi
  if [ "$(head -c 8 "$src")" = '!<thin>' ]; then
    ( cd "$(dirname "$src")" && "$AR" t "$src" | xargs -d '\n' "$AR" rcs "$dest" ) \
      || { echo "error: failed to normalise thin archive $src" >&2; exit 1; }
  else
    cp -f "$src" "$dest"
  fi
}
# Stage exactly the archives that link into qemu-system-arm (from its
# ninja link command). A blind `find -name '*.a'` also copies test
# archives (libtestqapi, libqos, ...) whose objects must NOT enter the
# --whole-archive link (undefined test symbols, duplicate mains).
QEMU_LINK_LINE="$(cd "$BUILD_DIR/qemu-out-$ABI" && ninja -t commands qemu-system-arm 2>/dev/null | grep -E ' -o qemu-system-arm( |$)' | head -1 || true)"
if [ -z "$QEMU_LINK_LINE" ]; then
  echo "error: qemu-system-arm link command not found via ninja -t commands" >&2
  exit 1
fi
# Meson/QEMU link structure varies (response files, whole-archive object
# lists, ...). Diagnostics first, then stage every archive from the
# build tree EXCEPT test archives (libtestqapi/libqos under tests/),
# whose objects must not enter the --whole-archive link. Absolute-path
# sysroot archives on the link line (NDK libz.a etc.) are staged too.
echo "LINKDIAG linkline_len=${#QEMU_LINK_LINE} whole_archive=$(printf '%s' "$QEMU_LINK_LINE" | grep -o 'whole-archive' | wc -l) objects=$(printf '%s' "$QEMU_LINK_LINE" | grep -oE '[^ ]+\.o( |$)' | wc -l) archives=$(printf '%s' "$QEMU_LINK_LINE" | tr ' ' '\n' | grep -c '\.a$' || true)"
printf '%s\n' "$QEMU_LINK_LINE" | tr -d '"' | tr ' \t' '\n' | grep -E '^/.*\.a$' | sort -u | while IFS= read -r abs; do
  stage_archive "$abs" lib-sysroot
done
# Meson's link_whole libraries are linked as loose objects, not
# archives (the 38KB link line has ~900 .o operands and almost no .a).
# Pack each <lib>.a.p object directory into <lib>.a for CMake.
mkdir -p "$BUILD_DIR/lib"
find "$BUILD_DIR/qemu-out-$ABI" -type d \( -name '*.a.p' -o -name '*.fa.p' \) | while IFS= read -r d; do
  case "$d" in
    */tests/*|*testfloat*) echo "LINKDIAG skip test objects: $d"; continue ;;
  esac
  base="$(basename "$d" .p)"
  case "$base" in
    *.fa) name="${base%.fa}.a" ;;
    *)    name="$base" ;;
  esac
  dest="$(realpath -m "$BUILD_DIR/lib/$name")"
  if [ -e "$dest" ]; then echo "LINKDIAG staging collision (overwrite): $dest <- $d"; fi
  rel="${d#$BUILD_DIR/qemu-out-$ABI/}"
  ( cd "$BUILD_DIR/qemu-out-$ABI" && find "$rel" -name '*.o' -print0 | xargs -0 "$AR" rcs "$dest" ) \
    || { echo "error: failed to pack objects from $d" >&2; exit 1; }
  echo "LINKDIAG packed $name ($(find "$d" -name '*.o' | wc -l) objects)"
done
find "$STAGE/lib" -name '*.a' -print0 2>/dev/null | while IFS= read -r -d '' f; do stage_archive "$f" lib-sysroot; done
count="$(find "$BUILD_DIR/lib" -name '*.a' | wc -l)"
if [ "$count" -eq 0 ]; then
  echo "error: no static archives were produced" >&2
  exit 1
fi
if [ ! -f "$BUILD_DIR/lib/libqemuutil.a" ]; then
  echo "error: libqemuutil.a missing from staging (CMake link recipe depends on it)" >&2
  exit 1
fi
echo "    staged $count archives (libqemuutil.a present)"
# Headers: upstream include/ tree plus build-generated headers
# (config-host.h, qapi/*.h, qemu-version.h) — the adapter compiles
# against exactly this set.
cp -r "$QEMU_SRC/include/." "$BUILD_DIR/include/"
cp -f "$BUILD_DIR/qemu-out-$ABI/config-host.h" "$BUILD_DIR/include/" 2>/dev/null || true
cp -f "$BUILD_DIR/qemu-out-$ABI/qemu-version.h" "$BUILD_DIR/include/" 2>/dev/null || true
cp -f "$BUILD_DIR/qemu-out-$ABI/config-poison.h" "$BUILD_DIR/include/" 2>/dev/null || true
cp -f "$BUILD_DIR/qemu-out-$ABI/qapi/"*.h "$BUILD_DIR/include/qapi/" 2>/dev/null || true
# Generated per-target device config headers (hw/<arch>/config-devices.h
# in the build root) — the adapter's QEMU includes pull these in.
for d in "$BUILD_DIR/qemu-out-$ABI"/hw/*/; do
  if [ -d "$d" ]; then
    sub="$(basename "$d")"
    mkdir -p "$BUILD_DIR/include/hw/$sub"
    cp -f "$d"*.h "$BUILD_DIR/include/hw/$sub/" 2>/dev/null || true
  fi
done
# glib/pixman headers for completeness (adapter includes via pkg-config
# cflags in host checks; the Android build gets them from the staged
# prefix at configure time, but keep a copy next to QEMU's).
cp -r "$STAGE/include/." "$BUILD_DIR/include/" 2>/dev/null || true
# glibconfig.h lives in lib/glib-2.0/include, not include/ — copy it
# next to glib.h so the adapter's <glib.h> resolves with just
# -Iinclude -Iinclude/glib-2.0 (see app/src/main/cpp/CMakeLists.txt).
if [ -f "$STAGE/lib/glib-2.0/include/glibconfig.h" ]; then
  mkdir -p "$BUILD_DIR/include/glib-2.0"
  cp -f "$STAGE/lib/glib-2.0/include/glibconfig.h" "$BUILD_DIR/include/glib-2.0/"
fi

if [ ! -f "$WORK_DIR/native/qemu_adapter.c" ]; then
  echo "error: $WORK_DIR/native/qemu_adapter.c is missing" >&2
  exit 1
fi
echo "==> Adapter present (native/qemu_adapter.c); contract header is the checked-in app/src/main/cpp/fireemu_qemu.h"
echo "==> Done. Build FireEmu with:"
echo "    ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=$BUILD_DIR"
