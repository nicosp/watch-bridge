#!/usr/bin/env bash
# Takes the README's screenshots on the attached test emulator, with made-up data only: the main
# screen, Settings, Watch faces (a face list seeded through DebugInject) and an ECG recording (a
# made-up recording from the "watch"). Needs the app installed (as for app/test/ui-smoke.sh).
# Writes docs/screenshots/*.png, scaled to 540 px wide.
#   app/test/screenshots.sh
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
. "$ROOT/env.sh"
PKG=io.github.nicosp.watchbridge
OUT="$ROOT/docs/screenshots"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"; adb_ shell am broadcast -a com.android.systemui.demo -e command exit >/dev/null' EXIT
adb_() { "$ADB" "$@" </dev/null; }
mkdir -p "$OUT"

read -r SW SH < <(adb_ shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr 'x' ' ')
SW=${SW:-1080}; SH=${SH:-2400}
CX=$((SW / 2)); YLO=$((SH * 3 / 10)); YHI=$((SH * 7 / 10)); YBOT=$((SH * 7 / 8))

dump() { adb_ shell uiautomator dump /sdcard/wb-ui.xml >/dev/null 2>&1; adb_ shell cat /sdcard/wb-ui.xml > "$WORK/ui.xml" 2>/dev/null; }
has() { sed -e 's/&amp;/\&/g; s/&#10;/ /g; s/&quot;/"/g' "$WORK/ui.xml" | >/dev/null grep -cE "text=\"[^\"]*($1)"; }
waitfor() { local end=$((SECONDS + ${2:-20})); while :; do dump; has "$1" && return 0; [ $SECONDS -ge $end ] && return 1; sleep 0.5; done; }
logwait() { local end=$((SECONDS + ${3:-20})); while :; do adb_ logcat -d -s "$1:*" | >/dev/null grep -cE -- "$2" && return 0; [ $SECONDS -ge $end ] && return 1; sleep 0.5; done; }
center() {   # center <attr> <value>: X Y of the first node whose attr is value
  local b x1 y1 x2 y2
  b="$(grep -oE "$1=\"$2\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" "$WORK/ui.xml" | head -1 | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]$')"
  [ -n "$b" ] || return 1
  IFS='[],' read -r _ x1 y1 _ x2 y2 _ <<<"$b"; echo "$(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))"
}
tap() { local p; p="$(center text "$1")" || return 1; adb_ shell input tap $p; }
tapdesc() { local p; p="$(center content-desc "$1")" || return 1; adb_ shell input tap $p; }
find_() { local _; waitfor "$1" 5 && return 0; for _ in $(seq 1 "${2:-6}"); do adb_ shell input swipe $CX $YHI $CX $YLO 600; waitfor "$1" 2 && return 0; done; return 1; }
top() { local _; for _ in 1 2 3 4; do adb_ shell input swipe $CX $YLO $CX $YBOT 600; done; }
home() { adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null; waitfor 'Watch"'; top; }
inject() { adb_ logcat -c; adb_ shell "am broadcast -n $PKG/.app.DebugInject $1" >/dev/null; }
# shot <name>: let the screen settle, then save it scaled down
shot() {
  sleep 1                                                              # animations (ripples, scroll) end
  adb_ exec-out screencap -p > "$WORK/$1.png" && convert "$WORK/$1.png" -resize 540x -strip -define png:exclude-chunks=date,time "$OUT/$1.png" && echo "  $OUT/$1.png"
}

adb_ shell pm path "$PKG" | >/dev/null grep -c package: || { echo "the app isn't installed"; exit 2; }
# a tidy status bar: fixed time, full battery, no notifications
adb_ shell settings put global sysui_demo_allowed 1
for c in "enter" "clock -e hhmm 1000" "battery -e level 100 -e plugged false" "network -e wifi show -e level 4" "network -e mobile hide" "notifications -e visible false"; do
  set -- $c; cmd="$1"; shift
  adb_ shell am broadcast -a com.android.systemui.demo -e command "$cmd" "$@" >/dev/null
done

# 1. main screen
inject "--es all_rows 0"; logwait WBInject "all rows false"
adb_ shell am start -S -W -n "$PKG/.app.MainActivity" >/dev/null; waitfor "No watch set up yet|Bluetooth is off|is not connected"; shot main
inject "--es all_rows 1"; logwait WBInject "all rows true"             # the rows, without a watch

