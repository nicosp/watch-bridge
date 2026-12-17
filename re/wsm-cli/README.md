# wsmcli: a lab for Samsung's WSM library

`wsmcli` is a small arm64 Android command-line tool linked against Samsung's
`libwsm2.so`. It runs both ends of a WSM session on one device: the phone side
in its own process and the watch side in a second one, because the library keeps
process-wide state. You can then study what the library produces:

- the four handshake messages, and which of their bytes are fixed headers and
  which change from run to run;
- AppCipher (per-channel encryption of SAP payloads): the ciphertext for any
  payload you choose, how much it grows, which bytes are random, where the
  plaintext ends up, and which bytes the integrity check covers.

That makes it easier to recognise these structures in a Bluetooth capture and
to check guesses about them.

**What it can't do:** decrypt traffic captured from a real watch. AppCipher keys
are derived from a live session's secret, which a capture doesn't contain; the
session key the library exports for reconnecting (`WSM_getESAPKey`) is wrapped by
its white-box and stays on the phone that paired (docs/re/WSM-CALLSITES.md). For real
sessions, use Watch Bridge's diagnostics (CONTRIBUTING.md): most services don't
encrypt their messages (§46), so the raw frame capture shows them in clear;
messages that are encrypted (flag `0x04`, e.g. health) appear encrypted there,
but anything Watch Bridge doesn't understand yet is also saved after decryption
as `watch-data/unhandled-*`.

## Build and run

Needs the Android NDK and your Samsung Accessory Service APK (DEVELOPMENT.md,
"Bundling Samsung's libraries"); the build refuses a `libwsm2.so` that isn't the audited build.
Runs on an arm64 phone or the x86_64 test emulator (ARM translation), via adb.

```sh
re/wsm-cli/build.sh                 # -> re/wsm-cli/build/ (gitignored)
re/wsm-cli/run.sh handshake -n 5    # pushes to /data/local/tmp/wsmcli and runs
```

Nothing is installed: the tool and the library sit in `/data/local/tmp/wsmcli`
on the device. It makes no network or Bluetooth connections.

## Commands

```sh
re/wsm-cli/run.sh handshake -n 5          # 5 handshakes; varying bytes shown as ..
re/wsm-cli/run.sh encrypt -t 'hello'      # text payload
re/wsm-cli/run.sh encrypt 0102030405      # hex payload
re/wsm-cli/run.sh -w encrypt -t 'hello'   # encrypt on the watch side
re/wsm-cli/run.sh -p 104 -C 104 encrypt -n 3 -t 'x'   # other channel ids, 3 encryptions
re/wsm-cli/run.sh layout                  # map AppCipher's format
re/wsm-cli/run.sh -v 1 handshake          # protocol version 1
re/wsm-cli/run.sh reauth                  # handshake, export the session key, then re-authenticate from it
```

To encrypt a file, push it first and pass its device path:
`adb push payload.bin /data/local/tmp/wsmcli/` then
`re/wsm-cli/run.sh encrypt -f /data/local/tmp/wsmcli/payload.bin`.

`-s` and `-c` set the identity strings (watch and phone, normally Bluetooth
addresses or peer ids). They feed the handshake, so changing them shows which
bytes depend on them.

## What it has shown so far

From `handshake` and `layout` with the audited library (FINDINGS.md §65):

| | Protocol v2 | Protocol v1 |
|---|---|---|
| Handshake messages | 67, 136, 200, 67 bytes | no commitment; 70, 102, 35 bytes |
| Message header | `[02][type][length]` | `[00][type][length]` |
| AppCipher size | payload + 84 bytes | payload padded to 16-byte blocks |
| Per-message randomness | yes | none: same payload, same ciphertext |
| Integrity check | every byte (bit flips rejected) | no MAC: bit flips are accepted and change the plaintext; only the padding is checked |
| Message counter | 32-bit little-endian, in clear, at payload length + 16 | none |
| Replays, old messages | accepted | accepted |

Watch Bridge uses v1 only with watches whose SAP version is below 773
(`SapProtocol.AUTH_V2_MIN_VERSION`), i.e. older firmware.

## How it works

The handshake is the one Samsung's Accessory Service performs
(`app/wsm-jni/wsm.h` documents each call):

1. phone `WSM_Client_generateCommitment` → commitment (protocol v2 only; in v1
   the watch side starts at step 2 with an empty buffer)
2. watch `WSM_Server_generateClientChallenge` → client challenge
3. phone `WSM_Client_checkAndGenerateServerChallenge` → server challenge
4. watch `WSM_Server_checkAndGenerateClientResponse` → client response;
   phone `WSM_Client_checkClientResponse` verifies it

Each message starts with `[version][type][total length]`. Both sides then derive
the same 6-character confirmation code, and `WSM_createAppKey` with the same
provider and consumer ids gives both sides the same channel key for
`WSM_encrypt2` / `WSM_decrypt2`.

The watch side is the same binary started again (`exec`, not just `fork`), so
it gets its own copy of the library's global state.

## Tracing

`wsmcli-trace` (built alongside) logs every crypto call `libwsm2.so`'s WSM code makes, with its
inputs, outputs and call site: elliptic-curve keys and ECDH, SHA-256/512, HMAC, AES-GCM/CTR/CBC,
random bytes, big-number division. It works by defining those BoringSSL functions in the
executable, which the library's PLT calls then reach first (`trace.c`). That's how the protocol
in `docs/re/WSM-PROTOCOL.md` was reconstructed.

```sh
re/wsm-cli/trace.sh -n 1 handshake               # -> private/wsm-trace/<time>-<pid>/
SEED=1 re/wsm-cli/trace.sh -n 1 handshake        # deterministic random bytes: repeatable
re/wsm-cli/trace.sh -n 1 encrypt -t 'hello'      # AppCipher
.venv/bin/python re/wsm_model.py verify private/wsm-trace/<run>   # does the model reproduce it?
```

The logs contain the keys of these made-up test sessions, and go to `private/`. They never
contain Samsung's protocol v1 table (`docs/re/WSM-PROTOCOL.md`): the tracer logs white-box calls
without their data and masks the 16 table-derived bytes in v1 hashes.

