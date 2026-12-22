# Pre-capture checklist — LAB WATCH ONLY (emulator + Samsung's apps)

> **STOP if this is your only watch.** This route pairs the watch with the emulator,
> which on a Galaxy watch means "Connect to new phone" = a FACTORY RESET. A reset watch
> can be set up again with Watch Bridge, but not if **Reactivation Lock** is on (that then
> takes Samsung's own software on a phone with an older Android version), so don't risk
> your only watch. For your own watch use
> **FIRST-SESSION.md** (Watch Bridge on the phone it is already paired with; no reset).
> This file is only for a spare, disposable "lab" Watch3.

Work top to bottom; `preflight.sh` verifies the machine side automatically.

## 0. SAFETY — on the watch (do this first, it's irreversible if skipped)
- [ ] On the WATCH, check **Reactivation Lock** is OFF
      (Settings → Security/Biometrics, or Settings → search "Reactivation").
      If ON and you reset/re-pair, a dead Samsung server can leave the watch
      stuck. Turn it off (needs your Samsung account) FIRST. See ../FINDINGS.md §6.
- [ ] Confirm this is a spare LAB watch you are willing to lose: pairing it to the
      emulator factory-resets it if it is paired elsewhere.

## 1. Emulator + Bluetooth bridge
- [ ] `./bt-to-emulator.sh` (from repo root) — bridges this PC's Bluetooth to the
      Android-17 emulator. Linux loses Bluetooth until `./bt-to-linux.sh`.
- [ ] Samsung's 3 apps installed in the emulator (preflight checks this; if not,
      `adb install` the APKs in ../private/apk/).

## 2. Frida (for PLAINTEXT payloads — the message schemas)
Without this you still capture the WSM auth + authMode, but NOT the per-message
JSON/field schemas. Stage a frida-server matching the host `frida` at
`private/tools/frida-server` (the preflight checks it). On the emulator:
```
adb root
adb push ../private/tools/frida-server /data/local/tmp/frida-server
adb shell chmod 755 /data/local/tmp/frida-server
adb shell '/data/local/tmp/frida-server &'      # leave running during capture
# verify from the host:
../.venv/bin/frida-ps -U | grep accessory
```
(Java-level hooks run on ART, so the x86_64 frida-server works even though
Samsung's libs run under ARM translation. The hook targets
com.sec.android.WSM.AppCipher.encrypt/decrypt — verified to match the installed
Accessory Service 3.1.96.61123.)

## 3. Run it
```
./capture.sh                 # follow the numbered on-device steps
python3 parse.py out         # -> out/DETAILS.md
```
Exercise each feature once: pair, a notification, a call (answer/reject from the
watch), find-my-phone, a media send, a health sync. Each is a labelled phase.

## 4. After
Share `out/DETAILS.md` in an issue after reading it; keep the rest of `out/` private. Since this file was written, most former
TODO(capture) items were resolved from Samsung's code (call commands, identities,
host manager, health, compression, fragmentation); the capture now CONFIRMS them and
answers the remaining open questions listed in FIRST-SESSION.md.

## What the capture yields (maps to the TODO(capture) items)
Status 2026-12-14: the real Watch3 connection (FINDINGS §71, §72) and Watch Bridge's frame
recordings already confirm the §1 and §3 rows (authentication required with SAP version
1025; the profile ids and channels in use), so `CaptureConfig.CAPTURED` is now `true`: the
defaults it holds are the ones in use.

| DETAILS.md section | fills |
|---|---|
| §1 version+authMode | confirms `SapConnection.needsAuth()` (WSM skipped when 0); CaptureConfig.FORCE_AUTH_MODE |
| §2 per-channel plaintext | NotificationCodec, SaCallCodec fields and command codes, `filetransfer/Saft.java` and `musictransfer/MusicTransferCodec.java` metadata, the health records (`health/ShealthSync.java`) |
| §3 channel/profile ids | `SapService.defaults()` (docs/services/SAP-REGISTRY.md) + CaptureConfig.*_PROFILE_ID / NOTIFICATION_CHANNEL_ID |

## Fallback (no Frida)
`capture.sh` still records `bridge.log` (the WSM handshake + authMode) and
per-phase logcat. You get the auth path and can confirm authMode, just not the
message schemas — rerun with Frida later for those.
