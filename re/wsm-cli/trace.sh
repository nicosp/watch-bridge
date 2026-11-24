#!/usr/bin/env bash
# Run wsmcli with tracing (trace.c) on the attached device and fetch the logs: every crypto call
# libwsm2.so's WSM code makes, with inputs and outputs, one file per process (phone and watch side).
#
#   re/wsm-cli/trace.sh handshake                 # -> private/wsm-trace/<time>/trace.<pid>
#   SEED=1 re/wsm-cli/trace.sh encrypt -t hello   # deterministic random bytes: repeatable runs
#   ALL=1 re/wsm-cli/trace.sh handshake           # also BoringSSL's calls to itself (large)
#
# The logs hold the keys of these test sessions (made up on the spot, nothing real): they go to
# private/, which stays out of the repository.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../../env.sh"
B="$HERE/build"
[ -x "$B/wsmcli-trace" ] || "$HERE/build.sh" >&2
D=/data/local/tmp/wsmcli
OUT="$ROOT/private/wsm-trace/$(date +%Y%m%d-%H%M%S)-$$"; mkdir -p "$OUT"   # $$: runs in the same second get their own folders
"$ADB" shell "mkdir -p $D && rm -f $D/trace.*" >/dev/null
"$ADB" push -q "$B/wsmcli-trace" "$B/libwsm2.so" "$D/" >/dev/null
args=""; for a in "$@"; do args+=" '${a//\'/\'\\\'\'}'"; done
envs="WSMTRACE=$D/trace${SEED:+ WSMTRACE_SEED=$SEED}${ALL:+ WSMTRACE_ALL=1}"
"$ADB" shell "cd $D && chmod 755 wsmcli-trace && $envs LD_LIBRARY_PATH=$D ./wsmcli-trace$args" | tee "$OUT/output.txt"
for f in $("$ADB" shell "ls $D/trace.* 2>/dev/null" | tr -d '\r'); do "$ADB" pull -q "$f" "$OUT/" >/dev/null; done
echo "traces: ${OUT#"$ROOT"/}/ ($(cat "$OUT"/trace.* 2>/dev/null | wc -l) calls)"
