#!/usr/bin/env bash
# Build the Watch Bridge app APK. Uses the MINIMAL client-only WSM surface
# (app/wsm-min) and Samsung's native libs extracted from the Samsung Accessory Service APK
# ($SAMSUNG_ACCESSORY_APK, default private/apk/; see README). The locked blob is referenced by exactly one class (WsmBlobCrypto) and
# loaded only on the authMode==3 path.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
need_samsung_apk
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
wsm_libs "$B/lib/arm64-v8a"      # Samsung engine + bridge (WSM_JNI=samsung|open, see env.sh)

# 3. dex + package + sign
mapfile -t CLASSES < <(find "$B/classes" -name '*.class')
"$BT/d8" --min-api 26 --output "$B" "${CLASSES[@]}" --lib "$JAR"
"$BT/aapt2" link -I "$JAR" --manifest "$HERE/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version 34 -o "$B/base.apk"
cd "$B"; cp base.apk app-unsigned.apk
zip -q app-unsigned.apk classes.dex
zip -q app-unsigned.apk lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so
[ -f "$HERE/debug.keystore" ] || keytool -genkeypair -keystore "$HERE/debug.keystore" \
  -storepass android -keypass android -alias d -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=watchbridge" >/dev/null 2>&1
"$BT/zipalign" -f 4 app-unsigned.apk app.apk
"$BT/apksigner" sign --ks "$HERE/debug.keystore" --ks-pass pass:android --key-pass pass:android app.apk
echo "APK: $B/app.apk"
echo "Blob references in app (should be ONLY WsmBlobCrypto + com.sec.android.WSM itself):"
grep -rl "com.sec.android.WSM" "$HERE/src" | sed "s#$ROOT/##" || true
