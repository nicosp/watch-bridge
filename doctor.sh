#!/usr/bin/env bash
# Check what the build and tests need, and say how to get anything missing.
#
#   ./doctor.sh         # report only
#   ./doctor.sh --fix   # also download the pinned org.json test dependency
#
# Required items are needed for the pure-Java tests; the rest unlock more steps.
# Paths come from env.sh; override them there or in private/env.local.sh.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
FIX=0; [ "${1:-}" = --fix ] && FIX=1
missing=0

if [ -t 1 ]; then G=$'\033[32m' Y=$'\033[33m' R=$'\033[31m' N=$'\033[0m'; else G='' Y='' R='' N=''; fi
ok()   { printf '  %s%-8s%s %-24s %s\n' "$G" ok "$N" "$1" "$2"; }
warn() { printf '  %s%-8s%s %-24s %s\n' "$Y" missing "$N" "$1" "$2"; }
bad()  { printf '  %s%-8s%s %-24s %s\n' "$R" MISSING "$N" "$1" "$2"; missing=1; }

echo "Required (pure-Java tests)"
if command -v javac >/dev/null; then
  v="$(javac -version 2>&1 | grep -oE '[0-9]+' | head -1)"
  if [ "${v:-0}" -ge 17 ]; then ok "JDK" "javac $v"; else bad "JDK" "javac $v found, need 17+"; fi
else bad "JDK" "install a JDK 17+ (e.g. apt install openjdk-17-jdk-headless)"; fi

# release_version <name> <path> <pinned version> <package>: ok if <path> is the pinned version.
release_version() {
  if [ "$(basename "$2")" = "$3" ]; then ok "$1" "$2 (the release version)"
  else warn "$1" "$2 works, but releases use $3: sdkmanager \"$4\" (needed to rebuild a release byte for byte)"; fi
}
if [ -f "$JAR" ]; then release_version "android.jar" "$(dirname "$JAR")" "$PLATFORM_VERSION" "platforms;$PLATFORM_VERSION"
else bad "android.jar" "sdkmanager \"platforms;$PLATFORM_VERSION\" (SDK at $SDK; set ANDROID_HOME if elsewhere)"; fi

if [ -z "$JSON_JAR" ] && [ $FIX = 1 ]; then
  mkdir -p "$PRIVATE/tools"; f="$PRIVATE/tools/json-$JSON_JAR_VERSION.jar"
  echo "  fetching org.json $JSON_JAR_VERSION from Maven Central..."
  # retries any error: Maven Central once answered 404 for a moment (CI, 2026-12-13); the checksum
  # below still has to match
  if curl -fsSL --retry 3 --retry-all-errors --retry-delay 5 -o "$f.part" "https://repo1.maven.org/maven2/org/json/json/$JSON_JAR_VERSION/json-$JSON_JAR_VERSION.jar" \
     && echo "$JSON_JAR_SHA256  $f.part" | sha256sum -c --quiet; then
    mv "$f.part" "$f"; JSON_JAR="$f"
  else rm -f "$f.part"; echo "  download failed or checksum mismatch"; fi
fi
if [ -n "$JSON_JAR" ] && [ -f "$JSON_JAR" ]; then ok "org.json" "$JSON_JAR"
else bad "org.json" "run ./doctor.sh --fix (downloads json-$JSON_JAR_VERSION.jar into private/tools/)"; fi

echo
echo "App build"
if [ -d "$BT" ]; then
  t=(); for x in aapt2 d8 zipalign apksigner; do [ -x "$BT/$x" ] || t+=("$x"); done
  if [ ${#t[@]} -eq 0 ]; then release_version "build-tools" "$BT" "$BUILD_TOOLS_VERSION" "build-tools;$BUILD_TOOLS_VERSION"; else warn "build-tools" "$BT lacks ${t[*]}"; fi
else warn "build-tools" "sdkmanager \"build-tools;$BUILD_TOOLS_VERSION\""; fi
if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
  ver="$("$BT/aapt2" dump badging "$SAMSUNG_ACCESSORY_APK" 2>/dev/null | sed -nE "1s/.*versionName='([^']*)'.*/\1/p")"
  ok "Samsung Accessory APK" "${ver:+version $ver, }$SAMSUNG_ACCESSORY_APK"
  cert="$("$BT/apksigner" verify --print-certs "$SAMSUNG_ACCESSORY_APK" 2>/dev/null | grep -m1 'SHA-256' | awk '{print $NF}')"
  if [ "$cert" = "$SAMSUNG_CERT_SHA256" ]; then ok "APK signature" "Samsung's certificate"
  else warn "APK signature" "NOT Samsung's certificate (${cert:-unsigned or unreadable}); don't use this APK"; fi
  tmp="$(mktemp -d)"
  if unzip -qo "$SAMSUNG_ACCESSORY_APK" 'lib/arm64-v8a/libwsm2.so' 'lib/arm64-v8a/libwsm2_jni.so' -d "$tmp" 2>/dev/null \
     && verify_wsm_libs "$tmp/lib/arm64-v8a" libwsm2.so libwsm2_jni.so >/dev/null 2>&1; then
    ok "WSM libraries" "audited build"
  else warn "WSM libraries" "not the audited build (known good: Accessory Service $WSM_AUDITED_VERSIONS); see README, 'If the build says the libraries aren't audited'"; fi
  rm -rf "$tmp"
