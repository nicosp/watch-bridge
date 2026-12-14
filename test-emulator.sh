#!/usr/bin/env bash
# Start or stop the test emulator used by the device tests in run-all-tests.sh.
#
#   ./test-emulator.sh start     # boot headless, wait until Android is up
#   ./test-emulator.sh stop      # shut it down cleanly
#   ./test-emulator.sh status
#
# Settings (environment): AVD (default watch3test), EMU_MEMORY in MB (default
# 3072), EMU_BOOT_TIMEOUT in seconds (default 300). Creating the AVD: README,
# "Test emulator".
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
AVD="${AVD:-watch3test}"
EMU="$SDK/emulator/emulator"
LOG="$PRIVATE/logs/emulator.log"

running() { [ -x "$ADB" ] && "$ADB" devices 2>/dev/null | >/dev/null grep -c "^emulator-[0-9]*[[:space:]]*device"; }
booted()  { [ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }

case "${1:-}" in
  start)
    if running && booted; then echo "An emulator is already running and booted."; exit 0; fi
    [ -x "$EMU" ] || { echo "No emulator at $EMU: sdkmanager emulator (DEVELOPMENT.md, 'Test emulator')" >&2; exit 1; }
    "$EMU" -list-avds 2>/dev/null | >/dev/null grep -cx "$AVD" || { echo "No AVD named $AVD: see DEVELOPMENT.md, 'Test emulator'" >&2; exit 1; }
    mkdir -p "$(dirname "$LOG")"
    echo "Starting $AVD (headless, ${EMU_MEMORY:-3072} MB RAM; log: ${LOG#"$ROOT"/})..."
    "$EMU" -avd "$AVD" -no-window -no-audio -no-boot-anim -no-snapshot-save -memory "${EMU_MEMORY:-3072}" > "$LOG" 2>&1 &
    pid=$!
    end=$((SECONDS + ${EMU_BOOT_TIMEOUT:-300}))
    while [ $SECONDS -lt $end ]; do
      if ! kill -0 "$pid" 2>/dev/null; then
        echo "The emulator exited during startup:" >&2
        grep -E 'FATAL|ERROR|Error' "$LOG" | tail -5 >&2
        grep -q 'disk space' "$LOG" && echo "Free some disk space (./doctor.sh shows how much is free)." >&2
        exit 1
      fi
      if booted; then echo "Booted after ${SECONDS}s. Run ./run-all-tests.sh, then ./test-emulator.sh stop."; exit 0; fi
      sleep 3
    done
    echo "Not booted after ${EMU_BOOT_TIMEOUT:-300}s; still starting in the background (log: $LOG)." >&2
    exit 1 ;;
  stop)
    running || { echo "No emulator running."; exit 0; }
    "$ADB" emu kill >/dev/null 2>&1
    for _ in $(seq 1 30); do running || { echo "Stopped."; exit 0; }; sleep 1; done
    echo "The emulator didn't stop within 30 s." >&2; exit 1 ;;
  status)
    if running; then booted && echo "running, booted" || echo "running, still booting"; else echo "not running"; fi ;;
  *)
    sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
