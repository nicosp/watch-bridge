#!/usr/bin/env bash
# Run every test in the project.
#
#   ./run-all-tests.sh             # pure-Java tests always; device tests when an emulator is attached
#   ./run-all-tests.sh weather 13  # only the steps whose name contains "weather" (any case), and step 13
#   ./run-all-tests.sh --list      # the steps, numbered
#   STRICT=1 ./run-all-tests.sh    # also fail when a pure-Java step is skipped (used by CI)
#
# A compile error always fails the run and is shown. A step is skipped only when a
# prerequisite is missing (android.jar, org.json, emulator, NDK, Samsung's library);
# ./doctor.sh says how to get each one.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
rc=0; n=0; ran=0; skipped=()
TOTAL=$(grep -c '^if step ' "$0")
case "${1:-}" in
  -h|--help) sed -n '2,/^set /{/^#/s/^# \{0,1\}//p}' "$0"; exit 0 ;;
  -l|--list) grep '^if step ' "$0" | sed -E 's/^if step "(.*)"; then$/\1/' | cat -n; exit 0 ;;
esac
ONLY=("$@")
S="$HERE/services"

# step <name>: starts a step; false when the step is not selected (arguments: name parts or numbers).
selected() {
  [ ${#ONLY[@]} -eq 0 ] && return 0
  local p; for p in "${ONLY[@]}"; do [ "$p" = "$n" ] || [[ "${1,,}" == *"${p,,}"* ]] && return 0; done
  return 1
}
step() { n=$((n + 1)); selected "$1" || return 1; ran=$((ran + 1)); echo; echo "== [$n/$TOTAL] $1 =="; CUR="$1"; }
fail() { echo "FAIL: $1"; rc=1; }
skip() {  # <reason> [optional]: optional prerequisites (emulator, NDK, Samsung's library) never fail STRICT runs
  echo "SKIP: $1"; skipped+=("$CUR: $1")
  [ "${STRICT:-0}" = 1 ] && [ "${2:-}" != optional ] && rc=1
  return 0
}
# jc <outdir> <classpath> <sources...>: compile, printing errors; non-zero on failure.
jc() {
  local out="$1" cp="$2"; shift 2
  rm -rf "$out"; mkdir -p "$out"
  # a capped heap: these runs share the machine with the emulator
  local log; log="$(javac -J-Xmx512m -nowarn -encoding UTF-8 ${cp:+-cp "$cp"} -d "$out" "$@" 2>&1)"; local r=$?
  [ $r -eq 0 ] || { echo "$log" | grep -v '^Note:' | head -40; [ -n "$log" ] || echo "javac exited with $r and no message (killed?)"; echo "COMPILE FAILED"; }
  return $r
}
need_jar()  { [ -f "$JAR" ] || { skip "android.jar not found (install an SDK platform; see ./doctor.sh)"; return 1; }; }
need_json() { [ -n "$JSON_JAR" ] && [ -f "$JSON_JAR" ] || { skip "org.json jar not found (run ./doctor.sh --fix)"; return 1; }; }
NDKCC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
# Samsung's library is arm64: x86_64 emulators need ARM translation (Android 13 images don't have it).
have_arm64() { "$ADB" shell getprop ro.product.cpu.abilist </dev/null 2>/dev/null | >/dev/null grep -c arm64-v8a; }
have_emulator() { [ -x "$ADB" ] && "$ADB" devices 2>/dev/null | >/dev/null grep -c "emulator-.*device"; }

# Every codec the host manager and router tests link against.
CODECS=("$S/notification/NotificationCodec.java" "$S/hostmanager/HmJsonCodec.java" "$S/hostmanager/HmFraming.java"
  "$S/hostmanager/HostManagerSession.java" "$S/hostmanager/WatchFaces.java" "$S/hostmanager/WatchApps.java" "$S/call/SaCallCodec.java" "$S/findphone/FmpCodec.java" "$S/alarm/AlarmCodec.java"
  "$S/music/MusicControlCodec.java" "$S/weather/OpenMeteo.java" "$S/weather/WeatherCodec.java" "$S/calendar/CalendarCodec.java"
  "$S/location/LbsCodec.java" "$S/webproxy/WebProxy.java" "$S/messages/MessagesCodec.java" "$S/voicememo/VoiceMemoCodec.java"
  "$S/filetransfer/Saft.java" "$S/gallery/GalleryCodec.java" "$S/musictransfer/MusicTransferCodec.java"
  "$S/contacts/ContactsCodec.java" "$S/health/HealthWireCodec.java" "$S/health/ShealthSync.java" "$S/reminder/ReminderSync.java" "$S/router/WatchRouter.java")

if step "Every test file is run by this script"; then
  # A *Tests.java that no step runs would never fail. Each test class must appear
  # as a `java ... <Class>` run here or in sap/run-tests.sh.
  unrun=()
  while IFS= read -r t; do
    c="$(basename "$t" .java)"
    grep -qE "(java .*[[:space:].]|^[[:space:]]*codec_test [a-z]+ )$c([[:space:]]|\$)" "$0" "$HERE/sap/run-tests.sh" || unrun+=("${t#"$HERE"/}")
  done < <(find "$HERE/app" "$HERE/sap" "$HERE/services" "$HERE/capture" -name '*Tests.java' -not -path '*/out*' | sort)
  if [ ${#unrun[@]} -eq 0 ]; then echo "RESULT: every *Tests.java is run"
  else printf 'not run by any step: %s\n' "${unrun[@]}"; fail "add a step for each file above"; fi
fi

if step "App manifest declares the permissions its code needs"; then
  # A missing permission fails only on a device, often silently (the web proxy refused every
  # connection for weeks without ACCESS_NETWORK_STATE). Each rule: an API pattern in app/src
  # and the permission it needs; extend the table when the app starts using a new one.
  RULES=(
    'getAllNetworks|getLinkProperties|getActiveNetwork|getNetworkCapabilities|registerNetworkCallback|registerDefaultNetworkCallback=ACCESS_NETWORK_STATE'
    'requestLocationUpdates|getLastKnownLocation|getCurrentLocation=ACCESS_FINE_LOCATION'
    'SmsManager=SEND_SMS'
    'Telephony\.Sms|content://sms=READ_SMS'
    'ContactsContract=READ_CONTACTS'
    'CalendarContract=READ_CALENDAR'
    'CallLog\.Calls=READ_CALL_LOG'
    'TelephonyCallback|PhoneStateListener=READ_PHONE_STATE'
    'acceptRingingCall|endCall\(=ANSWER_PHONE_CALLS'
    'ACTION_CALL\b=CALL_PHONE'
    'createRfcommSocket|BluetoothSocket|getBondedDevices=BLUETOOTH_CONNECT'
    'startForeground\(=FOREGROUND_SERVICE'
    '\.notify\(=POST_NOTIFICATIONS'
    'CameraManager|openCamera=CAMERA'
    'StepsRecord=health.WRITE_STEPS'
    'HeartRateRecord=health.WRITE_HEART_RATE'
    'SleepSessionRecord=health.WRITE_SLEEP'
    'ExerciseSessionRecord=health.WRITE_EXERCISE'
    'FloorsClimbedRecord=health.WRITE_FLOORS_CLIMBED'
    'DistanceRecord=health.WRITE_DISTANCE'
    'ActiveCaloriesBurnedRecord=health.WRITE_ACTIVE_CALORIES_BURNED'
    'OxygenSaturationRecord=health.WRITE_OXYGEN_SATURATION'
  )
  MANIFEST="$HERE/app/AndroidManifest.xml"; missing=0
  for r in "${RULES[@]}"; do
    pat="${r%=*}"; perm="${r##*=}"
    users="$(grep -rlE "$pat" "$HERE/app/src" --include='*.java' | sed "s#^$HERE/##" | tr '\n' ' ')"
    [ -n "$users" ] || continue
    if ! grep -qF "android:name=\"android.permission.$perm\"" "$MANIFEST"; then
      echo "missing android.permission.$perm (used by: $users)"; missing=$((missing + 1))
    fi
  done
  if [ $missing -eq 0 ]; then echo "RESULT: ${#RULES[@]} rules, every needed permission declared"
  else fail "$missing permission(s) missing from app/AndroidManifest.xml"; fi
fi

if step "Every remote host in the code is listed in REMOTE-SERVICES.md"; then
  # Hosts of the URLs, and the NTP server, in the app and services code (tests excluded).
  mapfile -t HOSTS < <(grep -rhoE '"https?://[A-Za-z0-9.-]+|"[a-z0-9.-]+\.ntp\.org"' "$HERE/app/src" "$HERE/services" --include='*.java' --exclude='*Tests.java' \
    | sed -E 's#^"(https?://)?##; s#"$##' | sort -u)
  unlisted=()
  for h in "${HOSTS[@]}"; do grep -qF "\`$h\`" "$HERE/REMOTE-SERVICES.md" || unlisted+=("$h"); done
  if [ ${#HOSTS[@]} -eq 0 ]; then fail "found no hosts: the pattern is broken"
  elif [ ${#unlisted[@]} -eq 0 ]; then echo "RESULT: ${#HOSTS[@]} hosts, all listed"
  else printf 'not in REMOTE-SERVICES.md: %s\n' "${unlisted[@]}"; fail "list each host above in REMOTE-SERVICES.md"; fi
fi

if step "Shell scripts pass shellcheck (warnings and errors)"; then
  if command -v shellcheck >/dev/null; then
    mapfile -t SCRIPTS < <(cd "$HERE" && git ls-files '*.sh' 2>/dev/null || find . -name '*.sh' -not -path './private/*' -not -path './.venv/*')
    if out="$(cd "$HERE" && shellcheck -S warning "${SCRIPTS[@]}" 2>&1)"; then echo "RESULT: ${#SCRIPTS[@]} scripts clean"
    else echo "$out" | head -40; fail "shellcheck"; fi
  else
    skip "shellcheck not installed (apt install shellcheck)" optional
  fi
fi

if step "SAP transport unit tests"; then
  bash "$HERE/sap/run-tests.sh" || fail "SAP transport tests"
fi

if step "Notification codec unit tests"; then
  if need_jar && need_json; then
    O="$S/notification/out"
    jc "$O" "$JAR" "$S/notification/NotificationCodec.java" "$S/notification/NotiCodecTests.java" \
      && { java -cp "$O:$JSON_JAR" NotiCodecTests || fail "notification tests"; } || rc=1
  fi
fi

if step "Host-manager JSON codec unit tests"; then
  if need_jar && need_json; then
    O="$S/hostmanager/out"
    jc "$O" "$JAR" "$S/hostmanager/HmJsonCodec.java" "$S/hostmanager/HmJsonTests.java" \
      && { java -cp "$O:$JSON_JAR" HmJsonTests || fail "host-manager JSON tests"; } || rc=1
  fi
fi

if step "Call codec unit tests"; then
  if need_jar; then
    O="$S/call/out"
    jc "$O" "$JAR" "$S/call/SaCallCodec.java" "$S/alarm/AlarmCodec.java" "$S/call/SaCallTests.java" \
      && { java -cp "$O" SaCallTests || fail "call tests"; } || rc=1
  fi
fi

if step "SAP file transfer (SAFT) engine tests"; then
  if need_json; then
    O="$S/filetransfer/out2"
    jc "$O" "$JSON_JAR" "$S/filetransfer/Saft.java" "$S/filetransfer/SaftEngineTests.java" \
      && { timeout 180 java -cp "$O:$JSON_JAR" SaftEngineTests || fail "SAFT tests"; } || rc=1
  fi
fi

if step "Health Connect mapping unit tests"; then
  HC="$HERE/app/src/io/github/nicosp/watchbridge/app/health"
  jc "$HERE/app/test/out" "" "$HC/HealthSample.java" "$HC/HealthMapping.java" "$HERE/app/test/HealthMappingTests.java" \
    && { java -cp "$HERE/app/test/out" HealthMappingTests || fail "Health Connect tests"; } || rc=1
fi

if step "Samsung library import (WsmLibrary) tests"; then
  if [ -f "$JAR" ]; then
    jc "$HERE/app/test/out" "$JAR" "$HERE/app/src/io/github/nicosp/watchbridge/app/WsmLibrary.java" "$HERE/app/test/WsmLibraryTests.java" \
      && { java -cp "$HERE/app/test/out:$JAR" io.github.nicosp.watchbridge.app.WsmLibraryTests "$HERE/env.sh" "$SAMSUNG_ACCESSORY_APK" || fail "Samsung library import tests"; } || rc=1
  else
    skip "android.jar not found (Android SDK platform; see README)" optional
  fi
fi

if step "Weather (Open-Meteo -> Samsung saweather) tests"; then
  if need_json; then
    O="$S/weather/out"
    jc "$O" "$JSON_JAR" "$S/weather/OpenMeteo.java" "$S/weather/WeatherCodec.java" "$S/alarm/AlarmCodec.java" "$S/weather/WeatherTests.java" \
      && { java -cp "$O:$JSON_JAR" WeatherTests "$S/weather/sample-openmeteo.json" || fail "weather tests"; } || rc=1
  fi
fi

if step "Host manager (connect sequence, framing, never-send list) tests"; then
  if need_jar && need_json; then
    O="$S/hostmanager/out2"
    jc "$O" "$JAR" "${CODECS[@]}" "$S/hostmanager/HostManagerTests.java" \
      && { java -cp "$O:$JSON_JAR" HostManagerTests || fail "host manager tests"; } || rc=1
  fi
fi

if step "Watch message router unit tests"; then
  if need_jar && need_json; then
    O="$S/router/out"
    jc "$O" "$JAR" "${CODECS[@]}" "$S/router/WatchRouterTests.java" \
      && { java -cp "$O:$JSON_JAR" WatchRouterTests || fail "router tests"; } || rc=1
  fi
fi

if step "Dedicated codec tests (one per service folder)"; then
  # Each test is compiled on its own against all codecs, so test helpers can't clash.
  codec_test() {  # <service folder> <test class>
    local o="$S/$1/out-tests"
    jc "$o" "$CODEC_OUT:$JSON_JAR" "$S/$1/$2.java" || { rc=1; return; }
    local r; r="$(java -Xmx256m -cp "$CODEC_OUT:$o:$JSON_JAR" "$2" 2>&1)" || { echo "$r" | grep -E "FAIL|Exception" | head -20; fail "$2"; }
    echo "  $2: $(echo "$r" | grep -E "^RESULT" | tail -1)"
  }
  if need_json; then
    CODEC_OUT="$S/out-codecs"
    # every codec, plus the transport the diagnostics decoder (services/diagnostics) needs
    mapfile -t ALL_CODECS < <(find "$S" -name '*.java' ! -name '*Tests.java' | sort; find "$HERE/sap/src" -name '*.java' ! -name 'SapConnection.java' ! -name 'SapListener.java' | grep -v '/secure/')
    if jc "$CODEC_OUT" "$JSON_JAR" "${ALL_CODECS[@]}"; then
  codec_test alarm AlarmTests
  codec_test camera CameraTests
  codec_test ecg EcgTests
  codec_test calendar CalendarTests
  codec_test diagnostics RedactorTests
  codec_test bcm FeatureExchangeTests
  codec_test findphone FmpTests
  codec_test gallery GalleryTests
  codec_test health HealthWireTests
  codec_test health ShealthSyncTests
  codec_test location LbsTests
  codec_test hostmanager WatchFacesTests
  codec_test hostmanager WatchAppsTests
  codec_test messages MessagesTests
  codec_test packages TizenPackageTests
  codec_test music MusicControlTests
  codec_test musictransfer MusicTransferTests
  codec_test voicememo VoiceMemoTests
  codec_test reminder ReminderSyncTests
    else rc=1; fi
  fi
fi

if step "Contacts codec tests"; then
  if need_json; then
    O="$S/contacts/out"
    jc "$O" "$JSON_JAR" "$S/alarm/AlarmCodec.java" "$S/contacts/ContactsCodec.java" "$S/contacts/ContactsTests.java" \
      && { java -cp "$O:$JSON_JAR" ContactsTests || fail "contacts tests"; } || rc=1
  fi
fi

if step "Web proxy unit tests (local server)"; then
  O="$S/webproxy/out"
  jc "$O" "" "$S/webproxy/WebProxy.java" "$S/webproxy/WebProxyTests.java" \
    && { timeout 120 java -cp "$O" WebProxyTests || fail "web proxy tests"; } || rc=1
fi

if step "Frame recording decoder tests, and real watch messages replayed (capture/decode-frames.sh, services/*/fixtures)"; then
  if need_json; then
    TR="$HERE/sap/src/io/github/nicosp/watchbridge/transport"; FD="$HERE/capture/frames"
    mapfile -t ALLCODECS < <(find "$S" -name '*.java' ! -name '*Tests.java' | sort)
    jc "$FD/out" "$JSON_JAR" "$TR/Crc16.java" "$TR/SapProtocol.java" "$TR/SapFrame.java" "$TR/SapMessages.java" "$TR/SapService.java" \
         "$TR/PeerHandshake.java" "$TR/SapCompression.java" "$TR/SapFragments.java" "$TR/SapReliability.java" \
         "${ALLCODECS[@]}" "$FD/FrameDecoderTests.java" "$FD/FixtureReplayTests.java" \
      && { java -cp "$FD/out:$JSON_JAR" FrameDecoderTests | grep -E "FAIL|RESULT"; [ "${PIPESTATUS[0]}" -eq 0 ] || fail "frame decoder tests"; } \
      && { java -cp "$FD/out:$JSON_JAR" FixtureReplayTests "$HERE" | grep -E "FAIL|Fixture"; [ "${PIPESTATUS[0]}" -eq 0 ] || fail "real watch messages replayed (services/*/fixtures)"; } || rc=1
  fi
fi

if step "wsmcli compiles (re/wsm-cli, syntax check without Samsung's library)"; then
  if [ -x "$NDKCC" ]; then
    if out="$("$NDKCC" -fsyntax-only -Wall -Wextra -Werror -I "$HERE/app/wsm-jni" "$HERE/re/wsm-cli/wsmcli.c" "$HERE/re/wsm-cli/trace.c" 2>&1)"; then
      echo "RESULT: wsmcli.c and trace.c compile"
    else echo "$out" | head -30; fail "wsmcli.c or trace.c does not compile"; fi
  else
    skip "Android NDK not installed (optional; see README)" optional
  fi
fi

if step "Codec tests on Android's runtime (emulator)"; then
  # The same test classes, run with app_process so org.json, regex and networking are
  # Android's own (they differ from the desktop JVM in small ways).
  if have_emulator; then
    AO="$S/out-android"; rm -rf "${AO:?}"; mkdir -p "$AO/codecs"
    # every codec, plus the transport the diagnostics decoder (services/diagnostics) needs
    mapfile -t ALL_CODECS < <(find "$S" -name '*.java' ! -name '*Tests.java' | sort; find "$HERE/sap/src" -name '*.java' ! -name 'SapConnection.java' ! -name 'SapListener.java' | grep -v '/secure/')
    if jc "$AO/codecs" "$JAR" "${ALL_CODECS[@]}"; then
      "$ADB" push -q "$S/weather/sample-openmeteo.json" /data/local/tmp/wb-sample-openmeteo.json </dev/null
      total=0
      while IFS= read -r t; do
        tc="$(basename "$t" .java)"   # not n: that is the step counter
        jc "$AO/$tc" "$JAR:$AO/codecs" "$t" || { rc=1; continue; }
        mapfile -t CLS < <(find "$AO/codecs" "$AO/$tc" -name '*.class')
        "$BT/d8" --min-api 26 --output "$AO/$tc.zip" "${CLS[@]}" --lib "$JAR" 2>/dev/null || { fail "$tc: d8"; continue; }
        "$ADB" push -q "$AO/$tc.zip" "/data/local/tmp/wbtest-$tc.zip" </dev/null
        arg=""; [ "$tc" = WeatherTests ] && arg=/data/local/tmp/wb-sample-openmeteo.json
        if [ "$tc" = TizenPackageTests ]; then                          # no keytool on Android: certificates made here
          java -cp "$AO/codecs:$AO/$tc" TizenPackageTests --make-certs "$AO/certs.txt" && "$ADB" push -q "$AO/certs.txt" /data/local/tmp/wb-certs.txt </dev/null
          arg=/data/local/tmp/wb-certs.txt
        fi
        # java.io.tmpdir: app_process defaults to /tmp, which older Android versions (13) don't have
        out="$("$ADB" shell "CLASSPATH=/data/local/tmp/wbtest-$tc.zip timeout 300 app_process -Djava.io.tmpdir=/data/local/tmp /system/bin $tc $arg" </dev/null 2>&1)"
        res="$(echo "$out" | grep -E '^RESULT' | tail -1)"
        if <<<"$res" grep -qE 'passed, 0 failed'; then total=$((total + 1))
        else echo "$out" | grep -E '^\s+FAIL|Exception' | head -10; fail "$tc on Android: ${res:-no result (crashed?)}"; fi
      done < <(find "$S" -name '*Tests.java' | sort)
      "$ADB" shell 'rm -f /data/local/tmp/wbtest-*.zip /data/local/tmp/wb-sample-openmeteo.json /data/local/tmp/wb-certs.txt' >/dev/null 2>&1
      echo "RESULT: $total test classes pass on Android's runtime"
    else rc=1; fi
  else
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  fi
fi

if step "WSM crypto integration test (emulator)"; then
  if ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif ! have_arm64; then
    skip "this emulator can't run arm64 code (no ARM translation), which Samsung's library is" optional
  elif ! have_wsm_engine; then
    skip "needs Samsung's libwsm2.so: the file at $WSM_ENGINE, or the Samsung Accessory Service APK (GET-SAMSUNG-LIBRARY.md)" optional
  elif [ "$WSM_JNI" = open ] && [ ! -x "$NDKCC" ]; then
    skip "with only libwsm2.so (no Samsung APK) this uses our open-source bridge, which needs the Android NDK" optional
  else
    bash "$HERE/wsm-test/build.sh" | tail -3; [ "${PIPESTATUS[0]}" -eq 0 ] || fail "WSM crypto test"
  fi
fi

if step "Simulated watch (real SapConnection vs simulated watch, emulator)"; then
  if ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif ! have_arm64; then
    skip "this emulator can't run arm64 code (no ARM translation), which Samsung's library is" optional
  elif ! have_wsm_engine; then
    skip "needs Samsung's libwsm2.so: the file at $WSM_ENGINE, or the Samsung Accessory Service APK (GET-SAMSUNG-LIBRARY.md)" optional
  elif [ "$WSM_JNI" = open ] && [ ! -x "$NDKCC" ]; then
    skip "with only libwsm2.so (no Samsung APK) this uses our open-source bridge, which needs the Android NDK" optional
  else
    SIMOUT="$(bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL" | head -20
    echo "$SIMOUT" | tail -12
    [ $SIMRC -eq 0 ] || fail "simulated watch"
  fi
fi

if step "Simulated watch with the open-source WSM bridge (WSM_JNI=open, emulator)"; then
  if [ ! -x "$NDKCC" ]; then
    skip "Android NDK not installed (optional; see README)" optional
  elif ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif ! have_arm64; then
    skip "this emulator can't run arm64 code (no ARM translation), which Samsung's library is" optional
  elif [ ! -f "$SAMSUNG_ACCESSORY_APK" ]; then
    skip "no Samsung APK: the previous step already used the open-source bridge" optional
  else
    SIMOUT="$(WSM_JNI=open bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL|WSM LIBS FAILED" | head -20
    echo "$SIMOUT" | tail -3
    [ $SIMRC -eq 0 ] || fail "simulated watch (open WSM bridge)"
  fi
fi

if step "Simulated watch with the open-source WSM (no Samsung library, emulator)"; then
  # JavaWsmCrypto on both sides: needs only an emulator, so it also runs in CI and for contributors
  # without Samsung's library. WSM v2 watch models only (v1 needs the library).
  if ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  else
    SIMOUT="$(SIM_WSM=java bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL|kept" | head -20
    echo "$SIMOUT" | tail -3
    [ $SIMRC -eq 0 ] || fail "simulated watch (open-source WSM)"
  fi
fi

if step "Release APK build (WSM_LIBS=none: no Samsung code)"; then
  if [ ! -x "$BT/d8" ]; then
    skip "Android build-tools not found (see README)" optional
  elif [ ! -x "$NDKCC" ]; then
    skip "Android NDK not installed (optional; see README)" optional
  elif BUILDOUT="$(WSM_LIBS=none bash "$HERE/app/build-app.sh" 2>&1)"; then
    L="$(unzip -l "$HERE/app/build/app.apk")"
    if <<<"$L" grep -q 'lib/arm64-v8a/libwsm2.so'; then fail "release APK contains Samsung's libwsm2.so"
    elif ! <<<"$L" grep -q 'lib/arm64-v8a/libwsm2_jni.so' || ! <<<"$L" grep -q 'lib/arm64-v8a/libwsm2_loader.so'; then fail "release APK lacks our WSM bridge or loader"
    elif ! "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" -d "$HERE/app/build/lib/arm64-v8a/libwsm2_jni.so" | >/dev/null grep -c 'NEEDED.*\[libwsm2.so\]'; then
      fail "our bridge doesn't declare its dependency on libwsm2.so"
    else echo "RESULT: release APK built OK: our bridge and loader, no Samsung code"; fi
  else
    echo "$BUILDOUT" | tail -30; fail "release APK build"
  fi
fi

if step "Android versions: no API newer than minSdk without a version check (re/api-check.py)"; then
  MINSDK="$(sed -nE 's/.*<uses-sdk android:minSdkVersion="([0-9]+)".*/\1/p' "$HERE/app/AndroidManifest.xml")"
  APIXML="$(dirname "$JAR")/data/api-versions.xml"
  if [ ! -d "$HERE/app/build/classes" ]; then
    skip "no app build to check (the release build step didn't run)" optional
  elif [ ! -f "$APIXML" ] || ! command -v python3 >/dev/null; then
    skip "needs python3 and the SDK platform's data/api-versions.xml" optional
  else
    python3 -I "$HERE/re/api-check.py" "$HERE/app/build/classes" "$APIXML" "$MINSDK" "$HERE/re/api-check-allow.txt" || fail "Android API levels"
  fi
fi

if step "App text: translatable, translations keep their placeholders (re/strings-check.py)"; then
  if command -v python3 >/dev/null; then python3 -I "$HERE/re/strings-check.py" "$HERE" || fail "app text"
  else skip "needs python3" optional; fi
fi

if step "App starts on the emulator (catches crashes on that Android version)"; then
  PKG=io.github.nicosp.watchbridge APK="$HERE/app/build/app.apk"
  if ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif [ ! -f "$APK" ]; then
    skip "no APK (the release build step didn't run)" optional
  else
    echo "Android $("$ADB" shell getprop ro.build.version.release </dev/null | tr -d '\r') (API $("$ADB" shell getprop ro.build.version.sdk </dev/null | tr -d '\r'))"
    # The APK's native code is arm64 only and runs only during a watch connection. On an emulator
    # without ARM translation (e.g. Android 13 x86_64 images), install a copy without it: this step
    # checks that the app's Java code starts on this Android version.
    if ! "$ADB" shell getprop ro.product.cpu.abilist </dev/null | >/dev/null grep -c arm64-v8a; then
      echo "no arm64 support on this emulator: installing the APK without its native libraries"
      T="$(mktemp -d)"; cp "$APK" "$T/full.apk"; zip -q -d "$T/full.apk" 'lib/*'
      "$BT/zipalign" -f 4 "$T/full.apk" "$T/nolib.apk"
      KS_PASS="$CI_TEST_KEY_PASSWORD" "$BT/apksigner" sign --ks "$CI_TEST_KEYSTORE" --ks-key-alias "$CI_TEST_KEY_ALIAS" --ks-pass env:KS_PASS "$T/nolib.apk" 2>/dev/null
      APK="$T/nolib.apk"
    fi
    # replaces any Watch Bridge on this (test) emulator; a build signed with another key is uninstalled first
    if ! out="$("$ADB" install -r "$APK" 2>&1 </dev/null)"; then
      if <<<"$out" grep -q UPDATE_INCOMPATIBLE; then "$ADB" uninstall "$PKG" >/dev/null </dev/null; out="$("$ADB" install "$APK" 2>&1 </dev/null)"; fi
    fi
    if ! "$ADB" shell pm path "$PKG" </dev/null | >/dev/null grep -c package:; then
      echo "$out" | tail -3; fail "install the app"
    else
      "$ADB" logcat -c </dev/null
      "$ADB" shell am start -W -n "$PKG/.app.MainActivity" >/dev/null </dev/null; sleep 4
      crash="$("$ADB" logcat -d -b crash </dev/null | grep -A12 "Process: $PKG" | head -14)"
      if [ -n "$crash" ]; then echo "$crash"; fail "the app crashed on start"
      elif [ -z "$("$ADB" shell pidof "$PKG" </dev/null)" ]; then fail "the app isn't running after start"
      else echo "RESULT: the app started and is running"; fi
      "$ADB" shell am force-stop "$PKG" </dev/null
    fi
  fi
fi

if step "App screens on the emulator (app/test/ui-smoke.sh)"; then
  if ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif ! "$ADB" shell pm path io.github.nicosp.watchbridge </dev/null | >/dev/null grep -c package:; then
    skip "the app isn't installed (the start-up step didn't run)" optional
  else
    UIOUT="$(bash "$HERE/app/test/ui-smoke.sh" 2>&1)"; UIRC=$?
    echo "$UIOUT" | grep -E "^\s+(PASS|FAIL)|UI SMOKE"
    [ $UIRC -eq 0 ] || fail "app screens"
  fi
fi

if step "App build with Samsung's libraries (for your own use)"; then
  if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
    if BUILDOUT="$(WSM_LIBS=bundle bash "$HERE/app/build-app.sh" 2>&1)"; then
      echo "RESULT: app APK built OK ($HERE/app/build/app.apk)"
    else
      echo "$BUILDOUT" | tail -30; fail "app build"
    fi
  else
    skip "Samsung Accessory Service APK missing ($SAMSUNG_ACCESSORY_APK; see README)" optional
  fi
fi

echo
if [ ${#ONLY[@]} -gt 0 ]; then
  [ "$ran" -gt 0 ] || { echo "No step matches: ${ONLY[*]} (./run-all-tests.sh --list shows them)"; exit 2; }
  echo "Ran $ran of $TOTAL steps (selected: ${ONLY[*]})."
fi
if [ ${#skipped[@]} -gt 0 ]; then
  echo "Skipped ${#skipped[@]} of $ran steps:"; printf '  - %s\n' "${skipped[@]}"
fi
[ "$rc" -eq 0 ] && echo "ALL TESTS: PASS" || echo "ALL TESTS: FAIL"
exit $rc
