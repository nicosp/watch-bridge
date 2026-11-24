#!/usr/bin/env bash
# Build wsmcli for arm64 Android with the NDK, linked against Samsung's libwsm2.so
# from your Accessory Service APK (refused unless it is the audited build).
#
#   re/wsm-cli/build.sh      # -> re/wsm-cli/build/{wsmcli,libwsm2.so} (gitignored)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../../env.sh"
need_samsung_apk
CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
[ -x "$CC" ] || { echo "needs the Android NDK: sdkmanager \"ndk;$NDK_VERSION\", or set ANDROID_NDK_HOME" >&2; exit 1; }
B="$HERE/build"; tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
mkdir -p "$B"
unzip -qo "$SAMSUNG_ACCESSORY_APK" 'lib/arm64-v8a/libwsm2.so' -d "$tmp"
verify_wsm_libs "$tmp/lib/arm64-v8a" libwsm2.so
cp "$tmp/lib/arm64-v8a/libwsm2.so" "$B/"
"$CC" -O2 -Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
  -I "$ROOT/app/wsm-jni" -o "$B/wsmcli" "$HERE/wsmcli.c" \
  -L "$B" -lwsm2 -Wl,-rpath,'$ORIGIN' -Wl,--allow-shlib-undefined -Wl,-z,max-page-size=16384
# wsmcli-trace: the same tool, plus trace.c: logs the crypto calls libwsm2.so makes (README, "Tracing")
"$CC" -O2 -Wall -Wextra -Werror -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
  -I "$ROOT/app/wsm-jni" -o "$B/wsmcli-trace" "$HERE/wsmcli.c" "$HERE/trace.c" \
  -L "$B" -lwsm2 -ldl -Wl,--export-dynamic -Wl,-rpath,'$ORIGIN' -Wl,--allow-shlib-undefined -Wl,-z,max-page-size=16384
echo "built $B/wsmcli and $B/wsmcli-trace (run them with re/wsm-cli/run.sh, re/wsm-cli/trace.sh)"
