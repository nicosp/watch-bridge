# Protocol capture — fill the TODO(capture) gaps from a real watch

Everything above the crypto layer has `TODO(capture)` holes: exact message field
names, the notification JSON schema, call command codes, SAFT fields, and the
service-connection channel/profile ids — plus the one fact that decides the whole
auth path, the watch's **authMode**. All of it comes from watching ONE real
Galaxy Watch 3 session. This directory automates that.

## Why a capture (and why plaintext)

The Bluetooth wire is AppCipher-encrypted, so a `bridge.log` (HCI) capture shows
only ciphertext for the services — fine for the WSM auth handshake, useless for
message schemas. So we hook the `AppCipher` JNI *inside* Samsung's Accessory
Service (running in the emulator) and log the payloads **before** encryption.

## What you need

1. A real Galaxy Watch 3 (or any Tizen Gear) you can put in pairing mode.
2. The emulator bridged to this PC's Bluetooth — start it with
   `../bt-to-emulator.sh` (see ../README.md). Samsung's 3 apps installed (from ../private/apk/; see ../README.md).
3. For plaintext payloads: **frida**. One-time setup:
   - `pip install frida-tools` on this PC (the `frida` CLI).
   - Download a matching `frida-server` to `../private/tools/frida-server`, then push it (arm64, since the libs run under ARM
     translation) to `/data/local/tmp/frida-server` on the emulator and `chmod +x`.
   Without frida you still capture the transport + authMode (bridge.log/logcat),
   just not the per-message schemas.

## Run it

```
./capture.sh
```
It walks you through numbered steps, each saying exactly what to do on the WATCH
and in the EMULATOR (pair, trigger a notification, make a call, find-phone, send
media). It records to `out/`. Then:
```
python3 parse.py out
```
which writes `out/DETAILS.md`: the watch's version+authMode, each channel's real
messages (notification JSON, call identifiers+fields, SAFT opcodes+params, media
msgIds), and the observed channel/profile ids.

## Then

Fold `DETAILS.md` back into the specs/codecs:
- authMode -> SapProtocol / WatchService path choice (skip WSM if 0).
- channel payloads -> confirm/extend NotificationCodec / SaCallCodec / SaftCodec
  / MediaTransfer field names.
- channel + profile ids -> SapConnection service-connection setup.

At that point the codecs are watch-verified and the app plumbing (../app) has
everything it needs to actually drive the watch.

## Safety

Capture only reads/records locally. The frida hook only logs payloads; it changes
nothing. Nothing is uploaded. Pairing a watch that is currently paired elsewhere
will reset it — see ../FINDINGS.md §6 (check Reactivation Lock first).