# 2. Settings
tapdesc "Settings" && waitfor "Notifications and calls" && shot settings
adb_ shell input keyevent KEYCODE_BACK

# 3. Watch faces: a made-up list with made-up round face thumbnails, as the watch last sent it
FACES='<ClockList><item><AppName>Info Board</AppName><PackageName>com.samsung.watchface.info</PackageName><ImageFileName>info.png</ImageFileName><PreLoad>true</PreLoad></item><item><AppName>Analog Classic</AppName><PackageName>org.example.analog</PackageName><ImageFileName>analog.png</ImageFileName><PreLoad>false</PreLoad></item><item><AppName>Big Numbers</AppName><PackageName>org.example.numbers</PackageName><ImageFileName>numbers.png</ImageFileName><PreLoad>false</PreLoad></item></ClockList>'
# draw three distinct 144px round faces (transparent corners so the row reads as round)
convert -size 144x144 xc:none -fill '#0d1b2a' -stroke '#415a77' -strokewidth 3 -draw 'circle 72,72 72,8' \
  -stroke '#8899aa' -strokewidth 3 -draw 'line 72,14 72,24' -draw 'line 72,120 72,130' -draw 'line 14,72 24,72' -draw 'line 120,72 130,72' \
  -stroke '#e0e1dd' -strokewidth 4 -draw 'line 72,72 72,36' -stroke '#9fd3c7' -strokewidth 3 -draw 'line 72,72 104,88' \
  -fill '#e0e1dd' -stroke none -draw 'circle 72,72 72,66' "$WORK/analog.png"
convert -size 144x144 xc:none -fill '#1b263b' -stroke '#2f80ed' -strokewidth 3 -draw 'circle 72,72 72,8' \
  -fill '#e0e1dd' -stroke none -gravity center -pointsize 40 -annotate 0 '10:09' "$WORK/numbers.png"
convert -size 144x144 xc:none -fill '#161b22' -stroke '#30363d' -strokewidth 3 -draw 'circle 72,72 72,8' \
  -fill '#9fd3c7' -stroke none -gravity north -pointsize 30 -annotate +0+30 '10:09' \
  -fill '#c9d1d9' -gravity center -pointsize 15 -annotate +0+4 'TUE 23' \
  -fill '#7aa2f7' -gravity south -pointsize 14 -annotate +0+26 '7,540' "$WORK/info.png"
ICON_DATA="$(base64 -w0 "$WORK/info.png"),$(base64 -w0 "$WORK/analog.png"),$(base64 -w0 "$WORK/numbers.png")"
inject "--es faces '$FACES' --es current com.samsung.watchface.info --es icon_names 'info.png,analog.png,numbers.png' --es icon_data '$ICON_DATA'"; logwait WBInject "faces saved"
home; find_ 'Watch faces"' && tap "Watch faces" && waitfor "last list the watch sent" && shot faces

# 4. ECG: consent, then a made-up recording from the "watch", opened
inject "--es ecg_reset 1"; logwait WBInject "ecg reset"
home; find_ 'ECG recordings"' && tap "ECG recordings" && waitfor "not a medical device"
top; dump; tap "Receive ECG recordings from the watch"
if find_ "I have read and accept these terms" 12; then tap "I have read and accept these terms"; fi
if find_ "Accept and turn on ECG" 4; then tap "Accept and turn on ECG"; fi
waitfor "Withdraw consent"
inject "--es ecg shot-1 --ei classification 1"; logwait EcgBridge "1 new, saved true"
home; find_ 'ECG recordings"' && tap "ECG recordings" && find_ "Sinus rhythm" 4
p="$(grep -oE 'text="[^"]*Sinus rhythm[^"]*"' "$WORK/ui.xml" | head -1 | cut -d'"' -f2)"
[ -n "$p" ] && tap "$p" && waitfor "25 mm/s" && shot ecg

# leave the emulator as it was: no consent, no recordings, no face list
inject "--es ecg_reset 1"; logwait WBInject "ecg reset"
inject "--es faces ''"; logwait WBInject "faces cleared"
inject "--es all_rows 0"; logwait WBInject "all rows false"
adb_ shell am force-stop "$PKG"
