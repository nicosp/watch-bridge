#!/usr/bin/env bash
# Checks that a Watch Bridge APK was built from this source: rebuilds it here (WSM_LIBS=none, with
# the APK's own version) and compares every file inside the two APKs. Only the signature may
# differ: it is in the APK signing block, not a file (and old-style v1 signature files in
# META-INF/ are ignored).
#
#   git checkout v1.2.3              # the release's tag
#   re/verify-release.sh watchbridge-1.2.3.apk
#
# Needs the versions releases are built with (env.sh: build-tools, platform, NDK; JDK 17);
# ./doctor.sh says whether you have them. Overwrites app/build/.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/env.sh"
[ $# -eq 1 ] && [ -f "$1" ] || { sed -n '2,10s/^# \{0,1\}//p' "$0"; exit 2; }
APK="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

badging="$("$BT/aapt2" dump badging "$APK" | sed -n 1p)"   # sed reads it all: no SIGPIPE
name="$(sed -nE "s/.*versionName='([^']*)'.*/\1/p" <<<"$badging")"
code="$(sed -nE "s/.*versionCode='([^']*)'.*/\1/p" <<<"$badging")"
echo "APK: $(basename "$APK"), version $name ($code)"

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
jv="$(javac -version 2>&1 | sed -nE '1s/[^0-9]*([0-9]+).*/\1/p')"; [ "$jv" = 17 ] || echo "warning: javac $jv; releases use JDK 17" >&2

echo "Rebuilding..."
unset SIGN_KEYSTORE SIGN_STOREPASS SIGN_ALIAS SIGN_KEYPASS   # any key will do: the signature isn't compared
WSM_LIBS=none VERSION_NAME="$name" VERSION_CODE="$code" bash "$ROOT/app/build-app.sh" > "$WORK/build.log" 2>&1 \
  || { tail -20 "$WORK/build.log"; echo "BUILD FAILED"; exit 1; }
MINE="$ROOT/app/build/app.apk"

# entries <apk>: "<sha256> <name>" for every file in it, sorted by name.
entries() {
  local e
  while IFS= read -r e; do
    printf '%s %s\n' "$(unzip -p "$1" "$e" | sha256sum | cut -d' ' -f1)" "$e"
  done < <(unzip -Z1 "$1" | grep -vE '^META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))$' | LC_ALL=C sort)
}
entries "$APK" > "$WORK/theirs"; entries "$MINE" > "$WORK/mine"
if diff -u "$WORK/theirs" "$WORK/mine" > "$WORK/diff"; then
  echo "MATCH: all $(wc -l < "$WORK/mine") files are identical; only the signature differs."
  echo "Signed by: $("$BT/apksigner" verify --print-certs "$APK" 2>/dev/null | awk '/certificate SHA-256/ && !n++ {print $NF}')"
else
  echo "DIFFERENT (--- the APK, +++ this build):"; grep -E '^[-+][0-9a-f]' "$WORK/diff"
  exit 1
fi
