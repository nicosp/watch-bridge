#!/usr/bin/env bash
# Run every test in the project.
#
#   ./run-all-tests.sh           # pure-Java tests always; device tests when an emulator is attached
#   STRICT=1 ./run-all-tests.sh  # also fail when a pure-Java step is skipped (used by CI)
#
# A compile error always fails the run and is shown. A step is skipped only when a
# prerequisite is missing (android.jar, org.json, emulator, NDK, Samsung APK);
# ./doctor.sh says how to get each one.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
rc=0; n=0; skipped=()
TOTAL=$(grep -c '^step ' "$0")
S="$HERE/services"

step() { n=$((n + 1)); echo; echo "== [$n/$TOTAL] $1 =="; CUR="$1"; }
fail() { echo "FAIL: $1"; rc=1; }
skip() {  # <reason> [optional]: optional prerequisites (emulator, NDK, Samsung APK) never fail STRICT runs
  echo "SKIP: $1"; skipped+=("$CUR: $1")
  [ "${STRICT:-0}" = 1 ] && [ "${2:-}" != optional ] && rc=1
  return 0
}
# jc <outdir> <classpath> <sources...>: compile, printing errors; non-zero on failure.
jc() {
  local out="$1" cp="$2"; shift 2
  rm -rf "$out"; mkdir -p "$out"
  local log; log="$(javac -nowarn -encoding UTF-8 ${cp:+-cp "$cp"} -d "$out" "$@" 2>&1)"; local r=$?
  [ $r -eq 0 ] || { echo "$log" | grep -v '^Note:' | head -40; echo "COMPILE FAILED"; }
  return $r
}
need_jar()  { [ -f "$JAR" ] || { skip "android.jar not found (install an SDK platform; see ./doctor.sh)"; return 1; }; }
need_json() { [ -n "$JSON_JAR" ] && [ -f "$JSON_JAR" ] || { skip "org.json jar not found (run ./doctor.sh --fix)"; return 1; }; }
have_emulator() { [ -x "$ADB" ] && "$ADB" devices 2>/dev/null | grep -q "emulator-.*device"; }

# Every codec the host manager and router tests link against.
CODECS=("$S/notification/NotificationCodec.java" "$S/hostmanager/HmJsonCodec.java" "$S/hostmanager/HmFraming.java"
  "$S/hostmanager/HostManagerSession.java" "$S/call/SaCallCodec.java" "$S/findphone/FmpCodec.java" "$S/alarm/AlarmCodec.java"
  "$S/music/MusicControlCodec.java" "$S/weather/OpenMeteo.java" "$S/weather/WeatherCodec.java" "$S/calendar/CalendarCodec.java"
  "$S/location/LbsCodec.java" "$S/webproxy/WebProxy.java" "$S/messages/MessagesCodec.java" "$S/voicememo/VoiceMemoCodec.java"
  "$S/filetransfer/Saft.java" "$S/gallery/GalleryCodec.java" "$S/musictransfer/MusicTransferCodec.java"
  "$S/contacts/ContactsCodec.java" "$S/health/HealthWireCodec.java" "$S/health/ShealthSync.java" "$S/router/WatchRouter.java")

step "Every test file is run by this script"
# A *Tests.java that no step runs would never fail. Each test class must appear
# as a `java ... <Class>` run here or in sap/run-tests.sh.
unrun=()
while IFS= read -r t; do
  c="$(basename "$t" .java)"
  grep -qE "(java .*[[:space:].]|^codec_test [a-z]+ )$c([[:space:]]|\$)" "$0" "$HERE/sap/run-tests.sh" || unrun+=("${t#"$HERE"/}")
