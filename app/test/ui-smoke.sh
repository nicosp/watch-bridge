#!/usr/bin/env bash
# Opens the app's screens on the attached emulator and checks each shows what it should, without a
# watch: main screen, Watch faces, the install screen and dialog (a test watch face),
# Send a report, the camera screen (driven like the watch would, through DebugInject), notification
# forwarding (an INIT from the "watch", then a notification posted and removed on the phone), and ECG
# (consent gate, a recording from the "watch", its screen, export, withdrawal).
# Fails on any crash. Needs the app installed (run-all-tests.sh installs it in the step before).
#   app/test/ui-smoke.sh
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
. "$ROOT/env.sh"
PKG=io.github.nicosp.watchbridge
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
fails=0
pass() { echo "  PASS $1"; }
failm() { echo "  FAIL $1"; fails=1; }
adb_() { "$ADB" "$@" </dev/null; }

# ---- screen size: swipes scale with it (CI's default emulator is smaller than a phone) ----
read -r SW SH < <(adb_ shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')
SW=${SW:-1080}; SH=${SH:-2400}
CX=$((SW / 2)); YLO=$((SH * 3 / 10)); YHI=$((SH * 7 / 10)); YBOT=$((SH * 7 / 8))

# ---- uiautomator helpers ----
dump_raw() { adb_ shell uiautomator dump /sdcard/wb-ui.xml >/dev/null 2>&1; adb_ shell cat /sdcard/wb-ui.xml > "$WORK/ui.xml" 2>/dev/null; }
# dump the screen; a slow emulator (CI) can show "<app> isn't responding" over everything: wait it out
dump() {
  local _
  dump_raw
  for _ in 1 2 3; do
    grep -q "isn&apos;t responding\|isn't responding" "$WORK/ui.xml" || return 0
    echo "  (dismissing an \"isn't responding\" dialog: $(grep -oE 'text="[^"]*responding"' "$WORK/ui.xml" | head -1))"
    tap "Wait" || adb_ shell input keyevent KEYCODE_BACK; sleep 3; dump_raw
  done
}
# has <text regex>: some node's text matches (entities decoded)
has() { sed -e 's/&amp;/\&/g; s/&#10;/ /g; s/&quot;/"/g' "$WORK/ui.xml" | >/dev/null grep -cE "text=\"[^\"]*($1)"; }
# find <text regex> [tries]: dump, scrolling down, until the text shows
find_() {
  local _
  for _ in $(seq 1 "${2:-6}"); do
    dump; has "$1" && return 0
    adb_ shell input swipe $CX $YHI $CX $YLO 600; sleep 0.7   # slow drag (see top)
  done
  return 1
}
# tap <exact text>
tap() {
  local b
  b="$(grep -oE "text=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
  [ -n "$b" ] || return 1
  local x1 y1 x2 y2; IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"
  adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
}
# menu <item>: open the overflow menu and pick the item; retried, as slow emulators (CI) can miss the
# key while the screen is still starting
menu() {
  local i
  for i in 1 2 3 4; do
    adb_ shell input keyevent KEYCODE_MENU; sleep $((1 + i))
    dump; if tap "$1"; then sleep 3; return 0; fi
    adb_ shell input keyevent KEYCODE_BACK; sleep 1                     # close whatever opened instead...
    adb_ shell am start -n "$PKG/.app.MainActivity" >/dev/null; sleep 2  # ...and if nothing had, Back left the app
  done
  return 1
}
# action <description>: tap a title-bar icon by its description (e.g. the Settings gear); retried as menu
action() {
  local i b x1 y1 x2 y2
  for i in 1 2 3 4; do
    dump; b="$(grep -oE "content-desc=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
    if [ -n "$b" ]; then
      IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"
      adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 )); sleep 3; return 0
    fi
    sleep $((1 + i))
  done
  return 1
}
# what's on screen (for a failure message)
seen() { grep -oE 'text="[^"]+"' "$WORK/ui.xml" | cut -d'"' -f2 | head -12 | paste -sd '|' - | cut -c1-300; }
top() { local _; for _ in 1 2 3 4; do adb_ shell input swipe $CX $YLO $CX $YBOT 600; done; sleep 1.5; }   # a slow drag: a fast one can land as a tap on small screens
home() { adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null; sleep 2; top; }   # -S: a fresh start at the main screen
check() { if find_ "$2" "${3:-6}"; then pass "$1"; else failm "$1 (no \"$2\" on screen; it shows: $(seen))"; fi; }

