#!/usr/bin/env bash
# Builds Buddy's native libraries for x86_64 Android (PrimeOS 2.1), all from source,
# into app/src/main/jniLibs/x86_64:
#   libproot.so + libproot-loader.so  PRoot (Termux's fork), runs the built-in Linux
#   libtalloc.so                      talloc, PRoot's memory allocator
#   libandroid-shmem.so               System V shared memory for PRoot's guests
#   libbuddypty.so                    the terminal's pty helper (pty.c)
#   libbuddystt.so                    on-phone speech to text (stt.c)
#   libbuddyopencl.so                 a stand-in libOpenCL.so (clshim.c)
# Uses the Android NDK (ANDROID_NDK_HOME) or the one under ANDROID_SDK_ROOT/ndk.
set -euo pipefail
cd "$(dirname "$0")"
HERE=$PWD

if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
  NDK="$ANDROID_NDK_HOME"
else
  NDK=$(ls -d "$ANDROID_SDK_ROOT"/ndk/* 2>/dev/null | head -1)
fi
if [[ -z "${NDK:-}" || ! -d "$NDK" ]]; then
  echo "No Android NDK found. Set ANDROID_NDK_HOME or install an NDK via sdkmanager." >&2
  exit 1
fi

BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
CC="$BIN/clang --target=x86_64-linux-android30"
STRIP=$BIN/llvm-strip
LDPAGE=-Wl,-z,max-page-size=16384

OUT=$HERE/../app/src/main/jniLibs/x86_64
WORK=$HERE/build-x86_64
TP=$HERE/../third_party
mkdir -p "$OUT" "$WORK/src" "$WORK/lib" "$WORK/include/sys"

finish() { # built file, name in the APK
  if readelf -dW "$1" | grep -q RUNPATH; then
    patchelf --remove-rpath "$1" 2>/dev/null || true
  fi
  $STRIP --strip-unneeded "$1"
  cp "$1" "$OUT/$2"
  echo "Built $2 (x86_64)"
}

[[ -f $TP/proot/src/GNUmakefile && -f $TP/libandroid-shmem/shmem.c ]] \
  || { echo "third_party submodules missing: run git submodule update --init" >&2; exit 1; }
cd "$WORK"
rm -rf talloc libandroid-shmem proot
cp -r "$TP/talloc" talloc
cp -r "$TP/libandroid-shmem" libandroid-shmem
cp -r "$TP/proot" proot
rm -rf libandroid-shmem/.git proot/.git

# talloc
T=$WORK/talloc
cp "$HERE/talloc-config.h" config.h
$CC -fPIC -O2 -fvisibility=hidden -D__STDC_WANT_LIB_EXT1__=1 -D_GNU_SOURCE \
  -I. -I"$T" -I"$T/lib/replace" -c "$T/talloc.c" -o talloc.o
$CC -shared -Wl,-soname,libtalloc.so $LDPAGE talloc.o -o lib/libtalloc.so
cp "$T/talloc.h" include/

# libandroid-shmem
S=$WORK/libandroid-shmem
$CC -fpic -std=c11 -O2 -Wall '-D_PATH_TMP="/data/data/com.termux/files/usr/tmp/"' -c "$S/shmem.c" -o shmem.o
$CC -shared -Wl,-soname,libandroid-shmem.so -Wl,--version-script="$S/exports.txt" $LDPAGE shmem.o \
  -o lib/libandroid-shmem.so -llog -landroid
cp "$S/shm.h" include/sys/shm.h

# PRoot
sed -i '1i #include <string.h>' "proot/src/extension/ashmem_memfd/ashmem_memfd.c"
CPPFLAGS="-I$WORK/include -DARG_MAX=131072 -DVERSION=\\\"5.1.107.102\\\"" LDFLAGS="-L$WORK/lib $LDPAGE" LOADER_LDFLAGS="$LDPAGE" \
  make -s -C "proot/src" proot loader/loader \
  GIT=false CC="$CC" LD="$CC" STRIP="$STRIP" OBJCOPY="$BIN/llvm-objcopy" OBJDUMP="$BIN/llvm-objdump" HAS_LOADER_32BIT= \
  PROOT_WITH_LIBANDROID_SHMEM=true PROOT_UNBUNDLE_LOADER=/nonexistent

finish lib/libtalloc.so libtalloc.so
finish lib/libandroid-shmem.so libandroid-shmem.so
finish "proot/src/proot" libproot.so
cp "proot/src/loader/loader" "$OUT/libproot-loader.so" && $STRIP "$OUT/libproot-loader.so" && echo "Built libproot-loader.so (x86_64)"

# the pty helper
JNI=()
if command -v javac >/dev/null; then
  J=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include
  JNI=(-I"$J" -I"$J/linux")
fi
$CC -shared -fPIC -O2 -Wall $LDPAGE "${JNI[@]}" -o pty.so "$HERE/pty.c"
finish pty.so libbuddypty.so

# stt and clshim
$CC -O2 -Wall -fPIE -pie $LDPAGE -I"$TP/sherpa-onnx" -o "$WORK/stt" "$HERE/stt.c" -ldl 2>/dev/null && finish "$WORK/stt" libbuddystt.so || echo "skipped stt (no sherpa-onnx header)"
$CC -shared -fPIC -O2 -fvisibility=hidden -Wall -Wextra $LDPAGE -Wl,-soname,libOpenCL.so -Wl,-Bsymbolic \
  -Wl,--no-undefined -o "$WORK/clshim.so" "$HERE/clshim.c" -ldl 2>/dev/null && finish "$WORK/clshim.so" libbuddyopencl.so || echo "skipped clshim"

echo "All x86_64 native libraries built in $OUT"
