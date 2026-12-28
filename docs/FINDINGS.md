# Galaxy Watch 3 / Tizen — reverse-engineering findings

Goal: use Tizen Galaxy watches on current Android without Samsung's apps. Research started
2026-11-22.

## Start here

A chronological research log: each section records what was learned then, and later sections
correct earlier ones (marked "corrects §N" / "superseded by §N"). Protocol details live in the
specs, which this log points to instead of repeating:

- `ARCHITECTURE.md`: how the code fits together.
- `docs/services/SERVICES.md` and `docs/services/SAP-REGISTRY.md`: every service, its profile and channels.
- `services/<name>/*.md`: one spec per service, with source references.
- `SAMSUNG-BLOB.md`, `docs/re/WSM-PROTOCOL.md`, `docs/re/WSM-CALLSITES.md`: Samsung's WSM library, its
  audit, and the reconstructed protocol.

**Current state (2026-12-10):** the app passes its unit tests, the simulated watch for seven
watch models and its screen tests. On 2026-12-10 it set up a factory-reset Galaxy Watch3
(SM-R850) from the Android emulator and then connected to it normally (§71). Checked one by one
on that watch: notifications and replies, calendar, contacts, call log, incoming calls, find my
phone, alarms (no snooze offered), watch faces, weather, music control, installing a watch face,
sending photos and music to the watch, voice memos from the watch, dismiss sync, location, steps,
heart rate and blood oxygen to Health Connect, Edit on phone, the Messages app, calls from the watch,
internet through the phone and voice input; the rest is untried (FEATURES.md). It covers every
service docs/services/SERVICES.md marks implemented, including ECG behind consent, and has an experimental
open-source WSM v2 (§68), which logged in to the real Watch3 as well (§71). The protocol is expected to work on all Tizen watches from the Gear S2
on (§63–§64). Since 2026-12-12 the same watch runs with a real phone (a Xiaomi phone on Android 17)
and the 0.0.1 pre-release (§72).

### Contents by topic

