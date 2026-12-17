#!/usr/bin/env bash
# Interactive capture of the TODO(capture) protocol details from a REAL Galaxy
# Watch 3, using the Android-17 emulator bridged to the watch's Bluetooth.
#
# It records three things while you exercise each feature:
#   - bridge.log      : raw Bluetooth/SAP (WSM auth handshake, authMode).
#   - logcat-*.log    : Samsung app logs per phase.
#   - appcipher.log   : PLAINTEXT service payloads (via Frida hook), if frida is
#                       available — this is what reveals each message's schema.
# Then run parse.py to turn the captures into a filled-in spec.
#
# Follow the on-screen steps; each one tells you exactly what to do on the WATCH
# and in the EMULATOR. Press Enter when a step says so.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
OUT="$HERE/out"; mkdir -p "$OUT"

say(){ printf '\n\033[1;36m%s\033[0m\n' "$*"; }
step(){ printf '\n\033[1;33m[STEP %s] %s\033[0m\n' "$1" "$2"; }
don(){ printf '   \033[32m-> %s\033[0m\n' "$*"; }
pause(){ read -rp $'\n   Press Enter when done... ' _; }

# ---- preflight ----
say "Preflight"
"$ADB" devices | >/dev/null grep -c "emulator-.*device" || {
  echo "No emulator. Start it first:  $ROOT/bt-to-emulator.sh   (bridges PC Bluetooth to the emulator)"; exit 1; }
for p in com.samsung.accessory com.samsung.android.app.watchmanager com.samsung.android.gearnplugin; do
  "$ADB" shell pm path "$p" >/dev/null 2>&1 || { echo "Missing $p in emulator — install from $PRIVATE/apk/"; exit 1; }
done
don "emulator up, Samsung apps installed"
FRIDA_BIN="$(command -v frida || echo "$ROOT/.venv/bin/frida")"
FRIDA=""; [ -x "$FRIDA_BIN" ] && "$ADB" shell 'ls /data/local/tmp/frida-server' >/dev/null 2>&1 && FRIDA=1
[ -n "$FRIDA" ] && don "frida available — will capture PLAINTEXT payloads" \
                 || echo "   (!) frida not set up — will capture transport+logcat only (no plaintext payloads)."

# enable verbose logging for the providers
for t in SAP SACallHandler PacketParser ForwardManager WearableManager SAFrameworkUtils SACapabilityManager NotificationListener; do
  "$ADB" shell setprop log.tag.$t VERBOSE 2>/dev/null
done

start_phase(){ # $1 = phase name
  PH="$1"
  "$ADB" logcat -c
  "$ADB" logcat -v time > "$OUT/logcat-$PH.log" 2>&1 &
  LOGCAT_PID=$!
  if [ -n "$FRIDA" ]; then
    "$ADB" shell "/data/local/tmp/frida-server &" >/dev/null 2>&1 &
    sleep 1
    ( "$FRIDA_BIN" -U -n com.samsung.accessory -l "$HERE/dump_appcipher.js" >> "$OUT/appcipher.log" 2>&1 & echo $! > "$OUT/.frida.pid" ) || true
  fi
}
end_phase(){ kill "$LOGCAT_PID" 2>/dev/null; [ -f "$OUT/.frida.pid" ] && kill "$(cat "$OUT/.frida.pid")" 2>/dev/null; rm -f "$OUT/.frida.pid"; }

say "=== Galaxy Watch 3 protocol capture (LAB WATCH ONLY) ==="
printf '\033[1;31mThis pairs the watch with the emulator. On a Galaxy watch that means a FACTORY RESET,\n'
printf 'and a reset watch cannot be set up again (Samsung servers are gone). For your own watch,\n'
printf 'use docs/capture/FIRST-SESSION.md instead.\033[0m\n'
read -r -p "Type LAB WATCH to continue: " ok
[ "$ok" = "LAB WATCH" ] || { echo "Stopped. Nothing was done."; exit 1; }
echo "You will pair your real watch with the emulator, then use each feature once."
echo "Everything is recorded to $OUT/. Nothing is sent anywhere."

# ---------------------------------------------------------------- PAIR + AUTH
step 1 "Put the watch in pairing mode"
don "On the WATCH: Settings -> (General ->) Reset is NOT needed if it's unpaired."
don "If it is paired to another phone, use 'Connect to new phone' (this resets it)."
don "Make sure the watch screen is ON and it is within ~1 m of this PC."
pause

step 2 "Start capturing and pair"
start_phase pair
don "In the EMULATOR: open Galaxy Wearable -> Start -> let it scan."
don "Pick your watch's entry WITHOUT 'LE'. Accept prompts on BOTH watch and emulator."
don "Wait until Galaxy Wearable shows the watch as connected."
pause
end_phase
don "Saved pair logs. (This captures the WSM handshake + authMode.)"

# ---------------------------------------------------------------- NOTIFICATIONS
step 3 "Capture a notification"
start_phase notification
don "On the EMULATOR phone: trigger a notification that mirrors to the watch."
don "Easiest: run in another terminal:"
echo "        $ADB shell cmd notification post -t 'CaptureTest' tag 'hello from capture'"
don "Watch the watch show it. Then dismiss it on the phone."
pause
end_phase

# ---------------------------------------------------------------- CALL
step 4 "Capture a call (optional)"
don "If your emulator has a phone line / you can place a test call, do it now so the"
don "watch shows the incoming-call screen; answer/reject FROM THE WATCH."
don "(Emulator: you can simulate an incoming call from Extended Controls -> Phone.)"
start_phase call
pause
end_phase

# ---------------------------------------------------------------- FIND PHONE
step 5 "Capture find-my-phone"
start_phase findphone
don "On the WATCH: use 'Find My Phone' to ring the emulator."
pause
end_phase

# ---------------------------------------------------------------- MEDIA (optional)
step 6 "Capture a media transfer (optional)"
start_phase media
don "From Galaxy Wearable, send a photo/track/voice memo to the watch, OR skip (Enter)."
pause
end_phase


# ---------------------------------------------------------------- HEALTH (optional)
step 7 "Capture a health sync (optional)"
start_phase health
don "On the WATCH: open Samsung Health and let it sync steps/heart-rate to the phone,"
don "OR in Galaxy Wearable open the health/steps card to pull data. Skip with Enter."
pause
end_phase

say "Capture complete. Files in $OUT/:"
ls -1 "$OUT" | sed 's/^/   /'
say "Now extract the protocol details:"
echo "   python3 $HERE/parse.py $OUT"
