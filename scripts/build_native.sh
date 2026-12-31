#!/usr/bin/env bash
# Cross-compiles KaliBox's ARM64 Android native binaries using the Android NDK:
#   - libproot.so        (Termux PRoot v5.1.107.107 with static talloc + libandroid-shmem)
#   - libproot-loader.so (unbundled PRoot loader)
#   - libkaliextract.so  (streaming tar / tar.gz / tar.xz extractor linked with static liblzma)
#   - libkalibox_pty.so  (JNI POSIX PTY helper for the interactive terminal)
#
# Output: build/android-arm64/lib*.so
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}"
[[ -d "$NDK" ]] || { echo "Android NDK not found. Set ANDROID_NDK_HOME." >&2; exit 1; }

API=29
HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
CC="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang"
AR="$TOOLCHAIN/bin/llvm-ar"
RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
STRIP="$TOOLCHAIN/bin/llvm-strip"
OBJCOPY="$TOOLCHAIN/bin/llvm-objcopy"
OBJDUMP="$TOOLCHAIN/bin/llvm-objdump"
READELF="$TOOLCHAIN/bin/llvm-readelf"

WORK="$ROOT/build/native-src"
OUT="$ROOT/build/android-arm64"
PREFIX="$WORK/prefix"
mkdir -p "$WORK" "$OUT" "$PREFIX/include" "$PREFIX/lib"

PROOT_VER="5.1.107.107"
PROOT_URL="https://github.com/termux/proot/archive/v${PROOT_VER}.zip"
PROOT_SHA="a5281b98fc3780547bcc41aae3e620cff4be81126e1a11d1dab286b225e01ee0"

TALLOC_VER="2.6.0"
TALLOC_URL="https://www.samba.org/ftp/talloc/talloc-${TALLOC_VER}.tar.gz"
TALLOC_SHA="26e4cfaaf37ef924b453079fcc08ef5deb612caf6579b11fe29ebedd6f60d93d"

SHMEM_VER="0.7"
SHMEM_URL="https://github.com/termux/libandroid-shmem/archive/refs/tags/v${SHMEM_VER}.tar.gz"
SHMEM_SHA="1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867"

XZ_VER="5.8.5"
XZ_URL="https://github.com/tukaani-project/xz/releases/download/v${XZ_VER}/xz-${XZ_VER}.tar.xz"
XZ_SHA="753b33d20371fc0765e202763ef7771000b255fcb0b73951cf8c2baa86be47d2"

fetch() {
  local name="$1" url="$2" sha="$3"
  local file="$WORK/$name"
  if [[ ! -f "$file" ]]; then
    echo "[native] downloading $name"
    curl -fLsS -o "$file.part" "$url"
    mv "$file.part" "$file"
  fi
  echo "$sha  $file" | sha256sum -c -
}

fetch "proot-${PROOT_VER}.zip" "$PROOT_URL" "$PROOT_SHA"
fetch "talloc-${TALLOC_VER}.tar.gz" "$TALLOC_URL" "$TALLOC_SHA"
fetch "libandroid-shmem-${SHMEM_VER}.tar.gz" "$SHMEM_URL" "$SHMEM_SHA"
fetch "xz-${XZ_VER}.tar.xz" "$XZ_URL" "$XZ_SHA"

# 1. Static libandroid-shmem
if [[ ! -f "$PREFIX/lib/libandroid-shmem.a" ]]; then
  echo "[native] building libandroid-shmem ${SHMEM_VER}"
  rm -rf "$WORK/libandroid-shmem-${SHMEM_VER}"
  tar -xzf "$WORK/libandroid-shmem-${SHMEM_VER}.tar.gz" -C "$WORK"
  "$CC" -O2 -fPIC -std=c11 -Wall -Wextra -D_PATH_TMP='"/tmp/"' -c "$WORK/libandroid-shmem-${SHMEM_VER}/shmem.c" -o "$WORK/shmem.o"
  "$AR" rcs "$PREFIX/lib/libandroid-shmem.a" "$WORK/shmem.o"
  mkdir -p "$PREFIX/include/sys"
  cp "$WORK/libandroid-shmem-${SHMEM_VER}/shm.h" "$PREFIX/include/sys/shm.h"
fi

# 2. Static libtalloc
if [[ ! -f "$PREFIX/lib/libtalloc.a" ]]; then
  echo "[native] building libtalloc ${TALLOC_VER}"
  rm -rf "$WORK/talloc-${TALLOC_VER}"
  tar -xzf "$WORK/talloc-${TALLOC_VER}.tar.gz" -C "$WORK"
  (
    cd "$WORK/talloc-${TALLOC_VER}"
    cat > cross-answers.txt <<'EOF'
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
    export CC AR RANLIB STRIP
    export CFLAGS="-O2 -fPIC"
    ./configure --prefix="$PREFIX" --disable-rpath --disable-python \
      --cross-compile --cross-answers=cross-answers.txt
    make -j"$(nproc)"
    "$AR" rcs "$PREFIX/lib/libtalloc.a" "$(ls bin/default/talloc.c.*.o | head -1)" "$(ls bin/default/lib/replace/replace.c.*.o | head -1)"
    cp talloc.h "$PREFIX/include/"
  )
fi

