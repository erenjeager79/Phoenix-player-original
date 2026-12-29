#!/bin/bash
# 0.2.7: builds the minimal LGPL FFmpeg used by libroomstageVideo.so.
#   build-ffmpeg.sh <ffmpeg-src> <out-dir> arm64 <ndk>   -> static libs for Android arm64-v8a (NDK clang, NEON asm)
#   build-ffmpeg.sh <ffmpeg-src> <out-dir> host          -> static libs for the x86_64 host tests (gcc; + a few demuxers for the test harness)
# Only decoders vc1, wmv3, mpeg1video, mpeg2video, h264, libdav1d (AV1, 0.3.0) and the filters bwdif/buffer/buffersink.
# No GPL parts (--enable-gpl is never given). 0.3.0: DAV1D=<dav1d prefix from build-dav1d.sh> is required (AV1 decoder).
set -e
SRC=$1; OUT=$2; KIND=$3; NDK=$4
[ -f "$DAV1D/lib/libdav1d.a" ] || { echo "set DAV1D=<build-dav1d.sh out dir>"; exit 1; }
export PKG_CONFIG_PATH="$DAV1D/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$DAV1D/lib/pkgconfig"
# FFmpeg 7.1.1 build bug: an h264-only build references ff_aom_uninit_film_grain_params (h2645_sei.c) but aom_film_grain.o is
# only compiled with HEVC (fixed upstream later). Same fix as upstream: compile it with the H.264 SEI code too. Idempotent.
grep -q 'CONFIG_H264_SEI)                += h264_sei.o h2645_sei.o aom_film_grain.o' "$SRC/libavcodec/Makefile" || \
  sed -i 's/^OBJS-$(CONFIG_H264_SEI)                += h264_sei.o h2645_sei.o$/OBJS-$(CONFIG_H264_SEI)                += h264_sei.o h2645_sei.o aom_film_grain.o/' "$SRC/libavcodec/Makefile"
grep -q 'h264_sei.o h2645_sei.o aom_film_grain.o' "$SRC/libavcodec/Makefile" || { echo "patch failed"; exit 1; }
mkdir -p "$OUT/obj"; cd "$OUT/obj"
COMMON="--prefix=$OUT --enable-pic --disable-shared --enable-static --disable-programs --disable-doc --disable-everything
 --disable-avdevice --disable-swresample --disable-swscale --disable-network --disable-autodetect --enable-pthreads
 --enable-avcodec --enable-avfilter --enable-avutil
 --enable-decoder=vc1,wmv3,mpeg1video,mpeg2video,h264,libdav1d --enable-libdav1d
 --enable-filter=bwdif,buffer,buffersink"
if [ "$KIND" = arm64 ]; then
  TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
  "$SRC/configure" $COMMON --disable-avformat --target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile --pkg-config=pkg-config --pkg-config-flags=--static \
    --cc=$TC/aarch64-linux-android30-clang --cxx=$TC/aarch64-linux-android30-clang++ --ar=$TC/llvm-ar --ranlib=$TC/llvm-ranlib \
    --nm=$TC/llvm-nm --strip=$TC/llvm-strip --enable-neon --enable-asm --enable-inline-asm \
    --extra-cflags="-O3 -ffunction-sections -fdata-sections -fstack-protector-strong" > configure.log
else
  "$SRC/configure" $COMMON --enable-avformat --enable-protocol=file --enable-demuxer=mpegts,matroska,mpegvideo,vc1,h264,asf,mov,ivf,obu --pkg-config-flags=--static \
    --enable-parser=vc1,mpegvideo,h264,av1 --enable-bsf=av1_frame_merge --enable-bsf=vc1_asftorcv --disable-x86asm \
    --extra-cflags="-O2 -ffunction-sections -fdata-sections" > configure.log
fi
grep -q "^License: LGPL" configure.log || { echo "NOT LGPL"; exit 1; }
grep -E "^License|^Enabled decoders|^Enabled filters" -A2 configure.log | head -12
make -j2 > make.log 2>&1 || { tail -30 make.log; exit 1; }
make install > /dev/null
echo "FFMPEG_BUILD_OK $KIND"; ls -la $OUT/lib
