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
  Channel ids known (SERVICES.md D: calls 104, FMP 103, alarm 100, ...). The
  SERVICE_CONNECTION_CREATION body = [acceptorId][profileId string][channel
  records]; the profileId STRINGS are framework-registered at runtime -> read
  them from the capture's service-connection frames.

## Per-service payloads — framing known, fields partial
  notification: [version:4|type:4] + JSON (v4); call: {"identifier":...}; SAFT:
  {"OpCode","Parameters"}; host-mgr/media: {"msgId",...}. The Frida hook prints
  these plaintext per channel -> read the exact JSON keys directly.

## Genuinely capture-only (don't chase statically)
- authMode/version byte OFFSET (MEX binary negotiation) — hook logs the values.
- profileId strings (runtime).
- exact reauth / post-switch message SEQUENCE (runtime behavior).
- health RECEIVE wire format (partly in the Samsung Health app).
