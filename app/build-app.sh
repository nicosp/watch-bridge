#!/usr/bin/env bash
# Build the Watch Bridge app APK. Uses the MINIMAL client-only WSM surface
# (app/wsm-min). Samsung's native libs (libwsm2.so, libwsm2_jni.so):
#   WSM_LIBS=bundle  extract them from the Samsung Accessory Service APK ($SAMSUNG_ACCESSORY_APK,
#                    default private/apk/; see DEVELOPMENT.md) into this APK. For your own use only.
#   WSM_LIBS=none    leave them out (needs the Android NDK). The APK contains no Samsung code and can
#                    be shared: our bridge (libwsm2_jni.so) and loader are built in; libwsm2.so is
#                    added in the app (WsmLibrary), only for WSM v1 watches. What the release workflow publishes.
#   WSM_LIBS=play    for Google Play, which doesn't allow loading native code from outside the APK: no
#                    way to use Samsung's library at all. Leaves out its Java classes (app/wsm-min), the
#                    code that adds and runs it (app/src/samsung, with app/src/play's SamsungWsm instead),
#                    their manifest entries, and all native code. Every watch uses the open-source WSM;
#                    WSM v1 watches can't connect. Needs no NDK.
# With bundle or none, Samsung's library runs only in the isolated WSM process (secure/WsmService).
# Default: bundle when the Samsung APK is there, else none.
# Release inputs (optional): VERSION_NAME, VERSION_CODE; SIGN_KEYSTORE, SIGN_STOREPASS, SIGN_ALIAS,
# SIGN_KEYPASS (else a local debug key, generated on the first build).
# Reproducible: with the same JDK major version and NDK (NDK_VERSION, env.sh), the same commit and
# version give the same APK apart from its signature; re/verify-release.sh checks a published one.
# The locked blob is referenced by exactly one class (WsmBlobCrypto) and loaded only on the authMode==3 path.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
[ -z "${WSM_TRAP:-}" ] || { echo "WSM_TRAP is for re/wsm-trap-test.sh only: unset it to build the app" >&2; exit 1; }
WSM_LIBS="${WSM_LIBS:-$([ -f "$SAMSUNG_ACCESSORY_APK" ] && echo bundle || echo none)}"
case "$WSM_LIBS" in
  bundle) need_samsung_apk ;;
  none)   echo "Building WITHOUT Samsung's libraries (WSM_LIBS=none): v1 watches need libwsm2.so added in the app." ;;
  play)   echo "Building for Google Play (WSM_LIBS=play): no way to load Samsung's library; v1 watches can't connect." ;;
  *)      echo "WSM_LIBS must be 'bundle', 'none' or 'play' (got '$WSM_LIBS')" >&2; exit 1 ;;
esac
B="$HERE/build"; rm -rf "$B"; mkdir -p "$B/classes" "$B/lib/arm64-v8a"

# 1. source file list (compiled by package decl, so no tree reshuffling needed)
LIST="$B/sources.txt"; : > "$LIST"
if [ "$WSM_LIBS" = play ]; then
  find "$HERE/src/play/java" -name '*.java' | sort >> "$LIST"     # SamsungWsm without the library
else
  find "$HERE/wsm-min" -name '*.java' | sort >> "$LIST"           # minimal com.sec.android.WSM (client only)
  find "$HERE/src/samsung/java" -name '*.java' | sort >> "$LIST"  # adding and running Samsung's library
fi
find "$ROOT/sap/src/main/java" -name '*.java' | sort >> "$LIST"   # transport + transport.secure
# every codec (services/<name>/*.java, tests and build output excluded): new ones need no registration
find "$ROOT/services" -mindepth 2 -maxdepth 2 -name '*.java' ! -name '*Tests.java' | sort >> "$LIST"
find "$HERE/src/main/java" -name '*.java' | sort >> "$LIST"       # app plumbing + secure + health(.java)
# resources (app/res: the user-visible text, translatable): compiled, linked with the manifest; R.java for javac
"$BT/aapt2" compile --dir "$HERE/res" -o "$B/res.zip"
mkdir -p "$B/gen"
MANIFEST="$HERE/AndroidManifest.xml"
if [ "$WSM_LIBS" = play ]; then                                      # the library's process and screen go with it
  MANIFEST="$B/AndroidManifest.xml"
  # Google Play needs an approved SMS permissions declaration for READ_SMS (its "connected device
  # companion" exception); until then no "Message history on the watch" there
  grep -v -e 'app.secure.WsmService"' -e 'app.WsmLibraryActivity"' -e "Samsung's WSM library runs only here" \
    -e 'permission.READ_SMS"' -e '"Message history on the watch" only' "$HERE/AndroidManifest.xml" > "$MANIFEST"
  [ "$(grep -c -e WsmService -e WsmLibraryActivity "$MANIFEST")" = 0 ] || { echo "play manifest still names the WSM library" >&2; exit 1; }
  [ "$(grep -c READ_SMS "$MANIFEST")" = 0 ] || { echo "play manifest still asks for READ_SMS" >&2; exit 1; }
