# SAP transport (phone side) — scaffold

Reconstructed Samsung Accessory Protocol transport, to sit on top of the PROVEN
WSM crypto (see ../wsm-test). It is the layer that would let a from-scratch
companion app actually talk to a Tizen Galaxy Watch 3.

## Status: scaffold, not yet watch-tested

| Piece | File | State |
|---|---|---|
| CRC-16/ARC | Crc16.java | VERIFIED — matches check value 0xBB3D, and Samsung's CHECKSUM_TABLE |
| RFCOMM UUID | SapProtocol.java | VERIFIED — `a49eb41e-cb06-495c-9f4f-bb80a90cdf00` |
| Wire framing `[len][lenCRC][payload][payloadCRC]` | SapFrame.java | VERIFIED from SABtRfConnection reader + SAConnection writer |
| 2-byte SAP header bitfield | SapFrame.java | VERIFIED constants; session-id bit packing marked TODO(capture) |
| Message types (auth / service-conn) | SapProtocol.java | VERIFIED constants |
| authMode gate `shouldSkipSecurity` | SapProtocol.java | VERIFIED from SAFrameworkUtils |
| WSM handshake over SAP | SapConnection.java | crypto VERIFIED (wsm-test); SAP wrapping UNTESTED |
| AppCipher service channel | SapConnection.java | crypto VERIFIED; service-conn setup TODO |
| Peer-description layout (reads authMode) | SapConnection.java | **TODO(capture)** — exact byte offsets unknown |
| Service-connection create/terminate body | SapConnection.java | **TODO(capture)** |
| Capability discovery TLV | — | **TODO(capture)** |
| Credit/flow-control, fragmentation | — | not implemented |

"TODO(capture)" = needs the exact byte layout confirmed against a real
`bridge.log` capture from a watch (the emulator Bluetooth bridge in
../README.md records every HCI packet). Everything else is reconstructed from the
decompiled Accessory Service and internally consistent.

## Why it can't be finished blind

Without a watch we cannot verify a single byte goes on the wire correctly. The
peer-description and service-connection message layouts especially must be read
off a real session; guessing them would produce plausible-but-wrong code. The
crypto was finishable because we had both ends (Client+Server) to test in
loopback; the transport has only one end until a watch exists.

## Next step

Get a lab Watch3 -> capture one real pairing with Samsung's apps via the emulator
bridge -> read the peer-description + service-connection bytes from bridge.log ->
fill the TODO(capture) sections -> this plus wsm-test is a working companion stack
(for whatever authMode the watch turns out to use).
