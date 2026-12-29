#!/usr/bin/env bash
# 0.4.49 (register D1): bump the version in every place it lives, in one command.
#
# The version is written in three places the build needs (BuildInfo.java, AndroidManifest.xml, tools/build-apk.sh)
# and asserted in the host test suites. build-apk.sh REFUSES to build when the first two disagree — this script is the
# thing that keeps them in step, so nobody has to remember the list again.
#
# Usage: tools/bump-version.sh 0.4.50 68
set -euo pipefail
[ $# -eq 2 ] || { echo "usage: tools/bump-version.sh <versionName> <versionCode>" >&2; exit 2; }
NEW_NAME="$1"; NEW_CODE="$2"
case "$NEW_NAME" in [0-9]*.[0-9]*.[0-9]*) ;; *) echo "version name must look like 0.4.50" >&2; exit 2;; esac
case "$NEW_CODE" in ''|*[!0-9]*) echo "version code must be a number" >&2; exit 2;; esac

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

OLD_NAME="$(grep -o 'VERSION = "[^"]*"' app/src/main/java/in/roomstage/player/BuildInfo.java | head -1 | sed 's/.*"\(.*\)"/\1/')"
OLD_CODE="$(grep -o 'CODE = [0-9]*' app/src/main/java/in/roomstage/player/BuildInfo.java | head -1 | sed 's/.*= //')"
echo "bumping $OLD_NAME / $OLD_CODE  ->  $NEW_NAME / $NEW_CODE"

python3 - "$OLD_NAME" "$OLD_CODE" "$NEW_NAME" "$NEW_CODE" <<'PY'
import glob, sys
old_name, old_code, new_name, new_code = sys.argv[1:5]

def rewrite(path, pairs):
    s = open(path, encoding='utf-8').read()
    o = s
    for a, b in pairs:
        s = s.replace(a, b)
    if s != o:
        open(path, 'w', encoding='utf-8').write(s)
        print('  ', path)

core = [
    ('app/src/main/java/in/roomstage/player/BuildInfo.java',
     [('VERSION = "%s"' % old_name, 'VERSION = "%s"' % new_name), ('CODE = %s' % old_code, 'CODE = %s' % new_code)]),
    ('app/src/main/AndroidManifest.xml',
     [('android:versionCode="%s"' % old_code, 'android:versionCode="%s"' % new_code),
      ('android:versionName="%s"' % old_name, 'android:versionName="%s"' % new_name)]),
    ('tools/build-apk.sh',
     [('VCODE=%s; VNAME=%s' % (old_code, old_name), 'VCODE=%s; VNAME=%s' % (new_code, new_name))]),
]
for path, pairs in core:
    rewrite(path, pairs)

# the suites assert the current version so that a shipped APK can never lie about itself
for f in sorted(glob.glob('tests/*.java')):
    rewrite(f, [
        ('VERSION = \\"%s\\"' % old_name, 'VERSION = \\"%s\\"' % new_name),
        ('CODE = %s' % old_code, 'CODE = %s' % new_code),
        ('android:versionCode=\\"%s\\"' % old_code, 'android:versionCode=\\"%s\\"' % new_code),
        ('android:versionName=\\"%s\\"' % old_name, 'android:versionName=\\"%s\\"' % new_name),
        ('VCODE=%s; VNAME=%s' % (old_code, old_name), 'VCODE=%s; VNAME=%s' % (new_code, new_name)),
    ])
PY

echo "check:"
grep -h 'VERSION =\|CODE =' app/src/main/java/in/roomstage/player/BuildInfo.java | sed 's/^/   BuildInfo  /'
grep -h 'android:version' app/src/main/AndroidManifest.xml | sed 's/^/   manifest   /'
grep -h 'VCODE=' tools/build-apk.sh | sed 's/^/   build-apk  /'
