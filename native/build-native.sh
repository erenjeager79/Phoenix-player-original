#!/bin/bash
# 0.2.7: builds libroomstageVideo.so.
#   build-native.sh arm64 <ffbuild-arm64> <ndk> <out.so>      (APK, arm64-v8a; stripped; only Java_* exported)
#   build-native.sh host  <ffbuild-host> <java-home> <out.so> (x86_64 host tests; + the test-only demuxer)
# 0.3.0: DAV1D=<build-dav1d.sh out dir> (static libdav1d.a, linked in for the AV1 decoder).
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
KIND=$1; FF=$2; TOOL=$3; OUT=$4
mkdir -p "$(dirname "$OUT")"
VS=$(mktemp); printf '{ global: Java_*; local: *; };\n' > $VS
if [ "$KIND" = arm64 ]; then
  TC=$TOOL/toolchains/llvm/prebuilt/linux-x86_64/bin
  $TC/aarch64-linux-android30-clang -O2 -fPIC -shared -fvisibility=hidden -Wall -Wno-deprecated-declarations -I$FF/include -I$DAV1D/include "$HERE/rs_video.c" \
    -o "$OUT" -L$FF/lib -lavfilter -lavcodec -lavutil -L$DAV1D/lib -ldav1d -lm -ldl -llog -landroid -lnativewindow \
    -Wl,--no-undefined -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -Wl,--version-script=$VS -Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,-z,noexecstack
  $TC/llvm-strip --strip-unneeded "$OUT"
else
  gcc -O2 -fPIC -shared -DRS_HOST -Wall -Wno-deprecated-declarations -I$FF/include -I$DAV1D/include -I$TOOL/include -I$TOOL/include/linux "$HERE/rs_video.c" \
    -o "$OUT" -L$FF/lib -lavformat -lavfilter -lavcodec -lavutil -L$DAV1D/lib -ldav1d -lm -ldl -lpthread -Wl,--no-undefined -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -Wl,--version-script=$VS
fi
rm -f $VS
ls -la "$OUT"
