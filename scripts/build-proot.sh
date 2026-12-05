#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles Termux's Android-patched PRoot + static libtalloc for
# arm64-v8a and armeabi-v7a using the Android NDK, and installs:
#   app/src/main/jniLibs/<abi>/libproot.so
#   app/src/main/jniLibs/<abi>/libproot-loader.so
#
# Total build time: ~25 seconds on GitHub Actions ubuntu-24.04.

TALLOC_VERSION="2.5.0"
PROOT_VERSION="5.1.107.104"

ANDROID_SDK="${ANDROID_HOME:-/usr/local/lib/android/sdk}"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_SDK}/ndk/28.2.13676358}"
if [ ! -d "$NDK_DIR" ]; then
  NDK_DIR="$(find "${ANDROID_SDK}/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1 || true)"
fi
if [ -z "$NDK_DIR" ] || [ ! -d "$NDK_DIR" ]; then
  echo "ERROR: Android NDK not found under ${ANDROID_SDK}/ndk" >&2
  exit 1
fi

TOOLCHAIN="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUT_ROOT="$(realpath "${1:-app/src/main/jniLibs}")"
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/openmi-proot-build.XXXXXXXX")"
trap 'rm -rf "$WORK_DIR"' EXIT

echo "[*] Using NDK: ${NDK_DIR}"
echo "[*] Output jniLibs: ${OUT_ROOT}"

echo "[*] Downloading talloc-${TALLOC_VERSION} and termux/proot v${PROOT_VERSION}..."
curl -fsSL "https://www.samba.org/ftp/talloc/talloc-${TALLOC_VERSION}.tar.gz" -o "${WORK_DIR}/talloc.tar.gz"
curl -fsSL "https://github.com/termux/proot/archive/refs/tags/v${PROOT_VERSION}.tar.gz" -o "${WORK_DIR}/proot.tar.gz"

build_for_abi() {
  local abi="$1"
  local clang_prefix="$2"
  local api="24"

  echo ""
  echo "============================================================"
  echo "[*] Building PRoot for ${abi} (${clang_prefix}${api})..."
  echo "============================================================"

  local abi_dir="${WORK_DIR}/${abi}"
  local prefix="${abi_dir}/sysroot"
  mkdir -p "${abi_dir}" "${prefix}/include" "${prefix}/lib"

  local CC="${TOOLCHAIN}/${clang_prefix}${api}-clang"
  local AR="${TOOLCHAIN}/llvm-ar"
  local RANLIB="${TOOLCHAIN}/llvm-ranlib"
  local STRIP="${TOOLCHAIN}/llvm-strip"
  local OBJCOPY="${TOOLCHAIN}/llvm-objcopy"
  local OBJDUMP="${TOOLCHAIN}/llvm-objdump"

  # 1. Build static libtalloc.a
  local talloc_src="${abi_dir}/talloc"
  mkdir -p "$talloc_src"
  tar -xzf "${WORK_DIR}/talloc.tar.gz" --strip-components=1 -C "$talloc_src"

  (
    cd "$talloc_src"
    cat <<'EOF' > cross-answers.txt
Checking uname sysname type: "Linux"
Checking uname machine type: "dontcare"
Checking uname release type: "dontcare"
Checking uname version type: "dontcare"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: OK
Checking for large file support without additional flags: OK
Checking for working strptime: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: OK
Checking getconf large file support flags work: OK
EOF
    CC="$CC" AR="$AR" RANLIB="$RANLIB" \
    CFLAGS="-O2 -fPIC" \
    ./configure \
      --prefix="$prefix" \
      --disable-rpath \
      --disable-python \
      --cross-compile \
      --cross-answers=cross-answers.txt
    make -j"$(nproc)"
    "$AR" rcu "${prefix}/lib/libtalloc.a" bin/default/talloc*.o bin/default/lib/replace/replace*.o
    cp talloc.h "${prefix}/include/talloc.h"
  )

  # 2. Build PRoot + unbundled loader (statically linked against libtalloc.a)
  local proot_src="${abi_dir}/proot"
  mkdir -p "$proot_src"
  tar -xzf "${WORK_DIR}/proot.tar.gz" --strip-components=1 -C "$proot_src"

  (
    cd "${proot_src}/src"
    sed -i '1i #include <string.h>' extension/ashmem_memfd/ashmem_memfd.c
    PROOT_UNBUNDLE_LOADER="/system/bin/true" \
    make -j"$(nproc)" \
      CC="$CC" \
      LD="$CC" \
      STRIP="$STRIP" \
      OBJCOPY="$OBJCOPY" \
      OBJDUMP="$OBJDUMP" \
      CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 -DVERSION=\\\"${PROOT_VERSION}\\\" -DPROOT_UNBUNDLE_LOADER=\\\"/system/bin/true\\\" -I. -I${prefix}/include" \
      CFLAGS="-Wall -O2 -fPIE -Wno-unused-parameter -Wno-unused-function -Wno-implicit-function-declaration" \
      LDFLAGS="-L${prefix}/lib -ltalloc -pie -Wl,-z,noexecstack" \
      proot loader/loader
  )

  mkdir -p "${OUT_ROOT}/${abi}"
  install -m 755 "${proot_src}/src/proot" "${OUT_ROOT}/${abi}/libproot.so"
  install -m 755 "${proot_src}/src/loader/loader" "${OUT_ROOT}/${abi}/libproot-loader.so"
  "$STRIP" "${OUT_ROOT}/${abi}/libproot.so" || true

  ls -lh "${OUT_ROOT}/${abi}/libproot.so" "${OUT_ROOT}/${abi}/libproot-loader.so"
  file "${OUT_ROOT}/${abi}/libproot.so" "${OUT_ROOT}/${abi}/libproot-loader.so" || true
}

build_for_abi "arm64-v8a" "aarch64-linux-android"
build_for_abi "armeabi-v7a" "armv7a-linux-androideabi"

echo ""
echo "[*] PRoot binaries ready under ${OUT_ROOT}"
