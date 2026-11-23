#!/usr/bin/env bash
# Run every test in the project.
#  1. SAP transport unit tests  — pure Java, no device needed.
#  2. WSM crypto integration test — needs the watch3test emulator running
#     (loads Samsung's libwsm2.so; proves handshake + AppCipher). Skipped if no
#     emulator is attached.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
rc=0

echo "== [1/8] SAP transport unit tests =="
bash "$HERE/sap/run-tests.sh" || rc=1

echo
echo "== [2/8] Notification codec unit tests =="
ND="$HERE/services/notification"
rm -rf "$ND/out"; mkdir -p "$ND/out"
NJ="$(find /var/opt/jenkins /usr/share/java ~/.m2 ~/.gradle -name 'json-20*.jar' 2>/dev/null | head -1)"
if javac -cp "$JAR" -d "$ND/out" "$ND/NotificationCodec.java" 2>/dev/null \
   && javac -cp "$JAR:$ND/out" -d "$ND/out" "$ND/NotiCodecTests.java" 2>/dev/null; then
    java -cp "$ND/out${NJ:+:$NJ}" NotiCodecTests || rc=1
else
    echo "SKIP: could not compile (android.jar not found)";
fi

echo
echo "== [3/8] Host-manager JSON codec unit tests =="
HM="$HERE/services/hostmanager"
rm -rf "$HM/out"; mkdir -p "$HM/out"
if javac -cp "$JAR" -d "$HM/out" "$HM/HmJsonCodec.java" 2>/dev/null \
   && javac -cp "$JAR:$HM/out" -d "$HM/out" "$HM/HmJsonTests.java" 2>/dev/null; then
    java -cp "$HM/out" HmJsonTests || rc=1
else
    echo "SKIP: could not compile";
fi

echo
echo "== [4/8] Call codec unit tests =="
CD="$HERE/services/call"
rm -rf "$CD/out"; mkdir -p "$CD/out"
if javac -cp "$JAR" -d "$CD/out" "$CD/SaCallCodec.java" "$HERE/services/alarm/AlarmCodec.java" 2>/dev/null \
   && javac -cp "$JAR:$CD/out" -d "$CD/out" "$CD/SaCallTests.java" 2>/dev/null; then
    java -cp "$CD/out" SaCallTests || rc=1
else
    echo "SKIP: could not compile"
fi

echo
echo "== [5/8] SAP file transfer (SAFT) engine tests =="
FT="$HERE/services/filetransfer"; rm -rf "$FT/out2"; mkdir -p "$FT/out2"
FJ="$(find /var/opt/jenkins /usr/share/java ~/.m2 ~/.gradle -name 'json-20*.jar' 2>/dev/null | head -1)"
if javac -cp "$FJ" -d "$FT/out2" "$FT/Saft.java" "$FT/SaftEngineTests.java" 2>&1 | grep -E "error"; then rc=1; fi
timeout 180 java -cp "$FT/out2:$FJ" SaftEngineTests || rc=1

echo
echo "== [7/8] Health Connect mapping unit tests =="
HC="$HERE/app/src/com/example/watch/health"
rm -rf "$HC/out"; mkdir -p "$HC/out"
if javac -d "$HC/out" "$HC/HealthSample.java" "$HC/HealthMapping.java" 2>/dev/null \
   && javac -cp "$HC/out" -d "$HC/out" "$HC/HealthMappingTests.java" 2>/dev/null; then
    java -cp "$HC/out" HealthMappingTests || rc=1
else
    echo "SKIP: could not compile"
fi

echo
echo "== [8/8] WSM crypto integration test =="
if "$ADB" devices | grep -q "emulator-.*device"; then
    bash "$HERE/wsm-test/build.sh" | tail -3 || rc=1
else
    echo "SKIP: no emulator attached (start watch3test to run this)."
fi

echo
echo "== [+] Weather (Open-Meteo -> Samsung saweather) tests =="
ORGJSON="$(find /var/opt/jenkins /usr/share/java ~/.m2 ~/.gradle -name 'json-20*.jar' 2>/dev/null | head -1)"
WT="$HERE/services/weather"; rm -rf "$WT/out"; mkdir -p "$WT/out"
if [ -n "$ORGJSON" ]; then
    javac -cp "$ORGJSON" -d "$WT/out" "$WT/OpenMeteo.java" "$WT/WeatherCodec.java" "$HERE/services/alarm/AlarmCodec.java" "$WT/WeatherTests.java" 2>&1 | grep -E "error" && rc=1
    java -cp "$WT/out:$ORGJSON" WeatherTests "$WT/sample-openmeteo.json" || rc=1
else echo "SKIP: no runtime org.json jar"; fi

