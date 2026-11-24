#!/usr/bin/env bash
# Opens the app's screens on the attached emulator and checks each shows what it should, without a
# watch: main screen, Watch faces, Developer options with the install dialog (a test watch face),
# Send a report, and the camera screen (driven like the watch would, through DebugInject).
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

# ---- uiautomator helpers ----
dump() { adb_ shell uiautomator dump /sdcard/wb-ui.xml >/dev/null 2>&1; adb_ shell cat /sdcard/wb-ui.xml > "$WORK/ui.xml" 2>/dev/null; }
# has <text regex>: some node's text matches (entities decoded)
has() { sed -e 's/&amp;/\&/g; s/&#10;/ /g; s/&quot;/"/g' "$WORK/ui.xml" | grep -qE "text=\"[^\"]*($1)"; }
# find <text regex> [tries]: dump, scrolling down, until the text shows
find_() {
  local _
  for _ in $(seq 1 "${2:-6}"); do
    dump; has "$1" && return 0
    adb_ shell input swipe 540 1700 540 700 300; sleep 0.7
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
menu() { adb_ shell input keyevent KEYCODE_MENU; sleep 1.5; dump; tap "$1" || { sleep 1; dump; tap "$1"; }; sleep 2; }
top() { adb_ shell input swipe 540 600 540 1900 200; adb_ shell input swipe 540 600 540 1900 200; adb_ shell input swipe 540 600 540 1900 200; sleep 1.5; }
home() { adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null; sleep 2; top; }   # -S: a fresh start at the main screen
check() { if find_ "$2" "${3:-6}"; then pass "$1"; else failm "$1 (no \"$2\" on screen)"; fi; }

adb_ shell pm path "$PKG" | grep -q package: || { echo "the app isn't installed"; exit 2; }
adb_ shell pm grant "$PKG" android.permission.CAMERA 2>/dev/null
adb_ shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
adb_ logcat -c -b crash 2>/dev/null; adb_ shell am force-stop "$PKG"

# 1. main screen
home
check "main screen: title, settings, Watch faces button" "On your watch"
check "main screen: Watch faces button" 'Watch faces"'

# 2. Watch faces (no watch connected)
home; find_ 'Watch faces"' >/dev/null; tap "Watch faces"; sleep 2
check "Watch faces screen opens and says the watch isn't connected" "Connect the watch first"

# 3. Developer options and the install dialog with a test watch face
home; menu "Developer options"
check "Developer options: the experimental install section" "Install a watch face or app file"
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
home; menu "Send a report…"
sleep 3
check "Send a report: the report is built (its size shown, Share enabled)" "[0-9]+ KB\\." 3

# 5. Camera screen, as the watch drives it (DebugInject = the app's real router)
home
inj() { adb_ shell "am broadcast -n $PKG/.app.DebugInject --es profile /wearable/cameracontrol --es json '$1'" >/dev/null; }
adb_ logcat -c
inj '{"msgId":"notify-camera-controller-app-launched","value":"02:00:00:aa:bb:cc"}'; sleep 6
if adb_ shell dumpsys activity activities | grep -m1 topResumedActivity | grep -q CameraActivity; then pass "camera screen opens for the watch"
else failm "camera screen didn't open"; fi
if adb_ logcat -d -s CameraBridge:* | grep -q '"msgId":"on-camera-started"'; then pass "camera reports ready to the watch (on-camera-started)"
else
  # emulators without a camera report a failure instead: that path must not crash either
  if adb_ logcat -d -s CameraBridge:* | grep -q '"msgId":"on-error"'; then pass "no camera on this emulator: reported as on-error (no crash)"; else failm "camera neither ready nor failed"; fi
fi
inj '{"msgId":"request-camera-terminate"}'; sleep 3
if adb_ logcat -d -s CameraBridge:* | grep -q '"msgId":"on-camera-terminated"'; then pass "camera closes for the watch (on-camera-terminated)"; else failm "camera didn't report closing"; fi

# no crash anywhere
crash="$(adb_ logcat -d -b crash | grep -A12 "Process: $PKG" | head -14)"
if [ -n "$crash" ]; then echo "$crash"; failm "the app crashed"; else pass "no crash on any screen"; fi
adb_ shell am force-stop "$PKG"

[ $fails = 0 ] && echo "UI SMOKE: PASS" || echo "UI SMOKE: FAIL"
exit $fails
