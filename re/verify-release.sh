#!/usr/bin/env bash
# Checks that a Watch Bridge APK was built from this source: rebuilds it here (app/build-app.sh, the
# same build and version as the APK) and compares the APK without its signature with this build,
# byte for byte, as F-Droid does before it ships a release's own signed APK.
#
#   git checkout v1.2.3              # the release's tag
#   re/verify-release.sh watchbridge-1.2.3.apk          # or watchbridge-fdroid-1.2.3.apk
#
# Needs the versions releases are built with (env.sh: build-tools, platform, NDK; JDK 17);
# ./doctor.sh says whether you have them. Overwrites app/build/. Releases from 0.1.1 on are built
# with Gradle; check 0.1.0 and earlier with the re/verify-release.sh of their own tag.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/env.sh"
[ $# -eq 1 ] && [ -f "$1" ] || { sed -n '2,11s/^# \{0,1\}//p' "$0"; exit 2; }
APK="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

badging="$("$BT/aapt2" dump badging "$APK" | sed -n 1p)"   # sed reads it all: no SIGPIPE
name="$(sed -nE "s/.*versionName='([^']*)'.*/\1/p" <<<"$badging")"
code="$(sed -nE "s/.*versionCode='([^']*)'.*/\1/p" <<<"$badging")"
# Which build: the GitHub one has our native libraries; F-Droid's has none and READ_SMS; Play's neither
files="$(unzip -Z1 "$APK")"; perms="$("$BT/aapt2" dump permissions "$APK")"   # whole: no SIGPIPE
if grep -q '^lib/' <<<"$files"; then build=none
elif grep -q 'android.permission.READ_SMS' <<<"$perms"; then build=fdroid
else build=play; fi
echo "APK: $(basename "$APK"), version $name ($code), build WSM_LIBS=$build"

# Warnings that explain a mismatch; they don't stop the check.
if tag="$(git -C "$ROOT" describe --tags --exact-match 2>/dev/null)"; then
  [ "${tag#v}" = "$name" ] || echo "warning: this checkout is tag $tag, the APK is version $name" >&2
else
  echo "warning: this checkout isn't at a release tag ($(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo '?')); a release builds from tag v$name" >&2
fi
[ -z "$(git -C "$ROOT" status --porcelain --untracked-files=no 2>/dev/null)" ] || echo "warning: this checkout has uncommitted changes" >&2
for p in "$BT:$BUILD_TOOLS_VERSION" "$(dirname "$JAR"):$PLATFORM_VERSION" "$NDK:$NDK_VERSION"; do
  [ "$(basename "${p%:*}")" = "${p##*:}" ] || echo "warning: ${p%:*} is not the release version ${p##*:} (see ./doctor.sh)" >&2
done

echo "Rebuilding..."
unset SIGN_KEYSTORE SIGN_STOREPASS SIGN_ALIAS SIGN_KEYPASS   # any key will do: the signature isn't compared
WSM_LIBS="$build" VERSION_NAME="$name" VERSION_CODE="$code" bash "$ROOT/app/build-app.sh" > "$WORK/build.log" 2>&1 \
  || { tail -20 "$WORK/build.log"; echo "BUILD FAILED"; exit 1; }
grep '^warning:' "$WORK/build.log" >&2 || true
MINE="$ROOT/app/build/app-unsigned.apk"

python3 -I "$ROOT/re/apk-unsign.py" "$APK" "$WORK/theirs.apk" || { echo "can't take the signature out of $(basename "$APK")"; exit 1; }
if cmp -s "$WORK/theirs.apk" "$MINE"; then
  echo "MATCH: without its signature, the APK is this build byte for byte ($(wc -c < "$MINE") bytes)."
  echo "Signed by: $("$BT/apksigner" verify --print-certs "$APK" 2>/dev/null | awk '/certificate SHA-256/ && !n++ {print $NF}')"
  exit 0
fi

# What differs, file by file: "<sha256> <name>" for every file in each, sorted by name
entries() {
  local e
  while IFS= read -r e; do
    printf '%s %s\n' "$(unzip -p "$1" "$e" | sha256sum | cut -d' ' -f1)" "$e"
  done < <(unzip -Z1 "$1" | LC_ALL=C sort)
}
entries "$WORK/theirs.apk" > "$WORK/theirs"; entries "$MINE" > "$WORK/mine"
echo "DIFFERENT (--- the APK, +++ this build):"
if diff -u "$WORK/theirs" "$WORK/mine" > "$WORK/diff"; then
  echo "  the same files, packed differently (order, alignment or zip headers)"
else
  grep -E '^[-+][0-9a-f]' "$WORK/diff"
fi
exit 1
