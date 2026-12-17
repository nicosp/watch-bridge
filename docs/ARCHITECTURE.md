# How Watch Bridge works

A one-page map of the code: how a watch connects, how a message travels in each
direction, where each layer lives, and what the protocol words mean. Protocol
details are in the specs (`services/*/*.md`); the research history is in
`FINDINGS.md`.

## The layers

```mermaid
flowchart TB
    watch(["Watch (Tizen)"])
    subgraph transport["sap/ — SAP transport (plain Java; Bluetooth in SapConnection, SapListener)"]
        conn["SapConnection<br/>frames, sessions, acks,<br/>fragments, compression"]
        peer["PeerHandshake<br/>peer description"]
    end
    subgraph crypto["Isolated process :wsm (WsmService)"]
        wsm["WsmBlobCrypto + Samsung's libwsm2.so<br/>handshake + AppCipher"]
    end
    jwsm["JavaWsmCrypto (sap/, default for v2)<br/>open-source WSM v2, no library"]
    subgraph app["app/ — Android app"]
        svc["WatchService<br/>owns the connection"]
        saft["SaftHub<br/>file transfer"]
        actions["WatchActions + bridges<br/>(CallControl, SmsBridge, ...)"]
        out["NotificationForwarder, CallMonitor,<br/>WeatherSource, ... → ServiceChannel"]
    end
    subgraph services["services/ — codecs (pure Java)"]
        router["WatchRouter<br/>by service profile"]
        codecs["NotificationCodec, SaCallCodec,<br/>HostManagerSession, ..."]
    end
    android(["Android: notifications, telephony,<br/>SMS, contacts, calendar, Health Connect"])

    watch <-->|Bluetooth RFCOMM| conn
    peer --- conn
    conn <-->|"auth; encrypt / decrypt<br/>(RemoteWsmCrypto, Binder calls)"| wsm
    conn <-.->|"or, by default for<br/>watches that speak v2"| jwsm
    conn -->|complete message| svc
    svc -->|/system/filetransfer| saft
    svc --> router
    router --> codecs
    router --> actions
    actions --> android
    android --> out
    out -->|send| conn
```

`sap/` and `services/` are plain Java, so they run in unit tests on a desktop
JVM; the exceptions are `SapConnection` and `SapListener` in `sap/`, which use
Android's Bluetooth and `Log` classes (`SapConnection` still runs in a unit test
over a socket, with a test-only `Log`). `app/` adds the Android side. Only
`WsmBlobCrypto` touches Samsung's library, and it runs only in `WsmService`, an
isolated process with no permissions and no access to the app's files. The
connection reaches it through the `WsmCrypto` interface: `RemoteWsmCrypto`
turns each call into a Binder call to that process, and `WsmHost` starts the
process for the first watch connection and ends it after the last, which
unloads the library.

`JavaWsmCrypto` (`sap/.../transport/secure/`) is an open-source implementation of
WSM protocol v2 (handshake, re-authentication, AppCipher), reconstructed in
`docs/re/WSM-PROTOCOL.md`, tested against Samsung's library and confirmed with a real
Galaxy Watch3. It is the default, so a watch that speaks v2 (SAP version 773 and
later) needs no Samsung library at all; it runs in the app's own process. Every
connection is a fresh login, so `WatchService` picks the implementation per
connection: the open-source one unless the watch speaks v1 or the developer-options
switch is off, and then Samsung's library in the isolated process.

## Connecting to a watch

1. **Bluetooth.** `WatchService` connects over RFCOMM to a watch paired through
   Android's companion-device "watch" profile (or the watch connects to us).
2. **Peer description** (`PeerHandshake`). The two sides exchange descriptions
   (versions, buffer sizes, transport modes, compression) in one of several
   formats, chosen by the watch's first byte. This is the "raw phase": frames
   are just `[length][body]`.
3. **WSM authentication** (`SapConnection.authenticate`, `RemoteWsmCrypto` or
   `JavaWsmCrypto`). A four-message handshake proves both sides and sets up the
   session. Watches with SAP version 773 or later use protocol v2, older ones v1.
   Every connection logs in afresh, as Samsung's phone does; no session key is
   stored (FINDINGS §71).
4. **Framed phase.** Every frame now has a 2-byte header with a session id.
   Session `0x3FF` carries connection control: requests to open or close a
   service connection.
5. **Capability discovery.** Each side lists its services
   (`/System/Reserved/ServiceCapabilityDiscovery`), so the phone learns the
   watch's component ids. From SAP version 771 this runs on reserved session
   1020 without a connection request (FINDINGS §71).
6. **Service connections.** The watch opens connections to the phone's
   services; the phone opens some itself (the pedometer and ECG services it
   consumes, or alarm and weather pushes). One of these, the Bluetooth feature
   exchange on `/system/bcmservice`, has to run before a real watch opens the
   host manager (docs/services/bcm/BCMSERVICE.md). Each connection gets one or more
   sessions, each with a channel id and a QoS (reliable QoS adds sequence
   numbers, acks and NAKs). Both sides pick session numbers at random from the
   same space, so two requests at the same moment can clash: the receiver
   refuses a number it holds, as Samsung does, and the opener tries again
   (FINDINGS §70).
