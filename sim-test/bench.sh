#!/usr/bin/env bash
# How much the isolated WSM process costs compared with loading Samsung's library in the app's own
# process: start-up, handshake, per-message encrypt/decrypt (64 B, 1 KB, 4 KB) and memory.
# Needs a running emulator (./test-emulator.sh start) and Samsung's libwsm2.so (the APK, or just the file), like sim-test/build.sh.
# On an x86_64 emulator the ARM library runs through translation: compare the two columns, and
# expect a real arm64 phone to be faster in both.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
PKG=io.github.nicosp.watchbridge.simtest
SIM_WSM=library SIM_BUILD_ONLY=1 bash "$HERE/build.sh" | tail -1 || exit 1

pss() {  # <pid>: "PSS / private dirty" in MB from dumpsys meminfo
  "$ADB" shell dumpsys meminfo "$1" | awk '/TOTAL PSS:/ { pss=$3 } /TOTAL PRIVATE DIRTY:/ { pd=$4 }
    /^ *TOTAL +[0-9]/ && !pss { pss=$2; pd=$3 } END { printf "PSS %.1f MB, private dirty %.1f MB", pss/1024, pd/1024 }'
}

wsm_pid() {  # isolated processes are named <pkg>:wsm:<service class>
  "$ADB" shell ps -A -o PID,NAME | awk -v p="$PKG:wsm" 'index($2, p) == 1 { print $1; exit }' | tr -d '\r'
}

"$ADB" shell am force-stop "$PKG"; "$ADB" logcat -c
"$ADB" shell am start -n "$PKG/.PhoneActivity" -e mode bench >/dev/null
declare -A seen=()
for _ in $(seq 1 240); do
  LOG="$("$ADB" logcat -d -s WBBENCH:*)"
  for m in BENCH_MEM_A BENCH_MEM_B BENCH_MEM_C; do
    [ -n "${seen[$m]:-}" ] && continue
    line="$(<<<"$LOG" grep -m1 "$m")" || continue
    seen[$m]=1; sleep 1.5
    pid="$(echo "$line" | grep -oE 'pid=[0-9]+' | cut -d= -f2)"
    echo "MEM $m: app process: $(pss "$pid")"
    if [ "$m" = BENCH_MEM_C ]; then
      wpid="$(wsm_pid)"
      [ -n "$wpid" ] && echo "MEM $m: isolated WSM process: $(pss "$wpid")" || echo "MEM $m: isolated WSM process not found"
    fi
  done
  <<<"$LOG" grep -qE 'BENCH_DONE|BENCH FAIL' && break
  sleep 0.5
done
echo "$LOG" | sed -E 's/^.* WBBENCH *: //' | grep -v '^-----'
sleep 3
echo "after the session closed, isolated process: $([ -n "$(wsm_pid)" ] && echo "still running" || echo "gone (library unloaded)")"
<<<"$LOG" grep -q BENCH_DONE
