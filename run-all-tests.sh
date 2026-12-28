#!/usr/bin/env bash
# Run every test in the project.
#
#   ./run-all-tests.sh             # pure-Java tests always; device tests when an emulator is attached
#   ./run-all-tests.sh weather 13  # only the steps whose name contains "weather" (any case), and step 13
#   ./run-all-tests.sh --list      # the steps, numbered
#   STRICT=1 ./run-all-tests.sh    # also fail when a pure-Java step is skipped (used by CI)
#
# A compile error always fails the run and is shown. A step is skipped only when a
# prerequisite is missing (android.jar, emulator, NDK, Samsung's library);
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
need_jar()  { [ -f "$JAR" ] || { skip "android.jar not found (install an SDK platform; see ./doctor.sh)"; return 1; }; }
NDKCC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
# Samsung's library is arm64: x86_64 emulators need ARM translation (Android 13 images don't have it).
have_arm64() { "$ADB" shell getprop ro.product.cpu.abilist </dev/null 2>/dev/null | >/dev/null grep -c arm64-v8a; }
have_emulator() { [ -x "$ADB" ] && "$ADB" devices 2>/dev/null | >/dev/null grep -c "emulator-.*device"; }

if step "Every test file is a unit test Gradle runs"; then
  # ./gradlew test runs every test in <module>/src/test/java; a *Tests.java anywhere else would never run.
  mapfile -t stray < <(find "$HERE/app" "$HERE/sap" "$HERE/services" "$HERE/capture" -name '*Tests.java' -not -path '*/src/test/java/*' -not -path '*/build/*' | sort)
  if [ ${#stray[@]} -eq 0 ]; then echo "RESULT: every *Tests.java is in a src/test/java folder"
  else printf 'not run by Gradle: %s\n' "${stray[@]#"$HERE"/}"; fail "move each file above to <module>/src/test/java"; fi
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

if step "Every remote host in the code is listed in docs/REMOTE-SERVICES.md"; then
  # Hosts of the URLs, and the NTP server, in the app and services code (tests excluded).
  mapfile -t HOSTS < <(grep -rhoE '"https?://[A-Za-z0-9.-]+|"[a-z0-9.-]+\.ntp\.org"' "$HERE/app/src" "$HERE/services" --include='*.java' --exclude='*Tests.java' \
    | sed -E 's#^"(https?://)?##; s#"$##' | sort -u)
  unlisted=()
  for h in "${HOSTS[@]}"; do grep -qF "\`$h\`" "$HERE/docs/REMOTE-SERVICES.md" || unlisted+=("$h"); done
  if [ ${#HOSTS[@]} -eq 0 ]; then fail "found no hosts: the pattern is broken"
  elif [ ${#unlisted[@]} -eq 0 ]; then echo "RESULT: ${#HOSTS[@]} hosts, all listed"
  else printf 'not in docs/REMOTE-SERVICES.md: %s\n' "${unlisted[@]}"; fail "list each host above in docs/REMOTE-SERVICES.md"; fi
fi

if step "Docs: every relative link resolves (re/doc-links.py)"; then
  python3 -I "$HERE/re/doc-links.py" "$HERE" || fail "fix the links above"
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

if step "Unit tests (./gradlew test: transport, services, decoder and real watch messages, app)"; then
  # JUnit, in sap/, services/ and app/ src/test/java. Gradle fetches JUnit and org.json on the first run.
  if need_jar; then
    if "$HERE/gradlew" --no-daemon --console=plain -q -p "$HERE" test; then
      # app and services build into build/ at the top (build-app.sh empties app/build; services'
      # sources are its own folder)
      read -r classes tests < <(cat "$HERE"/sap/build/test-results/test/*.xml "$HERE"/build/{services,app}/test-results/*/*.xml 2>/dev/null \
        | grep -o '<testsuite [^>]*' | grep -oE ' tests="[0-9]+"' | awk -F'"' '{c++; t+=$2} END {print c+0, t+0}')
      echo "RESULT: $classes test classes, $tests tests pass"
    else fail "unit tests (details above; reports in sap/build/reports/tests, build/services/reports/tests and build/app/reports/tests)"; fi
  fi
fi

if step "wsmcli compiles (re/wsm-cli, syntax check without Samsung's library)"; then
  if [ -x "$NDKCC" ]; then
    if out="$("$NDKCC" -fsyntax-only -Wall -Wextra -Werror -I "$HERE/app/wsm-jni" "$HERE/re/wsm-cli/wsmcli.c" "$HERE/re/wsm-cli/trace.c" 2>&1)"; then
      echo "RESULT: wsmcli.c and trace.c compile"
    else echo "$out" | head -30; fail "wsmcli.c or trace.c does not compile"; fi
  else
    skip "Android NDK not installed (optional; see DEVELOPMENT.md)" optional
  fi
fi

if step "Codec tests on Android's runtime (emulator)"; then
  # The same JUnit tests, run with app_process so org.json, regex and networking are Android's own
  # (they differ from the desktop JVM in small ways). The decoder and fixture replays (desktop
  # tools reading the repository) run only on the desktop.
  if have_emulator; then
    AO="$HERE/build/services/android-tests"; rm -rf "${AO:?}"; mkdir -p "$AO"
    if "$HERE/gradlew" --no-daemon --console=plain -q -p "$HERE" :services:testClasses :services:androidTestLibs; then
      SB="$HERE/build/services"
      mapfile -t CLS < <(find "$HERE/sap/build/classes/java/main" "$HERE/sap/build/classes/java/testFixtures" "$SB/classes/java/main" "$SB/classes/java/test" -name '*.class' | sort)
      if "$BT/d8" --min-api 26 --output "$AO/tests.zip" "${CLS[@]}" "$SB"/android-test-libs/*.jar --lib "$JAR" 2>"$AO/d8.log"; then
        "$ADB" push -q "$AO/tests.zip" /data/local/tmp/wbtest.zip </dev/null
        "$ADB" push -q "$S/weather/sample-openmeteo.json" /data/local/tmp/wb-sample-openmeteo.json </dev/null
        # repository files the tests read through Checks.root() (-Drepo.root below)
        "$ADB" shell 'rm -rf /data/local/tmp/wb-root && mkdir -p /data/local/tmp/wb-root/services/hostmanager/fixtures' </dev/null
        "$ADB" push -q "$S/hostmanager/fixtures/settings" /data/local/tmp/wb-root/services/hostmanager/fixtures/ </dev/null
        # no keytool on Android: the package tests' certificates are made here
        java -cp "$HERE/sap/build/classes/java/testFixtures:$SB/classes/java/main:$SB/classes/java/test:$SB/android-test-libs/*" TizenPackageTests --make-certs "$AO/certs.txt" \
          && "$ADB" push -q "$AO/certs.txt" /data/local/tmp/wb-certs.txt </dev/null
        total=0
        while IFS= read -r t; do
          tc="${t#"$S/src/test/java/"}"; tc="${tc%.java}"; tc="${tc//\//.}"   # the class, with its package; not n: that is the step counter
          case "$tc" in FrameDecoderTests|FixtureReplayTests) continue ;; esac
          # java.io.tmpdir: app_process defaults to /tmp, which older Android versions (13) don't have
          out="$("$ADB" shell "CLASSPATH=/data/local/tmp/wbtest.zip timeout 300 app_process -Djava.io.tmpdir=/data/local/tmp -Drepo.root=/data/local/tmp/wb-root -Dwb.weather.sample=/data/local/tmp/wb-sample-openmeteo.json -Dwb.certs=/data/local/tmp/wb-certs.txt /system/bin org.junit.runner.JUnitCore $tc" </dev/null 2>&1)"
          if <<<"$out" grep -qE '^OK \('; then total=$((total + 1))
          else echo "$out" | grep -E '^\s+FAIL|checks failed|Exception|^Tests run' | head -10; fail "$tc on Android"; fi
        done < <(find "$S/src/test/java" -name '*Tests.java' | sort)
        "$ADB" shell 'rm -rf /data/local/tmp/wbtest.zip /data/local/tmp/wb-sample-openmeteo.json /data/local/tmp/wb-certs.txt /data/local/tmp/wb-root' >/dev/null 2>&1
        echo "RESULT: $total test classes pass on Android's runtime"
      else head -20 "$AO/d8.log"; fail "d8"; fi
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
    SIMOUT="$(SIM_WSM=library bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
    echo "$SIMOUT" | grep -E "^\s+FAIL|COMPILE FAILED|SIM FAIL|PHONE FAIL" | head -20
    echo "$SIMOUT" | tail -12
    [ $SIMRC -eq 0 ] || fail "simulated watch"
  fi
fi

if step "Simulated watch with the open-source WSM bridge (WSM_JNI=open, emulator)"; then
  if [ ! -x "$NDKCC" ]; then
    skip "Android NDK not installed (optional; see DEVELOPMENT.md)" optional
  elif ! have_emulator; then
    skip "no emulator attached (start one with ./test-emulator.sh start)" optional
  elif ! have_arm64; then
    skip "this emulator can't run arm64 code (no ARM translation), which Samsung's library is" optional
  elif [ ! -f "$SAMSUNG_ACCESSORY_APK" ]; then
    skip "no Samsung APK: the previous step already used the open-source bridge" optional
  else
    SIMOUT="$(SIM_WSM=library WSM_JNI=open bash "$HERE/sim-test/build.sh" 2>&1)"; SIMRC=$?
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
    skip "Android build-tools not found (see DEVELOPMENT.md)" optional
  elif [ ! -x "$NDKCC" ]; then
    skip "Android NDK not installed (optional; see DEVELOPMENT.md)" optional
  elif BUILDOUT="$(WSM_LIBS=none bash "$HERE/app/build-app.sh" 2>&1)"; then
    L="$(unzip -l "$HERE/app/build/app.apk")"
    if <<<"$L" grep -q 'lib/arm64-v8a/libwsm2.so'; then fail "release APK contains Samsung's libwsm2.so"
    elif ! <<<"$L" grep -q 'lib/arm64-v8a/libwsm2_jni.so' || ! <<<"$L" grep -q 'lib/arm64-v8a/libwsm2_loader.so'; then fail "release APK lacks our WSM bridge or loader"
    elif ! unzip -p "$HERE/app/build/app.apk" lib/arm64-v8a/libwsm2_jni.so > "$HERE/app/build/libwsm2_jni.so" \
        || ! "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" -d "$HERE/app/build/libwsm2_jni.so" | >/dev/null grep -c 'NEEDED.*\[libwsm2.so\]'; then
      fail "our bridge doesn't declare its dependency on libwsm2.so"
    else echo "RESULT: release APK built OK: our bridge and loader, no Samsung code"; fi
  else
    echo "$BUILDOUT" | tail -30; fail "release APK build"
  fi
fi

if step "F-Droid and Google Play APK builds (WSM_LIBS=fdroid, play: no way to load Samsung's library)"; then
  # F-Droid ships only free software, and Play doesn't allow loading native code from outside the
  # APK: these builds must hold no native code, none of Samsung's classes, no library screen or
  # process, and no call that loads code. F-Droid's keeps READ_SMS; Play's doesn't (not approved yet).
  if [ ! -x "$BT/d8" ]; then
    skip "Android build-tools not found (see DEVELOPMENT.md)" optional
  else
    # Each build empties app/build: keep the release APK built above (the emulator steps install
    # it, and CI compares it with a rebuild) and put these next to it once both are built.
    KEEP="$(mktemp -d)"; [ -f "$HERE/app/build/app.apk" ] && cp "$HERE/app/build/app.apk" "$KEEP/app.apk"
    FREEOK=()
    for b in fdroid play; do
      if ! BUILDOUT="$(WSM_LIBS=$b bash "$HERE/app/build-app.sh" 2>&1)"; then echo "$BUILDOUT" | tail -30; fail "$b APK build"; continue; fi
      mv "$HERE/app/build/app.apk" "$KEEP/app-$b.apk"
      FAPK="$KEEP/app-$b.apk"; L="$(unzip -l "$FAPK")"
      M="$("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$FAPK")"
      D="$("$BT/dexdump" -d "$FAPK" 2>/dev/null)"
      if <<<"$L" grep -q ' lib/'; then fail "$b APK contains native code: $(<<<"$L" grep -o 'lib/.*' | paste -sd' ')"
      elif <<<"$M" grep -qi 'WsmService\|WsmLibraryActivity'; then fail "$b APK's manifest names the WSM library's process or screen"
      elif [ "$(<<<"$D" grep -c 'Lcom/sec/android/WSM/\|/app/WsmLibrary;\|/secure/WsmService;')" != 0 ]; then fail "$b APK contains Samsung's WSM classes or the library code"
      elif [ "$(<<<"$D" grep -cE 'Ljava/lang/(System|Runtime);\.load|DexClassLoader|PathClassLoader|InMemoryDexClassLoader')" != 0 ]; then fail "$b APK contains a call that loads code"
      elif [ $b = fdroid ] && ! <<<"$M" grep -q 'android.permission.READ_SMS'; then fail "F-Droid APK lacks READ_SMS (Message history on the watch)"
      elif [ $b = play ] && <<<"$M" grep -q 'android.permission.READ_SMS'; then fail "Play APK asks for READ_SMS"
      else FREEOK+=("app/build/app-$b.apk"); fi
    done
    mkdir -p "$HERE/app/build"; cp "$KEEP"/*.apk "$HERE/app/build/" 2>/dev/null || true; rm -rf "$KEEP"
    [ ${#FREEOK[@]} = 2 ] && echo "RESULT: F-Droid and Play APKs built OK (${FREEOK[*]}): no native code, no Samsung classes, nothing that loads code"
  fi
fi

if step "Gradle debug APKs (Android Studio's Run; release APKs come from build-app.sh)"; then
  # ./gradlew :app:assemble{Github,Play}Debug must keep building, with what the release builds put in:
  # our bridge and loader in the GitHub one; no native code, READ_SMS or WSM library entries in the
  # Play one; nothing from outside the repository in either (no Kotlin library).
  if [ ! -x "$BT/aapt2" ]; then skip "Android build-tools not found (see DEVELOPMENT.md)" optional
  else
    VARIANTS=(:app:assemblePlayDebug)
    [ -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ] && VARIANTS+=(:app:assembleGithubDebug)
    if BUILDOUT="$("$HERE/gradlew" --no-daemon --console=plain -q -p "$HERE" "${VARIANTS[@]}" 2>&1)"; then
      GD="$HERE/build/app/outputs/apk"; PG="$GD/play/debug/app-play-debug.apk"; GG="$GD/github/debug/app-github-debug.apk"
      PM="$("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$PG" 2>&1)"
      if unzip -l "$PG" | grep -q ' lib/'; then fail "Gradle Play APK has native code"
      elif <<<"$PM" grep -q 'READ_SMS\|WsmService\|WsmLibraryActivity'; then fail "Gradle Play APK's manifest has READ_SMS or the WSM library"
      elif unzip -l "$PG" | grep -q ' kotlin/' || "$BT/dexdump" "$PG" 2>/dev/null | grep -q "descriptor  : 'Lkotlin/"; then
        fail "Gradle Play APK contains Kotlin's library (kotlin.stdlib.default.dependency in gradle.properties)"
      elif [ ${#VARIANTS[@]} = 2 ] && [ "$(unzip -l "$GG" | grep -cE ' lib/arm64-v8a/libwsm2_(jni|loader)\.so$')" != 2 ]; then fail "Gradle GitHub APK lacks our WSM bridge or loader"
      elif [ ${#VARIANTS[@]} = 2 ] && { unzip -l "$GG" | grep -qE ' kotlin/| lib/.*/libwsm2\.so$' || "$BT/dexdump" "$GG" 2>/dev/null | grep -q "descriptor  : 'Lkotlin/"; }; then
        fail "Gradle GitHub APK has Kotlin's library or Samsung's libwsm2.so"
      else echo "RESULT: Gradle debug APKs built OK ($([ ${#VARIANTS[@]} = 2 ] && echo "GitHub and Play" || echo "Play only: no NDK for the GitHub one"))"; fi
    else echo "$BUILDOUT" | tail -30; fail "Gradle debug APK build"; fi
  fi
fi

if step "Android versions: no API newer than minSdk without a version check (Lint, Animal Sniffer)"; then
  # The app: Lint's NewApi check, which follows version checks. sap and services (no version checks;
  # Lint doesn't check plain Java modules): Animal Sniffer against Android's API at minSdk.
  MINSDK="$(sed -nE 's/^ext\.minSdk = ([0-9]+).*/\1/p' "$HERE/build.gradle")"
  if [ ! -f "$JAR" ]; then skip "android.jar not found (see ./doctor.sh)" optional
  elif "$HERE/gradlew" --no-daemon --console=plain -q -p "$HERE" :sap:animalsnifferMain :services:animalsnifferMain :app:lintGithubDebug; then
    echo "RESULT: nothing newer than Android API $MINSDK without a version check (app: Lint; sap, services: Animal Sniffer)"
  else fail "Android API levels (Lint: build/app/reports/lint-results-githubDebug.html; Animal Sniffer: above)"; fi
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
    echo "$UIOUT" | grep -E "^\s+(PASS|FAIL|NOTE)|UI SMOKE"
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
    skip "Samsung Accessory Service APK missing ($SAMSUNG_ACCESSORY_APK; see DEVELOPMENT.md)" optional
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
