#!/usr/bin/env bash
# Integration test: the REAL phone-side SapConnection (+ real libwsm2 client)
# against a SIMULATED watch (separate process, real libwsm2 server role), over a
# local socket in the emulator. Exits 0 only if every protocol stage passes.
# By default (SIM_WSM=java) both sides use the open-source WSM (JavaWsmCrypto), so no Samsung library
# is needed (CI runs it); the WSM v1 profile (gears2) is left out, as v1 needs the library.
# SIM_WSM=library uses Samsung's libwsm2.so instead (WSM_JNI=samsung|open picks the bridge to it).
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
SIM_WSM="${SIM_WSM:-java}"
[ "$SIM_WSM" = java ] || [ "$SIM_WSM" = library ] || { echo "SIM_WSM must be java or library"; exit 1; }
[ "$SIM_WSM" = java ] || need_wsm_engine || exit 1
PKG=io.github.nicosp.watchbridge.simtest
B="$HERE/build"; rm -rf "$B"; mkdir -p "$B/classes" "$B/lib/arm64-v8a"

cat > "$B/AndroidManifest.xml" <<X
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$PKG">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
  <application android:label="WB SimTest" android:extractNativeLibs="true" android:hasCode="true">
    <activity android:name=".PhoneActivity" android:exported="true">
      <intent-filter><action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
    <service android:name=".SimWatchService" android:process=":watch" android:exported="false"/>
    <!-- the phone side uses Samsung's library through the app's isolated WSM process, as the app does -->
    <service android:name="io.github.nicosp.watchbridge.app.secure.WsmService" android:isolatedProcess="true" android:process=":wsm" android:exported="false"/>
  </application>
</manifest>
X

LIST="$B/sources.txt"; : > "$LIST"
find "$ROOT/app/wsm-min" -name '*.java' >> "$LIST"
find "$ROOT/sap/src/main/java" -name '*.java' >> "$LIST"
for f in WsmBlobCrypto WsmService WsmHost RemoteWsmCrypto; do echo "$ROOT/app/src/samsung/java/io/github/nicosp/watchbridge/app/secure/$f.java" >> "$LIST"; done
echo "$ROOT/app/src/main/java/io/github/nicosp/watchbridge/app/CrashLog.java" >> "$LIST"   # WsmHost records WSM process deaths
find "$ROOT/services" -mindepth 2 -maxdepth 2 -name '*.java' ! -name '*Tests.java' | sort >> "$LIST"   # every codec, as the app
find "$HERE/src" -name '*.java' >> "$LIST"
javac -d "$B/classes" -classpath "$JAR" -source 17 -target 17 @"$LIST" 2>&1 | grep -vE "warning|^Note|^1 warning|system modules|--release" || true
[ -n "$(find "$B/classes" -name 'SimWatch.class')" ] || { echo "COMPILE FAILED"; exit 1; }
if [ "$SIM_WSM" != java ]; then wsm_libs "$B/lib/arm64-v8a" > /dev/null || { echo "WSM LIBS FAILED"; exit 1; }; fi   # WSM_JNI=samsung|open
mapfile -t CLASSES < <(find "$B/classes" -name '*.class')
"$BT/d8" --min-api 26 --output "$B" "${CLASSES[@]}" --lib "$JAR"
"$BT/aapt2" link -I "$JAR" --manifest "$B/AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version 34 -o "$B/base.apk"
cd "$B" || exit 1; cp base.apk u.apk
if [ "$SIM_WSM" = java ]; then zip -q u.apk classes.dex; else zip -q u.apk classes.dex lib/arm64-v8a/libwsm2.so lib/arm64-v8a/libwsm2_jni.so; fi
KS="$HERE/debug.keystore"                                              # a throwaway test key (gitignored), made once
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias d \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Watch Bridge sim test" >/dev/null 2>&1
"$BT/zipalign" -f 4 u.apk app.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android app.apk || { echo "SIGNING FAILED"; exit 1; }

