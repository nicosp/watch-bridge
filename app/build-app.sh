#!/usr/bin/env bash
# Build the Watch Bridge app APK. Uses the MINIMAL client-only WSM surface
# (app/wsm-min). Samsung's native libs (libwsm2.so, libwsm2_jni.so):
#   WSM_LIBS=bundle  extract them from the Samsung Accessory Service APK ($SAMSUNG_ACCESSORY_APK,
#                    default private/apk/; see README) into this APK. For your own use only.
#   WSM_LIBS=none    leave them out. The APK contains no Samsung code and can be shared;
#                    users add the library in the app (WsmLibrary) from Samsung Accessory Service.
#                    With WSM_JNI=open (needs the NDK) our bridge, libwsm2_jni.so, is built in, so
#                    users add only libwsm2.so. This is what the release workflow publishes.
# Default: bundle when the Samsung APK is there, else none.
# Release inputs (optional): VERSION_NAME, VERSION_CODE; SIGN_KEYSTORE, SIGN_STOREPASS, SIGN_ALIAS,
# SIGN_KEYPASS (else a local debug key, generated on the first build).
# The locked blob is referenced by exactly one class (WsmBlobCrypto) and loaded only on the authMode==3 path.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
WSM_LIBS="${WSM_LIBS:-$([ -f "$SAMSUNG_ACCESSORY_APK" ] && echo bundle || echo none)}"
case "$WSM_LIBS" in
  bundle) need_samsung_apk ;;
  none)   echo "Building WITHOUT Samsung's libraries (WSM_LIBS=none): users add them in the app." ;;
  *)      echo "WSM_LIBS must be 'bundle' or 'none' (got '$WSM_LIBS')" >&2; exit 1 ;;
esac
B="$HERE/build"; rm -rf "$B"; mkdir -p "$B/classes" "$B/lib/arm64-v8a"

# 1. source file list (compiled by package decl, so no tree reshuffling needed)
LIST="$B/sources.txt"; : > "$LIST"
find "$HERE/wsm-min" -name '*.java' >> "$LIST"                 # minimal com.sec.android.WSM (client only)
find "$ROOT/sap/src" -name '*.java' ! -name '*Tests.java' >> "$LIST"   # transport + transport.secure
for c in notification/NotificationCodec hostmanager/HmJsonCodec call/SaCallCodec \
         findphone/FmpCodec alarm/AlarmCodec music/MusicControlCodec weather/OpenMeteo weather/WeatherCodec calendar/CalendarCodec location/LbsCodec webproxy/WebProxy messages/MessagesCodec voicememo/VoiceMemoCodec filetransfer/Saft gallery/GalleryCodec musictransfer/MusicTransferCodec contacts/ContactsCodec health/HealthWireCodec health/ShealthSync hostmanager/HmFraming hostmanager/HostManagerSession router/WatchRouter diagnostics/FrameDecoder diagnostics/Redactor; do
  echo "$ROOT/services/$c.java" >> "$LIST"
done
find "$HERE/src" -name '*.java' ! -name '*Tests.java' >> "$LIST"       # app plumbing + secure + health(.java)
echo "compiling $(wc -l < "$LIST") java files (minimal WSM surface)"
javac -d "$B/classes" -classpath "$JAR" -source 17 -target 17 @"$LIST"

# 2. native libs straight from the Samsung APK (no wsm-test dependency)
if [ "$WSM_LIBS" = bundle ]; then
  wsm_libs "$B/lib/arm64-v8a"      # Samsung engine + bridge (WSM_JNI=samsung|open, see env.sh)
elif [ "$WSM_JNI" = open ]; then
  wsm_open_bridge "$B/lib/arm64-v8a"   # ours, linked against a stub; users add only libwsm2.so
else
  # Samsung's library (added later) is arm64-only. An APK with no native code runs as the device's
  # primary ABI (x86_64 on Chromebooks and emulators) and could never load it; a file under
  # lib/arm64-v8a makes Android run the app as arm64 there (native bridge). Never loaded.
  printf 'Watch Bridge: marks this APK as arm64 (see app/build-app.sh). Not a library.\n' > "$B/lib/arm64-v8a/libwatchbridge_abi.so"
fi

# 3. dex + package + sign
mapfile -t CLASSES < <(find "$B/classes" -name '*.class')
"$BT/d8" --min-api 26 --output "$B" "${CLASSES[@]}" --lib "$JAR"
"$BT/aapt2" link -I "$JAR" --manifest "$HERE/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version 34 -o "$B/base.apk" \
  ${VERSION_NAME:+--version-name "$VERSION_NAME"} ${VERSION_CODE:+--version-code "$VERSION_CODE"} --replace-version
cd "$B"; cp base.apk app-unsigned.apk
zip -q app-unsigned.apk classes.dex
if [ "$WSM_LIBS" = bundle ]; then zip -q app-unsigned.apk lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so
elif [ "$WSM_JNI" = open ]; then zip -q app-unsigned.apk lib/arm64-v8a/libwsm2_jni.so
else zip -q app-unsigned.apk lib/arm64-v8a/libwatchbridge_abi.so; fi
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
KS_PASS="$KS_PASS" KEY_PASS="$KEY_PASS" "$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KS_PASS --key-pass env:KEY_PASS app.apk
echo "APK: $B/app.apk ($([ "$WSM_LIBS" = bundle ] && echo "Samsung's libraries bundled: for your own use, do not publish" || echo "no Samsung code: shareable$([ "$WSM_JNI" = open ] && echo ", users add only libwsm2.so")"))"
echo "Blob references in app (should be ONLY WsmBlobCrypto + com.sec.android.WSM itself):"
grep -rl "com.sec.android.WSM" "$HERE/src" | sed "s#$ROOT/##" || true