- **Background and approach:** [§1 The immediate problem is solved (no RE needed)](#1-the-immediate-problem-is-solved-no-re-needed), [§2 Support timeline / why](#2-support-timeline--why), [§5 Prior research](#5-prior-research), [§6 The recurring blocker](#6-the-recurring-blocker), [§7 Recommended path](#7-recommended-path), [§35 Scope narrowed to the watches Samsung dropped (Tizen)](#35-scope-narrowed-to-the-watches-samsung-dropped-tizen-2026-11-22), [Artifacts](#artifacts-local-only-in-the-gitignored-private-folder)
- **Authentication and encryption (WSM):** [§4 Authentication: the key question, and it is CONDITIONAL](#4-authentication-the-key-question-and-it-is-conditional), [§8 Binary RE of libwsm2.so (2026-11-22, static analysis)](#8-binary-re-of-libwsm2so-2026-11-22-static-analysis), [§9 WORKING black-box WSM handshake](#9-working-black-box-wsm-handshake-2026-11-22), [§10 COMPLETE black-box crypto channel incl. data encryption](#10-complete-black-box-crypto-channel-incl-data-encryption-2026-11-22), [§23 Minimized the JNI-locked blob usage](#23-minimized-the-jni-locked-blob-usage-2026-11-22), [§24 Re-auth + session-key export added back](#24-re-auth--session-key-export-added-back-2026-11-22), [§26 Session key encrypted at rest + server-mode note](#26-session-key-encrypted-at-rest--server-mode-note-2026-11-22), [§27 Role switch implemented](#27-role-switch-implemented-2026-11-22), [§59 Privacy audit of the WSM libraries](#59-privacy-audit-of-the-wsm-libraries-2026-11-23), [§60 Open-source replacement for libwsm2_jni.so](#60-open-source-replacement-for-libwsm2_jniso-2026-11-23), [§61 libwsm2.so interface refined: types, handles, error codes](#61-libwsm2so-interface-refined-types-handles-error-codes-2026-11-23), [§62 WSM error codes: no human names in Samsung's apps](#62-wsm-error-codes-no-human-names-in-samsungs-apps-2026-11-23), [§65 WSM handshake and AppCipher formats, measured with wsmcli](#65-wsm-handshake-and-appcipher-formats-measured-with-wsmcli-2026-11-23), [§67 libwsm2.so call sites and trap proofs](#67-libwsm2so-call-sites-and-trap-proofs-2026-11-24), [§68 WSM protocol v2 reconstructed](#68-wsm-protocol-v2-reconstructed-2026-11-24)
- **SAP transport:** [§3 The watch link: Samsung Accessory Protocol (SAP)](#3-the-watch-link-samsung-accessory-protocol-sap), [§11 SAP transport scaffold](#11-sap-transport-scaffold-2026-11-22), [§28 Static-RE exhaustion pass](#28-static-re-exhaustion-pass-2026-11-22), [§29 Online research: sapd + the SAP service registry](#29-online-research-sapd--the-sap-service-registry-2026-11-22), [§30 Transport corrected per sapd + Samsung code](#30-transport-corrected-per-sapd--samsung-code-2026-11-22), [§32 Endpoint (component/agent) ID convention — resolved](#32-endpoint-componentagent-id-convention--resolved-2026-11-22), [§33 1-byte length field + peer description — resolved from Samsung code](#33-1-byte-length-field--peer-description--resolved-from-samsung-code-2026-11-22), [§34 All peer-description flavours + graceful failure](#34-all-peer-description-flavours--graceful-failure-2026-11-22), [§36 Compression — fully resolved from Samsung code, now supported](#36-compression--fully-resolved-from-samsung-code-now-supported-2026-11-22), [§37 Fragmentation — from Samsung code; fixes a wire-layout bug](#37-fragmentation--from-samsung-code-fixes-a-wire-layout-bug-2026-11-22), [§39 Reliability: acks, window, retransmission, NAK, duplicates](#39-reliability-acks-window-retransmission-nak-duplicates-2026-11-22), [§41 Phone-initiated service connections](#41-phone-initiated-service-connections-2026-11-22)
- **Host manager, connection and setup:** [§14 All services mapped; host-manager bus codec](#14-all-services-mapped-host-manager-bus-codec-2026-11-22), [§25 Silent connect to bonded watch](#25-silent-connect-to-bonded-watch-2026-11-22), [§45 Host manager connect sequence + WSM identity fix](#45-host-manager-connect-sequence--wsm-identity-fix-2026-11-22), [§55 Watch-profile setup flow](#55-watch-profile-setup-flow-2026-11-22), [§57 Setting up a brand-new watch: feasibility](#57-setting-up-a-brand-new-watch-feasibility-2026-11-22), [§58 New-watch setup mode implemented](#58-new-watch-setup-mode-implemented-2026-11-22), [§71 First real watch: new-watch setup on a Galaxy Watch3](#71-first-real-watch-new-watch-setup-on-a-galaxy-watch3-2026-12-10), [§72 First real phone](#72-first-real-phone-2026-12-12), [§73 Open protocol questions read from the Watch3 firmware](#73-open-protocol-questions-read-from-the-watch3-firmware-2026-12-14)
- **Watch services:** [§13 First service spec'd: notifications](#13-first-service-specd-notifications-2026-11-22), [§15 Light-tier providers done + channel-id map](#15-light-tier-providers-done--channel-id-map-2026-11-22), [§16 Medium tier: SAFT file-transfer engine](#16-medium-tier-saft-file-transfer-engine-2026-11-22), [§17 Medium tier complete: media transfer glue](#17-medium-tier-complete-media-transfer-glue-2026-11-22), [§18 Heavy tier (health), app plumbing, capture automation](#18-heavy-tier-health-app-plumbing-capture-automation-2026-11-22), [§19 Health -> Health Connect (open interop, no Samsung Health)](#19-health---health-connect-open-interop-no-samsung-health-2026-11-22), [§38 Incoming watch messages routed to handlers](#38-incoming-watch-messages-routed-to-handlers-2026-11-22), [§40 Weather, alarm, calendar, music control](#40-weather-alarm-calendar-music-control-2026-11-22), [§42 Call button "codes" — resolved from the plugin: there are none](#42-call-button-codes--resolved-from-the-plugin-there-are-none-2026-11-22), [§43 Health / step data](#43-health--step-data-2026-11-22), [§44 Full health history: Watch Bridge plays Samsung Health](#44-full-health-history-watch-bridge-plays-samsung-health-2026-11-22), [§47 Calendar: watch-side edits and reminder alerts](#47-calendar-watch-side-edits-and-reminder-alerts-2026-11-22), [§48 Location for the watch (/system/lbs-server)](#48-location-for-the-watch-systemlbs-server-2026-11-22), [§49 Internet for the watch (/system/webproxy)](#49-internet-for-the-watch-systemwebproxy-2026-11-22), [§50 Messages: reply/compose SMS from the watch (/app/minimessage)](#50-messages-replycompose-sms-from-the-watch-appminimessage-2026-11-22), [§51 Notifications: Samsung's real wire format (binary TLV v2), rewritten](#51-notifications-samsungs-real-wire-format-binary-tlv-v2-rewritten-2026-11-22), [§52 File transfer (SAFT) and the services on it](#52-file-transfer-saft-and-the-services-on-it-2026-11-22), [§53 Contacts](#53-contacts-2026-11-22), [§54 Call history for the watch](#54-call-history-for-the-watch-2026-11-22)
- **App, tests and tooling:** [§12 Tests](#12-tests-2026-11-22), [§20 Full app wired + buildable](#20-full-app-wired--buildable-2026-11-22), [§21 Named: Watch Bridge / io.github.nicosp.watchbridge](#21-named-watch-bridge--iogithubnicospwatchbridge-2026-11-22), [§22 Pre-capture readiness](#22-pre-capture-readiness-2026-11-22), [§31 Simulated-watch integration test — PASS](#31-simulated-watch-integration-test--pass-2026-11-22), [§46 Pre-pairing hardening](#46-pre-pairing-hardening-2026-11-22), [§56 Pre-pairing hardening round 2: tooling, safety audit, code review](#56-pre-pairing-hardening-round-2-tooling-safety-audit-code-review-2026-11-22)
- **Other Tizen watches:** [§63 WSM libraries across Samsung packages](#63-wsm-libraries-across-samsung-packages-2026-11-23), [§64 Service protocol across the Tizen watch plugins](#64-service-protocol-across-the-tizen-watch-plugins-2026-11-23), [§66 Version- and model-dependent messages across all Tizen watches](#66-version--and-model-dependent-messages-across-all-tizen-watches-2026-11-23)

## 1. The immediate problem is solved (no RE needed)

Galaxy Wearable on Android 17 sends you to the Play Store for the Galaxy Watch3 Plugin, which
says "not compatible". The cause is Google Play's target-SDK rule: the plugin's last build
(2.2.09.24012551, January 2024) targets API 33, and Play hides such apps from new users on newer
Android. The app itself runs on Android 17: a plain `adb install` of the Samsung-signed APK works.
Don't modify or re-sign it: the shared user id `com.samsung.accessory.wmanager`, signature
permissions and cross-app certificate checks would break.

## 2. Support timeline / why

Paid Tizen watch content ended 2024-09-30, free downloads in mid-2025, and Tizen watch services
on 2025-09-30. The watches keep working without new software. Samsung moved to Wear OS (every
watch since the Watch4, 2021); the Watch3 (2020) was the last Tizen watch.

## 3. The watch link: Samsung Accessory Protocol (SAP)

Classic Bluetooth RFCOMM (some BLE for discovery). SAP multiplexes services (notifications,
settings, health, file transfer, music, …) over one link. The plugin doesn't own the link:
connection, authentication and encryption live in Samsung Accessory Service
(`com.samsung.accessory`). Call audio is standard Bluetooth HFP, handled by Android.

## 4. Authentication: the key question, and it is CONDITIONAL

Accessory Service 3.1.96.61123 authenticates unless
`version <= 512 || shouldSkipSecurity(version, authMode)` (= `version >= 1025 && authMode == 0`).
The watch announces `authMode` (0 none, 3 WSM). [Resolved in §33: classic peer descriptions carry
no authMode, so classic watches above version 512 always authenticate.]

WSM lives in `libwsm2.so` (stripped arm64, wrapped by `com.sec.android.WSM` Client/Server):
commitment → client challenge → server challenge → client response → check, then session keys
and AppCipher. Its only run-time inputs are the two device identities: no password, account or
server. (Protocol v1 does use a secret built into the library: §68.) Legal
basis for the interoperability work: EU Software Directive art. 6, US DMCA 1201(f); Samsung's
library is never redistributed.

## 5. Prior research

- liebrandapps/SamsungAccessoryProtocol (Gear S3, 2017): a small JS SAP client with no
  authentication, so old Tizen devices accepted unauthenticated links. Open tension with §33:
  Samsung's phone always authenticates classic watches above version 512, so that Gear S3 either
  didn't enforce it or ran older firmware. Unconfirmed; Watch Bridge authenticates as Samsung
  does.
- sapd (javispedro; XDA "Figuring out Samsung Accessory Protocol internals"): connection and
  time sync without authentication; the crypto files are not published (§29).
- Gadgetbridge supports Galaxy Buds (also SAP), not Tizen watches.

## 6. The recurring blocker

Re-pairing a Tizen watch factory-resets it. With Samsung's services gone, **Reactivation Lock**
is the risk: a reset watch with it on needs a Samsung account check against servers that may not
answer. Check it (Settings, "Reactivation lock") before any reset. docs/capture/FIRST-SESSION.md is the
route that needs no reset (§46).

## 7. Recommended path

Don't reset a working watch; use a disposable lab watch for anything that resets. Capture tooling:
the Android emulator bridged to the PC's Bluetooth (Bumble, `bt-to-emulator.sh`), which records
every HCI packet. Superseded in practice by Watch Bridge's own diagnostics (§46, §56).

## Artifacts (local only, in the gitignored `private/` folder)

- `private/apk/`: Galaxy Watch3 Plugin 2.2.09.24012551, Galaxy Wearable 2.2.72, Accessory Service
  3.1.96.61123 (all Samsung-signed, certificate 34df0e7a…900a42); other plugins (§63).
- `bt-to-emulator.sh` / `bt-to-linux.sh`; emulator AVD `watch3test`.
- Decompiled sources: `re/decompile.sh` (jadx → `private/re/`); the specs' `$RE/...` paths.

## 8. Binary RE of libwsm2.so (2026-11-22, static analysis)

Capstone + pyelftools scripts in `re/` (wsm_symbols, wsm_core, wsm_trace, wsm_disasm, wsm_xref).
`libwsm2.so`: 752 exports, a statically linked BoringSSL, no network; `libwsm2_jni.so`: 36 JNI
wrappers onto `WSM_*` (Client/Server handshake, key export, AppCipher `encrypt2`/`decrypt2`,
re-auth). The daemon functions (`WSM_connect_to_daemon`, `is_WSM_connected`, …) are constant
stubs (§67).

What looked like an anti-RE wall, and what it turned out to be:
- The handshake reaches its crypto indirectly (§67: through the PLT, not obfuscated pointers).
- A white-box AES engine (`encBlock`/`decBlock`, `cbc_wb_*`, `WB_*`). Taken at the time as a
  baked-in master secret making a reimplementation "months, may not succeed". Corrected: it only
  wraps the exported session key locally (§67), protocol v2 is standard crypto (§68), and only v1
  uses a secret table (§68). `libSAP_sconeW_masi.so` is unrelated networking code (§62);
  `set_test_suite_identity` and the `c./s.identity` strings are a test hook and log fingerprints
  (§67).

The practical way out at the time: load Samsung's library as a black box (§9).

## 9. WORKING black-box WSM handshake (2026-11-22)

`wsm-test/` loads Samsung's arm64 libraries on the x86_64 emulator (ARM translation) and runs
client and server in two processes, exchanging only the handshake messages. Sizes 67, 136, 200,
67 bytes; both sides derive the same 6-character confirmation code, with identities we choose
and no Samsung server. Client and server must be separate processes (the library keeps
process-wide state). Raw key exports looked daemon-gated here; corrected in §31 and §65 (the
session must be finalised with `getESAPKey`).

## 10. COMPLETE black-box crypto channel incl. data encryption (2026-11-22)

AppCipher added to wsm-test: after the handshake each side creates an app key for the same
(provider, consumer) pair; encryption works both ways (17 bytes → 101). `encrypt` is in place and
needs headroom. With §9, the whole crypto layer works with Samsung's library as a black box.

## 11. SAP transport scaffold (2026-11-22)

First transport (`sap/`): RFCOMM UUID `a49eb41e-cb06-495c-9f4f-bb80a90cdf00`, frames
`[len][lenCRC][payload][payloadCRC]` with CRC-16/ARC (check value 0xBB3D, Samsung's table), the
2-byte SAP header, message types (auth 32/16/17/18, service connection 1–4). Several layout
guesses were wrong; corrected in §29–§30, §33 and §37.

## 12. Tests (2026-11-22)

`./run-all-tests.sh` started here: pure-Java transport tests (which caught fragmentation bits in
the wrong header byte) and the on-emulator WSM integration test. It now has 28 steps (README,
"Testing").

## 13. First service spec'd: notifications (2026-11-22)

First notification codec, from the plugin: a 1-byte header [version:4|type:4] and JSON bodies.
Superseded by §51: new notifications are binary TLV v2 (docs/services/notification/NOTIFICATION-WIRE.md).

## 14. All services mapped; host-manager bus codec (2026-11-22)

Most control functions are one host-manager JSON bus (276 `mgr_*` messages,
`services/hostmanager-messages.txt`), with dedicated providers for notifications, calls, media,
health and file transfer. Map: docs/services/SERVICES.md; envelope codec `HmJsonCodec`. The bus also
needs a 2-byte header (§45).

## 15. Light-tier providers done + channel-id map (2026-11-22)

Channel ids from the providers: calls 104, find my phone 103, alarm 100, calendar 101, reminder
103, weather 109, location 169, voice memo 2738 (camera is 127, not 4444: §29). The first call
codec guessed integer commands; corrected in §42. Registry: docs/services/SAP-REGISTRY.md.

## 16. Medium tier: SAFT file-transfer engine (2026-11-22)

First file-transfer codec, using Samsung's internal names (OpCode JSON 500–509). Wrong for
the wire; replaced in §52 (docs/services/SAFT-WIRE.md §0 lists what was wrong).

## 17. Medium tier complete: media transfer glue (2026-11-22)

A first music/gallery/voice helper on top of §16, also replaced in §52.

## 18. Heavy tier (health), app plumbing, capture automation (2026-11-22)

- Health: a first, plugin-only look (docs/services/health/HEALTH.md); the real wire format came later
  (§43–§44).
- App plumbing: the first `WatchService` / `ServiceChannel` / notification listener skeleton.
- Capture tooling (`capture/`): `capture.sh` (guided session with Samsung's apps), a Frida hook on
  AppCipher for plaintext, and `parse.py` → `DETAILS.md`. For a lab watch only (§46).

## 19. Health -> Health Connect (open interop, no Samsung Health) (2026-11-22)

Health data goes to Android Health Connect, the open on-device store, not Samsung Health. The
first mapping (`HealthMapping`) and a Kotlin writer that was never built; the platform-API
`HealthWriter` replaced it (§43–§44), and the unused mapping was removed on 2026-12-22.

## 20. Full app wired + buildable (2026-11-22)

The app first built and launched on Android 17: `MainActivity` → `WatchService` (connection, WSM,
per-channel AppCipher) → notification listener, call monitor, media, health. `CaptureConfig`
collects the values a capture should confirm. `app/build-app.sh` builds without Gradle.

## 21. Named: Watch Bridge / io.github.nicosp.watchbridge (2026-11-22)

Package `io.github.nicosp.watchbridge` (transport, services, app). Samsung's WSM Java classes keep
`com.sec.android.WSM`, because the native symbols (`Java_com_sec_android_WSM_*`) are bound to it.

## 22. Pre-capture readiness (2026-11-22)

Frida and a matching frida-server staged in `private/tools/`; `docs/capture/PRECAPTURE.md` (checklist,
Reactivation Lock first) and `capture/preflight.sh`. Lab watch only (§46).

## 23. Minimized the JNI-locked blob usage (2026-11-22)

Samsung's library is reached only through `WsmBlobCrypto`, behind the `WsmCrypto` /
`CipherChannel` interfaces; nothing else references `com.sec.android.WSM`. It is loaded only when
the watch needs WSM. `app/wsm-min/` declares only the native methods the app uses. The interface
later let an open-source implementation drop in (§68: `JavaWsmCrypto`).

## 24. Re-auth + session-key export added back (2026-11-22)

Reconnecting without re-pairing: after a first pairing the session key is exported and stored;
later connections re-authenticate from it (`WsmCrypto.exportSessionKey`, `reauthServerChallenge`,
`reauthVerify`). Re-auth formulas: §68.

## 25. Silent connect to bonded watch (2026-11-22)

`WatchService` is a foreground service (type connectedDevice) started at boot and on app update;
per remembered watch it reconnects with backoff (3–60 s) and re-authenticates from the stored key
(no longer: since §71 every connection is a fresh login).
Bluetooth ACL events trigger reconnects. It needs BLUETOOTH_CONNECT (Android 14 enforces it).

## 26. Session key encrypted at rest + server-mode note (2026-11-22)

`KeyVault` encrypts the stored key with a hardware-backed AndroidKeyStore AES-256-GCM key (so a
copy is useless on another phone; it is also left out of backups). Roles are per connection: the
phone connecting out is the WSM client; the server role exists because the same Accessory
Service runs on both ends and supports a role switch (§27).

## 27. Role switch implemented (2026-11-22)

An auth request with authType 1 asks the phone to switch to the server role; its packet is the
peer's commitment. `WsmBlobCrypto` holds a client or a server and switches on demand. Identity
order in the server role: §45.

## 28. Static-RE exhaustion pass (2026-11-22)

The peer description's field order (`SAFrameworkAccessory`) went into docs/capture/DECODE-HINTS.md.
What looked capture-only then (authMode offset, profile strings, call codes) was resolved
statically later (§29, §33, §42).

## 29. Online research: sapd + the SAP service registry (2026-11-22)

- sapd's crypto files (`wmscrypt.cc`, `wmspeer.cc`, key tables) are unpublished; its design notes
  match v1 (docs/re/WSM-PROTOCOL.md cites them as independent corroboration). GearBridge, galaxy-watch-revive and Gadgetbridge: no Tizen SAP support.
- The plugin's and Accessory Service's binary XML service declarations decode to the
  authoritative registry of profiles, roles, channels and QoS: docs/services/SAP-REGISTRY.md (camera is
  channel 127; health arrives on `/system/watch_pedometer`, channel 999, phone as consumer).
- From sapd: messages before authentication are raw (`[u16 len][body]`, no header or CRC); the
  watch's peer description (type 5) gets a reply (type 6); security frames are
  `[type][authType][AuthPacket]`; in v1 (peer version below 773) the watch speaks first;
  capability discovery runs on `/System/Reserved/ServiceCapabilityDiscovery` (channel 255, agent
  0xFFFF, control session 0x3FF); for most services the watch opens the connection to the phone's
  provider; the phone listens on `a49eb41e-…-aa80a90cdf4a` and `…bb80…cdf00` is the "nudge".

## 30. Transport corrected per sapd + Samsung code (2026-11-22)

- CRC is on only for version 513 or clMode 1 (`SAConnection.setCrcEnabled`); the length field is
  1 byte only for version ≥ 1025 with CSDU ≤ 256 (§33: never for our watches).
- Service message = `[flags][data]`: 0x04 AppCipher-encrypted (keyed by provider and consumer
  agent ids), 0x10 compressed (§36).
- `SapConnection` rewritten for the raw and framed phases, capability discovery both ways,
  watch-opened connections, our consumer services, per-QoS bodies; `SapListener` on the aa80 UUID.

## 31. Simulated-watch integration test — PASS (2026-11-22)

`sim-test/`: the real `SapConnection` and Samsung's library (client) against a simulated watch in
another process (server role), over a local socket on the emulator, written independently from
the protocol notes. It proves internal consistency and the real crypto, not a real watch's bytes.
Found at once: AppCipher keys failed because the session was never finalised; Samsung calls
`getESAPKey` on both roles after auth, and `WsmBlobCrypto` now does too. It now runs every stage
for seven watch models (README, "Testing").

## 32. Endpoint (component/agent) ID convention — resolved (2026-11-22)

Samsung (`SACapabilityServiceHandler.getCandidateUid`) picks component ids at random in
256..65279, unique and persisted; ≤ 255 is reserved, ≥ 65280 system, 65535 capability discovery
(acceptor = initiator = 65535, channel 255); remote services above 65279 are ignored. Provider
ids: `package.hashCode() & 0xFFFF`. aspVersion = major<<8 | minor. Our ids were 1..6 (reserved);
`SapService` now derives stable ids in range from profile and role.

## 33. 1-byte length field + peer description — resolved from Samsung code (2026-11-22)

The watch's first byte picks the flavour: 5–7 classic, 1–4 TLV, 19–22 TLV 3.3, 48 legacy. Gear
and Galaxy watches over RFCOMM send classic 5.
- Length field: CSDU is only in the TLV lite path; classic keeps CSDU = SSDU = 65531, so lengths
  are always 2 bytes for our watches.
- Classic layout: `u8 type, u16 ver, u16 sw, [u8 status: 6/7], u8 configCode (phone 2), u32 APDU,
  u16 SSDU, u16 sessions, u16 timeout, u8 tlMode, u16 tlWindow, u8 clMode`, four `;`-strings, then
  ≥ 518 a 36-byte unique id, ≥ 769 devCategory, ≥ 771 compression and service count. **No
  authMode and no CSDU.** Negotiation: numerics min, tlMode kept if equal else 0, clMode min,
  version min(1025, watch); authMode stays 3, so classic watches above 512 always authenticate.
- Fixed: the parser rejected the trailer after the strings; decisions used the watch's raw
  version instead of the negotiated one; the reply now mirrors Samsung's.

## 34. All peer-description flavours + graceful failure (2026-11-22)

`PeerHandshake` follows Samsung's two state machines: classic 5 → 6, then the watch's 9 (success)
or 8 + code when its version ≥ 769 (we had missed the 9); TLV probe/offer/answer (1–4, 19–22);
phone-opened links fall back to classic after 1.5 s of silence. TLV peer descriptions do carry
authMode, so a TLV watch announcing 0 at version ≥ 1025 skips authentication (Samsung's rule, §4). Error codes: 0 category not
allowed, 1 max connections, 2 in progress, 3 version. Failures raise `Rejected(reason,
permanent)`; a permanent one shows one "watch not supported" notice and retries every 30 min.

## 35. Scope narrowed to the watches Samsung dropped (Tizen) (2026-11-22)

Tizen watches only (Gear 2 … Watch3). Refused with a readable reason: the '0' legacy flavour (its
hard-coded identity is "S-Band", a fitness band) and SAP-Lite accessories (config codes 1–3,
bands). Kept: classic 5/6 + 9/8, phone-opened classic, TLV 3.3 and 2.x.

## 36. Compression — fully resolved from Samsung code, now supported (2026-11-22)

`SACodec` is plain zlib (`Deflater`/`Inflater`, default level, 65531-byte buffer). Send: if
compression was negotiated and the message is over 512 bytes (or sent compressed), deflate after
the flags byte, set 0x10, keep it only if smaller, then encrypt. Receive: decrypt, then inflate;
failure drops the message. Samsung's phone always offers compression; classic watches get it if
they offer it. `SapCompression` caps output at 65531 bytes (bomb guard).

## 37. Fragmentation — from Samsung code; fixes a wire-layout bug (2026-11-22)

- Transport fragmentation (tlMode bit 0) is never used: the phone negotiates tlMode 2
  (retransmission only). The data body is `[u16 seq][message]` for QoS 5 when tlMode has bit 1 or
  version is 513, else `[message]`. There is no separate fragment byte.
- The SDK fragments messages: the per-message header byte has bits 0–1 (00 whole, 01 first or
  middle, 11 last), 0x04 encrypted, 0x10 compressed. Pieces are SSDU − 100 when encrypted, else
  SSDU, each compressed and encrypted on its own; the receiver reassembles up to APDU.
- Fixed: our sapd-based body had an extra byte, so every service message would have been
  misparsed by a real watch. `SapFragments` implements this.

## 38. Incoming watch messages routed to handlers (2026-11-22)

`services/router/WatchRouter` routes each complete message by profile and builds replies;
`app/WatchActions` does the Android side; unhandled messages are saved as
`watch-data/unhandled-*`. Find my phone (no spec file; `services/findphone/FmpCodec`):
`fmp-startalert-req{time}` → ring + `fmp-startalert-rsp{result, reason}`; `fmp-stopalert-req` →
`fmp-stopalert-rsp`; the phone's "Found it" → `fmp-founddevice-req`. Bug found by the simulator:
sessions were matched by `SapService` object identity, so every app send would have failed; now
by profile and role.

## 39. Reliability: acks, window, retransmission, NAK, duplicates (2026-11-22)

From `SASmartAcknowledger`/`SASmartRetransmitter`: ack `[type][u16 seq]`, NAK
`[2][n][n × (u16 start, u16 end)]`, sequence 1..65535 wrapping to 1. Receive: deliver in order,
BlockAck after 1.5 s idle or 10 unacked; duplicate → not delivered, immediate BlockAck; gap → hold
up to 10 ahead and NAK the missing ranges every second (100 max). Send: window 10; NAK resends the
listed frames; 10 s without ack resends everything in flight; more than 10 retries fails the link.
`SapReliability` implements this (we used to ack everything at once, keep no retransmit buffer and
deliver duplicates).

## 40. Weather, alarm, calendar, music control (2026-11-22)

Specs: docs/services/WEATHER.md, ALARM.md, CALENDAR.md, MUSIC-CONTROL.md.
All plain JSON, plain `send`. Weather from Open-Meteo (no key; location rounded to 0.01°), mapped
to Samsung's icons. The alarm mirrors a ringing phone alarm from any clock app's notification.
Samsung's phone also opens provider connections itself to push (§41).

## 41. Phone-initiated service connections (2026-11-22)

Capability discovery records the watch's consumers too; `SapConnection.openService` opens a
connection to them (shared by concurrent opens, waits for discovery, reports rejection and
timeout); `send` opens the service when needed, and `ServiceChannel.send` is asynchronous and
ordered. Session ids are random in 1..992 (1021 for v770, 1022 below) like Samsung's
`SASession.generateUniqueId`; a request reusing one we hold is refused (clashes: §70).

## 42. Call button "codes" — resolved from the plugin: there are none (2026-11-22)

There is no call spec file; this is the reference. `sacallhandler`: plain JSON, plain `send`,
channel 104, dispatched by substring (reject, then request, then control command, then general):
- answer: `identifier_call_control_command` + `call_control_command` `"answer_call"`
  (`"answer_as_voice_call"` → `acceptRingingCall(0)`); other values ignored;
- reject / end: `identifier_reject_call` + `reject_call_number` → `TelecomManager.endCall()`;
- dial: `identifier_request_call` + `request_call_number` → ACTION_CALL;
- `general_command_id` + `general_command`: SILENCE_RINGER, CLS_MISSED_NOTI_WITHOUT_DB,
  GET_INFO_DURING_CALL, GET_CALL_IMAGE, MUTE_BUTTON_STATUS, REQ_CNAP_INFO, REQ_HDVOICE_*_STATUS,
  RSP_RAD_POPUP, UPDATE_SMARTCALL_ITEM;
- phone → watch: `call_state_change` as a string (`ringing`, `waiting`, `offhook`, `idle`),
  `call_state_change_number`, `acceptable` (ANSWER_PHONE_CALLS granted).

Our guessed integer commands and states would never have matched; `SaCallCodec`, `CallControl`
and `CallMonitor` follow this.

## 43. Health / step data (2026-11-22)

For a Watch3 (device type 10050) the plugin only relays channel-999 envelopes to Samsung Health
(`com.sec.android.app.shealth`); the legacy Gear record parser is never used. The plugin's own
parts (COMP header, capability for `wearable_manager`, the tile viewer's daily summary) are in
`HealthWireCodec` (docs/services/health/HEALTH-WIRE.md). Health Connect is written through the
platform API (`HealthWriter`). Samsung Health 6.24.1.031 was verified against APKMirror's listing
and decompiled for the other half (§44).

## 44. Full health history: Watch Bridge plays Samsung Health (2026-11-22)

The watch sends rows of Samsung Health's own tables as JSON, in envelopes Watch Bridge answers as
Samsung Health would: docs/services/health/SHEALTH-SIDE.md and `ShealthSync` (steps, heart rate, sleep
and stages, exercise, floors, stress). Records are upserted into Health Connect by the watch's
row id; the daily summary is only a fallback. The COMP header length is big-endian (00 0B).
Unknown until a real watch: which tables a Watch3 sends, how far back the first sync goes, step
bin width (1 min inferred).

## 45. Host manager connect sequence + WSM identity fix (2026-11-22)

- Every host-manager payload starts with a 2-byte header (00 00 whole; long messages split) that
  our codec lacked (`HmFraming`). `HostManagerSession` runs the plugin's connect sequence and
  answers the watch's requests; a never-send list (reset, locks, account, restore, …) is enforced
  in code. Spec: docs/services/hostmanager/HOSTMANAGER.md.
- WSM identities (`SASecurityUtil`): the remote identity is the watch's peer id (from the peer
  description) when the negotiated version is ≥ 770, else its Bluetooth address. The server's
  identity comes first: `Client(remote, local)`, `Server(local, remote)`; our role-switch server
  had them swapped.
- **Corrected 2026-12-10 (§71):** the local identity follows the same rule. From version 770 it
  is the phone's own peer id, the one it sends in its peer description
  (`SAFrameworkAccessory.getLocalAddress()` returns `SAPlatformUtils.getMyUniqueId()`); only below
  770 is it the Bluetooth address. This note used to say `BluetoothAdapter.getAddress()`
  throughout, and a real Watch3 refused that login.

## 46. Pre-pairing hardening (2026-11-22)

- Plain or secure per service, as the plugin's providers choose: plain `send` for notifications,
  calls, find my phone (whose location replies, which Watch Bridge doesn't send, are secure),
  music control and transfer, alarm, calendar, weather and location; `secureSend` for health
  (and later ECG); the host manager per message. (`SapService.secure`.)
- Main screen: status, setup buttons, per-feature switches, diagnostics export (no keys),
  companion-device association and presence.
- Safety: the old capture plan ("connect to new phone") resets the watch. docs/capture/FIRST-SESSION.md
  is the safe route (the phone the watch is paired with; Samsung's apps disabled reversibly);
  `capture.sh` is for lab watches only.

## 47. Calendar: watch-side edits and reminder alerts (2026-11-22)

Edits from the watch and event reminders on the public CalendarContract API (CALENDAR.md §8;
the platform's EVENT_REMINDER replaces Samsung Calendar's broadcast). The `DebugInject` test hook
(guarded by android.permission.DUMP, so only the system and `adb shell`) feeds messages through
the real router.

## 48. Location for the watch (/system/lbs-server) (2026-11-22)

docs/services/LOCATION.md; `LbsCodec`, `LocationBridge` (platform LocationManager). Opt-in,
off by default. Needs ACCESS_BACKGROUND_LOCATION ("allow all the time"): without it Android
withholds fixes from the background app.

## 49. Internet for the watch (/system/webproxy) (2026-11-22)

docs/services/WEBPROXY.md; `WebProxy` (8-byte frames, CONNECT tunnels, HTTP rewritten to
origin form). Samsung's proxy is an open proxy; ours allows only public unicast destinations on
ports 80 and 443 and refuses TRACE, with connection limits (WEBPROXY.md §6). Mobile-data requests
(sub 2) are treated as normal ones.

## 50. Messages: reply/compose SMS from the watch (/app/minimessage) (2026-11-22)

docs/services/MESSAGES.md. On a non-Samsung phone Samsung's plugin only honours sending; SMS
alerts reach the watch as notifications. Watch Bridge does the same. Email
(docs/services/EMAIL.md): Samsung disables it off Samsung phones, and mail notifications already
reach the watch, so it isn't implemented.

## 51. Notifications: Samsung's real wire format (binary TLV v2), rewritten (2026-11-22)

Corrects §13: new notifications are binary TLV, version nibble 2; v4 JSON is only for control
messages; the watch opens with INIT (v15). Spec and implementation:
docs/services/notification/NOTIFICATION-WIRE.md (`NotificationCodec`, `NotificationForwarder`).
Choices of ours: group notifications follow Android's group alert behaviour; blocking an app on
the watch doesn't clear the phone's copies; the dialer's call notification is left to the call
service. Unknown until a real watch: which attributes it requires.

## 52. File transfer (SAFT) and the services on it (2026-11-22)

Corrects §16–§17: SAFT is its own connection to `/system/filetransfer` with two channels (100
JSON `filetransfer-*`, 101 data), sender = provider; spec docs/services/SAFT-WIRE.md,
engine `Saft.java`, `SaftHub`, `MediaSaver`. The transport gained extra channels per service and
the `initiate` flag. Voice memo, gallery and music transfer use it (VOICEMEMO.md, GALLERY.md,
MUSIC-TRANSFER.md); music auto-sync is answered as disabled, gallery auto-sync is not answered
(as Samsung, §71). Reminders get Samsung's no-Reminder-app
answer (REMINDER.md).

## 53. Contacts (2026-11-22)

docs/services/CONTACTS.md: Samsung's plugin syncs contacts on non-Samsung phones too (AES key
per watch, JSON files over SAFT, live deltas). Unknown: whether the watch's requests carry
`crypt` (it decides the file mode).

## 54. Call history for the watch (2026-11-22)

Measured on the Android 17 emulator: READ/WRITE_CALL_LOG are hard-restricted (a Play-style
install can't get them), but a CompanionDeviceManager association with the watch profile
(COMPANION_DEVICE_WATCH role) grants them, together with SMS, contacts, calendar, phone, nearby
devices and notifications: one system dialog covers Watch Bridge's permissions. Call-log sync
follows Samsung's non-Samsung-phone loader (CONTACTS.md: newest first up to `callMaxCount`,
deltas, watch uploads applied except updates).

## 55. Watch-profile setup flow (2026-11-22)

- The system association dialog lists an already paired watch only for a single-device request
  with a MAC filter (CompanionDeviceDiscoveryService); a name pattern only scans, and a connected
  watch doesn't answer scans. So setup asks BLUETOOTH_CONNECT, picks the bonded Galaxy watch and
  associates by address (several → chooser; none → scan for a watch in pairing mode).
- The watch role grants 13 runtime permissions and notification-listener access, but not the
  battery exemption, location or Health Connect; the app asks for those separately.
- Presence is observed by association id.

## 56. Pre-pairing hardening round 2: tooling, safety audit, code review (2026-11-22)

- Tooling: compatibility options (Samsung's behaviour by default; shown in diagnostics), raw
  frame capture (off by default: plain frames carry message contents),
  `capture/switch-to-watchbridge.sh` / `restore-samsung.sh`.
- Safety: host-manager sends are checked by `HostManagerSession` and again at the router;
  `ServiceChannel` refuses the host manager; destructive messages of other services are never
  built.
- Code review (three independent reviewers) fixed, among others: per-connection termination (it
  used to end every session of a profile, failing the link ~110 s later); an opener woken before
  its sessions were active (the earlier intermittent simulator failure); SAFT races; notification
  text conversion and package visibility; data-sync edge cases in contacts, call log, SMS,
  calendar, location and the web proxy (which now also blocks the phone's own networks).

## 57. Setting up a brand-new watch: feasibility (2026-11-22)

docs/services/hostmanager/OOBE.md and OOBE-WEARABLE.md: feasible offline, except with Reactivation
Lock on (needs a Samsung account and a server code: refused). Galaxy Wearable needs no server to
pair; its only blocking network step is downloading the plugin, which Watch Bridge replaces.
Danger: the setup screen's "reset your watch" popup sends `mgr_reset_device_req`, which stays
forbidden.

## 58. New-watch setup mode implemented (2026-11-22)

Opt-in at three levels: the user picks "Set up a new watch"; the watch must report it was reset;
Reactivation Lock must be reported off. The one-shot release of the end-of-setup message is
checked at the router's send point. Details: OOBE.md (status and §7); guide docs/capture/NEW-WATCH.md.
Needs a resettable watch to confirm.

## 59. Privacy audit of the WSM libraries (2026-11-23)

SAMSUNG-BLOB.md, reproducible with `re/wsm_audit.py`: `libwsm2.so` imports only memory, string,
lock and log functions plus file reads of `/dev/urandom` / `/dev/random`, a stderr write and
`syscall(278)` (getrandom); no network, dlopen, exec or Android APIs. The JNI bridge only touches
its own arguments. At run time the library logs step codes, its version (2.2.13) and identity
fingerprints. `app/build-app.sh` accepts only audited hashes (`env.sh` `WSM_AUDITED`).

## 60. Open-source replacement for libwsm2_jni.so (2026-11-23)

`app/wsm-jni/wsm_jni.c` re-implements the JNI entry points the app uses, from the disassembly of
Samsung's bridge, including its length checks (v1/v2 sizes), return values and memory handling
(SAMSUNG-BLOB.md, "The open-source bridge"). Built with `WSM_JNI=open`; the simulated watch passes
with it, and it is the default when the Samsung APK isn't present.

## 61. libwsm2.so interface refined: types, handles, error codes (2026-11-23)

The recovered C interface is in `app/wsm-jni/wsm.h`: return types (`WSM_destroy` and
`WSM_destroyAppKey` return int; `encrypt2`/`decrypt2` a sign-extended 32-bit length);
`WSM_set_protocol_version` sets the flag that picks the v1 or v2 implementation; handles are
random 31-bit integers in linked lists, not pointers; error codes are library-wide constants
(-1..-27, -42, -112, -200..-261, -500, -503, -901..-908) with no names in the binary.

## 62. WSM error codes: no human names in Samsung's apps (2026-11-23)

None of Samsung's apps names the native error codes; the Java wrapper only prints
"error code : N". One hint: -1 from `WSM_Client_checkClientResponse` means the response didn't
verify. Correction to §8: `libSAP_sconeW_masi.so` is "Scone", a networking library (STUN/TURN,
relay), not the white-box crypto.

## 63. WSM libraries across Samsung packages (2026-11-23)

`re/compare-plugin-wsm.sh`: every Tizen watch plugin (gearnplugin 2.2.09.24012551, gearoplugin
2.2.03.23121551 for Gear S2/S3/Sport, geargplugin 2.2.05.24020151, gearpplugin 2.2.07.24020151,
gearrplugin 2.2.08.24012551; all Samsung-signed) embeds the byte-identical Accessory Service
3.1.96.41110, whose WSM libraries match the audited ones in all ABIs. So the SAP/WSM stack is the
same for every Tizen watch. The Gear S plugin also embeds a call provider (no WSM).

## 64. Service protocol across the Tizen watch plugins (2026-11-23)

`re/compare-plugin-services.sh` compares the declared services and the service classes at
bytecode level (jadx output differs per APK even for identical bytecode).
- Galaxy Watch, Watch Active and Watch Active2 declare exactly the Watch3's services and
  channels. Gear S lacks Bixby (channel 301) and stickers (channel 107), neither implemented.
- Watch Active2's plugin is the Watch3 plugin under another package name.
- Galaxy Watch and Watch Active share code; against Watch3 they add LTE messages (call
  forwarding, eSIM, mobile network) and lack a few newer ones. Every message Watch Bridge sends
  exists in them, except ones on its never-send list.
- The Gear S plugin differs most but keeps the same handshake keys, minus features those watches
  lack.

Conclusion: the protocol should work unchanged on Galaxy Watch, Watch Active and Watch Active2,
very likely on Gear S2/S3/Sport (older firmware unverified). LTE features are not implemented.

## 65. WSM handshake and AppCipher formats, measured with wsmcli (2026-11-23)

`re/wsm-cli/` (re/wsm-cli/README.md) runs a phone-side and a watch-side session in two processes
against the audited library on the emulator.
- `WSM_createAppKey` fails until `WSM_getESAPKey` was called after authentication (§31).
- v2 handshake: 67, 136, 200, 67 bytes, header `[02][type][len]`, types 6, 0, 1, 2. v1: no
  commitment; 70, 102 and 35 bytes, header `[00][type][len]`.
- AppCipher v2: payload + 84 bytes; a 32-bit little-endian counter in clear at payload length +
  16; everything else changes on every encryption; every byte is authenticated. Formats: §68.
- AppCipher v1 is much weaker: 16-byte blocks with padding, deterministic (the same IV for every
  message on a channel), CBC-like, no MAC (bit flips are accepted). §68: an all-zero key.
- Neither version checks replays or order.
- Watch Bridge uses v1 only for watches below SAP version 773. Which models those are is not
  known: no watch's SAP version has been seen yet, and the simulator assumes 770 only for the
  Gear S2 (every other profile ≥ 1025, i.e. v2). This is Samsung's protocol; nothing to change, but
  worth knowing. (2026-12-10: a real Galaxy Watch3 reports SAP version 1025, so v2; §71. Other
  models are still unmeasured.)
- (2026-12-13) The cut-off is Samsung's: Samsung Accessory Service's `SASecurityManager` sets
  WSM protocol 1 below 773 and 2 otherwise. Its constants name the versions: 513 = SAP 2.1,
  769/770/771 = 3.1/3.2/3.3, 773/774 = 3.5/3.6, 1025 = 4.1 (the highest it supports). On the
  watch the version is in the firmware: Watch3 R850XXU1DWK2's `libsap.so` (package sap-1.14.1)
  sets 0x401 in `protocol_handler_v2_new` and in the peer-description packets. So it goes with
  the firmware, not the model; Samsung publishes no SAP version per firmware or Tizen version.
  Reading the same place in the last firmware of a Tizen 4.0 watch (Gear S3, Sport) and of the
  Gear S2 (Tizen 2.3.2) would settle which watches need Samsung's library; not done yet.
- (2026-12-14) The Gear S3 frontier's last firmware, R760XXU2FTD4 (April 2020, Tizen 4.0.0.7,
  package sap-1.12.0), also sets 0x401 = 1025 (SAP 4.1) in `protocol_handler_v2_new` and in
  `pack_peer_description`, like the Watch3. A Gear S3 updated to it uses the open-source WSM v2;
  one on older firmware may not. Its rootfs.img is ext4 that 7-Zip can't open; e2fsprogs'
  `debugfs -R 'dump <path> <out>'` reads it. The Gear Sport (same platform, last Tizen 4.0)
  very likely speaks 4.1 too; still unread, as is the Gear S2.
- (2026-12-14) Its services, compared with the Watch3's firmware (R850XXU1DWK2) by the SAP
  profile ids in every binary: all 21 that Watch Bridge serves and that appear as strings are
  in both, and the Gear S3 adds only `/system/emailnotification` (email, not implemented). Its
  host manager (`w-manager-service`) knows a subset of the Watch3's messages (302 of 312; it
  lacks the Find My Mobile config, silent disconnect, SIM state and widget-disable ones) and
  has the same `eula_passed_devices`, `preinstalled` and `support.safety.solis` handling.
  About as many of its binaries read the reported vendor (106, Watch3 112), including the
  reminder app's `isConnectedWithOurCompany` gate, which Watch Bridge's default vendor
  "samsung" passes. Its health service has the same common sync (`COMMON_SYNC_MSG_V45`,
  `wearable_message`, `long_term_sync`), its alarm alert reads `snzCount`/`snzRepeat` and its
  weather consumer the same keys. Nothing found that Watch Bridge would have to do
  differently; checked from strings, not decompiled.
- (2026-12-14) The Gear S2 sport's launch firmware, R720XXU2AOJ3 (October 2015, Tizen 2.3.1,
  package sap-1.7.4), announces 0x302 = 770 (SAP 3.2) as both versions in its peer
  description (`pack_peer_description`, found through its log string: `protocol_handler_v2_new`
  sets none in this build). That is below 773, so a Gear S2 on this firmware speaks WSM v1 and
  needs Samsung's library. Its last firmware (Tizen 2.3.2, 2017) is still unread and may be
  newer.
- (2026-12-14) The Tizen version each of these firmwares reports, from its own
  `/etc/config/model-config.xml` (`tizen.org/feature/platform.version`): Gear S R750XXU1ANJ4
  2.2.1.3, Gear S2 R720XXU2AOJ3 2.3.1.0 (its `/etc/tizen-release` says 2.3.0), Gear S3
  R760XXU2FTD4 4.0.0.7, Watch3 R850XXU1DWK2 5.5.0.2. The Tizen-to-WSM table (GET-SAMSUNG-LIBRARY.md) lists
  only these four.
- (2026-12-13) First older data point: the Gear S (SM-R750, not supported) on its October 2014
  firmware R750XXU1ANJ4 (package sap-1.0.140) announces protocol version 0x206 = 518 in
  `pack_peer_description` (u8 type, u16 protocol version, u16 software version, as
  `SapMessages` reads it; the packet carries the 36-byte unique id that 518 adds). So that
  watch speaks WSM v1 and would need Samsung's library. In that build
  `protocol_handler_v2_new` sets no version; the peer description is the place to read.
- (2026-12-13) The same firmware's watch-side WSM library (`libwsm.so`, samsung-wsm-0.1.0,
  v1 only) matches docs/re/WSM-PROTOCOL.md's v1 where it calls OpenSSL: P-256 keys, HMAC-SHA-256
  with 32-byte keys, and AppCipher v1 as AES-128-CBC with a zero key; its session key takes
  1000 iterations and 32 bytes, PBKDF2's parameters
  (docs/re/WSM-PROTOCOL.md, "The watch's side"). The secret table `T` was not touched.
- (2026-12-13) The Gear S is an older generation, not an older model of the supported family.
  Galaxy Wearable's model table maps "Gear S" with "Gear", "Gear 2", "Gear 2 Neo" and "Gear 2
  Lite" to `com.samsung.android.gear2plugin` with a second package,
  `com.samsung.android.gear2smodule` ("Gear2SModule"); "Gear S2", "Gear S3" and "Gear Sport"
  map to `gearoplugin`. Its entries carry `29, 2021` where `gearoplugin`'s carry `34, 2024`,
  probably the last Android version and year supported (not confirmed). `gear2plugin`
  2.2.02.16033141 (APKMirror, Samsung's certificate, the same as `gearoplugin`'s) is only the
  settings app: no service declarations, no bundled modules, and `/system/version` the only
  SAP profile name in its code. The services are in `gear2smodule` 2.2.02.16033141
  (APKMirror, the same certificate), which bundles ten service apps like the newer plugins
  (Accessory Service, HostManager, `ap_goproviders`, `ap_saproviders`, …). They declare 31
  profiles; 22 are also the Watch3's (docs/services/SAP-REGISTRY.md), with the same roles: host
  manager, notifications, calls, messages, calendar, contacts, alarm, music and music
  transfer, gallery (2.1 against 3), find my phone, location, web proxy (2 against 2.1), file
  transfer, voice memo, firmware update, Bluetooth feature exchange, pedometer. Gear S only:
  `/system/weather` (the Watch3 uses `weather2`), `/system/setting`, `/system/texttemplate`,
  `/system/logs`, `/system/favorites`, `/app/camera`, `/system/bigdata`, `/system/ma`,
  `/system/watch_pedometer11`. Watch3 only: ECG and blood pressure, reminders, `weather2`,
  `/wearable/cameracontrol`, the capability-discovery session (from SAP 771; the Gear S
  speaks 518), `skmsa`, `vrcontroller`.
- (2026-12-13) The Gear S's messages compared with Watch Bridge's (the protocol names in our
  codecs that the Watch3 plugin also has, looked up in the module's apps; `ap_goproviders` and
  `ap_saproviders` decompiled for calendar, calls, contacts and gallery):
  - Same: context, file transfer, web proxy, voice memo, Bluetooth exchange, notifications;
    alarm, find my phone, music transfer and pedometer lack one newer message each.
  - Same core, newer additions missing: messages (send, status, alerts, read and deleted; no
    message-history start date or group chat), calendar (the same messages and vCalendar
    event text, without our `WATCHUID:` and `ORIGINALSTART:`), music control (no app list or
    queue), location (no NTP time or location-setting switch), host manager (the setup flow:
    first connection, terms, settings sync, clocks, app order and install; about half our
    messages are later additions; their fields were not compared).
  - Different: calls (no call-state, answer or reject messages: the call screen ran over
    Bluetooth hands-free; only general commands such as silence, voicemail and reject with a
    text go over SAP), contacts (an older pull protocol: `contacts-fetch-req`,
    `favorites-fetch-req`, `logs-fetch-req`, `lastcall-req`), weather (the older
    `/system/weather`; about 60% of `weather2`'s field names), gallery (no sending photos to
    the watch; camera to phone only, `sacamera-*`). `/system/setting` and `/system/texttemplate`
    not looked at.
  - Underneath: SAP 518, which our transport models but has never run, and WSM v1 through
    Samsung's library.

  This is why the supported range starts at the Gear S2: the Gear S (and the Gear 2 family on
  the same companion) is an older generation, with a different companion app, protocol
  version, WSM version and several older services, and nothing of it has run against
  Watch Bridge. It is doable: most everyday features would need small changes, contacts and
  weather new code, calls the hands-free link. It needs someone with a Gear S to test, as
  every Watch3 step did on a real watch.

## 66. Version- and model-dependent messages across all Tizen watches (2026-11-23)

Four passes over the five plugins (and Samsung Health 6.24) for every place where the phone's
messages depend on the watch (Tizen or protocol version, features, model). Each gap was checked
in Samsung's code before changing anything.

Handled now:
- Transport: the watch's service versions are kept; the gallery duplicate check only from 3.0.
- Health: older capability forms (no `wearable_message`), `REMOTE_*` names at exactly 4.01, the
  Gear S2's fixed receiver, and below protocol 4.51 the old reply form, SYNC_DATA only, no
  REQUEST_DATA, no sync without `long_term_sync`.
- Host manager: legacy user agreement below Tizen 3.0, `mgr_first_connection_res` as a reset
  flag, standalone stop, `sync_required` 2, acks only older plugins send, `release.version` echo,
  time zone / time / locale pushes (HOSTMANAGER.md).
- Calls (Gear S): reject with a text and contact-name lookup. Notifications (Gear S): MESSAGE
  after INIT with the creation time, once per watch (NOTIFICATION-WIRE.md §6). Messages: status
  resends only from protocol 2. Contacts: photo rows without data_id/version below platform 4.0.

Same on the wire in all five plugins: SAFT keepalive, music control and transfer, voice memo,
location, web proxy, weather, alarm, calendar, find my phone, the notification format, call
state.

Open: health history below protocol 4.51 (Gear S2/S3/Sport: the legacy Gear sync path, saved as
`unhandled-*` for a capture); quick-reply templates; weather GEO_* keys the Gear S plugin sends;
`support_features` only when `peer_attached` has `feature` (unconfirmed; we always reply);
per-message images in MessagingStyle notifications.

## 67. libwsm2.so call sites and trap proofs (2026-11-24)

docs/re/WSM-CALLSITES.md: a static map of every way code reaches each export (`re/wsm_callsites.py`)
and a run-time proof (`re/wsm-trap-test.sh`: breakpoints at chosen functions, then the WSM test
and the simulated watch with both bridges).
- The library calls its own exports through the PLT (2,844 calls), so "no direct call" proves
  little; earlier scans were incomplete for that reason and because capstone stops at data inside
  .text unless skipdata is set.
- The daemon functions are constant stubs nobody calls; 418 exports have no call site at all.
- White-box AES only wraps the exported session key (`WSM_getESAPKey`) and unwraps it in
  `createAppKey`; the handshake runs with every white-box function trapped. The WSM code's own
  crypto is BoringSSL through the PLT, so it can be traced by interposing it (§68).
- `set_test_suite_identity` is an unused test hook; the `c./s.identity.%08x` log lines are
  crc32-style fingerprints.

## 68. WSM protocol v2 reconstructed (2026-11-24)

docs/re/WSM-PROTOCOL.md (the reference), model `re/wsm_model.py`, tracer `re/wsm-cli/trace.c`. Tracing
the library's BoringSSL calls gave every input and output; the independent model reproduces every
traced run byte for byte.
- v2 is standard crypto (P-521 ECDH with a commitment, HMAC-SHA-512 confirmation, HMAC-SHA-256
  session and AppCipher keys, AES-256 counter mode + HMAC-SHA-512) with no embedded secret, and so
  is v2 re-authentication. This overturns §8's estimate. Watch Bridge implements it in Java
  (`JavaWsmCrypto`, experimental, behind a developer switch; GET-SAMSUNG-LIBRARY.md, "Which watches need it"). (Since
  2026-12-10 it is the default for v2 watches; §71.)
- v1 derives its MAC keys through a table of secret values decrypted by the library's white-box
  AES; it is not extracted, so v1 watches keep Samsung's library.
- AppCipher v1 in wsmcli's flow is AES-128-CBC with an all-zero key; one known plaintext block
  reveals the IV and with it the channel (to confirm in the app's flow).

## 69. Two third-party tools: TizenInstaller and WatcherManager++ (2026-11-24)

Read statically (unpacked, not run); neither touches pairing or WSM.

- **TizenInstaller 1.0** (Windows, by Vilementar; a PyInstaller bundle of a Python 3.13 script
  and Samsung's `sdb.exe`): over Wi-Fi debugging it pushes the package to `/opt/usr/apps/tmp/` and
  runs `pkgcmd -i -t tpk|wgt -p <file> -w` ("mount install"), falling back to `pkgcmd -i`,
  `pkgcmd -i -G` and uninstall + reinstall. Nothing bypasses signatures (its own messages: -32
  "Certificate not registered for this watch DUID", -3 "Invalid Root CA chain"), so it installs
  store-signed packages only, as our Bluetooth install does (docs/services/INSTALL.md). It
  shows a face with `launch_app com.samsung.w-home watchface wf_set wf_id "<id>"`.
- **WatcherManager++ 1.5.1** (`fi.fluid.watchermanager`): Fluid's "Watcher" phone companion
  re-signed by a third party. It gives a watch face calendar, weather (forecast.io, long dead) and
  location over `/system/watcher` (channel 131) through Samsung's Accessory SDK, and carries a
  different watch app ("classy_watch", 2014, Tizen 2.1).
  - **Third-party companions need Samsung's framework interface.** The SDK binds to Accessory
    Service (`ISAFrameworkManager`: makeFrameworkConnection, registerComponent(Ext),
    createServiceConnection, serviceConnectionResponse, write, sendAppAuthenticateRequest, …;
    `ISAFTManager` for files). Hosting such apps would mean implementing that binder interface
    (service side in private/re/accessory-src). In this 2014 SDK `write()` has no secure flag.
  - **Watch apps bundled in phone apps.** Galaxy Wearable installs `assets/*.wgt` from phone apps
    that declare `com.samsung.WATCH_APP_TYPE.Integrated`; Watch Bridge could do the same
    (store-signed only).
  - **Expired store signatures.** The bundled app's chain (`GEAR2 PROD Public Signer/CA Class`)
    was valid 2013–2020. `TizenPackage` classifies it STORE without looking at dates; whether
    watches accept expired store chains is unknown (INSTALL.md §3).

## 70. Session number clashes (2026-11-24)

Both sides pick session numbers for the connections they open at random from the same space
(Samsung's `SASession.generateUniqueId`, checked only against its own sessions), and a request
reusing a number the receiver holds is refused (`SASessionManager`: "Session ID collision
detected. Rejecting the service connection request!"). So when both open connections at once, as
just after capability discovery, a clash is possible and the opener has to try again.
- Found as an intermittent simulated-watch failure (the phone had picked 15 for ECG as the
  simulated watch asked for 14/15). The simulated watch now avoids numbers in use, reopens after
  a refusal, and refuses clashes itself.
- The phone already retried connections it opens on demand. The consumer services it opens at
  connect (health sync, ECG) were never reopened after a refusal; now they are (twice at most).
  The simulated watch refuses the first ECG request every run to exercise this (`ECG_CONN_OK`).
- `sim-test/build.sh` keeps the full log of a failing run in `sim-test/out/failed/`.
- Running the simulator with the open-source WSM on both sides (`SIM_WSM=java`, faster than the
  library's isolated process) made simultaneous opens frequent and exposed two more phone bugs:
  a refused consumer request kept its session numbers reserved, so the watch's own requests on
  them were refused every time (the host manager never connected); and an on-demand open
  (sending a file) failed outright on a refusal. The phone now frees refused numbers and retries
  an on-demand open once; the simulated watch never asks again for a number that was refused.

## 71. First real watch: new-watch setup on a Galaxy Watch3 (2026-12-10)

A factory-reset Galaxy Watch3 (SM-R850, firmware R850XXU1DWK2, SAP version 1025, WSM v2) was set
up from Watch Bridge on the Android emulator. The PC's Bluetooth adapter was handed to the
emulator with Bumble's HCI bridge (`bt-to-emulator.sh`; run it without sudo). Setup reached "ready to finish",
survived a force-stop at that point, finished, and the watch then connected normally. Six things
the simulated watch had not caught:

- **Bonding first.** Without a bond, Android tries a temporary pairing when opening RFCOMM and the
  watch refuses it. Pair the watch through the companion-device dialog before connecting. At
  about −100 dBm the link kept timing out; it worked at about −85 dBm.
- **WSM local identity.** From version 770 the phone's identity is its own peer id, not its
  Bluetooth address (§45 corrected). Watch Bridge's peer id is a UUID derived from the phone
  address (`SapConnection.localUniqueId`), and `wsmLocalIdentity()` feeds it to both WSM
  implementations.
- **Discovery on a reserved session.** From version 771 Samsung sends no connection request for
  discovery. Both sides use reserved session 1020 with reliability off
  (`SACapabilityManager.createReservedSession`, `startCapexSync`). One side waits for the
  other's query: the side that lists more services than its peer, or with equal counts the side
  with role 1 (`I/g.java`; `SapConnection.capWaitsForQuery`). Samsung gives up after 10 seconds without a query; Watch Bridge sends
  its own instead (`SapConnection.startReservedCapability`).
- **Role flags.** From version 774 the role byte in a discovery answer carries flags: bits 0–1
  are the role (0 provider, else consumer), bit 2 socket support, bit 3 message exchange
  (`SACapabilityUtils`). The watch sends 4 and 5, and we had read its whole list as empty. Our
  answers now set bit 2, as Samsung does by default. They also cover only the profiles asked
  for, grouped in one application record, with a placeholder record (component 65280) for each
  one we lack (`sendCapabilityDiscoveryMessage`, `createDummyRecord`). Only query types 2 and 3
  carry a checksum.
- **The feature exchange on `/system/bcmservice`.** The watch opens the host-manager
  connection only after the phone has opened `/system/bcmservice` (channel 222) and exchanged a
  few Bluetooth facts. Until then it waits on "Continue on your phone". Spec:
  `docs/services/BCMSERVICE.md`.
- **Open our services only after answering the watch.** Watch Bridge opened its consumer services
  (feature exchange, health sync) as soon as the watch's discovery answer arrived, a few
  milliseconds before its own answer to the watch's query. The watch then got a request naming a
  component it didn't know yet and refused it with status 1: the feature exchange on the first
  try, health sync on every try. On the reserved session Watch Bridge now waits until both
  directions are done, or 2 seconds if the watch asks nothing (`openConsumersWhenReady`). Both
  services then connect at the first request.
- **Pairing.** WatchService never opens RFCOMM to an unbonded watch: it waits for the bond, and
  it listens for bond changes itself, so a recreated activity can no longer lose the result.
  Before, presence observing could start the service before the bond existed, and its retries
  got in the way of the pairing.
- **No re-login with a stored key.** The watch never started one, and Watch Bridge waited 5
  seconds for it on every connection. Samsung's phone does not use it either: its client sends
  the commitment and runs the full handshake on every connection (`SASecurityClientFsm`;
  `SASecurityClientStateHandler.initializeClient` uses the stored key only for message keys
  after login). Watch Bridge now does the same and stores no session key (`KeyVault` removed;
  keys left by older versions are deleted). A reconnection logs in about 330 ms after the link
  is up. The WSM switch therefore applies from the next connection.

New-watch setup on the real watch answered two open questions in `docs/services/hostmanager/OOBE.md`:
setup restarts after a lost link before Finish (U-O7), and after Finish the watch connects as an
ordinary set-up watch.

Also fixed: on Android 17 a companion-device association without a stored name returns the
device profile as its display name, and the status line showed
"android.app.role.COMPANION_DEVICE_WATCH".

**Open-source WSM on the real watch.** With the developer switch on, the same watch logged in with
`JavaWsmCrypto` (§68) and no Samsung library loaded, in about 170 ms. The host manager, discovery,
the feature exchange and a notification all worked as with Samsung's library. It is now the
default: v2 watches (SAP version 773 and later) need no Samsung library, which the app asks for
only when a v1 watch connects or the switch is turned off. The setup checklist no longer lists the
library.

**Notifications.** Forwarding works on the real watch. Low-importance (silent) notifications
are now kept on the phone unless the user turns on "Notifications: also send silent ones"
(`NotificationForwarder.skipQuiet`). The emulator's "Physical keyboards configured" notice had
been reaching the watch. When Android groups two notifications from one app, the second one
reached the watch's list without a pop-up.

**Calendar.** Works on the real watch in both directions of sync. On connecting (here, after a
reinstall) the watch sent `calendar-sequence-req`, `calendar-change-req` and 14
`calendar-listwithoption-req`, and showed the phone's test event. A change on the phone was pushed
as `calendar-update-ind` and acknowledged by `calendar-update-ack` about 2 seconds later. One bug:
Watch Bridge registered its calendar observer only once, so if calendar permission was granted
while it ran, phone changes were never pushed until a restart. `CalendarBridge.start` now retries
the registration on every calendar message. Pushes, acknowledgements and each request's `msgId`
are logged.

**Contacts and call history.** Work on the real watch. With the permissions granted, on connecting
Watch Bridge sent the contacts file and the call-history file over SAFT (`SAContactJSONFile….zip`,
`SALogsJSONFile….zip`), and the watch listed the contact with a phone number and all three
calls. As with Samsung, contacts without a phone number are left out. The contacts and call-log
observers had the calendar's bug (registered once, never retried after a permission denial);
both now retry.

**Calls.** With READ_PHONE_STATE, ANSWER_PHONE_CALLS and CALL_PHONE granted, an emulated incoming
call (`adb emu gsm call`) showed on the watch with the contact's name. The watch then asked for
more details (`GET_INFO_DURING_CALL`, `UPDATE_SMARTCALL_ITEM`, `REQ_CNAP_INFO`, `GET_CALL_IMAGE`,
`REQ_HDVOICE_INCOMING_STATUS`); the call screen worked without them. Since 2026-12-10 Watch Bridge
answers the ones Samsung's Watch3 plugin answers from data any app can read, in its formats:
`GET_INFO_DURING_CALL` (contact name, emergency or voicemail number, `PHONE_TYPE`),
`GET_CALL_IMAGE` (`get_caller_ID_response`: the contact photo scaled towards 216x216, JPEG 90,
Base64) and a `MUTE_BUTTON_STATUS` query. A Galaxy Watch3 ringing for an emulated call asked for
both and got them. Its own log shows them used: `CALL_SAP_PROVIDER_REQUEST_CONTACT_NAME`,
`PHONE_TYPE_GSM`, and `CALL_SAP_PROVIDER_REQUEST_CALLER_ID` followed by the call app's
`_updateCallerImageCb`, with the incoming-call screen carrying on normally. That held for a contact
without a photo (the 0x0 reply) and for one with a 480x480 photo, sent as 240x240 (6460 B JPEG),
with no image error in the watch's log; the screen itself could not be captured over sdb. Once,
right after a watch restart, the watch's call service (`CALL_CONSUMER`) started with the call and
sent its requests before its SAP connection had settled (`CONNECTION_ALREADY_EXIST`): the phone
answered all three, but none showed in the watch's log. The next call, with the service running,
got them all. Whether Samsung's phone fares better there is unknown. The mute query comes when a
call is answered: with the emulated call accepted on the phone (`adb emu gsm accept`), the call
app ran `sendRequestGetMuteStatus` on `offhook`, got `MUTE_BUTTON_STATUS` "false" and applied it
(`call_consumer_set_mute_to_cm() [0]`). Tapping mute on the watch during that call logged
`callMute` and one request to the phone, but the watch handles mute on its own HFP microphone: with
the emulator's Bluetooth carrying no call audio (`SCO NOT OPENED`, `isEndedByScoNotOpened[1]`) it
closed its call screen and showed "Check on phone". Mute from the watch needs a real phone to test. The
rest need Samsung's own phone software (HD voice, network caller name, Smart Call spam ID) and are
left unanswered quietly, as is `MUTE_BUTTON_STATUS` with a value: another app can't mute the
phone's call. Answering from the watch was not testable here: the watch sent no
`call_control_command` over SAP. It also has a hands-free (HFP) link to the phone, which is the
likely route for answering, and the link stalled and dropped about 20 seconds later. That
points to the emulator Bluetooth setup, not Watch Bridge, and needs a real phone to confirm.

**Find my phone.** Works: `fmp-startalert-req` rings the phone (up to 3 minutes), and
`fmp-stopalert-req` stops it. Each request and the reason ringing stops are now logged. One
early stop came from the watch itself, 1.5 s after a start it sent just after reconnecting
(the watch had been moved out of range); the next start rang normally.

**Alarms.** Google Clock's ringing alarm on Android 17 posts its notification with
`NO_CLEAR|FOREGROUND_SERVICE` but without `FLAG_ONGOING_EVENT` (since Android 14 a
foreground-service notification may lack it), so `AlarmMirror` never saw it. It now accepts any of
the three flags, and also picks up an alarm already ringing when the listener connects. Verified on
the watch: the alarm shows (`alarm-alert-ind` on), Dismiss on the watch (`dismiss-alarm`) presses the
clock's own Dismiss and the alarm stops, and the watch is told it ended. The watch offered no
Snooze, although we send `snz` 1; the top side button also sent `dismiss-alarm`. Cause unknown:
the watch decides this itself. Not `unlimitedSnooze`: sending 3 (a newer Samsung Clock's version)
instead of -1 changed nothing.

**Sending photos and music to the watch: works.** The watch's Gallery and Music apps did take
the file, but our sender threw away their answer. They save the incoming file hidden, as
`.<name>` (for example `.42.jpg` in the watch's `media/Images` folder), and the watch names the
`filetransfer-setup-rsp` after that file: we send `"fileName":"42.jpg"` and get back
`{"msgId":"filetransfer-setup-rsp","fileName":".42.jpg","reason":-1,"result":0}`. Our sender
matched the answer by name, so it ignored it and failed with reason 4 after the 10 s setup timer.
The watch's package manager keeps the name we send, which is why contacts files and package
installs worked. Samsung's sender (`FTProviderImpl`) never looks at the name in a setup answer: it
takes it for the file in progress. `Saft.java` now does the same for the setup answer, the
`complete-req` and a `cancel-req`. Verified on the watch: a photo shows in the watch's Gallery and
a song plays in its Music app; each takes about a second. Found by reading the watch's own log:
on a retail watch `dlogutil` is refused, but the sdb shell user is in group `log` and can read
`/dev/log_main` and `/dev/log_system`.

Also from the log: with auto-sync off, Samsung never answers the watch's
`gallerytransfer-start-req` (`SAGalleryTransferFTService`), so we no longer answer it either. Music
still answers its start request as disabled.

**Share with.** Photos and songs shared from any app ("Send to watch" in the share sheet,
`ShareActivity`, as Samsung's `SAGAlleryShareActivity`) go through the same path as the Photos
and Music buttons. Verified from Google Photos up to the transfer above.

**Voice memos from the watch: work.** The first one was refused: the phone checked free space
on the file it was about to create, and Java reports 0 bytes for a file that doesn't exist, so
every file from the watch failed with "no room" (reason 11). The simulated watch didn't catch it
because its test uses its own receiver. The check now measures the folder (`Saft.freeBytesFor`).
After a reconnect the watch sent the memo again by itself: 56 KB, a valid 4.8 s AAC recording,
saved to `Recordings/Sounds/Gear`. On the factory-reset watch, Voice Recorder first asked on the
watch for storage and microphone permission. A 16:28 disconnect in the same session was a radio
link loss ("Link loss", −111 dBm, watch log), not a protocol fault; the phone reconnected by itself.
Pictures from the watch use the same receive path; the Watch3's Gallery shows no "send to phone",
so how to start one is still open.

**Dismiss sync: works both ways.** A notification removed on the phone (snoozed, or a text
message whose conversation was opened) disappears from the watch: Watch Bridge sends READ for its
seq, as Samsung does. Clear all on the watch (type 9) clears the forwarded notifications on the
phone. Once, after an 8 s link drop, the watch's INIT listed two test notifications as cleared and
Watch Bridge removed them from the phone, as Samsung does with the INIT clear lists; whether they
had been cleared on the watch is unknown, so the INIT log line now shows what the watch reports. "Show on phone" arrives as type 4; the test notification
came from Android's shell, which has nothing to open, so opening an app is not confirmed yet. The
watch shows text messages without that button. Watch Bridge now logs Show on phone and the
removals it sends.

Fixed in the process: Watch Bridge restarted its seq numbers at 229378 after every restart (an
update, a crash), as Samsung's in-memory counter does. A new notification then took the number of a
card still on the watch and replaced that card. The last seq is now kept across restarts. A
notification re-sent after a restart under a new seq still shows once on the watch, which
supports the spec's guess that the watch recognises repeats by their window id. One update posted
two minutes after a reconnect was not forwarded and could not be reproduced (later updates were).

**Location: works.** Location sharing on, with background location allowed. After each
connection the watch asks for GPS and network positions (`/system/lbs-server`). With a test
position set on the emulator, the first GPS fix went to the watch 4.5 s later and the watch then
stopped asking; the network request stopped at once (the emulator has no network location). Watch
Bridge now logs the first fix of each request and how many it sent, never the position.

**Health: steps work.** The first syncs returned 0 records while the watch had none. After a short
walk the next sync returned 3 records with one step bin; Watch Bridge wrote them to Health Connect,
which shows 16 steps from Watch Bridge, the same count as the watch. A heart-rate and a blood
oxygen measurement on the watch came in the next sync: the heart rate reached Health Connect, but the
oxygen reading sat in a table Watch Bridge did not read, `com.samsung.shealth.tracker.oxygen_saturation`
(its value is `spo2`, a percentage, per Samsung Health's data manifest). Watch Bridge now writes it
as an OxygenSaturationRecord and logs the names and row counts of the tables in
each sync, never their values. Sleep and exercise are not checked yet.

**ECG: not testable on this watch.** It has no ECG app, and it announces no ECG service
(`/app/health/samd/ecg`) when it connects. Samsung's ECG Monitor was offered only in some countries
and is activated from Samsung Health Monitor on the phone.

**Edit on phone (watch faces): works.** Touch and hold the watch face, swipe left, tap Edit on
phone. The watch sends `mgr_launch_watchface_req` inside `mgr_app_message_delivery_req`; Watch
Bridge only logged it, so nothing happened, and the watch then ignored the button ("already sent
request. waiting for response." in its log) until it was restarted. Watch Bridge now opens its
Watch faces screen and answers `mgr_launch_watchface_res` "success", as Samsung does
(docs/services/hostmanager/WATCHFACES.md). Found by reading the watch's own log over sdb.

**Bixby: needs Samsung's servers and account; not something Watch Bridge can redirect.** Holding
the Home key opens Bixby's first-time setup ("onboarding"), which shows a Home key settings screen
and goes no further. The watch's log (over sdb) shows why:
- the watch has no Samsung account (`account_query_account_by_package_name` fails), so onboarding
  never completes;
- the watch's Bixby provider looks for the phone's Bixby agent over SAP (`__findPeerAgent`, up to
  20 tries 16 s apart) and finds none, because Watch Bridge answers the capability query for
  `/system/BixbyVoiceSAPService` and `...2` with "not available", as Samsung does without it;
- Bixby's provisioning keeps `sa_api_server_url`, `sa_auth_server_url` and a list of Bixby engine
  URLs, all empty here. The first two match the address fields of the phone's
  `/bixby/bixbyvoice/saLogin` command (Samsung account servers), but no Samsung plugin we have
  ever sends that command; the engine URLs come from Samsung's provisioning;
- the voice engine is "BixbyClientEngine 3.4.40" over gRPC, with Opus audio and speech made on
  the server.

The programs themselves cannot be read over sdb (their folders are closed to the debug shell).
Pointing Bixby at another server would mean standing in for Samsung's account, provisioning and
gRPC voice servers, whose protocol is undocumented: not pursued.

**Messages app and calls from the watch: work.** A new text written in the watch's Messages app
reached Watch Bridge on `/app/minimessage` and went out through the phone (`SmsBridge`, radio
result OK). A call started on the watch is placed by Android itself: the watch dials over
Bluetooth's hands-free profile, Android's Bluetooth service starts the call and routes its audio
to the watch, and Watch Bridge passes the call states to the watch on `/system/callhandler`. The
test number could not be reached, so the call ended after a moment, as it should.

**Internet through the phone and voice input: work, after a fix.** With the watch's Wi-Fi on,
voice input (the microphone in the watch's input selector) stopped at Samsung's privacy policy
screen with no text: its terms were never agreed on this watch (`wis_stt_tos_is_N66_agreed`
fails), so it downloads them first, and that download never finished over the watch's Wi-Fi (why
is unknown: the debug shell has no internet of its own to test with). With the watch's Wi-Fi off
the watch goes online through `/system/webproxy`, and there Watch Bridge refused every
connection: `LocalNetworkGuard` lists the phone's networks, which needs `ACCESS_NETWORK_STATE`,
and the app never declared it, so each check failed and was treated as "refuse". With the
permission declared the watch reached Samsung's push server and the weather service, then voice
input loaded the terms from `tos.samsung-svoice.com`, sent speech to
`cs-us2-rel-http-n66.samsung-svoice.com`, and the dictated text went out as an SMS. The proxy now
logs each connection's host and port (never paths or contents), and the guard logs why it refuses
when its check fails. Voice input uses Samsung's speech servers directly (the "N66" engine, as
Bixby); it needs no Samsung account. With the watch's Wi-Fi back on, dictation still worked and
its speech again went through the phone: while the watch is connected to the phone, it uses the
phone for this even with Wi-Fi on. The failed attempt with Wi-Fi on sent nothing to the proxy at
all, not even a refused connection, so the terms download went another way and stalled; why is
unknown, and once the terms are agreed it is no longer needed.

What the refusing proxy affected (every refusal is in the phone's log): the watch's own requests
to Samsung's push service (`gld.push.samsungosp.com`), the weather service, Samsung Health
insights, Samsung's app-update check (`vas.samsungapps.com`, during the Bixby tests), and
device-management and certificate servers (`dir-apis.samsungdm.com`, `pinning.secb2b.com`) after
one reconnect. None of the other results in this section depended on them: the Galaxy Store test
used the watch's Wi-Fi and its requests succeeded; Bixby and the store's install both stop at the
watch's own missing Samsung account; and everything else runs over the Bluetooth link without the
proxy. With these requests now going through, the watch may behave differently than in the tests
above, for example by checking for software updates. The bug went unnoticed because the tests
exercise `WebProxy` without the app's `LocalNetworkGuard`.

**Camera remote.** Not testable on this watch: the Watch3 has no Camera Controller app, which the
watch's side of the camera remote needs, and the Galaxy Store on the watch lists no apps any more
(below). Tried later with the app installed from a file: §81.

**Galaxy Store on the watch.** Opens and works as a catalogue: over the watch's own Wi-Fi it
reached Samsung's servers (every request HTTP 200) and listed watch faces, but no apps. Installing
fails: the store asks the watch's Samsung Account app for a token, and there is no account on the
watch ("Samsung account not signed in host"), so it asks to connect the phone over Bluetooth,
although the watch is connected. With Samsung's apps, the phone's Samsung account is signed in on
the watch; Watch Bridge doesn't do that, as it would mean signing in to Samsung's account servers.
Faces can be installed from a file instead (docs/services/INSTALL.md).

**Watch faces.** Work: the list comes from the watch (`mgr_apps_info_res` clock list), and a
tap switches the face (`mgr_clock_set_idle_req`, confirmed by `mgr_clock_set_idle_res`).

**Installing a watch face.** Works. A 2017 Galaxy Store web face ("Mr.Time : Space Black",
`.wgt`, 101 KB, distributor `GEAR2 PROD Public Signer Class`, expired December 2020) installed
from Developer options: `mgr_wapps_install_data_req` (`reason` 0) came 0.3 s after the request,
the SAFT send for `/system/hostmanager` was taken at once, and `mgr_wapps_install_res`
(`returncode` 1) arrived about 9 s later, followed by the updated face list with the new face
first. The watch shows nothing while installing; the face could then be chosen on the watch.
So the watch ignores certificate expiry, and phone-to-watch SAFT works: the photo and music
failure above is specific to those profiles (docs/services/INSTALL.md). The web face's
older Gear category (`com.samsung.wmanager.WATCH_CLOCK`) is now recognised as a face.

**Music control.** Works on the real watch. With a player that publishes a MediaSession (a
throwaway test player), the watch's music screen showed the title and artist; Pause, Play and Next
on the watch reached the player (`onPause`, `onPlay`, `onSkipToNext`), and the new state and
track went back to the watch. The watch subscribes to now-playing while its music screen is open.
Players that publish no MediaSession show nothing: on the emulator that was YouTube Music while
signed out, and Chrome. Pushes and subscriptions are now logged.

**SMS replies.** Works through the notification: with READ_SMS and SEND_SMS granted, an
emulated SMS (`adb emu sms send`) showed on the watch as Google Messages' notification, and Reply
on the watch (with a quick response) came back as notification action 1 with the text. Google
Messages sent it (stored as a sent SMS) and the updated notification went back to the watch. Not
yet tested: sending from the watch's own Messages app (`send_message` on `/app/minimessage`,
sent by Watch Bridge itself).

**Weather unit.** Watch Bridge now honours Android's own temperature preference (Regional
preferences, the locale's `mu` extension) before falling back to the region; before, an English
(United States) phone always got Fahrenheit. Verified: with the app locale
`en-US-u-mu-celsius` the watch gets Celsius, without it Fahrenheit (the unit sent is now logged).

**Simulated watch.** From version 771 it now behaves like the real Watch3: it offers
`/system/bcmservice` 2.0 and asks the phone about it, refuses a connection request that arrives
before the phone has answered its query (`CONN_EARLY_FAIL`), runs the feature exchange
(`FE_OK`), and opens the host manager only afterwards. It also asks for every profile it uses in
one query, as the real watch does, since the phone now answers only the profiles asked for. The
frame decoder (`FrameDecoder`) knows reserved session 1020. The simulated-watch integration run
passes for every watch profile (528 checks, 2026-12-10).

**Capability race in the phone (fixed).** The open-source-WSM simulator failed about two runs in
five, locally and on CI: right after authentication the phone started its reader thread before
registering reserved session 1020, so a watch that sent its capability query at once had it
dropped (`data on unknown session 1020`). The phone then waited 2 s for a query that never came,
opened its services early, and the watch refused them (`CONN_EARLY_FAIL`). `SapConnection.start()`
now registers the session before the reader starts, and sends its own query at most once. A real
watch that answers that fast would hit the same race. Separately, CI lost the first lines of some
runs' logs (its emulator logs everything at verbose level), so `sim-test/build.sh` now streams the
simulator's log to a file instead of reading the ring buffer afterwards, and CI keeps
`sim-test/out/` when the emulator job fails.

## 72. First real phone (2026-12-12)

The 0.0.1 pre-release (signed release APK from GitHub) on a Xiaomi phone with Android 17, with the
Galaxy Watch3 from §71 moved over from the emulator. Read from two reports (Send a report) and what
the user saw:

- **Installing.** Play Protect blocks the APK when it is opened from the browser: it blocks apps
  from browsers, messaging apps and file managers that declare RECEIVE_SMS, READ_SMS, a
  notification listener or an accessibility service
  ([Google's guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)).
  Pausing Play Protect or `adb install` gets round it. READ_SMS was dropped after this and came
  back in 0.0.4 for message history (GitHub build only); the notification listener alone
  triggers it anyway. Android then greys out notification access
  ("Restricted setting") until App info ▸ Allow restricted settings.
- **Moving the watch.** The watch, set up with the emulator, reported itself reset to the new
  phone, and normal mode stopped as designed. Setup through "Set up a new watch" and Finish
  worked. The main screen now offers Set up for such a watch instead of a dead end.
- **Connection.** Up for hours with the open-source WSM v2. The watch dropped the link twice
  ("bt socket closed", after 8 and 12 minutes); Watch Bridge reconnected after 54 s and, the
  second time, 31 minutes later when the watch came back. The services in use exchanged messages.
  The errors, all since fixed:
  - Health (`/system/watch_pedometer`): the phone's open was accepted after 11 s, past the 8 s the
    phone waited; it closed the late accept and the watch refused the retries (status 1). The
    phone now waits 30 s for this service (`SapService.openTimeoutMs`). All services also shared
    one sending thread that did the open itself, so every send, notifications included, waited
    behind it. Samsung's accessory framework also sends everything for a watch through one queue,
    in order (`SAMainQueue`, drained one message at a time by `SADispatchController`), but never
    opens a service there: an app opens first, and `SASocket.send` fails if it isn't connected.
    `ServiceChannel` now does the same: one queue, and a service that isn't open is opened on the
    side, its messages joining the queue in order once the watch accepts.
  - Location (`/system/lbs-server`): the watch stops tracking (`cmd` 2, once per method) and then
    closes the service; stopping flushed an empty batch each time, so the phone opened the service
    again and the watch refused it. Stopping now sends only fixes still waiting.
  - Music: six "Broken pipe" sends while the watch was away. Sends are now skipped while the link
    is down.
  - GPS assistance: the watch refused `gpsPlus.dat` twice with reason 9 and accepted it once. Its
    location plugin (`libSLP-lbs-plugin-consumer`, read from the watch over sdb) accepts the file
    only while a "ready to receive" flag is set, and sets it when it handles our
    `lbs-gps-plus-rsp` with `result:1` ("gps_plus_rsp OK. ready to receive file"); it also needs
    enough free storage. The file offer goes on `/system/filetransfer`, so it can overtake the answer:
    offers 1 ms and 27 ms after the answer were refused, one 55 ms after was accepted. After a refusal
    the watch drops the request (the same cleanup as a "no file" answer) and closed
    `/system/lbs-server` within 200 ms both times. Once the flag is set it has no deadline for the
    file. The phone now waits 500 ms after the answer (`GpsPlus.send`). Samsung's phone offers the
    file at once (`SALbsServerProviderImpl.java:359-373`), but through the Samsung Accessory app. Separately,
    the watch's GPS records each injection (`nLTO_LastDownloadTime` matched our accepted send to the
    second) and logs "LTO data valid for One day. Not allowing forceful injeciton" [sic] within a
    day of one, for its own Wi-Fi download.
  - After updating to 0.0.2 nothing reconnected: the phone didn't deliver `MY_PACKAGE_REPLACED`
    (Xiaomi blocks it without Autostart), opening the app started only its screens, and the
    service started 6 minutes later, when tapping the watch in Bluetooth settings brought the
    link up and Android reported the watch present. The main screen now starts the service when
    a watch is set up and it isn't running.
  - `/system/bcmservice` refused once (status 1) at the 09:37 reconnect. The phone opens it (the
    watch's `weconnd` provides it); the watch took 16 s to ask for the phone's services, and after
    2 s without that question the phone opened its services anyway, naming a component the watch
    didn't know yet (as §71). The retry after the question was accepted. The phone now waits up to
    30 s for the question, and opens made on demand wait for it too.
- **Health sync works with the real phone.** Every sync until 11:05 had empty tables (the watch
  had counted no steps yet, its own log said 0 at 10:23). Once it had, steps, distance and
  calories burned reached Health Connect. Heart rate, sleep and exercise are not checked on this
  phone yet.
- **Calls on the real phone.** Calling from the watch works once Android's call audio to the
  watch is on (it had to be turned off and on again in the watch's Bluetooth settings). An
  incoming call shows on the watch, and when the caller hangs up the watch's call screen closes at
  once. Answering and rejecting on the watch are not tried yet.
- **Watch faces on the real phone.** Switching, reordering and customising a built-in face work. Removing is not tried yet.
- **"Show on phone" from a notification** opens the app on the real phone.
- **Phone restart:** the watch reconnected without opening Watch Bridge (BootReceiver on the Xiaomi phone).
- **Calls.** The watch's call app refuses to call ("enable call audio") while Android's
  hands-free (HFP) link to the watch is down, before asking the phone anything; turning Calls off
  and on in the phone's Bluetooth settings is the workaround. The health check now shows that
  link.
- **Store.** The watch's Store "Show on phone" (`mgr_install_host_app_req`, `GearApps://App`) was
  ignored; it now opens Galaxy Store where there is one and otherwise says to use the Store on
  the watch.
- **Look.** Xiaomi's default theme draws switches the same colour on and off. The app keeps the
  phone's own theme.
- **New text from the watch's Messages app** (0.0.4, 2026-12-13): `send_message` went out as an
  SMS (`respond_message_status` status 2) and the watch acked each step.
- **Message history** (0.0.4, 2026-12-13): turned on while the watch was connected, it read 64
  texts and sent them in two `AlertNotificationItemMessage`s (31 KB and 8 KB, `acquainted:true`),
  and the watch acked both, but none showed. The `InitialSyncTimeInd` of that connection's
  handshake was still the first attach (history was off then), and the watch drops texts older
  than it. 0.0.5 sends `InitialSyncTimeInd` with the start of the 30 days before the texts when
  history is turned on mid-session, and the watch takes it outside the handshake: on 0.0.6,
  turning history off and on while connected brought the old texts to the watch (2026-12-13).
  Updating alone didn't, as the phone kept the acked texts as sent; the next version sends the
  history once more after updating.
- **Silence and missed calls from the watch** (found by Android Lint, 2026-12-13):
  `TelecomManager.silenceRinger()` and `cancelMissedCallsNotification()` need
  MODIFY_PHONE_STATE, which only system apps and the default dialer get, so both watch commands
  (`SILENCE_RINGER`, `CLS_MISSED_NOTI_WITHOUT_DB`) failed with a SecurityException that was only
  logged. Now (`RingerMute`): the ring stream is muted until the call is answered or ends (or the
  phone restarts), and the dialer's missed-call notifications are dismissed through notification
  access. Not tried on a real call yet.
- **Calendar edits from the watch** (0.0.6, 2026-12-13): an all-day event created in the watch's
  Calendar app appeared in Google Calendar on the phone, then edited on the watch into a timed
  event it showed at the right time, then deleted on the watch it went from the phone. Each was
  one `calendar-gearchange-req` (the new event with `WATCHUID`, the edit and delete with the
  phone's `UID`, the delete with `ISDELETED` 1), answered by `calendar-gearchange-rsp`, applied,
  and followed by a `calendar-update-ind` the watch acked. The watch sends `DTSTART`/`DTEND` as
  local time without `Z` (`yyyyMMddTHHmmss`); for the all-day event, the local time of UTC
  midnight with `ALLDAY` 1, which Watch Bridge parses back to UTC midnight as Android wants.
  The event's reminder fired on the phone and went to the watch as `calendar-action-ind` (acked);
  snoozing it on the watch sent `calendar-action-req` with `action` "snooze", answered with
  success and nothing else, as there is no phone-side snooze off Samsung phones. (Since commit
  cf153d0, 2026-12-13, Watch Bridge alerts the watch again itself 5 minutes after a snooze;
  CALENDAR.md §8.)
- **Reconnect speed** (reports to 0.0.6, 2026-12-13). Once the watch was reachable again, the phone
  connected within 0.3–1.5 s; the long gaps in the connection history ("54/77/94 s after it went
  down") were the watch being away, a re-pairing, or an app update. Two delays were Watch Bridge's:
  after a drop with the watch still near, the reconnect loop noticed only at its next 15 s poll
  (11–13 s lost); and a loop waiting out its backoff (up to 60 s) was not woken when the watch's
  Bluetooth link came up or the companion-device presence reported it in range. Now a drop, the
  link coming up and presence wake the loop at once (not the signals its own connect attempt
  causes), and there were no periodic retries any more (until 2026-12-21, below): a drop, the link coming up or presence
  start a short burst (an attempt, then retries after 3, 6, 12, 24 and 48 s), the service
  starting or the screen turning on one attempt, and between them the loop waits for the next
  signal, so a phone away from its watch makes no connection attempts. The burst stays because
  the 12:08 drop closed the watch's connection with its Bluetooth link still up: no further
  signal came, and only a retry reconnected it.
  A report from 2026-12-14 (0.0.6) showed the retries themselves stretched while the phone slept:
  after a 06:23 drop the attempts came at 06:27 and 06:31, because the waits run on a clock that
  stops in deep sleep and nothing kept the phone awake once the link was gone. After a drop
  Watch Bridge now holds a wake lock for at most 30 s (released on reconnecting), which covers
  the first attempt and the retries after 3 and 6 s (a failed attempt takes about 5 s); later
  retries happen when the phone next wakes.
  2026-12-21 (Xiaomi, Android 17, Watch3 R850XXU1DWK2): the watch coming back gives **no signal**. Back beside
  the phone with the phone's screen off, it stayed disconnected for nearly 10 minutes, until the screen turned
  on; wrapped in foil and unwrapped, for 5 minutes until the test ended. The first was with the maker "Generic" in the
  feature exchange, the second with "samsung" (docs/services/BCMSERVICE.md, "Call audio"), so the
  LE advertisement the watch sends only to a "samsung" phone made no difference. While the watch is away
  an alarm now starts one attempt every 3 minutes, and every 15 after the first half hour
  (`WatchService.tryAgainLater`); Android may deliver it later while the phone is idle.
  2026-12-28: a watch that was off for days wasn't noticed for a while after it was turned on. **Try now** on
  the main screen (`WatchService.tryNow`) tries every 5 s for a minute (`TryNow`),
  then says it couldn't reach the watch; the 3-minute attempts start again.
  Checked the same day with the watch in foil, 3 minutes after the last failed attempt: the alarm's attempt
  found the unwrapped watch with the phone's screen off, and call audio followed 6 s after the connection.
- **Phone alarms from the Xiaomi Clock** (0.0.7 and 0.0.8, 2026-12-14). On 0.0.7 a report logged
  how the Xiaomi Clock (`com.android.deskclock`) posts its notifications: the ringing alarm has
  no category, so `AlarmMirror` ignored it and the watch never rang. Its rule is now package,
  channel `channel_id_deskclock_alarm` and a full-screen intent, and every known clock app has
  a rule of its own (docs/services/ALARM.md, which also has Samsung Clock and the ColorOS
  Clock, read from their APKs). On 0.0.8 a Xiaomi Clock alarm showed on the watch, and
  dismissing it on the watch stopped it on the phone. The watch offered no snooze, as with
  Google Clock (§71), although the Clock has a Snooze button and Watch Bridge sends `snz` 1.
- **Why the watch offered no snooze** (2026-12-14). The watch's log during an alarm (sdb) showed
  its alert app read `snz = 1` and then had no snooze icon. Its code (firmware R850XXU1DWK2,
  `alarm-mobile-alert-solis`, read with IDA) shows Snooze only when `snz` is set and `snzCount`
  > 0: the watch reads `snzCount` as the snoozes left, where the Clock copy in Samsung's plugin
  counts the snoozes done. Watch Bridge sent 0; it now sends the count `snzRepeat` stands for
  (3). With 0.0.9 the watch offered Snooze for a Xiaomi Clock alarm, and pressing it snoozed
  the alarm on the phone (2026-12-14).

## 73. Open protocol questions read from the Watch3 firmware (2026-12-14)

The open questions in the service specs were checked against FINDINGS and the real-watch logs,
then against the watch's own code: Galaxy Watch3 firmware R850XXU1DWK2, read with IDA. Each spec
now marks what was answered there; the main results:

- **Host manager** (`w-manager-service`). The watch never reads `deviceid`. It knows a phone by
  the `btMac` in `mgr_watch_info_req`: `is_initialed_watch` is true when that address is not in
  its list of phones that finished setup (filled by EULA-finished), so a watch set up by another
  phone or app looks "reset" too (§72); the app now says the watch "doesn't know this phone
  yet". Its "connected" point (consumer services started) comes
  after the host-status exchange or a matching status timestamp, only for a known `btMac`; it
  has no handshake timer. `hmVer` is only stored, `timestamp` is an opaque string, and
  `mgr_host_status_res` is applied only when `preinstalled` is missing or "true". Every
  `mgr_sync_init_setting_req` field is optional (`tablet` turns Smart Relay on, `safety` turns
  SOS on). HostStatus `deviceFeature` values enable or disable watch apps that name a `vendor`
  or `requiredDeviceFeature` (but see §75: until 0.0.26 the watch never applied Watch Bridge's). The Watch3 always takes the "solis" SOS path:
  `mgr_setting_safety_message_req` and `mgr_first_connection_res` are not in its firmware.
- **SOS** (`com.samsung.emergency-message` and its companion; documentation only, Watch Bridge
  keeps SOS off). The Home key starts SOS only when `db/wms/safety_enable` is 1. Contacts, at
  most 4, come from `mgr_ns_primary_contactlist_req`, and the settings from `sosrequests-*`
  messages to the companion. When SOS runs, the watch sends the texts itself through its
  Messages app, with a Google Maps link to its position, and calls the chosen contact (not an
  emergency number) with `call.sos`, probably over the hands-free link. With no phone it shows
  "Couldn't send SOS" after waiting 130 s per text, and doesn't resend. What Watch Bridge would
  need, and a safe test plan, are in docs/services/hostmanager/SOS.md.
- **Health** (`shealth-service`). Nothing the phone sends controls sleep recording; it needs the
  health sensor permission, golf mode off and no workout, and the night is lost if the sensor
  hub or the service restarts. The phone's capability only decides who works out sleep stages:
  without `sleep_library_version` (as Watch Bridge sends it) the watch does. A night the user
  wore the watch produced no sleep rows on the watch itself. Heart-rate rows come only from
  continuous measurement or manual readings. Two faults in Watch Bridge, both fixed the same
  day: it always sent `last_sync_time` 0, so the watch resent 30 days on every sync (it now
  sends the time the watch last accepted its `SYNC_DATA`, per watch), and it answered the
  watch's `sleep_request` start/stop messages as if they were syncs (now logged, unanswered).
  The watch ignores the phone's tile-summary request, which Watch Bridge no longer sends to it.
- **Alarm, calendar, messages, contacts.** `alarmSoundType`, `unlimitedSnooze` and
  `snzDuration` change nothing: the alert plays the watch's own sound with its own settings.
  `mute-alarm-req` stops sound and vibration and leaves the alert on screen. The calendar reads
  DTSTART/DTEND without the Z in the watch's own time zone, matches a deleted event by UID,
  DTSTART and DTEND, and accepts an update only at its stored sequence + 1 (otherwise it
  resyncs everything). `support_features` sets one flag per feature and never clears one. The
  watch's first contacts message is JSON, so contact files go encrypted and zipped.
- **Media and install.** The watch sends pictures with "Copy to phone" in its Gallery (more
  options, or long-press), hidden only for an iPhone host or standalone mode. Every music
  `start-rsp` replaces the auto-sync lists; with "enable" the watch deletes auto-synced files no
  longer listed, never hand-sent ones. The installer matches the file by its name, needs author
  and distributor signatures, and lists Tizen Studio's roots as revoked. The Camera Controller
  and Voice Recorder apps are not in this firmware.
- **Weather, web proxy, location, reminders.** The watch shows `*_ICON_NUM_CONVERTED` when
  present, parses 7 days and 24 hours, ignores `*_IS_DAY` and the hourly wind, and prints the
  current wind with " m/s" (Watch Bridge sent km/h; it now sends m/s). The proxy's sub 2 is for clients of the
  watch's port 8081; all real traffic used 8080 (sub 1). On every connection the watch takes one
  position fix by itself. A reminder `mobile-update-ind` with `sync_time` 0, or `support:false`,
  makes the watch delete its reminders (Watch Bridge never sends either). Real sessions confirm
  the 10-bit SAP session id.

## 74. Pictures from the watch waited a minute: Wi-Fi Direct (2026-12-14)

"Copy to phone" in the Watch3's Gallery worked, but each picture reached the phone about a
minute after the watch announced it. The watch's own log (sdb, `/dev/log_main`) showed why:

- The exchange itself was fine: `gallerytransfer-gear-manual-start-ind`, the phone's empty
  duplicate list, `sacamera-transfer-cnt` and the phone's `sacamera-transfer-cnt-ack` all
  arrived and were read within 0.3 s ("Got Transfer Ack. Start Transfer.").
- Then `w-gallery-consumer` asked weconn for Wi-Fi Direct ("open WFD connection"), because the
  watch's Wi-Fi was on. weconn switched Wi-Fi Direct on and asked the phone over the
  `/system/bcmservice` feature exchange: `6/17/1` (`SAP_PDU_WIFI_P2P_CMD_CONNECT`, request).
- Watch Bridge logged that record and did not answer. After 60 s weconn gave up
  (`__connecting_timeout`, result -110), the consumer logged "Failed to connect WFD" and sent
  the picture over Bluetooth in about 4 s.

Samsung's phone answers `6/17/1` by connecting Wi-Fi Direct, or with `6/17/3` (error) when it
doesn't know the watch's Wi-Fi Direct address or is busy (`WifiP2pHandler.onConnectRequested`).
The watch's `mod_p2p.so` (`__event_sap_consumer_recv_p2p_data_cb`) handles `6/17/3` by
cancelling the connection and switching Wi-Fi Direct off (`__p2p_cancel_connection`,
`__deactivate`, which also reports the Wi-Fi Direct bearer as off). VERIFIED in the firmware.
Watch Bridge now answers `6/17/1` with `6/17/3`. INFERRED until tried on the watch: that the
gallery then falls back to Bluetooth at once.

Later the same day Watch Bridge got Wi-Fi Direct itself, off by default (0.0.11). It worked once
the phone also sent its Wi-Fi Direct MAC, a placeholder (`6/2/2`, 0.0.12): with 0.0.13 a picture
from the watch's Gallery reached the phone over Wi-Fi Direct about 10 s after the tap.
[docs/re/WIFI-DIRECT.md §9](re/WIFI-DIRECT.md) has both tests.

The whole Wi-Fi Direct protocol, read the same day from both sides (Samsung's phone app and the
Watch3 firmware), is in [docs/re/WIFI-DIRECT.md](re/WIFI-DIRECT.md): the phone forms the group as owner,
the watch listens on TCP port 8230 and the phone runs a second, complete SAP link over that
socket, with SAFT unchanged apart from larger chunks.

## 75. The watch's own logs (2026-12-15)

Watch Bridge 0.0.24 added Watch logs (HOSTMANAGER.md §5.5): the phone sends
`mgr_wearable_dumpfile_req`, the watch zips `/opt/usr/media/debug` and sends it on host manager.
The first try stalled: the watch asked for Wi-Fi Direct and Watch Bridge offered only the file
services on that link ([docs/re/WIFI-DIRECT.md](re/WIFI-DIRECT.md) §9 has the fix and the timings).
With 0.0.25 a 6.4 MB zip came over Wi-Fi Direct. It holds the dlog buffers (main, system, radio,
kernel), a system-state dump (processes, memory, the last kernel log) and power, network,
Bluetooth, GPS and CSC module logs. It is personal data and stays out of the repository.

What it showed, from one day of a Watch3 with a Xiaomi phone:

- **The watch rejected the phone's status at every connection.** `handle_mgr_host_status_res`
  stores the phone's XML as `HostStatus.xml` and syncs it, but the loader
  (`wms_status_manager_get_device_status`) needs a `<connectivity>` element for any vendor but
  "LO" and fails without one: "Fail to get tag: connectivity", then "Status Retrival Fail" from
  `wms_status_manager_sync_host_status`. So none of `deviceFeature` reached the watch's
  `db/wms/host_status/*` keys (telephony, messaging, autolock, smartrelay, support.*). VERIFIED in
  the firmware and the log. Samsung's phone always writes the element and leaves it empty: its
  host status sets every other field but never connectivity (`HostDevice.requestGetHostStatus`,
  VERIFIED); only the watch's own status fills it (`peerID`, `btAddress`, `wifiAddress`). On the
  watch only the element's presence matters: the loader copies its children into the status
  (field 11) and frees them, and nothing in w-manager-service reads them (VERIFIED: the two status
  getters have one caller, `wms_status_manager_sync_host_status`, which never touches that field).
  0.0.26 sends `<connectivity/>`.
- **What the sync does once it loads.** For each watch app with a `features.xml` it checks
  `vendor`, `requiredPackage` (against the phone's `<apps>`, with `minVer` and `mandatory`) and
  `requiredDeviceFeature`, and disables the app if one fails. On the Watch3 only
  `com.samsung.fota-consumer` has one (`com.sec.android.fotaprovider`). The prediction that the
  watch would disable it was wrong: with 0.0.26 the sync loaded ("host platform version: 17",
  "vendor[ samsung ]", no "Status Retrival Fail") and the firmware-update service started a second
  later as before. The reason (VERIFIED): the per-app loop walks the watch's own apps as
  `WearableStatus.xml` lists them, and that file takes an app's requirements only from
  `<app>/shared/res/features.xml` (`/res/wgt/res/` for web apps). The update app's file is at
  `shared/features.xml`, so the watch never reads it and the app has no requirements. Messages and Notifications list protocol
  versions only.
- **Harmless:** weather logs Watch Bridge's 30-byte acknowledgement as "Wrong MessageType 9999"
  and reads the full data 0.5 s later; the calendar's "sendEvent fail" lines follow a completed
  sync and come from the watch telling its own apps; the web proxy's first connection after a
  reconnect fails inside the watch (SAP status 7) and its retry succeeds within 150 ms;
  `mgr_sync_init_setting_req` lacks `PhoneTypeSim*`/`PhoneNumberSim*` and the circle state, which
  Watch Bridge leaves out on purpose. dlog times are stamped +0900 although the watch's zone is
  right.
- **Bluetooth fallback for logs works (0.0.26).** In one try the phone joined discovery, saw the
  watch and started connecting, but no group formed; the phone gave up after 40 s. The watch's
  own 60 s timeout ended its Wi-Fi Direct attempt (result -110), it sent its answer again and
  the 7 MB zip came over Bluetooth in 68 s (about 100 KiB/s). It sent the answer once more after
  the transfer; Watch Bridge ignores answers it no longer waits for. The next try, 18 minutes later,
  went over Wi-Fi Direct in 13 s.
- **No crashes.** The only long power lock was `sdbd` (the debug bridge), holding the watch awake
  for up to 45 minutes at a time while debugging was on.

## 76. Firmware update over the host, and why it can't take a user file (2026-12-15)

Prompted by "could we let users pick a Samsung-signed firmware package?". The watch's update app
(`com.samsung.fota-consumer`: `fota-service` + the `fota-consumer` daemon) is a SAP **consumer** of
the phone service `/system/sfota` (`res/xml/appcessoryservices.xml`, TRANSPORT_BT + TRANSPORT_WIFI).
Samsung's phone update app provides it; its whole phone side is in the Watch3 plugin
(`com.samsung.accessory.fotaprovider`: device-info, send-package, install, update-report, show-on-phone).
Only the download from Samsung's servers lives in Samsung's separate updater, not in the plugin.
Watch Bridge offers no `/system/sfota`, so on every connect the app registers, finds nothing, and
exits with the watch (seen 7× in the §75 log, clean apart from its own log-manager error, which
happens with Samsung's phone too). VERIFIED (firmware + log).

What the path carries (watch `fota-service` strings, VERIFIED): a **delta** package only —
`fota-sendpackage-req` streams `delta.tar` with a server `md5`, `firmwareVersion`, `deltaSize`; the
watch checks the md5 and free space, saves to `/opt/usr/data/fota/save/`, extracts `delta.ua` from
the tar, writes `/opt/data/recovery/DELTA.PATH` and reboots to recovery. A delta patches one exact
build to the next; the full firmware (the `SM-R850…` AP/BL/CSC zip, flashed from a PC) is a different
format this path can't carry. `db/SyncML/oma-dm-service/*` and the standalone path
(`db/setup_wizard/standalone`, `is_wpc_mode`, `wifionly`) are for a phone-less watch downloading over
its own Wi-Fi; not open while paired.

Why a user-chosen file is unsafe, and the trust chain (all VERIFIED unless noted):
- **The FOTA agent verifies a Samsung signature itself.** `delta.ua` loads a cert from a bundled key
  (`keystorage.bin`/`load_cert_mem`), verifies it, then RSA-verifies the package
  (`EVP_PKEY_verify`, `SS_verify_DELTA_image`; logs "invalid FOTA signature", "Failure to positively
  validate digital signature of firmware update package", "verify_certificate failed"), and SHA-checks
  every source node and partition before patching (`SS_FSVerifyNode`, `SS_FSVerifyPartition`,
  `SS_IMGVerifyFullImage`). So a package not signed by Samsung is rejected on the watch regardless of
  what the phone sends; the phone only needs to pass the right md5. A tampered or wrong-version delta
  fails here, not silently.
- **The mounted system is dm-verity, read-only.** On the running Watch3 rootfs is
  `/dev/mapper/rootfs` over `dm-0` with a `kverityd` kernel thread (§75 system-state dump). The boot
  ramdisk (`usr/lib/initrd/initrd`) activates it with `crypt_activate_by_volume_key(..., flags=1)` —
  read-only, no ignore-corruption flag — so a modified block returns EIO (boot/read failure), it is
  not ignored. The root hash is a 0x428-byte verity footer read from the rootfs partition itself
  (`read_verity_meta`, magic at the struct's dword 64); the initrd does not re-verify that footer
  against a signed value, so dm-verity here is runtime integrity of the mounted image, not by itself
  an anti-reflash anchor.
- **Secure boot protects the kernel + ramdisk.** `ramdisk.img` and `ramdisk-recovery.img` each carry a
  272-byte trailer past a 4 KiB boundary (consistent with an RSA-2048 signature, INFERRED), and the BL
  package ships `sboot.bin`. So the initrd that sets up verity is itself on the signed, bootloader-
  verified boot chain. The anti-persistence guarantee for rootfs on a locked device therefore rests on
  the signed flash/download path, not on the verity footer (INFERRED: the FUS download accepting only
  Samsung-signed partition images was not read here).

Conclusion: the safe-by-construction design is Watch Bridge fetching the delta for this exact model,
region (CSC) and current build from Samsung's own update server and checking the server hash, never
taking a file from the user — the watch already trusts that flow. Even then the Watch3
(R850XXU1DWK2, Dec 2023, likely its last build) probably has no newer delta; the feature would matter
for watches left behind (e.g. reset to older firmware) or other models. Risk is lopsided: a failed
update can need a PC flash, unlike anything else Watch Bridge does. Not recommended now; the first
step if revisited is to read Samsung's update-server query for watches out of Samsung's updater and
document it beside `/system/sfota`.

## 77. The phone's voice assistant through the watch (2026-12-16)

The watch's Bixby can't be pointed at the phone. Its phone service (`/system/BixbyVoiceSAPService2`)
carries only settings, the watch id, onboarding and account tokens; speech recognition, requests
and spoken answers run inside the watch's Bixby library against Samsung's servers. No audio goes
to the phone.

Bluetooth hands-free can do it instead. The Watch3's hands-free agent (`bluetooth-hf-agent`,
D-Bus `org.bluez.hf_agent`, interface `org.tizen.HfApp`) offers `VoiceRecognition(i)`, which
sends `AT+BVRA`, but its D-Bus policy requires `bluetooth.admin` for it; `SendAtCmd(s)` sends any
AT command while the hands-free link is up and the policy checks no privilege. Nothing on the
watch triggers voice recognition (only a Bluetooth unit test calls the API). From the debug shell
(user `owner`, label `User::Shell`), `SendAtCmd("AT+BVRA=1")` went through on the real watch with
call audio on: the phone's default assistant opened and answered a question, but it listened on
the phone's microphone. The watch's log shows the phone answering `ERROR` and then
`+CME ERROR: 0`, and no call-audio link. INFERRED: Android opened the assistant and waited for it
to take the Bluetooth link, which it didn't.

So Watch Bridge takes the link itself (Developer options, "Voice assistant through the watch
(test)", `AssistantBridge`): `BluetoothHeadset.startVoiceRecognition(watch)` opens the call-audio
link, the watch becomes the communication device, then the assistant opens; the link closes
after 30 s. The watch asks with `AT+XEVENT=WATCHBRIDGE,ASSIST`, a vendor command Android hands
to apps (category: Plantronics' company id); `tizen/assistant-test` has the shell command and a
one-button watch app.

First try (0.0.27): Android refused `startVoiceRecognition` with "voice recognition not supported
on the device". The Watch3 doesn't list voice recognition among its hands-free features: it sends
`AT+BRSF=695` (echo cancelling, three-way calling, caller id, remote volume, enhanced call status,
codec negotiation, eSCO S4; bit 3, voice recognition activation, is not set), while the test phone
lists it (`0xF6F`). That also explains the phone's `ERROR` to `AT+BVRA=1`.
The feature list is fixed in the watch's firmware: the hands-free agent sets 695, or 951
(adding HF indicators) for some adapters, and never bit 3. The Gear S3's last firmware
(R760XXU2FTD4) has the same code and values; the Gear S2 sport (R720XXU2AOJ3) has no hands-free
client at all (no `BRSF` or `BVRA` anywhere; it has no speaker); only the unsupported 2014 Gear S
sends 191, with bit 3. So Watch Bridge doesn't ask for voice recognition.

Second try (0.0.28), from the phone's and the watch's logs:
- `setCommunicationDevice(<watch's bt_sco>)` was accepted, and Android opened the call audio with a
  "virtual voice call" (`startScoUsingVirtualVoiceCall`: call setup dialing, alerting, active).
- The watch closed it 25 ms later (disconnect reason 19, remote user terminated). Its hands-free
  agent (`__bt_hf_check_and_close_unexpected_sco_for_non_samsung_dev`) closes call audio opened
  within 1.6 s of a call setup the watch didn't dial or answer ("Unexpected SCO is opened"),
  unless the phone is a "companion device". That flag is set only when the phone answers the
  watch's `AT+BSSF=8` (sent at each hands-free connect, where the flag is cleared) with
  `+BSSF:<n>`; nothing else reads it. Android answers `ERROR`.
- `setMode(MODE_IN_COMMUNICATION)` was refused: the app lacked `MODIFY_AUDIO_SETTINGS`.
- Google's app refused `ACTION_VOICE_COMMAND` from a third-party app ("not authorized"); it takes
  it only from the system. On the test phone `ACTION_ASSIST` resolves to Google's assist gateway,
  and `VOICE_ASSIST` to a chooser.

0.0.29: the permission, `ACTION_ASSIST`, and the `+BSSF` answer before each start. Android lets
apps send only `+ANDROID` result codes (`sendVendorSpecificResultCode`), so the answer goes as a
second line inside one, `+ANDROID: 0\r\n\r\n+BSSF:8`: the watch splits results on CR LF and
handles each line alone (`hf_handle_rx_at_buff`).

Testing 0.0.29 hit another obstacle: Android doesn't make a watch the active call-audio
(hands-free) device by itself. On connect it logs "Do not set hfp active for watch device" (by its
Bluetooth class, wearable wrist watch); when a call ends it takes the role away ("release wearable
watch active role"); the 0.0.28 test's virtual call counted. Without the role AudioManager offers no
call audio for the watch, and only privileged code can set it (`BluetoothAdapter.setActiveDevice`;
the shell can't either). On the test phone, tapping the watch in the Bluetooth panel only offers to
disconnect it. Telecom is privileged: for a call routed to a Bluetooth device it makes the device
active and opens its call audio. So when the watch isn't active, Watch Bridge places a call of its
own (self-managed, `MANAGE_OWN_CALLS`), asks Telecom to route it to the watch
(`Connection.requestBluetoothAudio`), opens the assistant once call audio is up, and ends the call
afterwards (0.0.30).

0.0.30 on the test phone: Telecom routed the call to the watch and opened its call audio, and the
watch kept it open (with the `+BSSF` answer) until hung up on the watch. But `ACTION_ASSIST` from an
app opens the Google app's search page, and so does `VOICE_ASSIST` aimed at it; Samsung's
`com.samsung.android.intent.action.AI_ASSIST`, which the Google app also takes, wants a deep link.

The watch's own `AT+BVRA=1` does both missing parts: Android's hands-free service makes the watch
the active call-audio device itself (`setActiveDevice` from the Bluetooth process) and starts
`VOICE_COMMAND` as the system, which opens the listening assistant (Gemini on the test phone). The
watch stays active afterwards. Only the call audio isn't opened: Android waits for the assistant to
ask for it, which Google's app doesn't, so it listens on the phone's microphone (the first test).
So the watch app now sends `AT+BVRA=1` and then `AT+XEVENT=WATCHBRIDGE,ASSIST`, and for that Watch
Bridge only opens the call audio (0.0.31).

0.0.31 from the debug shell: Gemini opened listening, and when the call audio came up Android moved
its running microphone input from the phone to the watch (the audio policy's `setInputDevice`, from
the built-in microphone to the Bluetooth headset). Two timing problems: the watch's agent sends
nothing more until Android answers `AT+BVRA` (about 5 s, Android's wait for the assistant), so the
`XEVENT` came late; and when Gemini stopped listening it put the audio mode back to normal, after
which Android closed the call audio, so its spoken answer would play on the phone. 0.0.32: the watch
sends the `XEVENT` first and Watch Bridge waits (up to 10 s) for the watch to become the active
call-audio device; it puts communication mode back when another app changes it, and reopens the
call audio if it closed right after such a change. Not yet tried.

The Bixby key is no trigger: when Bixby starts, the watch asks the phone for
`/system/BixbyVoiceSAPService2` (a capability query Watch Bridge sees), but the phone can't make the
watch send `AT+BVRA=1`. The test watch app starts the assistant on every launch instead, so it can
be set as the watch's double press of the Home key.

Bixby itself, with Watch Bridge: it opens on its welcome (setup) screen at once, since setup was
never done ("isDoneOnBoarding() is false"). After Next its setup asks the watch's Samsung account
service for a token and gets "Account is not signed in" (the watch's Samsung account comes from
Samsung's phone app); the screen stays blank, then shows "Samsung account failed to sync. Please
try again." with an OK button. Meanwhile it looks for the phone's Bixby service
every 16 s, up to 20 times; Watch Bridge answers that it has none, which doesn't end the search (the
watch also does this for about 90 s after each connect). The blank screen is the watch's
Samsung account app waiting about 25 s for the phone's answer to its sign-in request
(`samsung_account_login`, tunnelled through the host manager); Samsung's phone app answers at once,
without a result. Its callback treats any result other than "1" (or none) as "not available" and
reports that to the app that asked at once, so Watch Bridge now answers with result "0" and no
account data (HOSTMANAGER.md section 4). Tried with 0.0.33: the watch logged "Request authcode is
not available / result code : 0" 110 ms after the request, and Bixby showed its error at once.

**0.0.32 results.** The watch was still the active call-audio device from the test before, so
Watch Bridge opened the call audio as soon as the watch's event came, 70 ms before the watch's
voice request. Android then refused to start the assistant: its headset service starts one only
while the audio mode is normal ("audio mode not idle"). 0.0.34 waits instead until something
records with the voice-recognition source (the assistant listening; 4 s at most), and only then
takes the call audio to the watch, the order that moved the assistant's microphone in 0.0.31.

**0.0.34 results.** The order works: Android started the assistant for the watch's request, the
assistant started listening in its own audio mode (7, assistant conversation), Watch Bridge then
asked for the watch's call audio, and Android moved the assistant's microphone input to the watch.
But Watch Bridge did so in communication mode, taking the audio mode from the assistant; when the
assistant set its mode again 1.6 s later, Android ended the call audio, and Watch Bridge then kept
resetting the mode that Android kept putting back. 0.0.35 first asks only for the watch as the
communication device and leaves the mode to the assistant (communication mode only if the call
audio doesn't come up within 4 s), and gives up instead of fighting the assistant's mode or a
mode Android puts back more than three times.

**0.0.35 results, and the end of the test.** Two more problems, both outside Watch Bridge's
control. First, Gemini (Google's app) refuses a voice request ("no Bluetooth headset is connected")
unless the watch is already the phone's active call-audio device when the request arrives. The
test phone gives up a watch's active role each time call audio ends, and the watch's own voice
request makes it active again only about 30 ms before Gemini checks, too late. A first request,
cancelled, and then a second one worked; the watch's agent waits about 5 s for Android's answer to
each, so that costs 5 s. Second, while Gemini holds its own audio mode (7), Android's audio service
routes call audio only for the app that set the mode: Watch Bridge's request for the watch as the
communication device was accepted but changed nothing, Gemini listened on the phone's microphone,
and stopped after about 8 s of silence. Taking the mode from Gemini (0.0.34) worked for 1.5 s,
until Gemini took it back. (Watch Bridge also missed a recording that had begun before the watch's
event arrived: a recording callback reports changes only.)

The test was dropped after 0.0.35 as too unreliable: it depends on timing in Android's headset
service, on the phone maker's active-device rules and on how the assistant app uses audio, none of
which an app can control. The developer option, `AssistantBridge`, `AssistantCall` and
`tizen/assistant-test` were removed; they remain in the git history (last in 399790f). The answer
to the watch's Samsung sign-in request (above) stays.

## 78. The watch's test menu and battery calibration (2026-12-17)

The Watch3 firmware (R850XXU1DWK2) has Samsung's test menu, `com.samsung.testmode`, with about
100 `*#…#` codes. They are typed on the keypad of the watch's Phone app (`w-call`) or on the
emergency keypad; both check the code with Samsung's `libkstr-parser` and launch the test menu
with it. The test menu checks the code again against a licence (`testmode_check_reserved_kstr_with_license`,
in the same library, which is not in our firmware extract), so which codes open on a retail watch
is unknown until tried; on a retail Watch3 `*#0228#` and `*#1234#` open (2026-12-17), so the licence check is not a blanket block. Its items include battery status (`*#0228#` on Samsung phones: voltages,
temperatures and "Quick start", which asks the fuel gauge to re-estimate the charge from the battery's
resting voltage), accelerometer calibration, version and hardware information, debug and UART
settings and log dumps. The host-manager protocol has no message that opens it, so Watch Bridge
can't offer it; it is only reachable on the watch.
The full code list, grouped by what each opens, is in [docs/WATCH-SECRET-CODES.md](WATCH-SECRET-CODES.md).


## 79. How reactivation lock is enabled and removed (2026-12-21)

Reactivation lock on the Watch3 (R850XXU1DWK2) is served by the daemon `reactivationlock_server`
(client side `libreactivationlock_client.so`), decompiled from the firmware extract. It listens on
a local Unix socket, `/tmp/ReactivationlockSocket`, and handles a small command set. Every command
first passes `checkAllowedProcess`, which, for the state-changing commands, requires both a SMACK
label that is one of `com.samsung.w-manager-service`, `com.samsung.b2-setup-wizard` or the RL test
tool, and the cynara privilege `http://tizen.org/privilege/internal/default/platform`.

- `0xA1` LOCK (enable): stores the SHA-256 of an account string and sets the locked flag in a
  protected partition (path obfuscated through a Mealy-machine string decoder). **No signature and
  no server contact.** If already locked with a different account hash it refuses.
- `0xA2` UNLOCK: clears the flag, but only if the supplied account's hash matches the stored one
  (unless the call comes from the signed path below, which sets `isRequestedByCS`).
- `0xA3` verify account; `0xA4` get state (ungated — any caller can read locked/unlocked).
- `0xA5`/`0xA6` unlock_ready / unlock_complete: the Samsung-service remote-unlock path.
  `0xA5` returns a fresh 32-byte random challenge bound to the device serial
  (`/csa/imei/serialno.dat`); `0xA6` runs `verify_authenticated_command`, which `X509_verify`s a
  signature against an embedded Samsung CA certificate (`rawServer_cert`) over that challenge, and
  only then unlocks without the account match.

So **enabling the lock is purely local** — it is set by the Samsung-account / Find My subsystem
(the `w-manager-service` / setup-wizard caller) when a Samsung account is signed in and the toggle
is turned on; no service centre and no server call. The whole cryptographic apparatus (embedded
cert, challenge-response, serial binding) exists only on the *unlock* side, for recovering a device
whose owner lost the account — that is the one step that genuinely needs Samsung. The lock binds
whichever Samsung account enabled it, so the thing to be careful about is which account you use, not
whether you can re-enable it.

No failsafe in the daemon requires that an account actually exists before it locks. The LOCK
handler hashes whatever account bytes it is handed and stores them; it never checks that a Samsung
account is registered. Its one apparent guard against an empty account does not work:
`make_Sha256Hash` does reject a zero-length input (it returns `-22`), but the caller tests it as
`if ( !make_Sha256Hash(...) ) return ...;`, and the function returns `1` on success and a negative
value on error — never `0` — so neither case takes the branch. An empty account therefore does not
abort the lock; execution falls through with the hash buffer still at its initialised all-zeros, and
the device locks to an all-zero "account" that no real account's SHA-256 can ever match. Such a
device could then be cleared only by the Samsung-signed remote unlock (`0xA6`), not by the normal
account unlock (`0xA2`). So the daemon does not defend itself: the "a lock always has a real account
behind it" guarantee rests entirely on the privileged caller (`w-manager-service` / setup-wizard)
only ever issuing LOCK with a genuine signed-in account, and on nothing else being able to reach the
command. That is a reason not to assume the watch is self-protecting here, not a reason for a normal
owner to worry: nothing reachable through Watch Bridge, and no third-party app, can issue it (see
below). The legitimate enable path — the phone's Samsung-account sign-in flow — always supplies a
real, verified account, not an empty one.

Enabling it over the host-manager protocol is possible, but only with a real Samsung-account
sign-in — correcting an earlier draft of this note that said the protocol exposes no such message.
`w-manager-service` on the watch handles the BAP message `mgr_reactivationlock_set_req` (and
`…unlock_req`): the phone sends Samsung-account OAuth material (`authcode`, `authURL`, `apiURL`,
`dsc`, `userid`); the watch calls `samsung_account_sign_in` with it; and only in the success
callback (`_wms_bap_event_handler_request_access_token_cb`) does it call `reactivationlock_lock`,
bound to the `user_id` the sign-in returned — not to bytes the phone chose. A failed or absent
sign-in yields `mgr_reactivationlock_set_res failure` ("account api is not available" /
"Login is failed by sa" / "Failed to get user id by sa") and no lock, so this path cannot bind an
empty or arbitrary account; the all-zero-account hole above is reachable only by a privileged caller
talking to the daemon directly, not through this flow.

The watch never enables the lock on its own: there is no watch-side toggle, boot default or
automatic trigger. (`setting-service` only reads the volatile `memory/wms/reactivation_lock_status`
to show OOBE/connection status; that is not the daemon's lock state.) The decision to send
`set_req`, and any default, lives in the phone's Galaxy Wearable Samsung-account plugin — an Android
app outside this firmware extract, so it is not characterised here; do not read "the watch won't
self-lock" as "the official phone app never enables it".

Watch Bridge sends no reactivation-lock, account or sign-in message and holds no Samsung-account
credentials, and the project forbids adding any (README, CONTRIBUTING, REVERSE-ENGINEERING), so it
cannot enable the lock, by accident or otherwise. Any third-party app is further blocked from the
daemon directly by the platform SMACK label and privilege the commands require, and could at most
read the state (`0xA4`).

## 80. The watch's button to take a call: Android refuses it (2026-12-22)

Seen on a Xiaomi phone (Android 17) with a Galaxy Watch3, in Android's own log, in a call made on the
phone and in one whose hands-free link had dropped:

- Android doesn't make a watch the active hands-free device by itself (`BluetoothRouteManager:
  isWatch`). It does when the call is answered or dialled on the watch, or the user picks the watch in
  the phone's call screen; the active device is lost again when the link drops.
- The watch's button to take the call opens the audio link (SCO) from its side; after it come
  `AT+XSAT=11,A_PC`, `Q_WB` and `Q_CT`, which Android doesn't know. Android accepts the link and closes
  it within some 10 ms: `isScoAcceptable: rejected SCO since <watch> is not the current active device
  null`. The sound stays on the phone.
- Apps hear of it only as `BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED` from "disconnected" to
  "disconnected", twice within 70 ms. The watch says nothing about it on its own services.

Making the watch the active device needs a system permission, but an app that may manage ongoing calls
can ask Telecom to move the sound (`InCallService.requestBluetoothAudio`). The companion role for
watches includes that permission (`MANAGE_ONGOING_CALLS`, in the role list of that phone's
PermissionController), so `CallAudioService` does it when it sees that broadcast (`TakeCall`).

## 81. The camera remote works without the preview (2026-12-28)

Samsung's Camera Controller 1.1.16 (`com.samsung.cameracontroller`, a `.tpk` with Samsung's own
platform signature, listed on Tizen Archive) installed on the Galaxy Watch3 SM-R850 through Watch
Bridge. Decompiling it showed why a watch never offered a shutter (issue 27): our states message lacked
`isSupported`, which the watch reads as "mode not supported", and the app waits for a Wi-Fi Display
that only Samsung phones open. Both are solved with ordinary messages (docs/services/CAMERA.md 4.5).

On the watch: four of four pictures taken, thumbnails received, the 2 s timer kept, the shutter still
working 106 s after the start (the app's own time limits are 30 and 60 s), and again after closing and
reopening the app. The bezel does nothing: this version has zoom from the watch turned off.

## 82. The camera's live preview on the watch, from an ordinary app (2026-12-28)

Samsung's phones send the camera's picture to the watch as a Wi-Fi Display, which was thought to need
Samsung's phone software. The watch turned out to be a plain Miracast sink. Watch Bridge forms the
Wi-Fi Direct group, answers the watch's RTSP on port 7236 and sends H.264: the picture shows in
Samsung's Camera Controller on the SM-R850, and the shutter works with it. The one thing an app can't
do is announce the port; Android does while the phone's "Wireless display" is on. Details:
docs/services/CAMERA.md 6.2.

- The picture must be sent lying on its side (the sink turns it back). Sent upright, it lay on its side
  on the watch; turned the other way, it was upside down.
- After an app update during a session the Wi-Fi Direct group stayed, and the watch wasn't found until
  it was removed.
- The Watch3 has no left- or right-handed setting: nothing about it in its settings app (R850XXU1DWK2).
  It turns its screen only on the charger, by a motion sensor (`e_devicemgr_screen_rotation.c`).