adb_ shell pm path "$PKG" | >/dev/null grep -c package: || { echo "the app isn't installed"; exit 2; }
adb_ shell pm grant "$PKG" android.permission.CAMERA 2>/dev/null
adb_ shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
adb_ logcat -c -b crash 2>/dev/null; adb_ shell am force-stop "$PKG"
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces ''" >/dev/null 2>&1   # no saved face list left from earlier runs

# 1. main screen
home
check "main screen: the Watch section" 'Watch"'
check "main screen: Watch faces row, with its description" "Choose and arrange the faces on the watch"

# 1b. Settings (the gear in the title bar): the switches, grouped, off the main screen
home; action "Settings" || failm "Settings: the gear didn't open it (screen: $(seen))"
sleep 2
check "Settings: opens with the grouped switches" "Notifications and calls"
check "Settings: a switch has its description" "Phone notifications show on the watch"
check "Settings: the voice memo switch is there" "Copy voice memos to the phone automatically" 10
adb_ shell input keyevent KEYCODE_BACK; sleep 1
home
if find_ "Copy voice memos to the phone automatically" 3; then failm "main screen: still shows the settings switches"; else pass "main screen: no settings switches"; fi

# 2. Watch faces (no watch connected)
home; find_ 'Watch faces"' >/dev/null; tap "Watch faces"; sleep 2
check "Watch faces screen opens and says the watch isn't connected" "Connect the watch first"
# the last list the watch sent (seeded through DebugInject), read-only without the watch
FACES='<ClockList><item><AppName>Info Board</AppName><PackageName>com.samsung.watchface.info</PackageName><PreLoad>true</PreLoad></item><item><AppName>Tom Face</AppName><PackageName>org.example.tj</PackageName><PreLoad>false</PreLoad></item></ClockList>'
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces '$FACES' --es current com.samsung.watchface.info" >/dev/null; sleep 1
home; find_ 'Watch faces"' >/dev/null; tap "Watch faces"; sleep 2
check "Watch faces: the saved list shows while not connected" "last list the watch sent"
check "Watch faces: the face showing is marked" "Info Board.On the watch now"
find_ 'Tom Face"' 10 >/dev/null                                        # small screens: scroll it into view
b="$(grep -oE "text=\"Tom Face\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
if [ -n "$b" ]; then
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; X=$(( (x1 + x2) / 2 )); Y=$(( (y1 + y2) / 2 ))
  # touch and hold: separate down and up events timed on the device (a timed swipe can land as a
  # plain tap on a slow emulator), retried
  for _ in 1 2 3; do
    adb_ shell "input motionevent DOWN $X $Y; sleep 1.5; input motionevent UP $X $Y"; sleep 1.5
    dump; has "Remove from the watch" && break
  done
  check "Watch faces: touch and hold offers move and remove for an installed face" "Remove from the watch" 1
  check "Watch faces: ... and Move up (not Move down: it's last)" "Move up" 1
  if has "Move down"; then failm "Watch faces: Move down offered for the last face"; fi
  tap "Remove from the watch"; sleep 1.5; top                 # the status line is at the top
  check "Watch faces: nothing is removed without the watch" "Connect the watch first" 1
else failm "Watch faces: the saved face isn't listed"; fi
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces ''" >/dev/null

# 3. The install screen (main screen button; also opened for .tpk/.wgt files) with a test watch face
home; find_ "Install a watch app or face file" >/dev/null || failm "main screen: no install button"
adb_ shell am start -n "$PKG/.app.InstallActivity" >/dev/null; sleep 2
check "install screen: opens" "Choose a .tpk or .wgt file" 20
( cd "$WORK" && keytool -genkeypair -keystore k.p12 -storepass testpass -alias a -keyalg EC -groupname secp256r1 \
    -dname "CN=GEAR2 PROD Public Distributor" -validity 2 >/dev/null 2>&1 \
  && keytool -exportcert -keystore k.p12 -storepass testpass -alias a -file c.der >/dev/null 2>&1 \
  && printf '<widget xmlns="http://www.w3.org/ns/widgets" xmlns:tizen="http://tizen.org/ns/widgets" version="1.0.0"><tizen:application id="Wb.Face" package="WbTest" required_version="2.3.1"/><tizen:category name="http://tizen.org/category/wearable_clock"/><name>UI Test Face</name></widget>' > config.xml \
  && printf '<Signature><KeyInfo><X509Data><X509Certificate>%s</X509Certificate></X509Data></KeyInfo></Signature>' "$(base64 -w0 c.der)" > signature1.xml \
  && zip -q wb-ui-test-face.wgt config.xml signature1.xml )
