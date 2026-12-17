#!/usr/bin/env bash
# Run-time proof that functions of Samsung's libwsm2.so are never called: put a trap at their
# entry (re/wsm_trap.py, through WSM_TRAP in env.sh) and run everything that uses the library
# on the emulator. Any call, direct or through a computed pointer, crashes with the trapped
# function named in the crash report; the run then names it and fails.
#
#   re/wsm-trap-test.sh                          # the WSM daemon functions (default)
#   re/wsm-trap-test.sh WSM_encrypt WSM_decrypt  # any exported functions
#   re/wsm-trap-test.sh @unreferenced            # every export with no static call site
#                                                # (re/wsm_callsites.py)
#
# Steps:
#   1. control: trap WSM_Client_init, which every handshake calls; the WSM test must crash
#      there. Proves the traps fire on this device (under ARM translation they arrive as
#      SIGILL); without it a clean run would prove nothing.
#   2. the WSM crypto test (wsm-test: client and server roles, both protocol versions' calls)
#   3. the simulated watch with Samsung's bridge, then with ours (sim-test: every model's
#      handshake, re-authentication with stored keys, encryption both ways)
# The proof covers the paths those tests run (see docs/re/WSM-CALLSITES.md for what they cover).
# Needs: the emulator with ARM translation, Samsung's library (as the other WSM tests), and
# the Python tools (re/requirements.txt in .venv). Writes results to private/wsm-callsites/.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/env.sh"
OUT="$ROOT/private/wsm-callsites"; mkdir -p "$OUT"
TRAPS="${*:-is_WSM_connected WSM_connect_to_daemon WSM_disconnect_daemon}"
[ -x "$WSM_TRAP_PY" ] || { echo "needs the Python tools: python3 -m venv .venv && .venv/bin/pip install -r re/requirements.txt" >&2; exit 2; }
"$ADB" devices 2>/dev/null | >/dev/null grep -c "emulator-.*device" || { echo "no emulator attached (./test-emulator.sh start)" >&2; exit 2; }
need_wsm_engine || exit 2
LOG="$OUT/trap-run.log"; : > "$LOG"

# the trapped functions that fired (frame #00 at offset +0 of an export in libwsm2.so), each with
# its caller (frame #01: "file (function+offset)"), as "function<-caller"
fired() {
  "$ADB" logcat -b crash -d </dev/null | grep -E '#[0-9]+ pc ' | awk '
    function flush() { if (f != "") print f "<-" (v ? "Java, through JNI (the stack ends at the ARM translation trampoline)" : "?"); f = ""; v = 0 }
    / #00 pc / { flush(); if (match($0, /\/libwsm2\.so \([A-Za-z0-9_]+\+0\)/)) f = substr($0, RSTART + 13, RLENGTH - 16); next }
    f == "" { next }
    /libnative_bridge_vdso/ { v = 1; next }        # skip the trampoline, report the first real caller
    { c = $0; sub(/.* pc [0-9a-f]+ +/, "", c); sub(/ \(BuildId.*/, "", c); n = split(c, p, "/"); print f "<-" p[n]; f = ""; v = 0 }
    END { flush() }' | sort -u
}
run() {  # <label> <traps> <command...>: runs it, prints the outcome; sets FIRED and PASSED
  local label="$1" traps="$2"; shift 2
  "$ADB" logcat -b crash -c </dev/null
  echo "== $label (traps: $traps)" | tee -a "$LOG"
  local out; out="$(WSM_TRAP="$traps" "$@" 2>&1)"; echo "$out" >> "$LOG"
  FIRED="$(fired | paste -sd ';' -)"
  PASSED=0; <<<"$out" grep -qE "INTEGRATION TEST: PASS|SIM INTEGRATION: PASS" && PASSED=1
  echo "   test passed: $([ $PASSED = 1 ] && echo yes || echo no); traps fired: ${FIRED:-none}" | tee -a "$LOG"
}

run "control: WSM crypto test with WSM_Client_init trapped" "WSM_Client_init" bash "$ROOT/wsm-test/build.sh"
if [ $PASSED = 1 ]; then
  echo "CONTROL FAILED: the test passed with WSM_Client_init trapped, so traps don't fire on this device: no proof possible" | tee -a "$LOG"; exit 2
elif ! grep -q "WSM_Client_init<-" <<<"$FIRED"; then
  echo "CONTROL FAILED: the test failed without the trap firing (a build or test problem?): see ${LOG#"$ROOT"/}" | tee -a "$LOG"; exit 2
fi
echo "   control OK: a trapped function that is called stops the test and is named" | tee -a "$LOG"

bad=0
run "WSM crypto test" "$TRAPS" bash "$ROOT/wsm-test/build.sh"; [ $PASSED = 1 ] && [ -z "$FIRED" ] || bad=1
if [ -f "$SAMSUNG_ACCESSORY_APK" ]; then
  run "simulated watch, Samsung's bridge" "$TRAPS" env WSM_JNI=samsung bash "$ROOT/sim-test/build.sh"; [ $PASSED = 1 ] && [ -z "$FIRED" ] || bad=1
else echo "== simulated watch, Samsung's bridge: skipped (needs the Samsung APK)" | tee -a "$LOG"; fi
if [ -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" ]; then
  run "simulated watch, our bridge" "$TRAPS" env WSM_JNI=open bash "$ROOT/sim-test/build.sh"; [ $PASSED = 1 ] && [ -z "$FIRED" ] || bad=1
else echo "== simulated watch, our bridge: skipped (needs the NDK)" | tee -a "$LOG"; fi

lib="$(mktemp -d)"; WSM_TRAP='' wsm_libs "$lib" >/dev/null 2>&1
{ echo; echo "library: libwsm2.so $(sha256sum "$lib/libwsm2.so" | cut -d' ' -f1)"; echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"
  echo "device: $("$ADB" shell getprop ro.build.fingerprint </dev/null | tr -d '\r')"; } | tee -a "$LOG"
rm -rf "$lib"
if [ $bad = 0 ]; then echo "TRAP PROOF: PASS - none of the trapped functions was called (log: ${LOG#"$ROOT"/})"
else echo "TRAP PROOF: FAIL - a trapped function was called, or a test failed (log: ${LOG#"$ROOT"/})"; fi | tee -a "$LOG"
exit $bad
