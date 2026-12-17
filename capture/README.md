# Protocol capture — confirm the code against a real watch with Samsung's apps

The codecs are Watch Bridge's own code, written from the protocol notes made by
studying Samsung's decompiled apps (no Samsung code is copied into them); the few values still marked
`TODO(capture)` (and anything a spec calls "unconfirmed") should be confirmed
against one real session between a watch and Samsung's own apps. This directory
automates that capture. (To record a session with Watch Bridge itself, use its
diagnostics instead: CONTRIBUTING.md.)

## Why a capture (and why plaintext)

Some services send AppCipher-encrypted messages (most don't: FINDINGS §46), and a
`bridge.log` (HCI) capture shows only ciphertext for those. So we hook the `AppCipher` JNI *inside* Samsung's Accessory
Service (running in the emulator) and log the payloads **before** encryption.

## What you need

1. A real Galaxy Watch 3 (or any Tizen Gear) you can put in pairing mode.
2. The emulator bridged to this PC's Bluetooth — start it with
   `../bt-to-emulator.sh` (see ../DEVELOPMENT.md). Samsung's 3 apps installed (from ../private/apk/; see ../REVERSE-ENGINEERING.md).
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

Compare `DETAILS.md` with the specs and codecs:
- authMode: Watch Bridge already skips WSM when the watch says 0
  (`SapConnection.needsAuth()`); confirm which your watch uses.
- channel payloads: confirm or correct the field names in the codecs
  (`services/<name>/`, e.g. NotificationCodec, SaCallCodec, `filetransfer/Saft.java`,
  `musictransfer/MusicTransferCodec.java`).
- channel and profile ids: `SapService.defaults()` (from docs/services/SAP-REGISTRY.md).

Values that differ go into the codec (or `app/.../CaptureConfig.java` for the few
collected there), with the spec updated.

## Safety

Capture only reads/records locally. The frida hook only logs payloads; it changes
nothing. Nothing is uploaded. Pairing a watch that is currently paired elsewhere
will reset it — see ../FINDINGS.md §6 (check Reactivation Lock first).
