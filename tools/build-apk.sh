#!/usr/bin/env bash
# Gradle-free build of Phoenix Player (formerly RoomStage Player; package id unchanged).
# Usage: tools/build-apk.sh DEPS_DIR OUT_DIR KEY.pk8 CERT.pem [--resume|--clean]
#   DEPS_DIR from tools/fetch-deps.sh (contains sdk/ and m2/jars, m2/art)
#
# 0.4.49 (register D2/D1):
#   * every precondition is checked BEFORE the expensive work (the native libraries used to be checked after
#     javac and R8 had already run, so a missing .so cost a full build);
#   * --resume signs and verifies an existing work/aligned.apk when it is newer than every input, so an interrupted
#     run never means redoing the dex — and never means hand-running apksigner again;
#   * the run always ends with verify + zipalign -c + sha256sum, so a partial or unverified artifact is visible;
#   * the version in this file is CHECKED against BuildInfo.java and fails the build when they disagree (D1).
set -euo pipefail
set +x

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEPS="$(cd "$1" && pwd)"; OUT="$2"; KEY="$3"; CERT="$4"
MODE="${5:-clean}"
BT="$DEPS/sdk/build-tools/android-15"
AJAR="$(ls "$DEPS"/sdk/platforms/*/android.jar | head -1)"
MIN=30; VCODE=101; VNAME=0.13.7
W="$OUT/work"
JDK="$(dirname "$(readlink -f "$(which javac)")")"

die() { echo "BUILD FAILED: $*" >&2; exit 1; }