# 3. PRoot + unbundled loader (16 KB page aligned)
echo "[native] building proot ${PROOT_VER}"
rm -rf "$WORK/proot-${PROOT_VER}"
unzip -q "$WORK/proot-${PROOT_VER}.zip" -d "$WORK"
(
  cd "$WORK/proot-${PROOT_VER}/src"
  # Ensure clean unbundled loader path placeholder (overridden at runtime via PROOT_LOADER).
  # Disable 32-bit loader on arm64-v8a since Kali NetHunter rootfs is 64-bit ARM64.
  make -j"$(nproc)" \
    CC="$CC" LD="$CC" STRIP="$STRIP" OBJCOPY="$OBJCOPY" OBJDUMP="$OBJDUMP" \
    PROOT_UNBUNDLE_LOADER="/data/local/tmp/kalibox-loader" \
    PROOT_WITH_LIBANDROID_SHMEM=true \
    HAS_LOADER_32BIT= \
    CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 -DVERSION=\\\"${PROOT_VER}\\\" -I. -I$PREFIX/include" \
    CFLAGS="-O2 -fPIE -Wall -Wextra -Wno-unused-parameter -Wno-sign-compare -Wno-deprecated-declarations -DWITH_LIBANDROID_SHMEM -DPROOT_UNBUNDLE_LOADER=\\\"/data/local/tmp/kalibox-loader\\\"" \
    LDFLAGS="-pie -L$PREFIX/lib -Wl,-z,noexecstack,-z,max-page-size=16384 -ltalloc -landroid-shmem -llog -landroid" \
    proot loader/loader
  cp proot "$OUT/libproot.so"
  cp loader/loader "$OUT/libproot-loader.so"
)

# 4. Static liblzma (from xz)
if [[ ! -f "$PREFIX/lib/liblzma.a" ]]; then
  echo "[native] building liblzma ${XZ_VER}"
  rm -rf "$WORK/xz-${XZ_VER}" "$WORK/xz-build"
  tar -xJf "$WORK/xz-${XZ_VER}.tar.xz" -C "$WORK"
  cmake -S "$WORK/xz-${XZ_VER}" -B "$WORK/xz-build" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM="android-${API}" \
    -DBUILD_SHARED_LIBS=OFF \
    -DXZ_TOOL_XZ=OFF \
    -DXZ_TOOL_XZDEC=OFF \
    -DXZ_TOOL_LZMAINFO=OFF \
    -DXZ_TOOL_SCRIPTS=OFF \
    -DXZ_DOC=OFF \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="-O2 -fPIC"
  cmake --build "$WORK/xz-build" --target liblzma -j"$(nproc)"
  cp "$WORK/xz-build/liblzma.a" "$PREFIX/lib/liblzma.a"
  cp -r "$WORK/xz-${XZ_VER}/src/liblzma/api/"* "$PREFIX/include/"
fi

# 5. libkaliextract.so (executable CLI packed in nativeLibraryDir)
echo "[native] building libkaliextract.so"
"$CC" -O2 -fPIE -pie -Wall -Wextra \
  -I"$PREFIX/include" \
  "$ROOT/native/kali_extract.c" \
  "$PREFIX/lib/liblzma.a" -lz \
  -Wl,-z,noexecstack,-z,max-page-size=16384 \
  -o "$OUT/libkaliextract.so"

# 6. libkalibox_pty.so (JNI shared library)
echo "[native] building libkalibox_pty.so"
"$CC" -O2 -fPIC -shared -Wall -Wextra \
  "$ROOT/native/kalibox_pty.c" \
  -Wl,-z,noexecstack,-z,max-page-size=16384 \
  -o "$OUT/libkalibox_pty.so"

# 7. libkalibox_term.so (C++20 VT100/ANSI/xterm-256color terminal engine)
CXX="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang++"
echo "[native] building libkalibox_term.so (C++20)"
"$CXX" -std=c++20 -O2 -fPIC -shared -Wall -Wextra -Werror \
  -static-libstdc++ \
  "$ROOT/native/kalibox_term.cpp" \
  "$ROOT/native/kalibox_term_jni.cpp" \
  -Wl,-z,noexecstack,-z,max-page-size=16384 \
  -o "$OUT/libkalibox_term.so"

# 8. libkalibox_vnc.so (Rust RFB 3.8 client engine + C JNI bridge)
echo "[native] building libkalibox_vnc.so (Rust)"
command -v cargo >/dev/null 2>&1 || { echo "cargo/rustc not found." >&2; exit 1; }
rustup target list --installed | grep -qx 'aarch64-linux-android' || rustup target add aarch64-linux-android
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC" \
  cargo build --manifest-path "$ROOT/native/kalibox_vnc/Cargo.toml" \
  --release --target aarch64-linux-android
VNC_LIB="$ROOT/native/kalibox_vnc/target/aarch64-linux-android/release/libkalibox_vnc.a"
"$CC" -O2 -fPIC -shared -Wall -Wextra -Werror \
  "$ROOT/native/kalibox_vnc_jni.c" \
  "$VNC_LIB" \
  -lz -llog -ldl -lm \
  -Wl,--gc-sections,-z,noexecstack,-z,max-page-size=16384 \
  -o "$OUT/libkalibox_vnc.so"

# Strip debug symbols & verify 16 KB ELF LOAD alignment on every produced binary
for so in libproot.so libproot-loader.so libkaliextract.so libkalibox_pty.so libkalibox_term.so libkalibox_vnc.so; do
  "$STRIP" --strip-debug "$OUT/$so"
  echo "[native] built $OUT/$so ($(du -h "$OUT/$so" | cut -f1))"
  "$READELF" -lW "$OUT/$so" | grep 'LOAD'
  "$READELF" -dW "$OUT/$so" | grep 'NEEDED' || true
done