adb_ push -q "$WORK/wb-ui-test-face.wgt" /sdcard/Download/wb-ui-test-face.wgt
adb_ shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/wb-ui-test-face.wgt >/dev/null 2>&1
find_ "Choose a .tpk or .wgt file" >/dev/null && tap "Choose a .tpk or .wgt file…"; sleep 3
picked=0
for _ in 1 2 3 4; do                                                   # the system file picker
  dump; if tap "wb-ui-test-face.wgt"; then picked=1; break; fi
  tap "Downloads" || tap "Download" || adb_ shell input keyevent KEYCODE_MENU; sleep 2
done
sleep 3
if [ $picked = 1 ]; then
  check "install dialog: reads the file (watch face, name, store signature)" "Watch face \(\.wgt\).*UI Test Face.*Galaxy Store signature" 2
  check "install dialog: no watch -> says so" "The watch isn't connected" 2
  dump; tap "Cancel"
else failm "install dialog: the file picker didn't offer the test file"; fi
adb_ shell rm -f /sdcard/Download/wb-ui-test-face.wgt

# 4. Send a report: builds the report and shows its preview
home; menu "Send a report…" || failm "Send a report: the menu didn't open it (screen: $(seen))"
sleep 3
check "Send a report: the report is built (its size shown, Share enabled)" "[0-9]+ KB\\." 3

# 5. Camera screen, as the watch drives it (DebugInject = the app's real router)
home
inj() { adb_ shell "am broadcast -n $PKG/.app.DebugInject --es profile /wearable/cameracontrol --es json '$1'" >/dev/null; }
adb_ logcat -c
inj '{"msgId":"notify-camera-controller-app-launched","value":"02:00:00:aa:bb:cc"}'; sleep 6
if adb_ shell dumpsys activity activities | awk '/topResumedActivity/ && !n++' | >/dev/null grep -c CameraActivity; then pass "camera screen opens for the watch"
else failm "camera screen didn't open"; fi
if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-camera-started"'; then pass "camera reports ready to the watch (on-camera-started)"
else
  # emulators without a camera report a failure instead: that path must not crash either
  if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-error"'; then pass "no camera on this emulator: reported as on-error (no crash)"; else failm "camera neither ready nor failed"; fi
fi
inj '{"msgId":"request-camera-terminate"}'; sleep 3
if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-camera-terminated"'; then pass "camera closes for the watch (on-camera-terminated)"; else failm "camera didn't report closing"; fi

# 6. Notification forwarding: the watch's INIT starts the session, then a new notification goes
#    out as a popup with its title and text, and its leaving the phone (snoozed) sends READ. With no
#    watch connected the forwarder logs a text-free summary of each packet (type, seq, id:length).
adb_ shell cmd notification allow_listener "$PKG/$PKG.app.PhoneNotificationListener"; sleep 3
adb_ logcat -c
adb_ shell am broadcast -n "$PKG/.app.DebugInject" --es profile /system/NotificationService \
  --es hex f60380100000000000000000001000000000 >/dev/null; sleep 3          # INIT: features 6, nothing unread
nlog() { adb_ logcat -d -s NotiForwarder:*; }
if nlog | >/dev/null grep -c "watch INIT: features"; then pass "notifications: the watch's INIT is read"; else failm "notifications: INIT not handled"; fi
TITLE="WB Title"; BODY="WB body text"                                   # 8 and 12 bytes
NTAG="wbtest$$"                                                         # unique: an earlier run's may still be snoozed
adb_ shell cmd notification post -t "'$TITLE'" "$NTAG" "'$BODY'" >/dev/null; sleep 3
fwd="$(nlog | grep -E -- "-> watch seq [0-9]+ [0-9]+\|com\.android\.shell\|[0-9]+\|$NTAG\|" | tail -1)"
seq="$(grep -oE 'seq [0-9]+' <<<"$fwd" | grep -oE '[0-9]+')"; key="$(sed -E 's/.*-> watch seq [0-9]+ ([^ ]+).*/\1/' <<<"$fwd")"
if [ -n "$seq" ] && grep -q "(popup)" <<<"$fwd"; then pass "notifications: a new one goes to the watch as a popup (seq $seq)"
else failm "notifications: the posted notification wasn't forwarded as a popup"; fi
if [ -n "$seq" ] && nlog | grep -E "\(no watch connected\) v2 type 0 seq $seq attrs" | tail -1 | >/dev/null grep -cE " 0:17 .* 26:8 27:12 "; then
  pass "notifications: its packet carries the app, title and text (0:17 26:8 27:12)"
