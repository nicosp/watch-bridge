# SAP transport (phone side)

Watch Bridge's own implementation of the Samsung Accessory Protocol (SAP). It is
written from the protocol notes in this repository (FINDINGS.md and the specs),
which were made by studying Samsung Accessory Service; no Samsung code is copied
into it. It is plain Java, so it runs in desktop unit tests. The exceptions are
`SapConnection` and `SapListener`, which use Android's Bluetooth and `Log` classes
(compiled against `android.jar`, not run in the desktop tests).
ARCHITECTURE.md shows where it sits; FINDINGS.md has the research history.

| Piece | File |
|---|---|
| Frames `[len][lenCRC][payload][payloadCRC]`, the 2-byte header, CRC-16/ARC | `SapFrame.java`, `Crc16.java` |
| Peer description (raw phase, all of Samsung's layouts) | `PeerHandshake.java` |
| Constants: message types, QoS, channels, versions | `SapProtocol.java` |
| Connection control, capability discovery, service connections | `SapMessages.java`, `SapConnection.java` |
| Reliable sessions: sequence numbers, acks, NAKs, duplicates | `SapReliability.java` |
| Fragments and compression | `SapFragments.java`, `SapCompression.java` |
| The phone's services (profiles, channels, roles, QoS, secure) | `SapService.java` (from docs/services/SAP-REGISTRY.md) |
| Watch-initiated connections (listener) | `SapListener.java` |
| WSM: the interface, AppCipher channels, the open-source v2 implementation | `secure/WsmCrypto.java`, `secure/CipherChannel.java`, `secure/JavaWsmCrypto.java` |

Samsung's own WSM library is reached through `WsmCrypto` from the app
(`app/src/.../app/secure/`); `JavaWsmCrypto` implements WSM v2 without it
(docs/re/WSM-PROTOCOL.md).

Code in `src/main/java`; tests (JUnit, `./gradlew :sap:test`) in `src/test/java`: `SapTests`,
`SapMessagesTests`, `PeerHandshakeTests`, `SapReliabilityTests`,
`SapFragmentsTests`, `SapVersionTests`, `JavaWsmCryptoTests`, and `SapConnectionTests`: the
real `SapConnection` against a scripted watch over a loopback socket (handshake, WSM v2 with
`JavaWsmCrypto`, capability discovery, connections either side opens, refusals and retries,
encrypted, compressed and fragmented data, a lost and a duplicate frame, termination, the end of
the link), with a test-only `android.util.Log` in `src/test/java`. `src/testFixtures` holds
`testing.Checks`, the base every test in the project uses. The simulated watch (`sim-test/`)
runs this transport and the app's services against a simulated watch for every watch model, on
the emulator.

Status: complete against Samsung's code and the simulated watch, and confirmed on a
real Galaxy Watch3 (FINDINGS.md §71).