echo "== 0. preflight (every precondition, before any work)"
[ -x "$JDK/javac" ] || die "no javac in $JDK"
[ -x "$JDK/java" ]  || die "no java in $JDK"
[ -f "$BT/aapt2" ]  || die "no aapt2 in $BT"
[ -f "$BT/apksigner" ] || die "no apksigner in $BT"
[ -f "$BT/zipalign" ] || die "no zipalign in $BT"
[ -f "$BT/lib/d8.jar" ] || die "no R8/d8 jar in $BT/lib"
[ -f "$AJAR" ] || die "no android.jar in $DEPS/sdk/platforms"
[ -f "$KEY" ]  || die "missing signing key $KEY"
[ -f "$CERT" ] || die "missing certificate $CERT"
# 0.2.7: the app's own FFmpeg video decoder (VC-1 / MPEG-2 / H.264 + bwdif), built by native/build-native.sh arm64
VSO="${VIDEO_SO:-$ROOT/native/prebuilt/arm64-v8a/libroomstageVideo.so}"
[ -f "$VSO" ] || die "missing $VSO (native/build-native.sh arm64 ...)"
# 0.2.8: full ASS/SSA subtitles (libass 0.17.3 + FreeType + FriBidi + HarfBuzz), built by native/build-ass.sh arm64
ASO="${ASS_SO:-$ROOT/native/prebuilt/arm64-v8a/libroomstageAss.so}"
[ -f "$ASO" ] || die "missing $ASO (native/build-ass.sh <src> <out> arm64 <ndk>)"
[ -f "$DEPS/m2/art/media3-ffmpeg-decoder-1.9.0+1.aar" ] || die "missing media3-ffmpeg-decoder aar in $DEPS/m2/art"
ls "$DEPS"/m2/jars/*.jar > /dev/null 2>&1 || die "no jars in $DEPS/m2/jars"

# 0.4.49 (register D1): the version is written in BuildInfo.java and here, and the two must agree or nothing is built.
BI="$ROOT/app/src/main/java/in/roomstage/player/BuildInfo.java"
BIV="$(grep -o 'VERSION = "[^"]*"' "$BI" | head -1 | sed 's/.*"\(.*\)"/\1/')"
BIC="$(grep -o 'CODE = [0-9]*' "$BI" | head -1 | sed 's/.*= //')"
[ "$BIV" = "$VNAME" ] || die "version mismatch: BuildInfo says $BIV, build-apk.sh says $VNAME (tools/bump-version.sh <name> <code>)"
[ "$BIC" = "$VCODE" ] || die "versionCode mismatch: BuildInfo says $BIC, build-apk.sh says $VCODE (tools/bump-version.sh <name> <code>)"
echo "   preflight OK · version $VNAME / $VCODE · work $W"

# ---------------------------------------------------------------- --resume: sign what is already built
if [ "$MODE" = "--resume" ] && [ -f "$W/aligned.apk" ] && [ -d "$W/classes" ]; then
  newest="$(find "$ROOT/app/src/main" "$ROOT/tools/build-apk.sh" -type f -newer "$W/aligned.apk" 2>/dev/null | head -1)"
  if [ -z "$newest" ]; then
    echo "== resume: work/aligned.apk is newer than every input — jumping to sign + verify"
    echo "== 5. sign"
    mkdir -p "$OUT"
    "$BT/apksigner" sign --key "$KEY" --cert "$CERT" --min-sdk-version $MIN --v2-signing-enabled true --v3-signing-enabled true \
      --out "$OUT/Phoenix-Player-$VNAME.apk" "$W/aligned.apk"
    "$BT/apksigner" verify -v --print-certs "$OUT/Phoenix-Player-$VNAME.apk" | grep -E "Verifies|v2|v3|SHA-256" || die "apksigner verify failed"
    "$BT/zipalign" -c -P 16 4 "$OUT/Phoenix-Player-$VNAME.apk" || die "zipalign check failed"
    echo "zipalign OK"
    sha256sum "$OUT/Phoenix-Player-$VNAME.apk"
    ls -la "$OUT/Phoenix-Player-$VNAME.apk"
    exit 0
  fi
  echo "== resume: $newest changed since work/aligned.apk — rebuilding"
fi

rm -rf "$W"; mkdir -p "$W"/{res,gen,classes,dex,apk,aar}

echo "== 1. resources"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$W/res/app.zip"
LIBRES=()
for aar in core-1.8.0 media3-exoplayer-1.9.0 annotation-experimental-1.3.1 lifecycle-runtime-2.3.1; do
  mkdir -p "$W/aar/$aar"; (cd "$W/aar/$aar" && unzip -q -o "$DEPS/m2/art/$aar.aar" 'res/*' 2>/dev/null || true)
  if [ -d "$W/aar/$aar/res" ]; then "$BT/aapt2" compile --dir "$W/aar/$aar/res" -o "$W/res/$aar.zip"; LIBRES+=(-R "$W/res/$aar.zip"); fi
done
"$BT/aapt2" link -o "$W/apk/base.apk" -I "$AJAR" --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  -A "$ROOT/app/src/main/assets" --java "$W/gen" --auto-add-overlay \
  --extra-packages androidx.core:androidx.media3.exoplayer:androidx.annotation.experimental:androidx.lifecycle:androidx.lifecycle.runtime \
  --proguard "$W/aapt-rules.pro" \
  --min-sdk-version $MIN --target-sdk-version 34 --version-code $VCODE --version-name $VNAME \
  "${LIBRES[@]}" "$W/res/app.zip"

echo "== 2. javac"
CP="$(ls "$DEPS"/m2/jars/*.jar | tr '\n' ':')"
find "$ROOT/app/src/main/java" "$W/gen" -name '*.java' > "$W/sources.txt"
"$JDK/javac" -J-Xmx600m -encoding UTF-8 -source 8 -target 8 -nowarn -Xlint:-options \
  -bootclasspath "$AJAR:$BT/core-lambda-stubs.jar" -cp "$CP" -d "$W/classes" @"$W/sources.txt"

echo "== 3. dex (R8 shrinking unless R8=0)"
(cd "$W/classes" && "$JDK/jar" cf "$W/app-classes.jar" .)
LIBS=()
for j in "$DEPS"/m2/jars/*.jar; do
  case "$(basename "$j")" in annotations-13.0.jar|annotation-1.6.0.jar) continue;; esac  # compile-only annotations
  case "$(basename "$j")" in rive-android-*.jar) continue;; esac  # 0.4.21: no Rive left in the app
  LIBS+=("$j")
done
if [ "${R8:-1}" = "1" ]; then
  # 0.2.6: R8 shrinking. Rules: tools/r8-rules.pro + aapt2 manifest rules + the consumer rules shipped in the .aar files.
  RULES=(--pg-conf "$ROOT/tools/r8-rules.pro" --pg-conf "$W/aapt-rules.pro")
  for aar in "$DEPS"/m2/art/*.aar; do
    n="$(basename "$aar" .aar)"
    if unzip -p "$aar" proguard.txt > "$W/aar/$n.pro" 2>/dev/null && [ -s "$W/aar/$n.pro" ]; then RULES+=(--pg-conf "$W/aar/$n.pro"); fi
  done
  CPA=()
  for j in "$DEPS"/m2/jars/annotations-13.0.jar "$DEPS"/m2/jars/annotation-1.6.0.jar; do [ -f "$j" ] && CPA+=(--classpath "$j"); done
  # 1100m: this host has ~2 GB RAM;1600m let the OOM killer take R8 down mid-build (0.4.12 first attempt)
  "$JDK/java" -Xmx1100m -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --min-api $MIN --lib "$AJAR" "${CPA[@]}" \
    "${RULES[@]}" --pg-map-output "$OUT/r8-mapping.txt" --output "$W/dex" "$W/app-classes.jar" "${LIBS[@]}"
else
  "$BT/d8" -JXmx1200m --release --min-api $MIN --lib "$AJAR" --output "$W/dex" "$W/app-classes.jar" "${LIBS[@]}"
fi

echo "== 4. package"
cp "$W/apk/base.apk" "$W/unsigned.apk"
mkdir -p "$W/pkg/lib/arm64-v8a"
unzip -p "$DEPS/m2/art/media3-ffmpeg-decoder-1.9.0+1.aar" jni/arm64-v8a/libffmpegJNI.so > "$W/pkg/lib/arm64-v8a/libffmpegJNI.so"
# 0.4.21: the Rive runtime is gone (the last Rive button, Plasma Shockwave, is pure Java canvas now), so
# librive-android.so and libc++_shared.so are no longer packaged — about 2.6 MB of dead weight removed.
cp "$VSO" "$W/pkg/lib/arm64-v8a/libroomstageVideo.so"
cp "$ASO" "$W/pkg/lib/arm64-v8a/libroomstageAss.so"
cp "$W"/dex/*.dex "$W/pkg/"
# 0.3.0: native libraries are stored COMPRESSED (download/APK ~3.7 MB smaller); the manifest says extractNativeLibs="true",
# so Android unpacks them once at install time, exactly as it loads any extracted library.
(cd "$W/pkg" && zip -q -X -r "$W/unsigned.apk" ./*.dex && zip -q -X -9 -r "$W/unsigned.apk" lib)
"$BT/zipalign" -f -P 16 4 "$W/unsigned.apk" "$W/aligned.apk"

echo "== 5. sign"
mkdir -p "$OUT"
"$BT/apksigner" sign --key "$KEY" --cert "$CERT" --min-sdk-version $MIN --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT/Phoenix-Player-$VNAME.apk" "$W/aligned.apk"

echo "== 6. verify (a partial or unsigned artifact can never look finished)"
"$BT/apksigner" verify -v --print-certs "$OUT/Phoenix-Player-$VNAME.apk" | grep -E "Verifies|v2|v3|SHA-256" || die "apksigner verify failed"
"$BT/zipalign" -c -P 16 4 "$OUT/Phoenix-Player-$VNAME.apk" || die "zipalign check failed"
echo "zipalign OK"
sha256sum "$OUT/Phoenix-Player-$VNAME.apk"
ls -la "$OUT/Phoenix-Player-$VNAME.apk"
