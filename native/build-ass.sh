#!/bin/bash
# RoomStage Player 0.2.8: libass 0.17.3 + FreeType 2.13.3 + FriBidi 1.0.16 + HarfBuzz 10.1.0 + rs_ass.c -> libroomstageAss.so
# No meson/cmake: the sources are compiled directly (configuration headers in native/ass/).
# Usage: native/build-ass.sh <src-dir with the 4 unpacked tarballs> <out-dir> host <jdk>
#        native/build-ass.sh <src-dir> <out-dir> arm64 <ndk>
# Output: <out-dir>/libroomstageAss.so
set -euo pipefail
SRC="$1"; OUT="$2"; TARGET="$3"; TOOL="${4:-}"
HERE="$(cd "$(dirname "$0")" && pwd)"
FT="$SRC/freetype-2.13.3"; FB="$SRC/fribidi-1.0.16"; HB="$SRC/harfbuzz-10.1.0"; LA="$SRC/libass-0.17.3"
for d in "$FT" "$FB" "$HB" "$LA"; do [ -d "$d" ] || { echo "missing $d"; exit 1; }; done
mkdir -p "$OUT/obj"
JOBS="${JOBS:-2}"
if [ "$TARGET" = host ]; then
  CC=gcc; CXX=g++
  COMMON="-O2 -fPIC -DRS_HOST -DRS_NO_ASM -D_GNU_SOURCE"
  JNI="-I$TOOL/include -I$TOOL/include/linux"
  LINK=(g++ -shared -o "$OUT/libroomstageAss.so")
  LIBS=(-lm)
else
  TC="$TOOL/toolchains/llvm/prebuilt/linux-x86_64/bin"
  CC="$TC/aarch64-linux-android30-clang"; CXX="$TC/aarch64-linux-android30-clang++"
  COMMON="-O2 -fPIC -ffunction-sections -fdata-sections -fvisibility=hidden -D_GNU_SOURCE"
  JNI=""
  printf '{ global: Java_*; local: *; };\n' > "$OUT/exports.map"
  LINK=("$CXX" -shared -static-libstdc++ -Wl,--gc-sections -Wl,--version-script="$OUT/exports.map" -Wl,-z,max-page-size=16384 -s -o "$OUT/libroomstageAss.so")
  LIBS=(-llog -lm)
fi

# libass with the Android provider in the font-constructor table (patched copy, source tree untouched)
rm -rf "$OUT/libass"; cp -r "$LA/libass" "$OUT/libass"
python3 - "$OUT/libass/ass_fontselect.c" <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
inc = '#include "ass_fontselect.h"\n'
assert inc in s
s = s.replace(inc, inc + '#ifdef CONFIG_ANDROID_FONTS\n#include "ass_android.h"\n#endif\n', 1)
end = '    { ASS_FONTPROVIDER_NONE, NULL, NULL },\n};'
assert end in s
s = s.replace(end, '#ifdef CONFIG_ANDROID_FONTS\n    { ASS_FONTPROVIDER_FONTCONFIG,      &ass_android_add_provider,      "android"},\n#endif\n' + end, 1)
open(p, 'w').write(s)
PY
# RoomStage hook: fonts added after rendering started (MKV attachments read in parallel) -> drop the font / glyph caches so the
# next frame selects fonts again (the embedded provider picks the new fonts up in ass_render_frame); no system font rescan
cat >> "$OUT/libass/ass_render_api.c" <<'C'

void ass_rs_fonts_changed(ASS_Renderer *priv)
{
    ass_reconfigure(priv);
    ass_cache_empty(priv->cache.font_cache);
    ass_cache_empty(priv->cache.metrics_cache);
}
C

FTF="-DFT2_BUILD_LIBRARY -I$HERE/ass -I$FT/include -DFT_CONFIG_MODULES_H=<ftmodule.h>"
FBF="-DFRIBIDI_LIB_STATIC -DHAVE_STDLIB_H=1 -DHAVE_STRING_H=1 -DHAVE_MEMSET=1 -DHAVE_STRINGIZE=1 -I$HERE/ass -I$FB/lib"
HBF="-DHAVE_FREETYPE=1 -DHAVE_FT_GET_VAR_BLEND_COORDINATES=1 -DHAVE_FT_SET_VAR_BLEND_COORDINATES=1 -DHAVE_FT_DONE_MM_VAR=1 -DHAVE_FT_GET_TRANSFORM=1 -I$FT/include -I$HERE/ass -fno-exceptions -fno-rtti -fno-threadsafe-statics -std=c++11"
LAF="-I$HERE/ass -I$OUT/libass -I$FT/include -I$FB/lib -I$HB/src -DFRIBIDI_LIB_STATIC"

LIST="$OUT/compile.txt"; : > "$LIST"
add() { echo "$1|$2|$3" >> "$LIST"; } # compiler-kind | flags | source
for f in base/ftsystem.c base/ftinit.c base/ftdebug.c base/ftbase.c base/ftbbox.c base/ftbitmap.c base/ftglyph.c base/ftmm.c \
         base/ftstroke.c base/ftsynth.c base/fttype1.c base/ftfstype.c base/ftgasp.c truetype/truetype.c sfnt/sfnt.c cff/cff.c \
         psaux/psaux.c psnames/psnames.c pshinter/pshinter.c autofit/autofit.c smooth/smooth.c gzip/ftgzip.c; do add c "$FTF" "$FT/src/$f"; done
for f in "$FB"/lib/*.c; do add c "$FBF" "$f"; done
add cxx "$HBF" "$HB/src/harfbuzz.cc"
for f in ass.c ass_bitmap.c ass_bitmap_engine.c ass_blur.c ass_cache.c ass_drawing.c ass_filesystem.c ass_font.c ass_fontselect.c \
         ass_library.c ass_outline.c ass_parse.c ass_rasterizer.c ass_render.c ass_render_api.c ass_shaper.c ass_string.c ass_strtod.c \
         ass_utils.c c/c_be_blur.c c/c_blend_bitmaps.c c/c_blur.c c/c_rasterizer.c; do add c "$LAF" "$OUT/libass/$f"; done
if [ "$TARGET" != host ]; then for f in asm.S be_blur.S blend_bitmaps.S blur.S rasterizer.S; do
  [ "$f" = asm.S ] || add c "$LAF" "$OUT/libass/aarch64/$f"; done; fi
add c "$LAF" "$HERE/ass/ass_android.c"
add c "$LAF $JNI" "$HERE/rs_ass.c"

export CC CXX COMMON OUT
compile() {
  IFS='|' read -r kind flags src <<< "$1"
  o="$OUT/obj/$(echo "$src" | md5sum | cut -c1-8)-$(basename "$src").o"
  if [ "$kind" = cxx ]; then $CXX $COMMON $flags -c "$src" -o "$o"; else $CC $COMMON $flags -c "$src" -o "$o"; fi || { echo "FAILED: $src"; exit 1; }
}
export -f compile
tr '\n' '\0' < "$LIST" | xargs -0 -P "$JOBS" -I{} bash -c 'compile "$@"' _ {}
"${LINK[@]}" "$OUT"/obj/*.o "${LIBS[@]}"
ls -la "$OUT/libroomstageAss.so"
