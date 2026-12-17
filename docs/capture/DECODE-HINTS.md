# Capture decode hints — statically-known layouts to speed up interpreting the bytes

Everything cleanly extractable by static RE is already in the codecs/specs. The
remaining TODO(capture) items live in binary MEX negotiation, runtime
registration, or the Samsung Health app — not in readable constants. These hints
map what we DO know so a capture is decoded in minutes.

## Device (peer) description — FIELD ORDER (from SAFrameworkAccessory ctor)
The wire device-description carries, in roughly this order (types are the ctor's):
  id, friendlyName, services[], type, encryptionPadding, SSDUSize, APDUSize,
  sessions, timeout, tlMode(byte), tlWindowSize, clMode(byte), **authMode(byte)**,
  peerId, devCategory(byte), **version(int)**
-> In the capture, find the device-description frame (first frames after connect,
   before any AUTH message) and locate authMode (a byte, 0 or 3) + version (int,
   compare to 1025 threshold). The Frida hook also logs version+authMode directly
   via shouldSkipSecurity — use that as ground truth, then back-map the offsets.

## Accessory-auth frame — EXACT (verified)
  [SAP hdr 2][messageType 1][authType 1][securityPacket ...]
  messageType: INIT=32, REQUEST=16, RESPONSE=17, CONFIRM=18, RE_AUTH=1
  authType: 0 normal, **1 = role switch** (peer asks us to be server)
  securityPacket sizes (v2): commitment 67, clientChallenge 136, serverChallenge
  200, clientResponse 67; reauth challenge 99/200.

## SAP outer frame — EXACT (verified, unit-tested)
  [len 2][lenCRC 2][payload][payloadCRC 2], CRC-16/ARC. payload starts with the
  2-byte SAP header (version/frameType/frag/sessionId bitfield).

## Service connection — PARTIAL
  Channel ids known (docs/services/SAP-REGISTRY.md: calls 104, FMP 103, alarm 100, ...). The
  SERVICE_CONNECTION_CREATION body = [acceptorId][profileId string][channel
  records]; the profileId STRINGS are framework-registered at runtime -> read
  them from the capture's service-connection frames.

## Per-service payloads — framing known, fields partial
  notification: [version:4|type:4] + JSON (v4); call: {"identifier":...}; SAFT:
  {"OpCode","Parameters"}; host-mgr/media: {"msgId",...}. The Frida hook prints
  these plaintext per channel -> read the exact JSON keys directly.

## Genuinely capture-only (don't chase statically)
Status 2026-12-14: a real Galaxy Watch3 (R850XXU1DWK2) has been connected since 2026-12-10
(FINDINGS §71, §72), and Watch Bridge's own frame recordings (`recording-frames-*.txt` in a
report) now answer most of these without Frida:
- authMode/version byte OFFSET (MEX binary negotiation) — hook logs the values.
  Answered: a Watch3 uses the 3.3 peer-description flavour, SAP version 1025, and requires
  authentication (WSM v2); the recording's first line shows it.
- profileId strings (runtime). Answered: the watch lists its profiles in the capability
  exchange on reserved session 1020 (FINDINGS §71); the recording prints them with the
  watch app behind each.
- exact reauth / post-switch message SEQUENCE (runtime behavior). Partly answered: the
  watch never starts a re-login, and Watch Bridge runs the full handshake on every
  connection, as Samsung's phone does (FINDINGS §71). Role switch not seen.
- health RECEIVE wire format (partly in the Samsung Health app).
- The SAP header's 10-bit session id (4 high bits in byte 0, 6 low bits in byte 1,
  `SapFrame.header`): confirmed, since real sessions 979 to 1020 decode and work.