done < <(find "$HERE/app" "$HERE/sap" "$HERE/services" "$HERE/capture" -name '*Tests.java' -not -path '*/out*' | sort)
if [ ${#unrun[@]} -eq 0 ]; then echo "RESULT: every *Tests.java is run"
else printf 'not run by any step: %s\n' "${unrun[@]}"; fail "add a step for each file above"; fi

step "Shell scripts pass shellcheck (warnings and errors)"
if command -v shellcheck >/dev/null; then
  mapfile -t SCRIPTS < <(cd "$HERE" && git ls-files '*.sh' 2>/dev/null || find . -name '*.sh' -not -path './private/*' -not -path './.venv/*')
  if out="$(cd "$HERE" && shellcheck -S warning "${SCRIPTS[@]}" 2>&1)"; then echo "RESULT: ${#SCRIPTS[@]} scripts clean"
  else echo "$out" | head -40; fail "shellcheck"; fi
else
  skip "shellcheck not installed (apt install shellcheck)" optional
fi

step "SAP transport unit tests"
bash "$HERE/sap/run-tests.sh" || fail "SAP transport tests"

step "Notification codec unit tests"
if need_jar && need_json; then
  O="$S/notification/out"
  jc "$O" "$JAR" "$S/notification/NotificationCodec.java" "$S/notification/NotiCodecTests.java" \
    && { java -cp "$O:$JSON_JAR" NotiCodecTests || fail "notification tests"; } || rc=1
fi

step "Host-manager JSON codec unit tests"
if need_jar && need_json; then
  O="$S/hostmanager/out"
  jc "$O" "$JAR" "$S/hostmanager/HmJsonCodec.java" "$S/hostmanager/HmJsonTests.java" \
    && { java -cp "$O:$JSON_JAR" HmJsonTests || fail "host-manager JSON tests"; } || rc=1
fi

step "Call codec unit tests"
if need_jar; then
  O="$S/call/out"
  jc "$O" "$JAR" "$S/call/SaCallCodec.java" "$S/alarm/AlarmCodec.java" "$S/call/SaCallTests.java" \
    && { java -cp "$O" SaCallTests || fail "call tests"; } || rc=1
fi

step "SAP file transfer (SAFT) engine tests"
if need_json; then
  O="$S/filetransfer/out2"
  jc "$O" "$JSON_JAR" "$S/filetransfer/Saft.java" "$S/filetransfer/SaftEngineTests.java" \
    && { timeout 180 java -cp "$O:$JSON_JAR" SaftEngineTests || fail "SAFT tests"; } || rc=1
fi

step "Health Connect mapping unit tests"
HC="$HERE/app/src/io/github/nicosp/watchbridge/app/health"
jc "$HERE/app/test/out" "" "$HC/HealthSample.java" "$HC/HealthMapping.java" "$HERE/app/test/HealthMappingTests.java" \
  && { java -cp "$HERE/app/test/out" HealthMappingTests || fail "Health Connect tests"; } || rc=1

step "Samsung library import (WsmLibrary) tests"
if [ -f "$JAR" ]; then
  jc "$HERE/app/test/out" "$JAR" "$HERE/app/src/io/github/nicosp/watchbridge/app/WsmLibrary.java" "$HERE/app/test/WsmLibraryTests.java" \
    && { java -cp "$HERE/app/test/out:$JAR" io.github.nicosp.watchbridge.app.WsmLibraryTests "$HERE/env.sh" "$SAMSUNG_ACCESSORY_APK" || fail "Samsung library import tests"; } || rc=1
else
  skip "android.jar not found (Android SDK platform; see README)" optional
fi

step "Weather (Open-Meteo -> Samsung saweather) tests"
if need_json; then
  O="$S/weather/out"
  jc "$O" "$JSON_JAR" "$S/weather/OpenMeteo.java" "$S/weather/WeatherCodec.java" "$S/alarm/AlarmCodec.java" "$S/weather/WeatherTests.java" \
    && { java -cp "$O:$JSON_JAR" WeatherTests "$S/weather/sample-openmeteo.json" || fail "weather tests"; } || rc=1
fi

step "Host manager (connect sequence, framing, never-send list) tests"
if need_jar && need_json; then
  O="$S/hostmanager/out2"
  jc "$O" "$JAR" "${CODECS[@]}" "$S/hostmanager/HostManagerTests.java" \
    && { java -cp "$O:$JSON_JAR" HostManagerTests || fail "host manager tests"; } || rc=1
fi

step "Watch message router unit tests"
if need_jar && need_json; then
  O="$S/router/out"
  jc "$O" "$JAR" "${CODECS[@]}" "$S/router/WatchRouterTests.java" \
    && { java -cp "$O:$JSON_JAR" WatchRouterTests || fail "router tests"; } || rc=1
fi

step "Dedicated codec tests (one per service folder)"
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
codec_test calendar CalendarTests
codec_test diagnostics RedactorTests
codec_test findphone FmpTests
codec_test gallery GalleryTests
codec_test health HealthWireTests
codec_test health ShealthSyncTests
codec_test location LbsTests
codec_test messages MessagesTests
codec_test music MusicControlTests
codec_test musictransfer MusicTransferTests
codec_test voicememo VoiceMemoTests
  else rc=1; fi
fi

step "Contacts codec tests"
if need_json; then
  O="$S/contacts/out"
  jc "$O" "$JSON_JAR" "$S/alarm/AlarmCodec.java" "$S/contacts/ContactsCodec.java" "$S/contacts/ContactsTests.java" \
    && { java -cp "$O:$JSON_JAR" ContactsTests || fail "contacts tests"; } || rc=1
fi

step "Web proxy unit tests (local server)"
O="$S/webproxy/out"
jc "$O" "" "$S/webproxy/WebProxy.java" "$S/webproxy/WebProxyTests.java" \
  && { timeout 120 java -cp "$O" WebProxyTests || fail "web proxy tests"; } || rc=1

step "Frame recording decoder tests (capture/decode-frames.sh)"
if need_json; then
  TR="$HERE/sap/src/io/github/nicosp/watchbridge/transport"; FD="$HERE/capture/frames"
  mapfile -t ALLCODECS < <(find "$S" -name '*.java' ! -name '*Tests.java' | sort)
  jc "$FD/out" "$JSON_JAR" "$TR/Crc16.java" "$TR/SapProtocol.java" "$TR/SapFrame.java" "$TR/SapMessages.java" "$TR/SapService.java" \
       "$TR/PeerHandshake.java" "$TR/SapCompression.java" "$TR/SapFragments.java" "$TR/SapReliability.java" \
       "${ALLCODECS[@]}" "$FD/FrameDecoderTests.java" \
    && { java -cp "$FD/out:$JSON_JAR" FrameDecoderTests | grep -E "FAIL|RESULT"; [ "${PIPESTATUS[0]}" -eq 0 ] || fail "frame decoder tests"; } || rc=1
fi

step "wsmcli compiles (re/wsm-cli, syntax check without Samsung's library)"
NDKCC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
if [ -x "$NDKCC" ]; then
  if out="$("$NDKCC" -fsyntax-only -Wall -Wextra -Werror -I "$HERE/app/wsm-jni" "$HERE/re/wsm-cli/wsmcli.c" 2>&1)"; then
    echo "RESULT: wsmcli.c compiles"
  else echo "$out" | head -30; fail "wsmcli.c does not compile"; fi
else
  skip "Android NDK not installed (optional; see README)" optional
fi

step "Codec tests on Android's runtime (emulator)"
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
      out="$("$ADB" shell "CLASSPATH=/data/local/tmp/wbtest-$tc.zip timeout 300 app_process /system/bin $tc $arg" </dev/null 2>&1)"
      res="$(echo "$out" | grep -E '^RESULT' | tail -1)"
      if echo "$res" | grep -qE 'passed, 0 failed'; then total=$((total + 1))
      else echo "$out" | grep -E '^\s+FAIL|Exception' | head -10; fail "$tc on Android: ${res:-no result (crashed?)}"; fi
    done < <(find "$S" -name '*Tests.java' | sort)
    "$ADB" shell 'rm -f /data/local/tmp/wbtest-*.zip /data/local/tmp/wb-sample-openmeteo.json' >/dev/null 2>&1
    echo "RESULT: $total test classes pass on Android's runtime"
  else rc=1; fi
else
  skip "no emulator attached (start one with ./test-emulator.sh start)" optional
fi

step "WSM crypto integration test (emulator)"
if ! have_emulator; then
  skip "no emulator attached (start one with ./test-emulator.sh start)" optional
elif [ ! -f "$SAMSUNG_ACCESSORY_APK" ]; then
  skip "needs the Samsung Accessory Service APK (see README, 'Samsung libraries')" optional
else
  bash "$HERE/wsm-test/build.sh" | tail -3; [ "${PIPESTATUS[0]}" -eq 0 ] || fail "WSM crypto test"
fi

step "Simulated watch (real SapConnection vs simulated watch, emulator)"
if ! have_emulator; then
  skip "no emulator attached (start one with ./test-emulator.sh start)" optional
elif [ ! -f "$SAMSUNG_ACCESSORY_APK" ]; then
  skip "needs the Samsung Accessory Service APK (see README, 'Samsung libraries')" optional
else
  SIMOUT="$(bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
  echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL" | head -20
  echo "$SIMOUT" | tail -12
  [ $SIMRC -eq 0 ] || fail "simulated watch"
fi

step "Simulated watch with the open-source WSM bridge (WSM_JNI=open, emulator)"
if [ ! -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; then
  skip "Android NDK not installed (optional; see README)" optional
elif ! have_emulator; then
  skip "no emulator attached (start one with ./test-emulator.sh start)" optional
elif [ ! -f "$SAMSUNG_ACCESSORY_APK" ]; then
  skip "needs the Samsung Accessory Service APK (see README, 'Samsung libraries')" optional
else
  SIMOUT="$(WSM_JNI=open bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
  echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL|WSM LIBS FAILED" | head -20
  echo "$SIMOUT" | tail -3
  [ $SIMRC -eq 0 ] || fail "simulated watch (open WSM bridge)"
fi

step "App build without Samsung's libraries (WSM_LIBS=none: the shareable APK)"
if [ ! -x "$BT/d8" ]; then
  skip "Android build-tools not found (see README)" optional
elif BUILDOUT="$(WSM_LIBS=none bash "$HERE/app/build-app.sh" 2>&1)"; then
  if unzip -l "$HERE/app/build/app.apk" | grep -q 'libwsm2'; then fail "blob-free APK contains a Samsung library"
  else echo "RESULT: blob-free app APK built OK, no Samsung code inside"; fi
else
  echo "$BUILDOUT" | tail -30; fail "app build (WSM_LIBS=none)"
fi

step "Release APK build (WSM_LIBS=none WSM_JNI=open: our bridge in, users add libwsm2.so)"
if [ ! -x "$BT/d8" ]; then
  skip "Android build-tools not found (see README)" optional
elif [ ! -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; then
  skip "Android NDK not installed (optional; see README)" optional
elif BUILDOUT="$(WSM_LIBS=none WSM_JNI=open bash "$HERE/app/build-app.sh" 2>&1)"; then
  L="$(unzip -l "$HERE/app/build/app.apk")"
  if echo "$L" | grep -q 'lib/arm64-v8a/libwsm2.so'; then fail "release APK contains Samsung's libwsm2.so"
  elif ! echo "$L" | grep -q 'lib/arm64-v8a/libwsm2_jni.so'; then fail "release APK lacks our WSM bridge"
  elif ! "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" -d "$HERE/app/build/lib/arm64-v8a/libwsm2_jni.so" | grep -q 'NEEDED.*\[libwsm2.so\]'; then
    fail "our bridge doesn't declare its dependency on libwsm2.so"
  else echo "RESULT: release APK built OK: our bridge, no Samsung code"; fi
else
  echo "$BUILDOUT" | tail -30; fail "release APK build"
fi

step "App build with Samsung's libraries (for your own use)"
if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
  if BUILDOUT="$(WSM_LIBS=bundle bash "$HERE/app/build-app.sh" 2>&1)"; then
    echo "RESULT: app APK built OK ($HERE/app/build/app.apk)"
  else
    echo "$BUILDOUT" | tail -30; fail "app build"
  fi
else
  skip "Samsung Accessory Service APK missing ($SAMSUNG_ACCESSORY_APK; see README)" optional
fi

echo
if [ ${#skipped[@]} -gt 0 ]; then
  echo "Skipped ${#skipped[@]} of $TOTAL steps:"; printf '  - %s\n' "${skipped[@]}"
fi
[ "$rc" -eq 0 ] && echo "ALL TESTS: PASS" || echo "ALL TESTS: FAIL"
exit $rc
