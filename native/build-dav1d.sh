#!/bin/bash
# 0.3.0: builds dav1d (BSD-2-Clause, VideoLAN) as a static library for FFmpeg's libdav1d decoder in libroomstageVideo.so.
#   build-dav1d.sh <dav1d-src> <out-dir> arm64 <ndk>   -> Android arm64-v8a (NDK clang, NEON assembly, 8 + 10/12-bit)
#   build-dav1d.sh <dav1d-src> <out-dir> host          -> x86_64 host tests (gcc, C only: no nasm on the build host)
# Needs meson + ninja on PATH (pip install meson ninja). Source: https://downloads.videolan.org/pub/videolan/dav1d/1.5.1/
set -e
SRC=$1; OUT=$2; KIND=$3; NDK=$4
mkdir -p "$OUT"; OUT=$(cd "$OUT" && pwd)
OPTS="--buildtype=release --default-library=static -Denable_tools=false -Denable_tests=false -Denable_examples=false
 -Dbitdepths=8,16 -Dlogging=false --prefix=$OUT --libdir=lib"
if [ "$KIND" = arm64 ]; then
  TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
  cat > "$OUT/cross.txt" <<EOF
[binaries]
c = '$TC/aarch64-linux-android30-clang'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
[built-in options]
c_args = ['-O3', '-fPIC', '-ffunction-sections', '-fdata-sections', '-fstack-protector-strong']
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8-a'
endian = 'little'
EOF
  meson setup "$OUT/build" "$SRC" $OPTS -Denable_asm=true --cross-file "$OUT/cross.txt" > "$OUT/setup.log"
else
  CFLAGS="-O2 -fPIC" meson setup "$OUT/build" "$SRC" $OPTS -Denable_asm=false > "$OUT/setup.log"
fi
ninja -C "$OUT/build" -j2 > "$OUT/build.log" 2>&1 || { tail -30 "$OUT/build.log"; exit 1; }
ninja -C "$OUT/build" install > /dev/null
echo "DAV1D_BUILD_OK $KIND"; ls -la "$OUT/lib"