else failm "notifications: packet attributes wrong: $(nlog | grep -E "v2 type 0 seq ${seq:-x} " | tail -1)"; fi
[ -n "$key" ] && adb_ shell "cmd notification snooze --for 60000 '$key'" >/dev/null; sleep 3   # no 'cancel' subcommand
if [ -n "$seq" ] && nlog | >/dev/null grep -cE "\(no watch connected\) v2 type 2 seq $seq "; then pass "notifications: gone from the phone -> READ to the watch"
else failm "notifications: no READ after dismissing"; fi
adb_ shell cmd notification disallow_listener "$PKG/$PKG.app.PhoneNotificationListener"

# 7. ECG (services/ecg/ECG.md): off by default, consent gate, a recording "from the watch", withdrawal
ecg() { adb_ shell "am broadcast -n $PKG/.app.DebugInject $1" >/dev/null; sleep 2; }
ecg "--es ecg_reset 1"
home; find_ 'ECG recordings"' >/dev/null; tap "ECG recordings"; sleep 2
check "ECG: off by default, with the not-a-medical-device notice" "not a medical device" 2
check "ECG: no recordings" "No recordings\." 3
dump; if has "Withdraw consent"; then failm "ECG: Withdraw consent offered before any consent"; else pass "ECG: no Withdraw consent before consent"; fi
adb_ logcat -c; ecg "--es ecg ui-before"
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "ECG is off; message ignored"; then pass "ECG: a recording before consent is ignored"; else failm "ECG: a recording before consent wasn't ignored"; fi
top; dump; tap "Receive ECG recordings from the watch"; sleep 2
check "ECG: turning it on opens the terms first" "Before you turn on ECG" 2
if find_ "I have read and accept these terms" 12; then tap "I have read and accept these terms"; sleep 1; fi
if find_ "Accept and turn on ECG" 4; then tap "Accept and turn on ECG"; sleep 2; fi
check "ECG: accepted -> on, Withdraw consent offered" "Withdraw consent" 6
adb_ logcat -c; ecg "--es ecg ui-1 --ei classification 2"
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "1 new, saved true"; then pass "ECG: a recording after consent is stored"; else failm "ECG: the recording wasn't stored"; fi
home; find_ 'ECG recordings"' >/dev/null; tap "ECG recordings"; sleep 2
check "ECG: the recording is listed with the watch's result" "AFib · 72 bpm" 4
dump; b="$(grep -oE "text=\"[^\"]*AFib · 72 bpm\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
if [ -n "$b" ]; then
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 )); sleep 3
  check "ECG recording: the watch's result and heart rate" "Watch's result: AFib" 2
  check "ECG recording: the waveform on ECG paper" "25 mm/s, 10 mm/mV" 4
else failm "ECG: couldn't open the recording"; fi
adb_ logcat -c; ecg "--es ecg_export ui-1"
if adb_ logcat -d -s WBInject:* | >/dev/null grep -cE "ecg export: pdf [0-9]{4,} bytes starts %PDF-, csv 1[0-9]{4} lines"; then pass "ECG: PDF and CSV export"
else failm "ECG: export ($(adb_ logcat -d -s WBInject:* | grep 'ecg export' | tail -1))"; fi
home; find_ 'ECG recordings"' >/dev/null; tap "ECG recordings"; sleep 2
if find_ "Withdraw consent" 6; then tap "Withdraw consent"; sleep 1.5; dump; tap "Withdraw consent"; sleep 2; fi
adb_ logcat -c; ecg "--es ecg ui-after"
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "ECG is off; message ignored"; then pass "ECG: withdrawn -> recordings ignored again"; else failm "ECG: still receiving after withdrawal"; fi
ecg "--es ecg_reset 1"

# no crash anywhere
crash="$(adb_ logcat -d -b crash | grep -A12 "Process: $PKG" | head -14)"
if [ -n "$crash" ]; then echo "$crash"; failm "the app crashed"; else pass "no crash on any screen"; fi
adb_ shell am force-stop "$PKG"

[ $fails = 0 ] && echo "UI SMOKE: PASS" || echo "UI SMOKE: FAIL"
exit $fails