7. **Host manager** (`HostManagerSession`). The watch's settings service runs
   its connect sequence (status exchange, time zone, initial settings). Messages
   that could reset, lock or wipe the watch are refused in code.

## A message from the watch

1. `SapConnection` reads a frame, finds its session, and for reliable sessions
   puts it in order and drops duplicates (`SapReliability`).
2. Each message starts with a flags byte: `0x04` means AppCipher-encrypted
   (decrypted with that connection's key), `0x10` means compressed (inflated by
   `SapCompression`), and the low two bits mark fragments (`SapFragments`
   reassembles them).
3. The complete message goes to `WatchService`. File transfer goes to
   `SaftHub`; everything else to `WatchRouter.route(profile, payload)`.
   During a big file transfer, with Wi-Fi Direct turned on, a second
   `SapConnection` runs over TCP with only the file services; its messages take
   the same path and are answered on that link. `SaftHub` sends files on the most
   preferred `WatchLink` (`BluetoothLink`, `WifiDirectLink`): see
   [docs/re/WIFI-DIRECT.md §9](re/WIFI-DIRECT.md).
4. The router parses it with the service's codec (`services/<name>/`) and
   calls `WatchActions`, which does the Android work: answer a call, send an
   SMS, write to Health Connect. Replies go back through the router's
   `Replier`. Messages no handler understands are logged and saved as
   `watch-data/unhandled-*`.

## A message to the watch

Phone events (a notification, an incoming call, a weather refresh) are turned
into the service's wire format by its codec, then sent with
`ServiceChannel.send`, which opens the service connection if needed. In
`SapConnection.send` the message is split into fragments, compressed when
compression was negotiated and it pays off, encrypted when that service sends
securely (most don't; see FINDINGS §46), and framed with sequence numbers on
reliable sessions.

## Where things live

| Layer | Code | Specs and tests |
|---|---|---|
| SAP transport | `sap/src/main/java/.../transport/` | `docs/services/SAP-REGISTRY.md`, `sap/src/test/java/` |
| WSM | `app/wsm-min/`, `app/wsm-jni/`, `app/src/.../app/secure/` (Samsung's library); `sap/src/main/java/.../transport/secure/JavaWsmCrypto.java` (open source) | `SAMSUNG-BLOB.md`, `docs/re/WSM-PROTOCOL.md`, `re/wsm_model.py`, `sap/src/test/java/.../transport/secure/JavaWsmCryptoTests.java`, `wsm-test/`, `re/wsm-cli/` |
| Service codecs | `services/<name>/*.java` | `services/<name>/*.md`, `services/src/test/java/*Tests.java` |
| Routing | `services/router/WatchRouter.java` | `services/src/test/java/WatchRouterTests.java` |
| Android side | `app/src/.../app/` | `sim-test/` (simulated watch on the emulator), `app/test/ui-smoke.sh` (screens) |
| Diagnostics | `FrameRecorder`, `DiagnosticsExport` | `capture/decode-frames.sh`, CONTRIBUTING.md |

## Glossary

| Term | Meaning |
|---|---|
| SAP | Samsung Accessory Protocol: the transport between phone and watch, over Bluetooth RFCOMM. |
| Peer description | The first messages on a link: each side's versions, buffer sizes and modes. |
| WSM | Samsung's security library (`libwsm2.so`) and its handshake; closed source, audited (SAMSUNG-BLOB.md). Protocol reconstructed (docs/re/WSM-PROTOCOL.md); v2 also in open-source Java (`JavaWsmCrypto`). |
| ESAP key | The session key WSM stores for re-authentication without a full handshake. |
| AppCipher | WSM's per-connection message encryption, keyed by the provider and consumer ids. |
| Confirmation code | The 6-character code both sides derive from a WSM handshake; equal codes mean it succeeded. |
| Profile | A service's name on the link, e.g. `/system/NotificationService`. |
| Provider / consumer | The two roles of a service connection; the provider serves data, the consumer uses it. |
| Agent / component id | The number identifying one side's service in connection requests. |
| Session / channel | A service connection's lanes: the session id is in every frame header, the channel id names the lane's purpose. |
| QoS | A session's delivery mode; "reliable" (5) adds sequence numbers, acks and NAKs. |
| Capability discovery | The exchange where each side lists its services and component ids. |
| Host manager | The watch's settings and setup service (`/system/hostmanager`), JSON messages with a `msgId`. |
| SAFT | SAP File Transfer, used for photos, music, voice memos and contacts files. |
| OOBE | Out-of-box experience: first-time setup of a factory-reset watch. |
| Plugin | Samsung's per-model phone app (e.g. `gearnplugin` for the Watch3) that Watch Bridge replaces. |
