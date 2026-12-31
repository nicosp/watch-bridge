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
# the first failure keeps the screen and the log (CI uploads sim-test/out of a failing run)
failm() {
  echo "  FAIL $1"
  [ $fails = 0 ] && keep failure
  fails=1
}
note() { echo "  NOTE $1"; }                                             # run-all-tests.sh shows these too
OUT="$ROOT/sim-test/out/ui-smoke"; rm -rf "$OUT"
keep() {                                                                 # keep <name>
  mkdir -p "$OUT"; cp "$WORK/ui.xml" "$OUT/$1.xml" 2>/dev/null
  adb_ exec-out screencap -p > "$OUT/$1.png" 2>/dev/null
  adb_ logcat -d -v time > "$OUT/$1.log" 2>/dev/null
}
adb_() { "$ADB" "$@" </dev/null; }

# ---- screen size: swipes scale with it (CI's default emulator is smaller than a phone) ----
read -r SW SH < <(adb_ shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')
SW=${SW:-1080}; SH=${SH:-2400}
CX=$((SW / 2)); YLO=$((SH * 3 / 10)); YHI=$((SH * 7 / 10)); YBOT=$((SH * 7 / 8))

# ---- uiautomator helpers ----
# A dump can fail (a screen that isn't still yet, a window just opening): the old file is removed
# first, or the screen before it would pass for the current one.
dump_raw() {
  local _ said=""
  for _ in 1 2 3; do
    said="$(adb_ shell 'rm -f /sdcard/wb-ui.xml; uiautomator dump /sdcard/wb-ui.xml' 2>&1 | tr -d '\r' | tail -1)"
    if adb_ shell cat /sdcard/wb-ui.xml > "$WORK/ui.xml" 2>/dev/null && [ -s "$WORK/ui.xml" ]; then return 0; fi
    sleep 0.5
  done
  : > "$WORK/ui.xml"; note "couldn't read the screen: $said"
}
# dump the screen; a slow emulator (CI) can show "<app> isn't responding" over everything: wait it out
dump() {
  local _
  dump_raw
  for _ in 1 2 3; do
    grep -q "isn&apos;t responding\|isn't responding" "$WORK/ui.xml" || return 0
    note "dismissing an \"isn't responding\" dialog: $(grep -oE 'text="[^"]*responding"' "$WORK/ui.xml" | head -1)"
    tap "Wait" || adb_ shell input keyevent KEYCODE_BACK; sleep 3; dump_raw
  done
}
# has <text regex>: some node's text matches (entities decoded)
has() { sed -e 's/&amp;/\&/g; s/&#10;/ /g; s/&quot;/"/g' "$WORK/ui.xml" | >/dev/null grep -cE "text=\"[^\"]*($1)"; }
# No fixed waits for the app: every step waits for what it expects to see, up to a limit far above
# what a slow emulator (CI) needs, so timing decides only how fast the test runs, not whether it passes.
LIMIT=${UI_WAIT_LIMIT:-20}
# waitfor <text regex> [seconds]: dump until the text shows
waitfor() {
  local end=$((SECONDS + ${2:-$LIMIT}))
  while :; do dump; has "$1" && return 0; [ $SECONDS -ge $end ] && return 1; sleep 0.5; done
}
# waitgone <text regex> [seconds]: dump until the text is gone
waitgone() {
  local end=$((SECONDS + ${2:-$LIMIT}))
  while :; do dump; has "$1" || return 0; [ $SECONDS -ge $end ] && return 1; sleep 0.5; done
}
# logwait <logcat tag> <regex> [seconds]: until the app's log has a matching line
logwait() {
  local end=$((SECONDS + ${3:-$LIMIT}))
  while :; do adb_ logcat -d -s "$1:*" | >/dev/null grep -cE -- "$2" && return 0; [ $SECONDS -ge $end ] && return 1; sleep 0.5; done
}
# find <text regex> [scrolls]: wait for the text, then scroll down a step at a time until it shows
find_() {
  local _
  waitfor "$1" 5 && return 0
  for _ in $(seq 1 "${2:-6}"); do
    adb_ shell input swipe $CX $YHI $CX $YLO 600   # slow drag (see top)
    waitfor "$1" 2 && return 0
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
# tapdesc <description>: tap a node by its content description (title-bar icons); 1 if not on screen
tapdesc() {
  local b x1 y1 x2 y2
  b="$(grep -oE "content-desc=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
  [ -n "$b" ] || return 1
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"
  adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
}
hasdesc() { >/dev/null grep -c "content-desc=\"$1\"" "$WORK/ui.xml"; }
# menu <item> <then>: open the overflow menu (its ⋮ button, else the menu key), pick the item, and
# wait until <then> shows; each step waits for the screen, and the whole is tried again if a tap was lost
menu() {
  local _
  for _ in 1 2 3; do
    waitfor 'Watch"' || true
    if hasdesc "More options"; then tapdesc "More options"; else adb_ shell input keyevent KEYCODE_MENU; fi
    if waitfor "$1" 8 && tap "$1" && waitfor "$2"; then return 0; fi
    adb_ shell input keyevent KEYCODE_BACK                             # close whatever opened instead...
    adb_ shell am start -n "$PKG/.app.MainActivity" >/dev/null          # ...and if nothing had, Back left the app
  done
  return 1
}
# action <description> <then>: tap a title-bar icon by its description (e.g. the Settings gear) and
# wait until <then> shows; tried again if the tap was lost
action() {
  local _
  for _ in 1 2 3; do
    local end=$((SECONDS + LIMIT))
    until dump; hasdesc "$1"; do [ $SECONDS -ge $end ] && return 1; sleep 0.5; done
    tapdesc "$1" && waitfor "$2" && return 0
  done
  return 1
}
# open_row <row title> <then>: from the main screen, tap a row and wait for its screen
open_row() {
  local _
  for _ in 1 2 3; do
    home; find_ "$1\"" >/dev/null && tap "$1" && waitfor "$2" && return 0
  done
  return 1
}
# what's on screen (for a failure message)
seen() { grep -oE 'text="[^"]+"' "$WORK/ui.xml" | cut -d'"' -f2 | head -12 | paste -sd '|' - | cut -c1-300; }
top() { local _; for _ in 1 2 3 4; do adb_ shell input swipe $CX $YLO $CX $YBOT 600; done; }   # a slow drag: a fast one can land as a tap on small screens
home() { adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null; waitfor 'Watch"' || true; top; }   # -S: a fresh start at the main screen
check() { if find_ "$2" "${3:-6}"; then pass "$1"; else failm "$1 (no \"$2\" on screen; it shows: $(seen))"; fi; }

adb_ shell pm path "$PKG" | >/dev/null grep -c package: || { echo "the app isn't installed"; exit 2; }
adb_ shell pm grant "$PKG" android.permission.CAMERA 2>/dev/null
adb_ shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
# the system file picker stays on top of the app when a step (or an earlier run) didn't finish with it
closepicker() { local p; for p in com.android.documentsui com.google.android.documentsui; do adb_ shell am force-stop $p; done; }
closepicker
adb_ logcat -c -b crash 2>/dev/null; adb_ shell am force-stop "$PKG"
adb_ logcat -c; adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces ''" >/dev/null 2>&1   # no saved face list left from earlier runs
logwait WBInject "faces cleared" || true

# 0. without a watch the main screen shows only setup (skipped where this emulator has one set up)
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es all_rows 0" >/dev/null; logwait WBInject "all rows false" || true
adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null
if waitfor "No watch set up yet" 8; then
  check "main screen, no watch: says what comes later" "appear here once a watch is set up" 1
  if has 'Watch faces"'; then failm "main screen, no watch: shows rows that need a watch"; else pass "main screen, no watch: no rows that need a watch"; fi
else echo "  SKIP main screen without a watch (one is set up on this emulator)"; fi
# 0b. forgetting the only watch: the service stops, and the main screen offers setup again
adb_ shell pm grant "$PKG" android.permission.BLUETOOTH_CONNECT 2>/dev/null   # Android runs the service only with it
serving() { adb_ shell dumpsys activity services "$PKG" | >/dev/null grep -c 'ServiceRecord{.*app\.WatchService'; }
if has "No watch set up yet"; then
  adb_ shell "am broadcast -n $PKG/.app.DebugInject --es remember_watch 02:00:00:00:00:01" >/dev/null; logwait WBInject "watch remembered" || true
  adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null
  end=$((SECONDS + LIMIT)); until serving || [ $SECONDS -ge $end ]; do sleep 0.5; done
  if serving; then pass "a watch is set up: the connection service runs"; else failm "a watch is set up: the connection service isn't running"; fi
  menu "Watches" "Watches this phone knows" || failm "Watches: the menu didn't open it (screen: $(seen))"
  check "Watches: the watch in use is listed" "In use" 1
  tap "Forget"; check "Watches: forgetting the watch in use says what happens" "disconnects from this watch" 1
  adb_ logcat -c
  tap "Forget" || tap "FORGET"                                         # the dialog covers the row's own button
  if waitfor "No watch set up yet"; then pass "Watches: forgotten, the main screen offers setup"; else failm "Watches: after forgetting it shows: $(seen)"; fi
  end=$((SECONDS + LIMIT)); while serving && [ $SECONDS -lt $end ]; do sleep 0.5; done
  if serving; then failm "no watch left: the connection service still runs"; else pass "no watch left: the connection service stopped"; fi
  if logwait ContactsBridge "watch forgotten: [1-9][0-9]* unsent"; then pass "Watches: contacts the forgotten watch never got are deleted"
  else failm "Watches: unsent contacts were kept for the forgotten watch"; fi
fi
# the rest needs every row, with or without a watch
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es all_rows 1" >/dev/null; logwait WBInject "all rows true" || true

# 1. main screen
home
check "main screen: the Watch section" 'Watch"'
check "main screen: Watch faces row, with its description" "Choose and arrange the faces on the watch"

# 1b. Settings (the gear in the title bar): the switches, grouped, off the main screen
home; action "Settings" "Notifications and calls" || failm "Settings: the gear didn't open it (screen: $(seen))"
check "Settings: opens with the grouped switches" "Notifications and calls"
check "Settings: a switch has its description" "Phone notifications show on the watch"
check "Settings: the voice memo switch is there" "Copy voice memos to the phone automatically" 10
adb_ shell input keyevent KEYCODE_BACK
home
if find_ "Copy voice memos to the phone automatically" 3; then failm "main screen: still shows the settings switches"; else pass "main screen: no settings switches"; fi

# 2. Watch faces (no watch connected)
open_row "Watch faces" "faces installed on your watch" || failm "Watch faces: the row didn't open it (screen: $(seen))"
check "Watch faces screen opens and says the watch isn't connected" "Connect the watch first"
# the last list the watch sent (seeded through DebugInject), read-only without the watch
FACES='<ClockList><item><AppName>Info Board</AppName><PackageName>com.samsung.watchface.info</PackageName><PreLoad>true</PreLoad></item><item><AppName>Tom Face</AppName><PackageName>org.example.tj</PackageName><PreLoad>false</PreLoad></item></ClockList>'
adb_ logcat -c
adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces '$FACES' --es current com.samsung.watchface.info" >/dev/null
logwait WBInject "faces saved" || true                               # logged once the list is written: home below restarts the app
open_row "Watch faces" "last list the watch sent" || failm "Watch faces: the saved list didn't show (screen: $(seen))"
check "Watch faces: the saved list shows while not connected" "last list the watch sent"
check "Watch faces: the face showing is marked" "Info Board.On the watch now"
faceat() {                                                             # the face's centre, read from a fresh dump
  local b x1 y1 x2 y2
  b="$(grep -oE "text=\"Tom Face\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
  [ -n "$b" ] || return 1
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; X=$(( (x1 + x2) / 2 )); Y=$(( (y1 + y2) / 2 ))
}
if find_ 'Tom Face"' 10 && faceat; then                               # small screens: scroll it into view
  # touch and hold: separate down and up events timed on the device (a timed swipe can land as a
  # plain tap on a slow emulator), and every other try a timed swipe that stays in place, as on CI
  # all tries of one kind have failed in the same run; the position is read again before each try,
  # as the list can still move while the screen settles
  for try in 1 2 3 4; do
    case $try in
      1|3) adb_ shell "input motionevent DOWN $X $Y; sleep 1.5; input motionevent UP $X $Y" ;;
      *)   adb_ shell input swipe $X $Y $X $Y 1500 ;;
    esac
    waitfor "Remove from the watch" 8 && break
    note "touch and hold, try $try at $X,$Y: no menu; $(adb_ shell dumpsys window | grep -m1 -o 'mCurrentFocus=.*' | tr -d '\r'); it shows: $(seen)"
    [ "$try" = 1 ] && keep touch-and-hold
    adb_ shell input keyevent KEYCODE_BACK                             # whatever opened instead
    # with nothing open, Back left this screen: open it again
    waitfor 'Tom Face"' 5 || open_row "Watch faces" "last list the watch sent" || true
    find_ 'Tom Face"' 10 && faceat || break
  done
  check "Watch faces: touch and hold offers move and remove for an installed face" "Remove from the watch" 1
  check "Watch faces: ... and Move up (not Move down: it's last)" "Move up" 1
  if has "Move down"; then failm "Watch faces: Move down offered for the last face"; fi
  tap "Remove from the watch"; waitgone "Remove from the watch" || true; top   # the status line is at the top
  check "Watch faces: nothing is removed without the watch" "Connect the watch first" 1
else failm "Watch faces: the saved face isn't listed"; fi
adb_ logcat -c; adb_ shell "am broadcast -n $PKG/.app.DebugInject --es faces ''" >/dev/null
logwait WBInject "faces cleared" || true

# 3. The install screen (main screen button; also opened for .tpk/.wgt files) with a test watch face
home; find_ "Install a watch app or face file" >/dev/null || failm "main screen: no install button"
adb_ shell am start -n "$PKG/.app.InstallActivity" >/dev/null
check "install screen: opens" "Choose a .tpk or .wgt file" 20
( cd "$WORK" && keytool -genkeypair -keystore k.p12 -storepass testpass -alias a -keyalg EC -groupname secp256r1 \
    -dname "CN=GEAR2 PROD Public Distributor" -validity 2 >/dev/null 2>&1 \
  && keytool -exportcert -keystore k.p12 -storepass testpass -alias a -file c.der >/dev/null 2>&1 \
  && printf '<widget xmlns="http://www.w3.org/ns/widgets" xmlns:tizen="http://tizen.org/ns/widgets" version="1.0.0"><tizen:application id="Wb.Face" package="WbTest" required_version="2.3.1"/><tizen:category name="http://tizen.org/category/wearable_clock"/><name>UI Test Face</name></widget>' > config.xml \
  && printf '<Signature><KeyInfo><X509Data><X509Certificate>%s</X509Certificate></X509Data></KeyInfo></Signature>' "$(base64 -w0 c.der)" > signature1.xml \
  && zip -q wb-ui-test-face.wgt config.xml signature1.xml )
adb_ push -q "$WORK/wb-ui-test-face.wgt" /sdcard/Download/wb-ui-test-face.wgt
adb_ shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/wb-ui-test-face.wgt >/dev/null 2>&1
find_ "Choose a .tpk or .wgt file" >/dev/null && tap "Choose a .tpk or .wgt file…"
picked=0
for _ in 1 2 3 4 5 6; do                                               # the system file picker
  if waitfor "wb-ui-test-face.wgt" && tap "wb-ui-test-face.wgt"; then picked=1; break; fi
  # an open menu hides the list from the dump: close it again when it has nothing for us
  if ! tap "Downloads" && ! tap "Download"; then
    if has "Show hidden files"; then adb_ shell input keyevent KEYCODE_BACK; else adb_ shell input keyevent KEYCODE_MENU; fi
  fi
done
[ $picked = 1 ] || { failm "install dialog: the file picker didn't offer the test file (screen: $(seen))"; closepicker; }
if [ $picked = 1 ]; then
  waitfor "UI Test Face" || true
  check "install dialog: reads the file (watch face, name, store signature)" "Watch face \(\.wgt\).*UI Test Face.*Galaxy Store signature" 2
  check "install dialog: no watch -> says so" "The watch isn't connected" 2
  dump; tap "Cancel"; waitgone "UI Test Face" || true
fi
adb_ shell rm -f /sdcard/Download/wb-ui-test-face.wgt

# 4. Send a report: builds the report and shows its preview
home; menu "Send a report…" "[0-9]+ KB\\.|Preparing the report" || failm "Send a report: the menu didn't open it (screen: $(seen))"
waitfor "[0-9]+ KB\\." 60 || true                                    # building the report can take a while
check "Send a report: the report is built (its size shown, Share enabled)" "[0-9]+ KB\\." 3

# 4b. Help (menu): the topics
home; menu "Help" "The watch disconnects" || failm "Help: the menu didn't open it (screen: $(seen))"
check "Help: background settings" "keep running in the background" 1
check "Help: notification access" "Open notification access" 3
check "Help: calls" "The watch can't make or answer calls" 4

# 5. Camera screen, as the watch drives it (DebugInject = the app's real router)
home
inj() { adb_ shell "am broadcast -n $PKG/.app.DebugInject --es profile /wearable/cameracontrol --es json '$1'" >/dev/null; }
adb_ logcat -c
inj '{"msgId":"notify-camera-controller-app-launched","value":"02:00:00:aa:bb:cc"}'
camtop() { adb_ shell dumpsys activity activities | awk '/topResumedActivity/ && !n++' | >/dev/null grep -c CameraActivity; }
end=$((SECONDS + LIMIT)); until camtop || [ $SECONDS -ge $end ]; do sleep 0.5; done
logwait CameraBridge '"msgId":"on-(camera-started|error)"' || true
if camtop; then pass "camera screen opens for the watch"
else failm "camera screen didn't open"; fi
if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-camera-started"'; then pass "camera reports ready to the watch (on-camera-started)"
else
  # emulators without a camera report a failure instead: that path must not crash either
  if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-error"'; then pass "no camera on this emulator: reported as on-error (no crash)"; else failm "camera neither ready nor failed"; fi
fi
inj '{"msgId":"request-camera-terminate"}'
logwait CameraBridge '"msgId":"on-camera-terminated"' || true
if adb_ logcat -d -s CameraBridge:* | >/dev/null grep -c '"msgId":"on-camera-terminated"'; then pass "camera closes for the watch (on-camera-terminated)"; else failm "camera didn't report closing"; fi

# 6. Notification forwarding: the watch's INIT starts the session, then a new notification goes
#    out as a popup with its title and text, and its leaving the phone (snoozed) sends READ. With no
#    watch connected the forwarder logs a text-free summary of each packet (type, seq, id:length).
adb_ logcat -c
adb_ shell cmd notification allow_listener "$PKG/$PKG.app.PhoneNotificationListener"
nlog() { adb_ logcat -d -s NotiForwarder:*; }
# the INIT is sent again until the listener is connected and has read it
for _ in 1 2 3 4 5 6; do
  adb_ shell am broadcast -n "$PKG/.app.DebugInject" --es profile /system/NotificationService \
    --es hex f60380100000000000000000001000000000 >/dev/null              # INIT: features 6, nothing unread
  logwait NotiForwarder "watch INIT: features" 5 && break
done
if nlog | >/dev/null grep -c "watch INIT: features"; then pass "notifications: the watch's INIT is read"; else failm "notifications: INIT not handled"; fi
TITLE="WB Title"; BODY="WB body text"                                   # 8 and 12 bytes
NTAG="wbtest$$"                                                         # unique: an earlier run's may still be snoozed
adb_ shell cmd notification post -t "'$TITLE'" "$NTAG" "'$BODY'" >/dev/null
logwait NotiForwarder "\\|$NTAG\\|.*\\(popup\\)" || true
logwait NotiForwarder "\\(no watch connected\\) v2 type 0 seq" || true
fwd="$(nlog | grep -E -- "-> watch seq [0-9]+ [0-9]+\|com\.android\.shell\|[0-9]+\|$NTAG\|" | tail -1)"
seq="$(grep -oE 'seq [0-9]+' <<<"$fwd" | grep -oE '[0-9]+')"; key="$(sed -E 's/.*-> watch seq [0-9]+ ([^ ]+).*/\1/' <<<"$fwd")"
if [ -n "$seq" ] && grep -q "(popup)" <<<"$fwd"; then pass "notifications: a new one goes to the watch as a popup (seq $seq)"
else failm "notifications: the posted notification wasn't forwarded as a popup"; fi
if [ -n "$seq" ] && nlog | grep -E "\(no watch connected\) v2 type 0 seq $seq attrs" | tail -1 | >/dev/null grep -cE " 0:17 .* 26:8 27:12 "; then
  pass "notifications: its packet carries the app, title and text (0:17 26:8 27:12)"
else failm "notifications: packet attributes wrong: $(nlog | grep -E "v2 type 0 seq ${seq:-x} " | tail -1)"; fi
[ -n "$key" ] && adb_ shell "cmd notification snooze --for 60000 '$key'" >/dev/null   # no 'cancel' subcommand
[ -n "$seq" ] && { logwait NotiForwarder "\\(no watch connected\\) v2 type 2 seq $seq " || true; }
if [ -n "$seq" ] && nlog | >/dev/null grep -cE "\(no watch connected\) v2 type 2 seq $seq "; then pass "notifications: gone from the phone -> READ to the watch"
else failm "notifications: no READ after dismissing"; fi
adb_ shell cmd notification disallow_listener "$PKG/$PKG.app.PhoneNotificationListener"

# 7. ECG (docs/services/ECG.md): off by default, consent gate, a recording "from the watch", withdrawal
# ecg <DebugInject extras>: broadcast and wait until DebugInject has handled it (am broadcast -W
# isn't there: the receiver logs each broadcast it finishes)
ecg() { adb_ logcat -c; adb_ shell "am broadcast -n $PKG/.app.DebugInject $1" >/dev/null; logwait WBInject "done|ecg" 15 || true; }
ecg "--es ecg_reset 1"
open_row "ECG recordings" "not a medical device" || failm "ECG: the row didn't open it (screen: $(seen))"
check "ECG: off by default, with the not-a-medical-device notice" "not a medical device" 2
check "ECG: no recordings" "No recordings\." 3
dump; if has "Withdraw consent"; then failm "ECG: Withdraw consent offered before any consent"; else pass "ECG: no Withdraw consent before consent"; fi
ecg "--es ecg ui-before"; logwait EcgBridge "ECG is off; message ignored" || true
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "ECG is off; message ignored"; then pass "ECG: a recording before consent is ignored"; else failm "ECG: a recording before consent wasn't ignored"; fi
top; dump; tap "Receive ECG recordings from the watch"
check "ECG: turning it on opens the terms first" "Before you turn on ECG" 2
if find_ "I have read and accept these terms" 12; then tap "I have read and accept these terms"; fi
if find_ "Accept and turn on ECG" 4; then tap "Accept and turn on ECG"; waitgone "Accept and turn on ECG" || true; fi
check "ECG: accepted -> on, Withdraw consent offered" "Withdraw consent" 6
ecg "--es ecg ui-1 --ei classification 2"; logwait EcgBridge "1 new, saved true" || true
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "1 new, saved true"; then pass "ECG: a recording after consent is stored"; else failm "ECG: the recording wasn't stored"; fi
open_row "ECG recordings" "AFib · 72 bpm" || true
check "ECG: the recording is listed with the watch's result" "AFib · 72 bpm" 4
dump; b="$(grep -oE "text=\"[^\"]*AFib · 72 bpm\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
if [ -n "$b" ]; then
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
  waitfor "Watch's result: AFib" || true
  check "ECG recording: the watch's result and heart rate" "Watch's result: AFib" 2
  check "ECG recording: the waveform on ECG paper" "25 mm/s, 10 mm/mV" 4
else failm "ECG: couldn't open the recording"; fi
ecg "--es ecg_export ui-1"; logwait WBInject "ecg export:" 30 || true
if adb_ logcat -d -s WBInject:* | >/dev/null grep -cE "ecg export: pdf [0-9]{4,} bytes starts %PDF-, csv 1[0-9]{4} lines"; then pass "ECG: PDF and CSV export"
else failm "ECG: export ($(adb_ logcat -d -s WBInject:* | grep 'ecg export' | tail -1))"; fi
open_row "ECG recordings" "Withdraw consent" || true
if find_ "Withdraw consent" 6; then
  tap "Withdraw consent"
  # the confirmation dialog repeats the button: wait for the second one, tap it, wait for it to close
  end=$((SECONDS + LIMIT)); until dump; [ "$(grep -o 'text="Withdraw consent"' "$WORK/ui.xml" | wc -l)" -ge 2 ] || [ $SECONDS -ge $end ]; do sleep 0.5; done
  b="$(grep -oE 'text="Withdraw consent"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' "$WORK/ui.xml" | tail -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
  if [ -n "$b" ]; then IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; adb_ shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 )); fi
  waitgone "Withdraw consent" || true
fi
ecg "--es ecg ui-after"; logwait EcgBridge "ECG is off; message ignored" || true
if adb_ logcat -d -s EcgBridge:* | >/dev/null grep -c "ECG is off; message ignored"; then pass "ECG: withdrawn -> recordings ignored again"; else failm "ECG: still receiving after withdrawal"; fi
ecg "--es ecg_reset 1"

adb_ shell "am broadcast -n $PKG/.app.DebugInject --es all_rows 0" >/dev/null; logwait WBInject "all rows false" || true

# no crash anywhere
crash="$(adb_ logcat -d -b crash | grep -A12 "Process: $PKG" | head -14)"
if [ -n "$crash" ]; then echo "$crash"; failm "the app crashed"; else pass "no crash on any screen"; fi
adb_ shell am force-stop "$PKG"

[ $fails = 0 ] && echo "UI SMOKE: PASS" || echo "UI SMOKE: FAIL"
exit $fails