fi
"$BT/aapt2" link -I "$JAR" --manifest "$MANIFEST" "$B/res.zip" --java "$B/gen" \
  --min-sdk-version 33 --target-sdk-version 34 -o "$B/base.apk" \
  ${VERSION_NAME:+--version-name "$VERSION_NAME"} ${VERSION_CODE:+--version-code "$VERSION_CODE"} --replace-version
find "$B/gen" -name '*.java' | sort >> "$LIST"
echo "compiling $(wc -l < "$LIST") java files (minimal WSM surface)"
javac -d "$B/classes" -classpath "$JAR" -source 17 -target 17 @"$LIST"

# 2. native libs straight from the Samsung APK (no wsm-test dependency)
if [ "$WSM_LIBS" = bundle ]; then
  wsm_libs "$B/lib/arm64-v8a"      # Samsung engine + bridge (WSM_JNI=samsung|open, see env.sh)
elif [ "$WSM_LIBS" = play ]; then
  :                                # no native code at all
else
  wsm_open_bridge "$B/lib/arm64-v8a"   # ours, linked against a stub: users add only libwsm2.so
  wsm_loader "$B/lib/arm64-v8a"        # loads it from a descriptor in the isolated process
fi

# 3. dex + package + sign
mapfile -t CLASSES < <(find "$B/classes" -name '*.class' | LC_ALL=C sort)
"$BT/d8" --min-api 33 --output "$B" "${CLASSES[@]}" --lib "$JAR"
cd "$B"; cp base.apk app-unsigned.apk
# Same bytes on every machine: fixed timestamps (in UTC), no extra file attributes, fixed order.
if [ "$WSM_LIBS" = bundle ]; then ADD=(classes.dex lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so)
elif [ "$WSM_LIBS" = play ]; then ADD=(classes.dex)
else ADD=(classes.dex lib/arm64-v8a/libwsm2_jni.so lib/arm64-v8a/libwsm2_loader.so); fi
touch -d "@${SOURCE_DATE_EPOCH:-946684800}" "${ADD[@]}"
TZ=UTC zip -q -X -D app-unsigned.apk "${ADD[@]}"
if [ -n "${SIGN_KEYSTORE:-}" ]; then
  : "${SIGN_STOREPASS:?SIGN_STOREPASS is required with SIGN_KEYSTORE}" "${SIGN_ALIAS:?SIGN_ALIAS is required with SIGN_KEYSTORE}"
  KS="$SIGN_KEYSTORE"; KS_PASS="$SIGN_STOREPASS"; KEY_ALIAS="$SIGN_ALIAS"; KEY_PASS="${SIGN_KEYPASS:-$SIGN_STOREPASS}"
else
  [ -f "$HERE/debug.keystore" ] || keytool -genkeypair -keystore "$HERE/debug.keystore" \
    -storepass android -keypass android -alias d -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=watchbridge" >/dev/null 2>&1
  KS="$HERE/debug.keystore"; KS_PASS=android; KEY_ALIAS=d; KEY_PASS=android
fi
"$BT/zipalign" -f 4 app-unsigned.apk app.apk
# passwords through the environment, never on the command line
# v2/v3 only (minSdk 26): the signature stays out of the APK's files, so builds compare file by file.
KS_PASS="$KS_PASS" KEY_PASS="$KEY_PASS" "$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KS_PASS --key-pass env:KEY_PASS --v1-signing-enabled false app.apk
case "$WSM_LIBS" in
  bundle) echo "APK: $B/app.apk (Samsung's libraries bundled: for your own use, do not publish)" ;;
  play)   echo "APK: $B/app.apk (for Google Play: no Samsung code and no way to load it, no native code)" ;;
  *)      echo "APK: $B/app.apk (no Samsung code: shareable)" ;;
esac
if [ "$WSM_LIBS" != play ]; then
  echo "Blob references in app (should be ONLY WsmBlobCrypto + com.sec.android.WSM itself):"
  grep -rl "com.sec.android.WSM" "$HERE/src" | sed "s#$ROOT/##" || true
fi
