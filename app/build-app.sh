#!/usr/bin/env bash
# Build the Watch Bridge app APK: app/build/app.apk. Gradle builds it unsigned
# (:app:assemble<Flavor>Release, app/build.gradle), then this script signs it. Which build (WSM_LIBS):
#   WSM_LIBS=none    no Samsung code (needs the Android NDK): our bridge (libwsm2_jni.so) and loader
#                    are built in; libwsm2.so is added in the app (WsmLibrary), only for WSM v1
#                    watches. Shareable: what the GitHub releases are. Flavor github.
#   WSM_LIBS=fdroid  only free software, for F-Droid: no native code and no way to use Samsung's
#                    library (app/src/nolib's SamsungWsm, app/src/fdroid's manifest removals). Every
#                    watch uses the open-source WSM; WSM v1 watches can't connect. Needs no NDK.
#   WSM_LIBS=play    for Google Play, which doesn't allow loading native code from outside the APK:
#                    as fdroid, and no READ_SMS ("Message history on the watch") until Google
#                    approves its SMS permissions declaration (app/src/play/AndroidManifest.xml).
#   WSM_LIBS=bundle  Samsung's libraries from the Samsung Accessory Service APK
#                    ($SAMSUNG_ACCESSORY_APK, default private/apk/; see DEVELOPMENT.md) in the APK.
#                    For your own use only.
# With bundle or none, Samsung's library runs only in the isolated WSM process (secure/WsmService).
# Default: bundle when the Samsung APK is there, else none.
# Version: app/version.properties, or VERSION_NAME and VERSION_CODE. Signing key: SIGN_KEYSTORE,
# SIGN_STOREPASS, SIGN_ALIAS, SIGN_KEYPASS (else a local debug key, generated on the first build).
# Reproducible: with JDK 17 and the versions in env.sh, the same commit and version give the same
# unsigned APK, byte for byte; app/build/app-unsigned.apk is that, and app.apk is it signed (v2/v3:
# only a signing block is added, so re/apk-unsign.py gives app-unsigned.apk back).
# re/verify-release.sh checks a published APK; F-Droid builds the same Gradle task.
# The locked blob is referenced by exactly one class (WsmBlobCrypto) and loaded only on the authMode==3 path.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
[ -z "${WSM_TRAP:-}" ] || { echo "WSM_TRAP is for re/wsm-trap-test.sh only: unset it to build the app" >&2; exit 1; }
WSM_LIBS="${WSM_LIBS:-$([ -f "$SAMSUNG_ACCESSORY_APK" ] && echo bundle || echo none)}"
GRADLE_ARGS=()
case "$WSM_LIBS" in
  bundle) need_samsung_apk; FLAVOR=Bundle; GRADLE_ARGS+=(-Pwsm.bundle) ;;
  none)   FLAVOR=Github; echo "Building WITHOUT Samsung's libraries (WSM_LIBS=none): v1 watches need libwsm2.so added in the app." ;;
  fdroid) FLAVOR=Fdroid; echo "Building for F-Droid (WSM_LIBS=fdroid): only free software; v1 watches can't connect." ;;
  play)   FLAVOR=Play;   echo "Building for Google Play (WSM_LIBS=play): no way to load Samsung's library; v1 watches can't connect." ;;
  *)      echo "WSM_LIBS must be 'none', 'fdroid', 'play' or 'bundle' (got '$WSM_LIBS')" >&2; exit 1 ;;
esac
# javac's output differs between JDK versions: releases are built with 17 (as env.sh's other versions)
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jv="$("$JAVA" -version 2>&1 | sed -nE '1s/[^"]*"([0-9]+).*/\1/p')"
[ "$jv" = 17 ] || echo "warning: Gradle runs on JDK ${jv:-?}; releases use JDK 17, so this APK won't match one (set JAVA_HOME)" >&2

# 1. Gradle: the unsigned APK. No build cache: a release is built from the sources alone.
B="$HERE/build"; rm -rf "$B"; mkdir -p "$B"
OUT="$ROOT/build/app/outputs/apk/${FLAVOR,}/release/app-${FLAVOR,}-release-unsigned.apk"
rm -f "$OUT"
"$ROOT/gradlew" --no-daemon --console=plain -q --no-build-cache -p "$ROOT" "${GRADLE_ARGS[@]}" ":app:assemble${FLAVOR}Release"
cp "$OUT" "$B/app-unsigned.apk"
"$BT/zipalign" -c -P 16 4 "$B/app-unsigned.apk" || { echo "Gradle's APK isn't aligned" >&2; exit 1; }

# 2. Sign: v2/v3 only, alignment kept as Gradle made it, so the files stay exactly as built
if [ -n "${SIGN_KEYSTORE:-}" ]; then
  : "${SIGN_STOREPASS:?SIGN_STOREPASS is required with SIGN_KEYSTORE}" "${SIGN_ALIAS:?SIGN_ALIAS is required with SIGN_KEYSTORE}"
  KS="$SIGN_KEYSTORE"; KS_PASS="$SIGN_STOREPASS"; KEY_ALIAS="$SIGN_ALIAS"; KEY_PASS="${SIGN_KEYPASS:-$SIGN_STOREPASS}"
else
  [ -f "$HERE/debug.keystore" ] || keytool -genkeypair -keystore "$HERE/debug.keystore" \
    -storepass android -keypass android -alias d -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=watchbridge" >/dev/null 2>&1
  KS="$HERE/debug.keystore"; KS_PASS=android; KEY_ALIAS=d; KEY_PASS=android
fi
cp "$B/app-unsigned.apk" "$B/app.apk"
# passwords through the environment, never on the command line
KS_PASS="$KS_PASS" KEY_PASS="$KEY_PASS" "$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KS_PASS --key-pass env:KEY_PASS --v1-signing-enabled false --alignment-preserved true \
  "$B/app.apk" 2> >(grep -vE '^WARNING: (A restricted method|java\.lang\.System::loadLibrary|Use --enable-native-access|Restricted methods)|^$' >&2 || true)
case "$WSM_LIBS" in
  bundle) echo "APK: $B/app.apk (Samsung's libraries bundled: for your own use, do not publish)" ;;
  fdroid) echo "APK: $B/app.apk (for F-Droid: only free software, no native code)" ;;
  play)   echo "APK: $B/app.apk (for Google Play: no Samsung code and no way to load it, no native code)" ;;
  *)      echo "APK: $B/app.apk (no Samsung code: shareable)" ;;
esac
if [ "$WSM_LIBS" = none ] || [ "$WSM_LIBS" = bundle ]; then
  echo "Blob references in app (should be ONLY WsmBlobCrypto + com.sec.android.WSM itself):"
  grep -rl "com.sec.android.WSM" "$HERE/src" | sed "s#$ROOT/##" || true
fi