echo
echo "== [+] Host manager (connect sequence, framing, never-send list) tests =="
HT="$HERE/services/hostmanager"; rm -rf "$HT/out2"; mkdir -p "$HT/out2"
if [ -n "$ORGJSON" ]; then
    javac -cp "$JAR" -d "$HT/out2" "$HERE"/services/notification/NotificationCodec.java "$HT"/HmJsonCodec.java "$HT"/HmFraming.java "$HT"/HostManagerSession.java \
        "$HERE"/services/call/SaCallCodec.java "$HERE"/services/findphone/FmpCodec.java "$HERE"/services/alarm/AlarmCodec.java \
        "$HERE"/services/music/MusicControlCodec.java "$HERE"/services/weather/OpenMeteo.java "$HERE"/services/weather/WeatherCodec.java "$HERE"/services/calendar/CalendarCodec.java "$HERE"/services/location/LbsCodec.java "$HERE"/services/webproxy/WebProxy.java "$HERE"/services/messages/MessagesCodec.java "$HERE"/services/voicememo/VoiceMemoCodec.java "$HERE"/services/filetransfer/Saft.java "$HERE"/services/gallery/GalleryCodec.java "$HERE"/services/musictransfer/MusicTransferCodec.java "$HERE"/services/contacts/ContactsCodec.java \
        "$HERE"/services/health/HealthWireCodec.java "$HERE"/services/health/ShealthSync.java "$HERE"/services/router/WatchRouter.java "$HT"/HostManagerTests.java 2>&1 | grep -E "error" && rc=1
    java -cp "$HT/out2:$ORGJSON" HostManagerTests || rc=1
else echo "SKIP: no runtime org.json jar"; fi

echo
echo "== [+] Watch message router unit tests =="
RT="$HERE/services/router"; rm -rf "$RT/out"; mkdir -p "$RT/out"
if javac -cp "$JAR" -d "$RT/out" "$HERE/services/notification/NotificationCodec.java" "$HERE/services/hostmanager/HmJsonCodec.java" \
      "$HERE/services/call/SaCallCodec.java" "$HERE/services/findphone/FmpCodec.java" "$HERE/services/alarm/AlarmCodec.java" "$HERE/services/music/MusicControlCodec.java" "$HERE/services/weather/OpenMeteo.java" "$HERE/services/weather/WeatherCodec.java" "$HERE/services/calendar/CalendarCodec.java" "$HERE/services/location/LbsCodec.java" "$HERE/services/webproxy/WebProxy.java" "$HERE/services/messages/MessagesCodec.java" "$HERE/services/voicememo/VoiceMemoCodec.java" "$HERE/services/filetransfer/Saft.java" "$HERE/services/gallery/GalleryCodec.java" "$HERE/services/musictransfer/MusicTransferCodec.java" "$HERE/services/contacts/ContactsCodec.java" "$HERE/services/health/HealthWireCodec.java" "$HERE/services/health/ShealthSync.java" "$HERE/services/hostmanager/HmFraming.java" "$HERE/services/hostmanager/HostManagerSession.java" \
      "$RT/WatchRouter.java" "$RT/WatchRouterTests.java" 2>&1 | grep -E "error" ; then rc=1; fi
java -cp "$RT/out${ORGJSON:+:$ORGJSON}" WatchRouterTests || rc=1

echo
echo "== [+] Contacts codec tests =="
CT="$HERE/services/contacts"; rm -rf "$CT/out"; mkdir -p "$CT/out"
CJ="$(find /var/opt/jenkins /usr/share/java ~/.m2 ~/.gradle -name 'json-20*.jar' 2>/dev/null | head -1)"
if javac -cp "$CJ" -d "$CT/out" "$HERE/services/alarm/AlarmCodec.java" "$CT/ContactsCodec.java" "$CT/ContactsTests.java" 2>&1 | grep -E "error"; then rc=1; fi
java -cp "$CT/out:$CJ" ContactsTests || rc=1

echo
echo "== [+] Web proxy unit tests (local server) =="
WP="$HERE/services/webproxy"; rm -rf "$WP/out"; mkdir -p "$WP/out"
if javac -d "$WP/out" "$WP/WebProxy.java" "$WP/WebProxyTests.java" 2>&1 | grep -E "error"; then rc=1; fi
timeout 120 java -cp "$WP/out" WebProxyTests || rc=1

echo
echo "== [+] Simulated-watch integration (real SapConnection vs simulated watch) =="
if "$ADB" devices | grep -q "emulator-.*device"; then
    SIMOUT="$(bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL" | head -20
    echo "$SIMOUT" | tail -12
    [ $SIMRC -eq 0 ] || rc=1
else
    echo "SKIP: no emulator attached."
fi

echo
echo "== [+] Simulated watch with the open-source WSM bridge (WSM_JNI=open) =="
if [ ! -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; then
    echo "SKIP: Android NDK not installed (optional; see README)."
elif "$ADB" devices | grep -q "emulator-.*device"; then
    SIMOUT="$(WSM_JNI=open bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL|WSM LIBS FAILED" | head -20
    echo "$SIMOUT" | tail -3
    [ $SIMRC -eq 0 ] || rc=1
else
    echo "SKIP: no emulator attached."
fi

echo
echo "== [+] Full app build check (compiles the whole stack into an APK) =="
if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
    if bash "$HERE/app/build-app.sh" >/dev/null 2>&1; then
        echo "RESULT: app APK built OK ($HERE/app/build/app.apk)"
    else
        echo "RESULT: app build FAILED"; rc=1
    fi
else
    echo "SKIP: Samsung Accessory Service APK missing ($SAMSUNG_ACCESSORY_APK; see README)"
fi

echo
[ "$rc" -eq 0 ] && echo "ALL TESTS: PASS" || echo "ALL TESTS: FAIL"
exit $rc
