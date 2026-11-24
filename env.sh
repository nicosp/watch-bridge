# shellcheck shell=bash disable=SC2034  # sourced: its variables are used by the scripts that source it
# Shared settings for the build, test and capture scripts. Source it; don't run it.
# Every value can be overridden from the environment.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# Optional machine-specific overrides (gitignored), e.g. export ANDROID_HOME=...
[ -f "$ROOT/private/env.local.sh" ] && . "$ROOT/private/env.local.sh"

# Android SDK: ANDROID_SDK_ROOT, then ANDROID_HOME, then Android Studio's default.
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
ADB="${ADB:-$SDK/platform-tools/adb}"
# The versions releases are built with (with NDK_VERSION below and JDK 17), so a release can be
# rebuilt byte for byte (re/verify-release.sh). Install them all with:
#   sdkmanager $(. ./env.sh; echo "$SDK_PACKAGES")
# When they aren't installed, the newest installed ones are used and ./doctor.sh says so.
BUILD_TOOLS_VERSION=37.0.0
PLATFORM_VERSION=android-37.0
NDK_VERSION=27.2.12479018
SDK_PACKAGES="build-tools;$BUILD_TOOLS_VERSION platforms;$PLATFORM_VERSION ndk;$NDK_VERSION"
# pinned <dir> <version>: <dir>/<version> if installed, else the newest in <dir>.
pinned() { if [ -d "$1/$2" ]; then echo "$1/$2"; else ls -d "$1"/* 2>/dev/null | sort -V | tail -1 || true; fi; }
BT="${BUILD_TOOLS:-$(pinned "$SDK/build-tools" "$BUILD_TOOLS_VERSION")}"
JAR="${ANDROID_JAR:-$(pinned "$SDK/platforms" "$PLATFORM_VERSION")/android.jar}"

# Local, never-committed material (gitignored): Samsung APKs, tools, logs.
PRIVATE="$ROOT/private"
WSM_RE="$ROOT/re"                                    # reversing tools (wsm_libs uses wsm_trap.py with WSM_TRAP)
WSM_TRAP_PY="${WSM_TRAP_PY:-$ROOT/.venv/bin/python}"
# Samsung Accessory Service APK. Its libwsm2.so / libwsm2_jni.so are bundled into
# the app at build time; we cannot redistribute them. See README "Samsung libraries".
SAMSUNG_ACCESSORY_APK="${SAMSUNG_ACCESSORY_APK:-$PRIVATE/apk/com.samsung.accessory.apk}"
# Or just Samsung's WSM engine, libwsm2.so, the one file app users add (GET-SAMSUNG-LIBRARY.md).
# Enough for the emulator tests, which then use our open-source bridge (WSM_JNI=open, needs the NDK).
WSM_ENGINE="${WSM_ENGINE:-$PRIVATE/libwsm2.so}"

# Signing key for CI test builds (pull requests, main): committed and public on purpose, so test
# builds install over each other and keep the watch's pairing. Never for releases: the release
# workflow refuses an APK signed with it. Anyone can sign with it, so only use test builds you trust.
CI_TEST_KEYSTORE="$ROOT/app/ci-test.keystore" CI_TEST_KEY_ALIAS=ci-test CI_TEST_KEY_PASSWORD=watchbridge-ci-test
CI_TEST_CERT_SHA256=c387cc7ebdc37ea0b4f51adbcb25f9e7c3f097a8074654c992a077f617a0b802

# org.json for running the codec tests on a desktop JVM (android.jar only has stubs).
# ./doctor.sh --fix downloads the pinned version into private/tools/.
JSON_JAR_VERSION=20240303
JSON_JAR_SHA256=3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed
JSON_JAR="${JSON_JAR:-$(ls "$PRIVATE"/tools/json-*.jar 2>/dev/null | head -1 || true)}"
[ -n "$JSON_JAR" ] || JSON_JAR="$(find ~/.m2 /usr/share/java -name 'json-20*.jar' 2>/dev/null | sort | tail -1 || true)"   # missing dirs: not an error

need_samsung_apk() {
  [ -f "$SAMSUNG_ACCESSORY_APK" ] && return 0
  echo "Samsung Accessory Service APK not found at: $SAMSUNG_ACCESSORY_APK" >&2
  echo "See README.md, section 'Samsung libraries', or set SAMSUNG_ACCESSORY_APK." >&2
  return 1
}

# have_wsm_engine: true when Samsung's libwsm2.so is available, from the APK or on its own.
have_wsm_engine() { [ -f "$SAMSUNG_ACCESSORY_APK" ] || [ -f "$WSM_ENGINE" ]; }
need_wsm_engine() {
  have_wsm_engine && return 0
  echo "Samsung's libwsm2.so not found: put it at $WSM_ENGINE (GET-SAMSUNG-LIBRARY.md, option 3)," >&2
  echo "or the Samsung Accessory Service APK at $SAMSUNG_ACCESSORY_APK (README, 'Samsung libraries')." >&2
  return 1
}

# SHA-256 of Samsung WSM library builds that have been privacy-audited
# (re/wsm_audit.py; results in SAMSUNG-BLOB.md). Format: "<sha256> <file>".
# Samsung's APK signing certificate (SHA-256), and Accessory Service builds known
# to carry exactly the audited libraries (standalone, and embedded in the plugins).
SAMSUNG_CERT_SHA256=34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42
WSM_AUDITED_VERSIONS="3.1.96.61123, 3.1.96.41110"
WSM_AUDITED="
1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8 libwsm2.so
d2f95e2d85082150fbecaec87e35ca5656123445f5c99a7d62168aed1a6bd93a libwsm2_jni.so
"

# verify_wsm_libs <dir> <file>...
# Refuses library files whose hash is not in WSM_AUDITED unless WSM_ALLOW_UNAUDITED=1.
verify_wsm_libs() {
  local dir="$1" f h bad=0; shift
  for f in "$@"; do
    h="$(sha256sum "$dir/$f" | cut -d' ' -f1)"
    if printf '%s\n' "$WSM_AUDITED" | grep -qx "$h $f"; then
      echo "$f: audited build ($h)"
    else
      echo "$f: NOT an audited build ($h)" >&2; bad=1
    fi
  done
  [ "$bad" = 0 ] && return 0
  if [ "${WSM_ALLOW_UNAUDITED:-0}" = 1 ]; then
    echo "WSM_ALLOW_UNAUDITED=1: building anyway. Run re/wsm_audit.py on these libraries (see SAMSUNG-BLOB.md)." >&2
    return 0
  fi
  echo "Refusing to build with unaudited Samsung libraries. Audit them with re/wsm_audit.py" >&2
  echo "(see SAMSUNG-BLOB.md), or set WSM_ALLOW_UNAUDITED=1 to build anyway." >&2
  return 1
}

# Which Java<->native bridge to package:
#   WSM_JNI=samsung  Samsung's libwsm2_jni.so from the APK (default when the APK is there)
#   WSM_JNI=open     our app/wsm-jni/wsm_jni.c, compiled with the Android NDK (default otherwise)
# Either way libwsm2.so (the WSM engine) is Samsung's: from the APK, or $WSM_ENGINE.
WSM_JNI="${WSM_JNI:-$([ -f "$SAMSUNG_ACCESSORY_APK" ] && echo samsung || echo open)}"
# The NDK that builds our WSM bridge and loader (NDK_VERSION above).
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$(pinned "$SDK/ndk" "$NDK_VERSION")}}"

# wsm_open_bridge <dest dir> [<dir with Samsung's libwsm2.so>]
# Builds our libwsm2_jni.so (app/wsm-jni/wsm_jni.c) into <dest dir>. Without Samsung's library it
# links against a stub libwsm2.so (same soname, empty functions named after the WSM_* symbols the
# bridge uses; never shipped), so the APK needs no Samsung code: the user adds libwsm2.so later and
# it satisfies the bridge's dependency at runtime.
wsm_open_bridge() {
  local dest="$1" link="${2:-}" tb="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin" stub=""
  local cc="$tb/aarch64-linux-android26-clang"
  [ -x "$cc" ] || { echo "the open-source WSM bridge needs the Android NDK (sdkmanager \"ndk;$NDK_VERSION\", or set ANDROID_NDK_HOME)" >&2; return 1; }
  mkdir -p "$dest"
  if [ -z "$link" ]; then
    stub="$(mktemp -d)"; link="$stub"
    "$cc" -c -O2 -o "$stub/bridge.o" "$ROOT/app/wsm-jni/wsm_jni.c" || return 1
    "$tb/llvm-nm" -u "$stub/bridge.o" | awk '$2 ~ /^(is_)?WSM_/ { print "void " $2 "(void) {}" }' > "$stub/stub.c"
    [ -s "$stub/stub.c" ] || { echo "no WSM_* symbols found in wsm_jni.c" >&2; return 1; }
    "$cc" -shared -fPIC -Wl,-soname,libwsm2.so -o "$stub/libwsm2.so" "$stub/stub.c" || return 1
  fi
  "$cc" -shared -fPIC -O2 -Wall -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
    -Wl,-soname,libwsm2_jni.so -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
    -o "$dest/libwsm2_jni.so" "$ROOT/app/wsm-jni/wsm_jni.c" -L"$link" -lwsm2 -llog || return 1
  [ -n "$stub" ] && rm -rf "$stub"
  echo "libwsm2_jni.so: built from app/wsm-jni/wsm_jni.c (open source)$([ "$link" = "$dest" ] || echo ", linked against a stub: Samsung's libwsm2.so is added at runtime")"
}

# wsm_loader <dest dir>: our libwsm2_loader.so (app/wsm-jni/wsm_loader.c), which loads a user-added
# libwsm2.so from a file descriptor in the isolated WSM process. Needs the NDK.
wsm_loader() {
  local cc="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
  [ -x "$cc" ] || { echo "builds without Samsung's library need the Android NDK (sdkmanager \"ndk;$NDK_VERSION\", or set ANDROID_NDK_HOME)" >&2; return 1; }
  mkdir -p "$1"
  "$cc" -shared -fPIC -O2 -Wall -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
    -Wl,-soname,libwsm2_loader.so -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
    -o "$1/libwsm2_loader.so" "$ROOT/app/wsm-jni/wsm_loader.c" -ldl || return 1
  echo "libwsm2_loader.so: built from app/wsm-jni/wsm_loader.c (open source)"
}

# wsm_libs <dest dir>: put libwsm2.so and libwsm2_jni.so (per WSM_JNI) into <dest dir>.
# libwsm2.so comes from the APK, or from $WSM_ENGINE when there is no APK.
wsm_libs() {
  local dest="$1" tmp; tmp="$(mktemp -d)"
  need_wsm_engine || return 1
  mkdir -p "$dest" "$tmp/lib/arm64-v8a"
  case "$WSM_JNI" in
    samsung)
      need_samsung_apk || { echo "WSM_JNI=samsung takes Samsung's bridge from the APK; with only libwsm2.so use WSM_JNI=open" >&2; return 1; }
      unzip -qo "$SAMSUNG_ACCESSORY_APK" 'lib/arm64-v8a/libwsm2.so' 'lib/arm64-v8a/libwsm2_jni.so' -d "$tmp" || return 1
      verify_wsm_libs "$tmp/lib/arm64-v8a" libwsm2.so libwsm2_jni.so || return 1
      cp "$tmp/lib/arm64-v8a/libwsm2.so" "$tmp/lib/arm64-v8a/libwsm2_jni.so" "$dest/" ;;
    open)
      if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
        unzip -qo "$SAMSUNG_ACCESSORY_APK" 'lib/arm64-v8a/libwsm2.so' -d "$tmp" || return 1
      else
        cp "$WSM_ENGINE" "$tmp/lib/arm64-v8a/libwsm2.so" || return 1
      fi
      verify_wsm_libs "$tmp/lib/arm64-v8a" libwsm2.so || return 1
      cp "$tmp/lib/arm64-v8a/libwsm2.so" "$dest/"
      wsm_open_bridge "$dest" "$dest" || return 1 ;;
    *) echo "WSM_JNI must be 'samsung' or 'open' (got '$WSM_JNI')" >&2; return 1 ;;
  esac
  rm -rf "$tmp"
  if [ -n "${WSM_TRAP:-}" ]; then
    # Tests only (re/wsm-trap-test.sh): traps at the entry of the named functions, in this copy of
    # the audited library (checked above). Space-separated names, or @unreferenced (re/wsm_trap.py).
    # shellcheck disable=SC2086  # one argument per word
    "$WSM_TRAP_PY" -I "$WSM_RE/wsm_trap.py" "$dest/libwsm2.so" "$dest/libwsm2.so" $WSM_TRAP >&2 || return 1
  fi
}
