#!/usr/bin/env bash
# Downloads the exact, hash-pinned Android build tools, platform and Maven artifacts used to build
# RoomStage Player without Gradle. Usage: tools/fetch-deps.sh [DEPS_DIR]   (default: ./deps-cache)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
D="${1:-$HERE/../deps-cache}"
mkdir -p "$D/sdk" "$D/m2/art" "$D/m2/jars"
D="$(cd "$D" && pwd)"

fetch() { # url sha256 out
  if [ -f "$3" ] && echo "$2  $3" | sha256sum -c --status; then return; fi
  curl -fsL --retry 3 -o "$3.part" "$1" || { rm -f "$3.part"; return 1; }
  echo "$2  $3.part" | sha256sum -c --status || { echo "hash mismatch (trying next mirror): $1" >&2; rm -f "$3.part"; return 1; }
  mv "$3.part" "$3"
}

fetch https://dl.google.com/android/repository/build-tools_r35_linux.zip \
  bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88 "$D/sdk/bt.zip" || { echo "FAILED build-tools"; exit 1; }
fetch https://dl.google.com/android/repository/platform-35_r02.zip \
  0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0 "$D/sdk/pf.zip" || { echo "FAILED platform"; exit 1; }
[ -d "$D/sdk/build-tools" ] || (mkdir -p "$D/sdk/build-tools" && cd "$D/sdk/build-tools" && unzip -q ../bt.zip)
[ -d "$D/sdk/platforms" ] || (mkdir -p "$D/sdk/platforms" && cd "$D/sdk/platforms" && unzip -q ../pf.zip)

while read -r sha path; do
  [ -z "$sha" ] && continue
  name="$(basename "$path")"
  ok=""
  for repo in https://dl.google.com/android/maven2/ https://repo1.maven.org/maven2/; do
    url="$repo${path//+/%2B}"
    if fetch "$url" "$sha" "$D/m2/art/$name"; then ok=1; break; fi
  done
  [ -n "$ok" ] || { echo "FAILED: $path"; exit 1; }
done < "$HERE/deps.lock"

cd "$D/m2/art"
for f in *.aar; do unzip -p "$f" classes.jar > "../jars/${f%.aar}.jar"; done
for f in *.jar; do cp -f "$f" ../jars/; done
echo "Dependencies ready in $D"