elif [ -f "$WSM_ENGINE" ]; then
  if printf '%s\n' "$WSM_AUDITED" | >/dev/null grep -cx "$(sha256sum "$WSM_ENGINE" | cut -d' ' -f1) libwsm2.so"; then ok "libwsm2.so" "audited build, $WSM_ENGINE (emulator tests use our bridge; needs the NDK)"
  else warn "libwsm2.so" "$WSM_ENGINE is not the audited build (GET-SAMSUNG-LIBRARY.md lists the hash)"; fi
else warn "Samsung's library" "optional: the emulator tests need libwsm2.so at $WSM_ENGINE (GET-SAMSUNG-LIBRARY.md, option 3), or the Samsung APK (README, 'Samsung libraries')"; fi

echo
echo "Device tests (optional)"
if [ -x "$ADB" ]; then ok "adb" "$ADB"; else warn "adb" "sdkmanager platform-tools"; fi
EMU="$SDK/emulator/emulator"
if [ -x "$EMU" ]; then
  avds="$("$EMU" -list-avds 2>/dev/null | tr '\n' ' ')"
  if echo " $avds " | >/dev/null grep -c ' watch3test '; then ok "test emulator" "AVD watch3test"
  else warn "test emulator" "no AVD 'watch3test' (have: ${avds:-none}); see README, 'Test emulator'"; fi
  if [ -x "$ADB" ] && "$ADB" devices 2>/dev/null | >/dev/null grep -c "emulator-.*device"; then ok "emulator running" "device tests will run"
  else warn "emulator running" "start it: ./test-emulator.sh start"; fi
else warn "emulator" "sdkmanager emulator; see README, 'Test emulator'"; fi
# The emulator refuses to start when its disk is nearly full (it needs a few GB).
avd_home="${ANDROID_AVD_HOME:-$HOME/.android/avd}"; [ -d "$avd_home" ] || avd_home="$HOME"
free_gb=$(df -Pk "$avd_home" 2>/dev/null | awk 'NR==2 {printf "%d", $4 / 1048576}')
if [ -n "$free_gb" ]; then
  if [ "$free_gb" -ge 5 ]; then ok "disk space" "${free_gb} GB free for the emulator"
  else warn "disk space" "only ${free_gb} GB free where the AVD lives; the emulator may refuse to start"; fi
fi
if [ -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; then
  release_version "NDK" "$NDK" "$NDK_VERSION" "ndk;$NDK_VERSION"
else warn "NDK" "builds the app and our WSM bridge: sdkmanager \"ndk;$NDK_VERSION\""; fi

echo
echo "Research tools (optional)"
if command -v shellcheck >/dev/null; then ok "shellcheck" "$(command -v shellcheck)"; else warn "shellcheck" "checks the shell scripts in run-all-tests.sh: apt install shellcheck"; fi
if command -v jadx >/dev/null; then ok "jadx" "$(command -v jadx)"; else warn "jadx" "for re/decompile.sh: https://github.com/skylot/jadx"; fi
if [ -x "$HERE/.venv/bin/python" ] && "$HERE/.venv/bin/python" -c 'import capstone, elftools' 2>/dev/null; then ok "Python RE deps" ".venv (capstone, pyelftools)"
else warn "Python RE deps" "python3 -m venv .venv && .venv/bin/pip install -r re/requirements.txt"; fi

echo
if [ $missing = 0 ]; then echo "Ready: ./run-all-tests.sh"; else echo "Fix the MISSING items above, then run ./run-all-tests.sh"; fi
exit $missing
