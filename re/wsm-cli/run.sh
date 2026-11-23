#!/usr/bin/env bash
# Copy wsmcli and libwsm2.so to the attached arm64 phone or emulator and run it.
#
#   re/wsm-cli/run.sh handshake -n 5
#   re/wsm-cli/run.sh encrypt -t 'hello'
#   re/wsm-cli/run.sh layout
#
# Uses /data/local/tmp/wsmcli on the device. Set ANDROID_SERIAL to pick a device.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../../env.sh"
B="$HERE/build"
[ -x "$B/wsmcli" ] || "$HERE/build.sh" >&2
D=/data/local/tmp/wsmcli
"$ADB" shell mkdir -p "$D" >/dev/null
"$ADB" push -q "$B/wsmcli" "$B/libwsm2.so" "$D/" >/dev/null
# Quote each argument for the device shell.
args=""; for a in "$@"; do args+=" '${a//\'/\'\\\'\'}'"; done
"$ADB" shell "cd $D && chmod 755 wsmcli && LD_LIBRARY_PATH=$D ./wsmcli$args"