"$ADB" uninstall "$PKG" >/dev/null 2>&1
"$ADB" install -r app.apk >/dev/null || { echo "INSTALL FAILED"; exit 1; }
[ "${SIM_BUILD_ONLY:-0}" = 1 ] && { echo "built and installed $PKG"; exit 0; }   # for sim-test/bench.sh
run_mode(){ MODE="$1"; PROF="${2:-watch3}"; TAG="$MODE-$PROF-$SIM_WSM"
"$ADB" shell am force-stop "$PKG" >/dev/null 2>&1; sleep 0.5
RUN="$TAG-$$-$RANDOM"   # names the test's own log files (simtest/Log.java)
"$ADB" logcat -c
# Stream our tags to a file from the start. Reading the ring buffer afterwards (logcat -d) lost the
# first lines on CI, whose emulator logs everything at verbose level and fills 2 MB in seconds.
mkdir -p "$HERE/out"; RUNLOG="$HERE/out/sim-$TAG.log"; : > "$RUNLOG"
"$ADB" logcat -v threadtime -s 'WBSIM:*' 'SAP:*' 'WsmService:*' > "$RUNLOG" 2>/dev/null & LCPID=$!
"$ADB" shell am start -n "$PKG/.PhoneActivity" -e mode "$MODE" -e profile "$PROF" -e wsm "$SIM_WSM" -e run "$RUN" >/dev/null
for _ in $(seq 1 60); do grep -q "SIM_DONE\|SIM FAIL\|PHONE FAIL" "$RUNLOG" && break; sleep 0.5; done
sleep 1
kill "$LCPID" 2>/dev/null; wait "$LCPID" 2>/dev/null
# Android drops lines when its log is flooded, so the test's own lines (WBSIM) are read from the files
# it wrote; the library's lines (SAP, WsmService) only logcat has. Without both files: all from logcat.
own(){ "$ADB" exec-out cat "/sdcard/Android/data/$PKG/files/log-$RUN-$1.txt" 2>/dev/null | grep " WBSIM *: "; }
PHONELOG="$(own phone)"; WATCHLOG="$(own watch)"
if [ -n "$PHONELOG" ] && [ -n "$WATCHLOG" ]; then
  LOST=$(( $(printf '%s\n' "$PHONELOG" "$WATCHLOG" | wc -l) - $(grep -c " WBSIM *: " "$RUNLOG") ))
  { grep -v " WBSIM *: " "$RUNLOG"; printf '%s\n' "$PHONELOG" "$WATCHLOG"; } | LC_ALL=C sort -s -k1,2 > "$RUNLOG.all" && mv "$RUNLOG.all" "$RUNLOG"
  [ "$LOST" -gt 0 ] && echo "  (logcat lost $LOST of the test's lines: read from its own files)"
else echo "  (no log files from the test: reading logcat)"; fi
LOG="$(cat "$RUNLOG")"
echo "=== sim watch: $MODE, profile $PROF"
echo "$LOG" | sed -E 's/^[0-9-]+ [0-9:.]+ +[0-9]+ +[0-9]+ //' | grep -vE "^-----" | sed 's/^/    /'
echo "----"
# a failing run's log is kept (the next run overwrites out/sim-$TAG.log), with the path printed once
FAILLOG="$HERE/out/failed/sim-$TAG-$(date +%Y%m%d-%H%M%S).log"
keep_fail(){ [ -f "$FAILLOG" ] && return; mkdir -p "$HERE/out/failed"; "$ADB" logcat -d > "$FAILLOG" 2>/dev/null; echo "  (full log of this failing run kept: $FAILLOG)"; }
# Checks read from a here-string, not "echo | grep -q": with pipefail, grep -q quitting at its match
# while echo was still writing made a present line count as missing (CI, 2026-12-10). Piped
# producers use "grep -c" instead, which reads everything.
need(){ <<<"$LOG" grep -q "$1" && echo "  PASS [$TAG] $2" || { echo "  FAIL [$TAG] $2"; fails=1; keep_fail; }; }
nope(){ <<<"$LOG" grep -q "$1" && { echo "  FAIL [$TAG] $2"; fails=1; keep_fail; } || echo "  PASS [$TAG] $2"; }
need "PEER_OK"         "peer description handshake ($MODE), Samsung layout both ways, negotiated version"
need "needsAuth=true"  "phone negotiated version and chose WSM auth"
if [ "$SIM_WSM" = java ]; then nope "WSM library loaded" "no Samsung library loaded anywhere (open-source WSM on both sides)"
else need "WSM library loaded in the isolated process" "phone runs Samsung's library in the isolated WSM process"; fi
wc=$(echo "$LOG" | grep -oE "WATCH_CONFIRM=[A-Za-z0-9]+" | cut -d= -f2); pc=$(echo "$LOG" | grep -oE "PHONE_CONFIRM=[A-Za-z0-9]+" | cut -d= -f2)
wv=$(echo "$LOG" | grep -oE "SIM WSM v[12]" | grep -oE "[12]$")
[ -n "$wc" ] && [ "$wc" = "$pc" ] && echo "  PASS [$TAG] raw-framed WSM auth v$wv, confirm codes equal ($wc)" || { echo "  FAIL [$TAG] auth confirm (watch=$wc phone=$pc)"; fails=1; keep_fail; }
need "CAP_OK"          "capability discovery: watch learned phone's NotificationService agent"
need "watch providers: .*watch_pedometer" "capability discovery: phone learned watch's providers"
need "SVC_CONNECTED /system/NotificationService" "watch-opened service connection accepted by phone"
need "DATA_P2W_OK"     "phone->watch notification: reliable, PLAIN send as Samsung (no 0x04)"
need "DATA_W2P_OK"     "watch->phone: decrypted by phone, delivered to listener"
need "ACK_OK"          "phone BlockAck'd the watch's reliable frame"
need "DATA_P2W_BIG_OK" "phone->watch big message: split, per piece compress; watch inflate->reassemble"
need "DATA_W2P_BIG_OK" "watch->phone big message in pieces: phone decrypt->inflate->reassemble"
need "ROUTED_RING"     "watch fmp-startalert-req routed by WatchRouter to the ring action"
need "SAFT_ACCEPTED_OK" "SAFT watch->phone: phone accepted a 2-channel (100+101) connection on its consumer"
need "SAFT_RX_OK"      "SAFT watch->phone: setup -> data -> bytes identical on the phone"
need "SAFT_W2P_OK"     "SAFT watch->phone: phone sent complete-req when all bytes arrived"
need "SAFT_CONN_OK"    "SAFT phone->watch: phone opened the watch's consumer with both channels"
need "SAFT_SETUP_OK"   "SAFT phone->watch: setup-req with all mandatory keys on ch 100"
need "SAFT_P2W_OK"     "SAFT phone->watch: watch received identical bytes, phone answered complete-req"
need "SAFT_TX_DONE_OK" "SAFT phone->watch: sender reported success"
need "SAFT_TERM_RSP status=0" "watch terminated its SAFT connection: phone answered"
need "SVC_DISCONNECTED /system/filetransfer role=consumer" "terminate closed only the watch's connection (our receiver side)"
nope "SVC_DISCONNECTED /system/filetransfer role=provider" "terminate did NOT close the phone's own SAFT connection"
need "TAP_OK"          "raw frame tap sees both directions from the first handshake frame"
need "SAFT_JPG_UNCOMPRESSED_OK" "SAFT phone->watch: .jpg data sent uncompressed (Samsung sendUncompressed)"
if [ "$MODE" != oobe ]; then
  need "INSTALL_REQ_OK"  "package install: plain mgr_wapps_install_req with Samsung's fields (\"null\" package, from 1, phone path, requestId_)"
  need "INSTALL_SAFT_SETUP_OK" "package install: the file went over SAFT from the phone's host manager to the watch's, named as the request said"
  need "INSTALL_FILE_OK" "package install: the watch got the whole file"
  need "INSTALL_OK"      "package install: the phone matched the watch's result to its request (package, watch face)"
  need "FACES_LIST_OK"   "watch faces: current from watch_info, list + order + the face's icon after a refresh"
  need "FACE_SET_REQ_OK" "watch faces: plain mgr_clock_set_idle_req with the chosen face"
  need "FACES_SET_OK"    "watch faces: the watch's answer makes it the current face"
  need "FACE_ORDER_REQ_OK" "watch faces: the new order as Samsung's order file (plain mgr_clocks_order_res)"
  need "FACES_ORDER_OK"    "watch faces: the watch's order, asked again, confirms the new one"
  need "FACE_REMOVE_REQ_OK" "watch faces: plain mgr_wapps_uninstall_req for the installed face only"
  need "FACES_REMOVE_OK"   "watch faces: preinstalled/showing faces refused; removed after the watch's answer"
fi
need "CAM_OK"          "camera remote: the watch opened ch127, launched the camera and pressed the shutter; the phone replied in Samsung's order, plain"
need "ECG_CONN_OK"     "ECG: the watch opened the ECG service and the phone accepted it (as a real Watch3, which opens it itself)"
need "ECG_OK"          "ECG: on the ECG app's service (ch 992) the phone answered information, sent terms/profile/wrist, and acknowledged a 30 s recording, all encrypted"
need "FMP_OK"          "WatchRouter reply fmp-startalert-rsp sent back plain (as Samsung) + sequenced on ch103"
need "SIM dropping frame seq=2" "simulated lost frame"
need "SIM NAK sent" "watch NAKed the missing frame"
need "watch NAK on session" "phone resent the NAKed frame (SASmartRetransmitter)"
[ "$(echo "$LOG" | grep -c "DATA_W2P_OK")" = 1 ] && echo "  PASS [$TAG] duplicate frame delivered exactly once" || { echo "  FAIL [$TAG] duplicate delivered $(echo "$LOG" | grep -c DATA_W2P_OK) times"; fails=1; keep_fail; }
need "PHONE_OPENED_ALARM acceptor" "phone opened /system/alarm itself, addressed to the watch consumer from discovery"
need "ALARM_PUSH_OK"   "push on the phone-opened alarm session received (plain, as Samsung)"
need "HEALTH_CAP_OK"   "health: watch capability -> our Samsung Health RESPONSE_CAPABILITY over ch999"
need "ROUTED_HEALTH STEPS 123 id=sim-s1" "health: SYNC_DATA step row decoded by the real router"
need "HEALTH_SYNC_RSP_OK" "health: RESPONSE echoes sequence_num 5 with SUCCESS"
need "HEALTH_REQUEST_DATA_OK" "health: phone REQUEST_DATA to the watch sync address"
need "PHONE WSM remote identity=0f1e2d3c" "WSM remote identity = the watch peer id (Samsung, version >= 770)"
need "HM_CONNECTED_OK" "host manager: full connect sequence, 00 00 framing, Samsung plain/secure choice per message"
need "PEDO_CONN_OK"    "the watch opened watch_pedometer and the phone accepted it (the phone never opens it at connect)"
# The frame recording of this run, decoded offline by capture/decode-frames.sh.
"$ADB" exec-out cat "/sdcard/Android/data/$PKG/files/frames.txt" > "$HERE/out/frames-$TAG.txt" 2>/dev/null
DEC="$("$ROOT/capture/decode-frames.sh" "$HERE/out/frames-$TAG.txt" 2>&1)"; echo "$DEC" > "$HERE/out/frames-$TAG.decoded.txt"
<<<"$DEC" grep -q "^Peer handshake (" && <<<"$DEC" grep -q "WSM authentication (protocol v" \
  && <<<"$DEC" grep -q "data on unknown sessions 0, decode errors 0" && <<<"$DEC" grep -q "/system/alarm" \
  && echo "  PASS [$TAG] frame recording decodes offline (capture/decode-frames.sh)" \
  || { echo "  FAIL [$TAG] frame recording decode (see sim-test/out/frames-$TAG.decoded.txt)"; fails=1; keep_fail; }
if <<<"$LOG" grep -q "FAIL"; then echo "  [$TAG] (a stage logged FAIL)"; fails=1; fi
}
fails=0
# One simulated watch per generation (sim-test/.../WatchProfile.java); the open-source JNI
# bridge run covers the reference watch and the WSM v1 one (all of them when it is the only run:
# libwsm2.so without the APK).
PROFILES="${SIM_PROFILES:-watch3 active2 watchactive galaxywatch gearsport gears3 gears2}"
[ "$WSM_JNI" = open ] && [ -f "$SAMSUNG_ACCESSORY_APK" ] && PROFILES="${SIM_PROFILES:-watch3 gears2}"
[ "$SIM_WSM" = java ] && PROFILES="${SIM_PROFILES:-watch3 active2 watchactive galaxywatch gearsport gears3}"   # v2 models only
for p in $PROFILES; do
  run_mode classic "$p"
  if [ "$p" = watch3 ]; then
    <<<"$LOG" grep -q "watch confirmed peer description (9)" && echo "  PASS [$TAG] success confirmation (9) consumed before auth" || { echo "  FAIL [$TAG] 9 not consumed"; fails=1; keep_fail; }
    need "SIM rejected the phone's /system/bcmservice (simulated session clash, once)" "a consumer service the phone opens at connect was refused once (a session clash)"
    need "BCM_CONN_OK"   "the phone opened it again with new session numbers, and the watch accepted it"
  fi
done
run_mode tlv33 watch3
for p in watch3 gears2; do
  case " $PROFILES " in *" $p "*) ;; *) continue ;; esac
  run_mode oobe "$p"
  need "OOBE_STATE OOBE_WAIT_USER" "new watch: data exchange done, phone waits for the user's confirmation"
  need "OOBE_FINISH_OK"  "new watch: user agreement (form per Tizen version, no diagnostics/HERE) + eula_finished once, plain, after the secure initial settings"
  need "OOBE_STATE OOBE_DONE" "new watch: the watch's reply ends setup on the phone"
  nope "OOBE_FAIL forbidden" "new watch: no reset / lock / restore / eula-screen message ever sent"
done
[ $fails -eq 0 ] && { echo "SIM INTEGRATION: PASS"; exit 0; } || { echo "SIM INTEGRATION: FAIL"; exit 1; }
