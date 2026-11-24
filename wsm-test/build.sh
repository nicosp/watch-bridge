#!/usr/bin/env bash
# Build + install + run a WSM black-box loopback test.
# Loads Samsung's libwsm2.so (ARM64; from the Accessory Service APK, or just the file
# at $WSM_ENGINE with our open-source bridge, see env.sh) and runs a full
# WSM Client<->Server authentication handshake between two processes, using the
# app's own WSM classes (app/wsm-min), then checks that both sides derive the same
# confirm code, export their session keys and can exchange AppCipher messages. Proves the blob can be driven as a
# black box with device addresses we choose. No watch required.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../env.sh"
need_wsm_engine
ANDROID_JAR="$JAR"
PKG=com.example.wsmtest

rm -rf "$HERE/build"; mkdir -p "$HERE/build/lib/arm64-v8a" "$HERE/build/out"
LIB="$HERE/build/lib/arm64-v8a"

# --- Samsung's ARM64 WSM engine + a JNI bridge (Samsung's or ours, per WSM_JNI; env.sh) ---
wsm_libs "$LIB" >/dev/null
echo "libs: $(ls -1 "$LIB" | tr '\n' ' ')"

# --- the app's own WSM classes (app/wsm-min), so this tests what the app uses; test code in src/ ---

cat > "$HERE/build/AndroidManifest.xml" <<X
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$PKG">
  <application android:label="WSMTest" android:extractNativeLibs="true" android:hasCode="true">
    <activity android:name=".MainActivity" android:exported="true">
      <intent-filter><action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
    <service android:name=".ServerService" android:process=":srv" android:exported="false"/>
  </application>
  <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/>
</manifest>
X

# --- compile ---
echo "== javac"
find "$HERE/src" "$HERE/../app/wsm-min" -name '*.java' | sort > "$HERE/build/sources.txt"
javac -d "$HERE/build/out" -classpath "$ANDROID_JAR" -source 17 -target 17 @"$HERE/build/sources.txt"
echo "== d8"
mapfile -t CLASSES < <(find "$HERE/build/out" -name '*.class')
"$BT/d8" --min-api 24 --output "$HERE/build" "${CLASSES[@]}" --lib "$ANDROID_JAR"
echo "== aapt2 link"
"$BT/aapt2" link -I "$ANDROID_JAR" --manifest "$HERE/build/AndroidManifest.xml" \
  --min-sdk-version 24 --target-sdk-version 34 -o "$HERE/build/base.apk"
# --- assemble apk: add dex + native libs ---
cd "$HERE/build"
cp base.apk app-unsigned.apk
zip -q app-unsigned.apk classes.dex
zip -q app-unsigned.apk lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so
echo "== sign"
[ -f "$HERE/debug.keystore" ] || keytool -genkeypair -keystore "$HERE/debug.keystore" \
  -storepass android -keypass android -alias d -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=wsmtest" >/dev/null 2>&1
"$BT/zipalign" -f 4 app-unsigned.apk app.apk
"$BT/apksigner" sign --ks "$HERE/debug.keystore" --ks-pass pass:android --key-pass pass:android app.apk
echo "APK: $HERE/build/app.apk"

# --- install + run + collect ---
"$ADB" install -r "$HERE/build/app.apk"
"$ADB" logcat -c
"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 5
LOG="$("$ADB" logcat -d -s WSMTEST:* AndroidRuntime:E)"
echo "$LOG" | sed 's/^/    /'

# --- assert: this is an integration test, fail loudly if the crypto didn't work ---
echo "----"
fails=0
# both processes must reach mutual auth
echo "$LOG" | grep -q "checkClientResponse OK" || { echo "ASSERT FAIL: no mutual-auth"; fails=1; }
# the two independent processes must derive the SAME confirm code
confirms=$(echo "$LOG" | grep -oE "confirmMsg=[A-Za-z0-9]+" | sort -u | wc -l)
nconf=$(echo "$LOG" | grep -c "confirmMsg=")
[ "$nconf" -eq 2 ] && [ "$confirms" -eq 1 ] || { echo "ASSERT FAIL: confirm codes not both present+equal (n=$nconf uniq=$confirms)"; fails=1; }
# both sides must export their session (ESAP) key, which the app stores for re-authentication
# (each side's is its own: they differ)
[ "$(echo "$LOG" | grep -cE "ESAPKey=[0-9a-f]{192}")" -eq 2 ] || { echo "ASSERT FAIL: a side didn't export its 96-byte session key"; fails=1; }
# data channel must round-trip both directions
[ "$(echo "$LOG" | grep -c "DATA_RESULT: PASS")" -ge 2 ] || { echo "ASSERT FAIL: data round-trip not PASS x2"; fails=1; }
if [ "$fails" -eq 0 ]; then
  echo "INTEGRATION TEST: PASS (mutual auth + matching confirm + bidirectional AppCipher)"; exit 0
else
  echo "INTEGRATION TEST: FAIL"; exit 1
fi
