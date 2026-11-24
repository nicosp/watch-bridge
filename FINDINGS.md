# Galaxy Watch 3 / Tizen — reverse-engineering findings

Goal: get a Tizen Galaxy Watch 3 usable on Android 17, and assess building a
from-scratch companion app (Gadgetbridge-style) to replace Samsung's.

Date of investigation: 2026-11-22. Tooling versions and files are under this folder.

## Start here

This is a chronological research log: each section records what was learned
that day, and later sections correct earlier ones where needed (for example
§30 corrects the transport from §11, §37 fixes a fragmentation layout bug, and
§51 replaces the notification wire format from §13). For the current protocol,
read the specs instead:

- `services/SERVICES.md`: every watch service and how it maps to code.
- `services/SAP-REGISTRY.md`: SAP service IDs and channels.
- `services/<name>/*.md`: one spec per service, with source references.
- `SAMSUNG-BLOB.md`: what the Samsung WSM library does and its privacy audit.

**Current state (2026-11-23):** the app builds and passes its unit tests and the
simulated-watch tests, but has not yet been run against a real watch. The same
protocol is expected to work on all Tizen watches from the Gear S2 on (§63–§64).

### Contents by topic

- **Background and approach:** [§1 The immediate problem is solved (no RE needed)](#1-the-immediate-problem-is-solved-no-re-needed), [§2 Support timeline / why](#2-support-timeline--why), [§5 Prior research](#5-prior-research), [§6 The recurring blocker](#6-the-recurring-blocker), [§7 Recommended path](#7-recommended-path), [§35 Scope narrowed to the watches Samsung dropped (Tizen)](#35-scope-narrowed-to-the-watches-samsung-dropped-tizen-2026-11-22), [Artifacts](#artifacts-local-only-in-the-gitignored-private-folder)
- **Authentication and encryption (WSM):** [§4 Authentication: the key question, and it is CONDITIONAL](#4-authentication-the-key-question-and-it-is-conditional), [§8 Binary RE of libwsm2.so (2026-11-22, static analysis)](#8-binary-re-of-libwsm2so-2026-11-22-static-analysis), [§9 WORKING black-box WSM handshake](#9-working-black-box-wsm-handshake-2026-11-22), [§10 COMPLETE black-box crypto channel incl. data encryption](#10-complete-black-box-crypto-channel-incl-data-encryption-2026-11-22), [§23 Minimized the JNI-locked blob usage](#23-minimized-the-jni-locked-blob-usage-2026-11-22), [§24 Re-auth + session-key export added back](#24-re-auth--session-key-export-added-back-2026-11-22), [§26 Session key encrypted at rest + server-mode note](#26-session-key-encrypted-at-rest--server-mode-note-2026-11-22), [§27 Role switch implemented](#27-role-switch-implemented-2026-11-22), [§59 Privacy audit of the WSM libraries](#59-privacy-audit-of-the-wsm-libraries-2026-11-23), [§60 Open-source replacement for libwsm2_jni.so](#60-open-source-replacement-for-libwsm2_jniso-2026-11-23), [§61 libwsm2.so interface refined: types, handles, error codes](#61-libwsm2so-interface-refined-types-handles-error-codes-2026-11-23), [§62 WSM error codes: no human names in Samsung's apps](#62-wsm-error-codes-no-human-names-in-samsungs-apps-2026-11-23), [§65 WSM handshake and AppCipher formats, measured with wsmcli](#65-wsm-handshake-and-appcipher-formats-measured-with-wsmcli-2026-11-23), [§67 libwsm2.so call sites and trap proofs](#67-libwsm2so-call-sites-and-trap-proofs-2026-11-24), [§68 WSM protocol v2 reconstructed](#68-wsm-protocol-v2-reconstructed-2026-11-24)
- **SAP transport:** [§3 The watch link: Samsung Accessory Protocol (SAP)](#3-the-watch-link-samsung-accessory-protocol-sap), [§11 SAP transport scaffold](#11-sap-transport-scaffold-2026-11-22), [§28 Static-RE exhaustion pass](#28-static-re-exhaustion-pass-2026-11-22), [§29 Online research: sapd + the SAP service registry](#29-online-research-sapd--the-sap-service-registry-2026-11-22), [§30 Transport corrected per sapd + Samsung code](#30-transport-corrected-per-sapd--samsung-code-2026-11-22), [§32 Endpoint (component/agent) ID convention — resolved](#32-endpoint-componentagent-id-convention--resolved-2026-11-22), [§33 1-byte length field + peer description — resolved from Samsung code](#33-1-byte-length-field--peer-description--resolved-from-samsung-code-2026-11-22), [§34 All peer-description flavours + graceful failure](#34-all-peer-description-flavours--graceful-failure-2026-11-22), [§36 Compression — fully resolved from Samsung code, now supported](#36-compression--fully-resolved-from-samsung-code-now-supported-2026-11-22), [§37 Fragmentation — from Samsung code; fixes a wire-layout bug](#37-fragmentation--from-samsung-code-fixes-a-wire-layout-bug-2026-11-22), [§39 Reliability: acks, window, retransmission, NAK, duplicates](#39-reliability-acks-window-retransmission-nak-duplicates-2026-11-22), [§41 Phone-initiated service connections](#41-phone-initiated-service-connections-2026-11-22)
- **Host manager, connection and setup:** [§14 All services mapped; host-manager bus codec](#14-all-services-mapped-host-manager-bus-codec-2026-11-22), [§25 Silent connect to bonded watch](#25-silent-connect-to-bonded-watch-2026-11-22), [§45 Host manager connect sequence + WSM identity fix](#45-host-manager-connect-sequence--wsm-identity-fix-2026-11-22), [§55 Watch-profile setup flow](#55-watch-profile-setup-flow-2026-11-22), [§57 Setting up a brand-new watch: feasibility](#57-setting-up-a-brand-new-watch-feasibility-2026-11-22), [§58 New-watch setup mode implemented](#58-new-watch-setup-mode-implemented-2026-11-22)
- **Watch services:** [§13 First service spec'd: notifications](#13-first-service-specd-notifications-2026-11-22), [§15 Light-tier providers done + channel-id map](#15-light-tier-providers-done--channel-id-map-2026-11-22), [§16 Medium tier: SAFT file-transfer engine](#16-medium-tier-saft-file-transfer-engine-2026-11-22), [§17 Medium tier complete: media transfer glue](#17-medium-tier-complete-media-transfer-glue-2026-11-22), [§18 Heavy tier (health), app plumbing, capture automation](#18-heavy-tier-health-app-plumbing-capture-automation-2026-11-22), [§19 Health -> Health Connect (open interop, no Samsung Health)](#19-health---health-connect-open-interop-no-samsung-health-2026-11-22), [§38 Incoming watch messages routed to handlers](#38-incoming-watch-messages-routed-to-handlers-2026-11-22), [§40 Weather, alarm, calendar, music control](#40-weather-alarm-calendar-music-control-2026-11-22), [§42 Call button "codes" — resolved from the plugin: there are none](#42-call-button-codes--resolved-from-the-plugin-there-are-none-2026-11-22), [§43 Health / step data](#43-health--step-data-2026-11-22), [§44 Full health history: Watch Bridge plays Samsung Health](#44-full-health-history-watch-bridge-plays-samsung-health-2026-11-22), [§47 Calendar: watch-side edits and reminder alerts](#47-calendar-watch-side-edits-and-reminder-alerts-2026-11-22), [§48 Location for the watch (/system/lbs-server)](#48-location-for-the-watch-systemlbs-server-2026-11-22), [§49 Internet for the watch (/system/webproxy)](#49-internet-for-the-watch-systemwebproxy-2026-11-22), [§50 Messages: reply/compose SMS from the watch (/app/minimessage)](#50-messages-replycompose-sms-from-the-watch-appminimessage-2026-11-22), [§51 Notifications: Samsung's real wire format (binary TLV v2), rewritten](#51-notifications-samsungs-real-wire-format-binary-tlv-v2-rewritten-2026-11-22), [§52 File transfer (SAFT) and the services on it](#52-file-transfer-saft-and-the-services-on-it-2026-11-22), [§53 Contacts](#53-contacts-2026-11-22), [§54 Call history for the watch](#54-call-history-for-the-watch-2026-11-22)
- **App, tests and tooling:** [§12 Tests](#12-tests-2026-11-22), [§20 Full app wired + buildable](#20-full-app-wired--buildable-2026-11-22), [§21 Named: Watch Bridge / io.github.nicosp.watchbridge](#21-named-watch-bridge--iogithubnicospwatchbridge-2026-11-22), [§22 Pre-capture readiness](#22-pre-capture-readiness-2026-11-22), [§31 Simulated-watch integration test — PASS](#31-simulated-watch-integration-test--pass-2026-11-22), [§46 Pre-pairing hardening](#46-pre-pairing-hardening-2026-11-22), [§56 Pre-pairing hardening round 2: tooling, safety audit, code review](#56-pre-pairing-hardening-round-2-tooling-safety-audit-code-review-2026-11-22)
- **Other Tizen watches:** [§63 WSM libraries across Samsung packages](#63-wsm-libraries-across-samsung-packages-2026-11-23), [§64 Service protocol across the Tizen watch plugins](#64-service-protocol-across-the-tizen-watch-plugins-2026-11-23), [§66 Version- and model-dependent messages across all Tizen watches](#66-version--and-model-dependent-messages-across-all-tizen-watches-2026-11-23)

## 1. The immediate problem is solved (no RE needed)

Galaxy Wearable on Android 17 bounces you to the Play Store to install the
Galaxy Watch3 Plugin, and the Play Store says "not compatible". Cause: **Google
Play's target-SDK rule**, not a dropped Android API.

- The plugin's last build (2.2.09.24012551, Jan 2024) targets API 33 (Android 13).
- Google Play hides apps that target too old an API from *new* users on *newer*
  Android. You've never installed it + you're on Android 17 ⇒ hidden.
- The app itself runs fine on Android 17. Verified in an emulator: plain
  `adb install` of the plugin succeeds, no bypass flag needed, no crash.

**Fix:** sideload the Samsung-signed APK (see README.md, "Samsung libraries"). This does NOT
require modifying the APK. Modifying/re-signing would BREAK it (shared user id
`com.samsung.accessory.wmanager`, signature-level permissions, cross-app cert
checks between plugin / Accessory Service / Samsung Health).

## 2. Support timeline / why

- 2024-09-30: paid Tizen watch content sales ended.
- 2025 (mid): free Tizen content downloads ended.
- 2025-09-30: Tizen watch services fully ended. Watches keep working, no new SW.
- Reason: Samsung moved to Wear OS (every watch since Watch4, 2021). Watch3
  (2020) was the last Tizen watch.

## 3. The watch link: Samsung Accessory Protocol (SAP)

- Transport: classic Bluetooth RFCOMM (the "non-LE" entry when pairing), some BLE
  for discovery.
- SAP multiplexes "services" over one link: notifications, time/settings sync,
  Samsung Health, file transfer (watch faces/apps), music, Find My Watch, etc.
  Each is a component of the plugin (288 components total).
- The PLUGIN does not own the link. Its `SPPHandler` delegates connect/disconnect
  to `SamAccessoryManager` (Samsung Accessory Service, pkg `com.samsung.accessory`).
  So all link setup + auth + encryption live in **Accessory Service**, not the plugin.
- Calls use standard Bluetooth hands-free (HFP) — Android handles those without
  Samsung apps.

## 4. Authentication: the key question, and it is CONDITIONAL

Decompiled Accessory Service (`com.samsung.accessory` 3.1.96.61123). Connection
setup (`I/g.java`) decides whether to authenticate:

```java
if (version <= 512 || SAFrameworkUtils.shouldSkipSecurity(version, authMode)) {
    i.r(accessory);          // SKIP auth -> ready
} else {
    accessory.setState(4);
    authorise(accessory);    // run the WSM challenge-response
}

// SAFrameworkUtils.shouldSkipSecurity:
return version >= 1025 && authMode == 0;
```

- `authMode` is announced by the **watch firmware** in its peer-description
  message. Not a user setting. Values seen in code: `0` (no auth), `3` (auth).
- So the WSM crypto blob is bypassed entirely when the peer advertises
  `authMode == 0` (and SAP version >= 1025).
- **Whether the Watch3 advertises authMode 0 or 3 can only be read from a real
  connection** (needs the watch in pairing mode = factory reset). Unknown so far.

### The auth itself (if required): WSM, a native blob

- Lives in `libwsm2.so` (~1.7 MB, stripped ARM64), wrapped by
  `com.sec.android.WSM` (`Client` / `Server`). Java side just marshals byte[].
- Flow: generateCommitment -> generateClientChallenge ->
  checkAndGenerateServerChallenge -> checkAndGenerateClientResponse ->
  checkClientResponse. Then derives session keys: getWSMEncKey / getWSMConfirmKey
  / getESAPKey, which encrypt SAP traffic (`AppCipher`).
- Constants: 136-byte commitment, 102/200-byte challenges, 30s timeout,
  FRESH_AUTH vs RE_AUTH, SAP_VERSION_SECURITY = 518.
- **No embedded private key, no password, no server dependency.** Inputs are only
  the two device addresses (`new Client(serverID, clientID)`). The native lib
  needs only libc/libstdc++/liblog — no networking. Crypto is a bundled
  OpenSSL-style AES/ECDH/ECDSA/SHA stack reading /dev/urandom.
- Shape looks like a PAKE (commitment->challenge->response). Reimplementing it
  means understanding the native math: weeks of ARM crypto RE. Legal basis:
  interop RE of owned hardware (EU Software Directive art.6; US DMCA 1201(f));
  keep it clean-room; do not redistribute Samsung's blob.
- NOTE: an automated mass-scan of the .so tripped a safety classifier; proceed
  deliberately (protocol structure, test vectors) not bulk key-dumping.

## 5. Prior research

- **liebrandapps/SamsungAccessoryProtocol** (Gear S3, 2017): a working ~200-line
  JS SAP client with ZERO auth/crypto. Gear S3 accepted an UNauthenticated
  connection. -> proof the authMode-0 path is real on older Tizen devices.
- **sapd / XDA "Figuring out Samsung Accessory Protocol internals"**: initial
  contact + time/date sync work WITHOUT auth; "later connections require
  authentication"; crypto parts need RE.
- **Gadgetbridge**: supports Samsung Galaxy Buds (also SAP) but NOT Tizen watches.
  Nobody has pushed a watch-class device through the auth layer in the main project.

Pattern: basic SAP connectivity + time sync are achievable without cracking
anything. The authenticated layer gates richer features and newer devices lean
on it more. Watch3 (2020, newer than Gear S3) is MORE LIKELY to demand auth, but
unconfirmed.

## 6. The recurring blocker

Every decisive next step (capture the handshake, move watch to Android 17 phone,
test anything on the real watch) requires RE-PAIRING, which factory-resets the
Tizen watch. With Samsung services dead:
- On-watch setup wizard can usually be completed offline (Samsung account skipped).
- **Reactivation Lock** is the real risk: if ON, a reset watch demands Samsung
  account verification against Samsung servers, which may no longer respond ->
  watch could be stuck. CHECK on the watch (Settings, "Reactivation lock")
  BEFORE any reset; turn it off (needs Samsung account) first.

## 7. Recommended path

1. Do NOT reset the only working watch.
2. Check Reactivation Lock state on it (non-destructive).
3. Get a second-hand Watch3 as a disposable LAB unit. One captured connection
   reveals its authMode, which decides:
   - authMode 0 -> weekend protocol port (like liebrandapps). No blob.
   - authMode 3 -> multi-week WSM binary RE.
4. Capture method already built: Android 17 emulator + Bumble HCI bridge to the
   PC's real Bluetooth (see README.md, bt-to-emulator.sh). bridge.log records
   every HCI packet. Confirmed working end-to-end (emulator drives the AX200,
   scans run, inquiry completes).

## Artifacts (local only, in the gitignored `private/` folder)

- `private/apk/gearnplugin.apk` — Galaxy Watch3 Plugin 2.2.09.24012551 (Samsung-signed)
- `private/apk/com.samsung.android.app.watchmanager.apk` — Galaxy Wearable 2.2.72
- `private/apk/com.samsung.accessory.apk` — Samsung Accessory Service 3.1.96.61123
  (all 3 verified signed with Samsung cert 34df0e7a...900a42)
- `bt-to-emulator.sh` / `bt-to-linux.sh` — switch PC Bluetooth to/from emulator
- Emulator AVD `watch3test` (Android 17, Google Play)
- Decompiled sources: re-create with `re/decompile.sh` (jadx -> private/re/).
  The specs' `$RE/...` paths refer to that folder.

## 8. Binary RE of libwsm2.so (2026-11-22, static analysis)

Tooling: Capstone (ARM64) + pyelftools in `.venv`; scripts in `re/`
(wsm_symbols.py, wsm_core.py, wsm_trace.py, wsm_disasm.py, wsm_xref.py).
Analyzed `lib/arm64-v8a/libwsm2.so` (752 exported funcs) and
`libwsm2_jni.so` (JNI bridge, 36 Java_ wrappers).

Architecture:
- JNI bridge `libwsm2_jni.so` forwards each Java native method to core
  `WSM_*` functions in libwsm2.so: WSM_Client_init,
  WSM_Client_generateCommitment, WSM_Client/Server_*challenge/response,
  WSM_getWSMEncKey/WSM_getWSMConfirmKey/WSM_getESAPKey, WSM_encrypt2/decrypt2,
  plus WSM_Reauth_* variants. Also WSM_connect_to_daemon / WSM_disconnect_daemon
  / is_WSM_connected -> stubs for an external WSM daemon this build doesn't have (no
  fallback: they return constants and nothing calls them; §67, re/WSM-CALLSITES.md).
- Crypto is statically-linked **BoringSSL** (BORINGSSL_self_test; full BN/EC/
  ECDSA/SHA/AES/DES/RSA/MD5 suite exported). Self-contained: 0 external crypto
  imports, no network syscalls. Randomness from /dev/urandom.

The anti-RE wall (two layers):
1. **Obfuscated dispatch.** Handshake funcs are thin (~360-450 b) wrappers whose
   only direct `bl` calls are to a logging formatter (sub_7388c: builds a 1124-
   byte string via a format ptr) and a stack helper. The actual crypto is reached
   by INDIRECT calls (function pointers / vtable), so static call-graph tracing to
   named primitives yields nothing. Deliberate.
2. **White-box cryptography.** libwsm2.so contains a white-box AES engine:
   `encBlock`/`decBlock` (~7.5 KB each), `cbc_wb_encrypt[_nopadding]`,
   `ecb_wb_encrypt/decrypt`, `WB_*`. These have 0 exported-caller xrefs.
   [CORRECTED in §67: `set_test_suite_identity` is not part of it: an unused test hook that
   stores two numbers nothing reads. The `s.identity.%08x` / `c.identity.%08x` strings are log
   lines with a crc32-style fingerprint of each identity, not key material. The exported
   `cbc_wb_*` / `ecb_wb_*` entry points are never called (trap proof); whether the handshake
   uses white-box code through unexported functions is open. See re/WSM-CALLSITES.md.] [CORRECTED in §62: libSAP_sconeW_masi.so is an unrelated networking library.] The lib ships as `libSAP_sconeW_masi.so` ("masi"
   = a licensed white-box crypto product). White-box crypto embeds a secret key
   inside obfuscated lookup tables so it never appears as bytes in memory.

Refined conclusion on "is there an embedded secret":
- Earlier static string scan found no PEM/raw key -> TRUE, none in the clear.
- BUT the white-box engine strongly implies a MASTER SECRET baked into the
  white-box tables. [CORRECTED in §67: the "per-identity key strings" this was based on
  are log fingerprints, so nothing shows keying per device identity.]
  So there IS effectively an embedded vendor secret, hidden by anti-RE design.

Feasibility impact:
- [CORRECTED in §68: protocol v2 is reconstructed and needs no key from the library.]
  Clean-room reimplementation of WSM would require extracting the white-box key
  (a research-grade problem: differential computation/fault analysis on the
  running tables) OR fully modelling the indirect-dispatched algorithm. This is
  MONTHS, not weeks, and may not succeed.
- PRAGMATIC ALTERNATIVE uncovered: a from-scratch companion app could LOAD
  Samsung's `libwsm2.so` (ARM) and call the `WSM_*` functions directly to run the
  handshake, treating it as a black box. Inputs are only the two device
  addresses (serverID/clientID) — which we have. This sidesteps the white-box
  entirely. Caveats: it's Samsung's copyrighted blob (fine to use on owned
  hardware; do NOT redistribute), it's ARM-only (needs an ARM/native-bridge
  host), and it still only matters if the Watch3 demands authMode 3.

Bottom line unchanged and reinforced: determine the Watch3's authMode FIRST
(needs a lab watch). If authMode 0 -> none of section 8 matters. If authMode 3 ->
reuse libwsm2.so as a black box rather than attempt to break the white-box.

## 9. WORKING black-box WSM handshake (2026-11-22)

Built a test app (galaxy-watch-3/wsm-test/, one self-contained build.sh) that
loads Samsung's ARM64 libwsm2.so + libwsm2_jni.so (from Accessory Service) and
drives the WSM auth as a BLACK BOX. Recreated the thin com.sec.android.WSM Java
JNI classes (Client/Server/ClientNative/ServerNative/CommonNative/AuthPacket)
and the 5-message state machine exactly as SASecurityUtil + the FSMs define it.

Ran on the Android 17 emulator (watch3test), which executes the ARM libs via
libndk_translation.so. Client and Server run in TWO SEPARATE OS processes
(MainActivity vs a :srv Service), communicating only the 4 wire messages over a
file channel in the app data dir — i.e. a faithful phone/watch split.

RESULT: PASS. Message sizes match the spec exactly (commitment 67, clientChallenge
136, serverChallenge 200, clientResponse 67). client.checkClientResponse() verifies
(mutual auth). Decisive proof: BOTH independent processes derived the SAME 6-char
confirmation code (e.g. "QqgURA") — the short-auth-string both devices would show.
Two independent WSM contexts + addresses WE chose -> identical shared secret.

This answers the feasibility question: Samsung's WSM blob CAN be reused as a black
box to complete the authenticated handshake, WITHOUT breaking the white-box and
WITHOUT a Samsung server/daemon (daemonReachable=false throughout). The two
device addresses are the only inputs (we picked arbitrary ones).

Important nuances:
- Single-process loopback FAILS (keys mismatch): the native lib keeps process-
  global session state, so Client+Server must be in separate processes. Real
  deployment (phone+watch) is naturally two processes, so this is fine.
- Raw key EXPORT (getWSMEncKey / getESAPKey) returns rc=0 without the Samsung WSM
  daemon/TEE. This does NOT block us: the real data path never exports the key.
  It uses AppCipher (WSM_createAppKey + WSM_encrypt2/decrypt2) to encrypt SAP
  payloads with the key kept INSIDE the blob. Wiring AppCipher encrypt/decrypt
  across the two processes is the next increment (not yet done; watch for the
  same daemon dependency, though the in-process confirm-code match suggests the
  session key is fully usable in-process).

Remaining to reach a real companion app (all gated on a lab Watch3 to test):
1. SAP transport: RFCOMM connect, framing, capability discovery, peer description
   (message formats are in the decompiled Accessory Service protocol/ package).
2. Read the watch's authMode from a live peer-description. If 0 -> skip all of
   section 8/9. If 3 -> run this WSM handshake over the SAP link, then AppCipher
   for each service channel.
3. Implement the service payloads wanted (time sync, notifications, etc.).

Repro: cd galaxy-watch-3/wsm-test && (emulator running) && bash build.sh

## 10. COMPLETE black-box crypto channel incl. data encryption (2026-11-22)

Extended wsm-test to the full data path (AppCipher). Added
com.sec.android.WSM.AppCipher + AppCipherNative (createAppKey / encrypt /
decrypt, in-place). After the handshake, each side builds an AppCipher from its
WSM handle with the same (providerID=1, consumerID=2) channel, then:
  client encrypts "hello-from-client" (17B -> 101B incl IV+MAC) -> server decrypts OK
  server encrypts "hello-from-server" -> client decrypts OK
Both directions: DATA_RESULT: PASS. (log kept locally in private/logs/)

So the ENTIRE crypto layer a companion app needs is now proven working as a pure
black box over Samsung's libwsm2.so:
  1. WSM mutual-auth handshake (5 msgs) -> matching confirm code across 2 procs
  2. shared session key established
  3. per-channel AppCipher encrypt/decrypt in BOTH directions
No white-box break, no Samsung server/daemon, addresses we choose.

Notes:
- getESAPKey sometimes returns a value, sometimes rc=0 run-to-run; the two sides'
  ESAP exports are NOT equal, but that is irrelevant: AppCipher derives the real
  per-channel app key internally and the encrypt/decrypt round-trip proves the
  shared key is correct. getWSMEncKey raw export stays rc=0 (daemon-gated) and is
  not needed.
- Must stay 2 processes (process-global state in the lib).
- AppCipher.encrypt is in-place, returns new length; give the buffer >= plaintext
  + ~40B headroom (IV+MAC). 17B plaintext -> 101B here.

ALL REMAINING WORK is the SAP transport + service payloads, and is gated on a
real/lab Watch3 (to read authMode and to talk to actual hardware). The crypto
unknown — the thing that made this look like a months-long research project — is
resolved: reuse the blob.

## 11. SAP transport scaffold (2026-11-22)

Built galaxy-watch-3/sap/ — phone-side SAP transport to sit on the proven WSM
crypto. VERIFIED wire facts extracted from the decompiled Accessory Service:
- RFCOMM service UUID: a49eb41e-cb06-495c-9f4f-bb80a90cdf00 (SABtRfConnection).
- Frame = [2B payloadLen][2B lenCRC][payload][2B payloadCRC], CRC-16/ARC
  (poly 0xA001; our impl matches the 0xBB3D check value and Samsung's
  CHECKSUM_TABLE). Payload starts with a 2-byte SAP header (version/frametype/
  frag/sessionId bitfield).
- Message types: accessory-auth INIT=32/REQUEST=16/RESPONSE=17/CONFIRM=18;
  service-conn create/term = 1/2/3/4; app-auth = 5/6.
- Connection sequence: RFCOMM connect -> peer-description exchange (reads
  version+authMode) -> if !shouldSkipSecurity run the WSM handshake carried as
  SAP accessory-auth messages (the exact flow wsm-test proved) -> per-service
  SERVICE_CONNECTION_CREATION -> AppCipher data.

Files: Crc16.java, SapProtocol.java, SapFrame.java (all VERIFIED, compile +
CRC self-test passes), SapConnection.java (scaffold wiring crypto to transport).

TODO(capture) — needs one real watch session (bridge.log) to pin exact bytes:
peer-description field offsets (where authMode is), service-connection body
layout, capability-discovery TLV, plus credit/flow-control + fragmentation.
Cannot be finished blind: unlike the crypto (both ends testable in loopback),
the transport has only one end until a watch exists.

PROJECT STATE: crypto layer = DONE & verified. transport = scaffold w/ verified
framing. Both gated on a lab Watch3 for the final mile. The hard research risk
(white-box crypto) is retired.

## 12. Tests (2026-11-22)

`./run-all-tests.sh` runs both layers:
1. `sap/run-tests.sh` — 26 pure-Java unit tests (no device): CRC-16/ARC vectors
   incl. 0xBB3D check value; SAP header pack/unpack round-trip over all
   version/frameType/frag/sessionId combos; frame round-trip; CRC-mismatch and
   truncation detection; shouldSkipSecurity truth table; protocol constants.
   Writing these caught a real bug: fragmentation bits were in the wrong header
   byte (fixed in SapFrame.header).
2. `wsm-test/build.sh` — now an assertive integration test (exit 0/1): requires
   the emulator; fails unless both processes reach mutual auth, the two confirm
   codes are present AND equal, and the AppCipher round-trip PASSes both ways.

Both currently PASS. The unit tests give regression cover for the transport
framing; the integration test gives end-to-end cover for the black-box crypto.

## 13. First service spec'd: notifications (2026-11-22)

Reversed sanotificationservice from the Watch3 plugin. services/notification/:
- NOTIFICATION.md — protocol spec. VERIFIED: 1-byte header [version:4|type:4];
  versions 2/3=binary-TLV, 4=JSON, 15=init; 11 message types (NEW_WITH_POPUP=0,
  REMOVED=1, READ=2, NEW_NO_POPUP=5, CLEAR_ALL=9, ACTION_REQUEST=10, ...).
  JSON fields partially known (title, messages[].value, user_display_name, ...).
- NotificationCodec.java — encoder for the JSON protocol (verified framing);
  newNotification()/clearAll()/jsonPacketRaw(). Output = service-channel payload,
  to be AppCipher-encrypted then sent over SAP.
- NotiCodecTests.java — 10 unit tests (header nibbles, packet assembly, UTF-8
  body), all pass, wired into run-all-tests.sh.
TODO(capture): exact JSON schema, the service channel/profile id, binary-TLV
layout (v2/3), INIT packet — all need a watch session.

Test suite total: 26 (transport) + 10 (notification) pure-Java + 1 on-device
crypto integration = all PASS.

## 14. All services mapped; host-manager bus codec (2026-11-22)

Discovered the architecture: most watch control/info functions are NOT separate
protocols but one **host-manager JSON bus** — a single channel carrying 276
message types as {"msgId":"mgr_<name>", ...fields} (catalog:
services/hostmanager-messages.txt, from the plugin's JSONUtil.HMMessage enum).
Dedicated providers (notifications, music, health, calls, file-transfer) have
their own formats.

Added:
- services/SERVICES.md — master map: the 276-message bus grouped by family
  (settings, wearable status, apps, watch-faces, find-my-device, battery/time,
  reactivation-lock, eSIM/numbersync, …) + a table of the ~14 dedicated providers
  with format + spec status.
- services/hostmanager/HmJsonCodec.java — one codec for the whole bus
  (encode {"msgId",...}, peekMsgId tolerant parse). +6 unit tests (HmJsonTests).
- services/hostmanager-messages.txt — the full 276-entry catalog.

Coverage now: transport+crypto DONE; notification service spec'd+codec+tests;
host-manager bus (276 msgs) codec+tests + full name catalogue; all other
providers classified. Per-message FIELD schemas + service channel ids remain
TODO(capture) — need a real Watch3 session. Test suite: 42 pure-Java unit tests
(transport 26, notification 10, host-manager 6) + 1 on-device crypto = all PASS
via ./run-all-tests.sh.

## 15. Light-tier providers done + channel-id map (2026-11-22)

Extracted SAP service CHANNEL IDs from the providers (resolves part of the
channel TODO): calls=104, FMP=103, alarm=100, calendar=101, reminder=103,
weather=109, location=169, camera=4444, voice-memo=2738, ... (services/SERVICES.md D).

Light tier coded + tested:
- call/SaCallCodec.java (+9 tests): channel 104, envelope {"identifier":"<type>",...}
  (verified via PENDING_STRING_IDENTIFIER_* consts). callStateChange (phone->watch),
  parseControlCommand / identifierOf (watch->phone). Fields verified
  (call_name/number, call_state_change, cnap_*). Command INT codes = TODO(capture).
  Audio = Bluetooth HFP (Android), not this provider.
- find-phone: host-manager bus (mgr_fmd_*), channel 103 -> HmJsonCodec.
- camera (4444), vr controller (104): small JSON, same pattern.

Test suite: 51 pure-Java unit tests (transport 26, notification 10, host-manager 6,
call 9) + 1 on-device crypto integration = all PASS (./run-all-tests.sh).

## 16. Medium tier: SAFT file-transfer engine (2026-11-22)

Reversed SAFT (Samsung Accessory File Transfer) from Accessory Service and built
filetransfer/SaftCodec.java (+14 tests). Control plane = FTJson
{"OpCode","Parameters"} with verified opcodes 500-509 (setup/complete/alive/
cancel/progress) + app opcodes 401-406; data plane = chunks prefixed 0x01. This
is the shared engine behind gallery/voice/music-transfer. TODO(capture): exact
required fields per opcode.

Test suite now: 65 pure-Java unit tests (transport 26, notification 10,
host-manager 6, call 9, SAFT 14) + 1 on-device crypto = all PASS.

## 17. Medium tier complete: media transfer glue (2026-11-22)

services/media/ (MediaTransfer.java + MEDIA.md + 11 tests). One helper covers
music(ch1001)/gallery(ch4444)/voice(ch2738): buildSend() composes the control
{"msgId",...metadata} message + SAFT setup/chunks/complete into the ordered send
sequence; reassemble() rebuilds the file. Reuses HmJsonCodec + SaftCodec (proven).
Note: MediaTransfer uses org.json at runtime; run-all-tests.sh auto-locates a real
org.json jar for it (android.jar's is a stub). TODO(capture): per-provider
metadata field sets, playlist batch semantics.

MEDIUM TIER DONE. Test suite: 76 pure-Java unit tests (transport 26, notification
10, host-manager 6, call 9, SAFT 14, media 11) + 1 on-device crypto = all PASS.
Remaining: HEAVY tier (health protobuf, messages/MMS) + Android plumbing.

## 18. Heavy tier (health), app plumbing, capture automation (2026-11-22)

HEALTH (services/health/HEALTH.md): spec'd as far as the plugin allows. Channel
4562/999; capability handshake (shp_mobile_samsung_health_capability_*, SACapability);
control on mgr_ bus (health_status,...); request/response via WearableRequest/
ResponseData headers; record models (PedoResultRecord steps/cal/dist, SHeartRate,
Sleep, Stress, UserProfile, exercise). The deep BINARY wire layout lives partly in
the Samsung Health app (not in this decompile) -> needs a capture + that app.
Lower priority than daily-driver features (which are done).

PLUMBING (app/): the integration layer. WatchService (owns SapConnection; opens a
ServiceChannel per feature), PhoneNotificationListener (real Android
NotificationListenerService -> NotificationCodec -> notification channel),
ServiceChannel (per-channel AppCipher encrypt/decrypt choke point), media send.
Skeleton: every codec plugs in at a marked point; needs TODO(capture) transport
bytes + a watch.

CAPTURE AUTOMATION (capture/): the piece that fills ALL TODO(capture) gaps.
- capture.sh: interactive, numbered on-device steps (pair, notification, call,
  find-phone, media). Records bridge.log (transport+authMode), logcat per phase,
  and PLAINTEXT service payloads via a Frida hook on AppCipher.encrypt/decrypt.
- dump_appcipher.js: the Frida hook (plaintext before encryption + authMode).
- parse.py: turns out/ into DETAILS.md — authMode, per-channel real messages
  (notification JSON / call identifiers / SAFT opcodes / media msgIds), channel
  ids. Validated end-to-end against synthetic captures.
- README.md: prerequisites (frida-server setup) + full step guide.

Run: ../bt-to-emulator.sh ; capture/capture.sh ; python3 capture/parse.py out.
This closes the loop: after one real-watch session, the codecs become
watch-verified and app/ can drive the watch.

## 19. Health -> Health Connect (open interop, no Samsung Health) (2026-11-22)

Health storage does NOT require Samsung Health. Write watch health values to
Android Health Connect (androidx.health.connect) — the open standard store that
FOSS apps + Gadgetbridge interoperate with. app/src/.../health/: HealthSample +
HealthMapping (watch record -> HC record, units, skip-zero rules; 15 unit tests
PASS) + HealthConnectWriter.kt (real insertRecords plumbing). Splits health into
RECEIVE (watch wire format = still TODO(capture), hard) and STORE (Health Connect
= solved/tested). Mapping: pedometer->Steps/Distance/ActiveCalories, HR->HeartRate,
sleep->SleepSession, stress->(no HC type).

Test suite: 91 pure-Java unit tests (transport 26, notification 10, host-manager 6,
call 9, SAFT 14, media 11, health-mapping 15) + 1 on-device crypto = all PASS.

## 20. Full app wired + buildable (2026-11-22)

app/ is now a complete, buildable, installable Android app, verified to launch on
Android 17 (screenshot: "Watch Bridge", capture status, watch picker; no crashes).
- MainActivity (pick paired watch, grant notification access) -> WatchService
  (owns SapConnection: RFCOMM + WSM auth + per-channel AppCipher) ->
  PhoneNotificationListener (real NotificationListenerService), CallMonitor
  (PHONE_STATE), MediaTransfer, HealthMapping -> Health Connect.
- SapConnection reworked to compile + run the real framed flow (SapFrame framing
  verified), degrading with clear logs where capture-gated; no more throws.
- CaptureConfig.java: SINGLE place for every capture-gated value (authMode,
  notification channel id, profile-id strings, call command codes). Post-capture =
  edit this one file, set CAPTURED=true, rebuild.
- app/build-app.sh: assembles WSM classes + Samsung native libs + transport +
  all codecs + plumbing into a signed APK. Added to run-all-tests.sh as a build
  check (whole stack compiles together).
- Manifest: all components + BT/notification/phone/health permissions.

STATE: everything provable without hardware is DONE, tested, and the app builds +
runs. The only remaining step is one real-watch capture -> fill CaptureConfig ->
rebuild. Test suite: 91 unit tests + crypto integration + full app build = all PASS.

## 21. Named: Watch Bridge / io.github.nicosp.watchbridge (2026-11-22)

App renamed from placeholder "Watch Bridge"/com.example.* to:
- display name: Watch Bridge
- applicationId: io.github.nicosp.watchbridge (clean; components in .app subpackage)
- Java packages: io.github.nicosp.watchbridge.{transport (was com.example.sap),
  services (was com.example.sap.services), app + app.health (was com.example.watch*)}
- WSM crypto classes STAY com.sec.android.WSM (JNI symbol names in libwsm2_jni.so
  are Java_com_sec_android_WSM_* — renaming would break native binding).
Rewrote 24 files + manifest + label; applicationId verified via aapt2
(io.github.nicosp.watchbridge), APK installs+launches. All tests + app build PASS.

## 22. Pre-capture readiness (2026-11-22)

Prepared everything short of the physical watch:
- Frida installed on host (frida-tools 17.27.4 in .venv); matching frida-server
  (android-x86_64) downloaded + staged at private/tools/frida-server (gitignored).
  Java-level hooks run on ART so x86_64 frida-server works despite ARM-translated
  Samsung libs. Hook targets (AppCipher.encrypt/decrypt) verified vs installed
  Accessory Service 3.1.96.61123.
- capture.sh: added a health-sync phase; frida path auto-detect (.venv).
- capture/PRECAPTURE.md: full checklist — Reactivation Lock FIRST, bridge, frida
  push commands, what to exercise, parse->CaptureConfig loop, no-frida fallback.
- capture/preflight.sh: auto-checks machine side (emulator, Samsung apps, frida
  host+server+running, bridge). Ran: all OK except the two MANUAL steps —
  (1) push+run frida-server on emulator (adb root push; blocked for me to do, it's
  a user step), (2) Reactivation Lock on the watch.
- .gitignore added (frida-server, build/out, .venv, keystore).

REMAINING BEFORE CAPTURE (user, ~2 steps): push/run frida-server on the emulator
(PRECAPTURE §2), and check Reactivation Lock on the watch. Then ./capture.sh.

## 23. Minimized the JNI-locked blob usage (2026-11-22)

Reduced the locked binary (libwsm2.so / com.sec.android.WSM) to the bare minimum:
- ISOLATION: the blob is referenced by exactly ONE app class, WsmBlobCrypto,
  behind interfaces WsmCrypto + CipherChannel (in the transport.secure package).
  SapConnection, ServiceChannel, WatchService and all codecs now have ZERO
  com.sec.android.WSM references (grep-verified in build-app.sh).
- LAZY LOAD: WsmBlobCrypto is constructed ONLY when conn.needsAuth() (authMode==3).
  authMode==0 watches run the whole app with libwsm2 NEVER loaded. SapConnection
  takes an injected WsmCrypto; it never constructs the blob itself.
- MINIMAL SURFACE: shipped a client-only WSM set (app/wsm-min) — dropped the
  Server role entirely (Server/ServerNative) and key-export/re-auth methods.
  Native methods declared: 24 -> 14. The app binds only: Client init/commitment/
  serverChallenge/checkResponse/confirm/destroy + AppCipher create/encrypt/
  decrypt/destroy + Common protocol-version. (wsm-test keeps the full set incl.
  Server for the loopback proof.)
- SWAPPABLE: a future clean-room WSM reimplementation replaces WsmBlobCrypto with
  zero changes elsewhere.
- build-app.sh now extracts the .so straight from the Accessory Service APK (private/apk/)
  (no wsm-test dependency) and prints the blob-reference check.
Possible further step (packaging): ship libwsm2.so as an on-demand/optional
module so authMode-0 devices never carry the blob on disk. Not done (needs
Play dynamic delivery); runtime loading is already minimized.
All tests + app build still PASS; APK installs.

## 24. Re-auth + session-key export added back (2026-11-22)

Added the reconnect machinery, still behind the WsmCrypto interface (blob still
referenced only by WsmBlobCrypto):
- Client: Client(serverID,clientID,ESAPKey) reauth ctor, getESAPKey(),
  recheckAndGenerateServerChallenge, recheckClientResponse; +ESAPKey class.
  Native surface 14 -> 19 (added getESAPKey, init(byte[]) x2, recheck x2). Server
  role still dropped.
- WsmCrypto: exportSessionKey(), reauthServerChallenge(), reauthVerify().
- SapConnection.reauthenticate(crypto) (watch sends challenge first; message
  types capture-confirmable, not hard-asserted) + exportSessionKey().
- WatchService: per-watch session-key store (SharedPreferences+Base64; TODO
  encrypt at rest). Flow: fresh pair -> export+store key; reconnect with stored
  key -> fast re-auth (no re-pair). forgetSessionKey() for watch reset.
Why it matters: reconnect to an already-bonded watch (BT drop, reboot, app
restart) likely needs RE_AUTH, not a fresh INIT, or the watch may force re-pair;
reauth is also lighter + supports key rotation. Exact reauth message sequence is
one of the capture items. All tests + app build PASS.

## 25. Silent connect to bonded watch (2026-11-22)

The app now reconnects to a remembered watch with no user action:
- BootReceiver (BOOT_COMPLETED / LOCKED_BOOT_COMPLETED / MY_PACKAGE_REPLACED) ->
  startForegroundService(WatchService).
- WatchService is a real foreground service (startForeground, type connectedDevice;
  requires BLUETOOTH_CONNECT granted — enforced by Android 14, verified). Per
  remembered watch it runs a reconnect loop: connect -> on failure retry with
  backoff 3s..60s -> on success RE-AUTH from stored key (no re-pair) -> stay.
- Runtime ACL receiver: ACTION_ACL_CONNECTED kicks the loop when the watch comes
  in range; ACTION_ACL_DISCONNECTED drops the session and triggers reconnect.
- MainActivity requests BT/notification/phone runtime permissions and, on tapping
  a watch, remembers it (SharedPreferences) so future connects are silent.
  forgetWatch() clears the pairing + stored key.
Verified: app builds; foreground service starts cleanly once BLUETOOTH_CONNECT is
granted (crashes without it — correct Android 14 FGS rule). Actual reconnect
behavior needs a real watch. All tests + app build PASS.

## 26. Session key encrypted at rest + server-mode note (2026-11-22)

- KeyVault.java: wraps the stored ESAP key with a hardware-backed AndroidKeyStore
  AES-256-GCM key (framework-only, no androidx dep; compiles). WatchService now
  encrypts on save / decrypts on load; unreadable blob -> drop + re-pair. Replaces
  the plaintext SharedPreferences TODO.
- Server role (dropped from app): in Accessory Service the role is per-connection
  (ACCESSORY_ROLE_SERVER=1, CLIENT=2). Phone connecting OUT to a watch = CLIENT
  (sends commitment first); watch = SERVER. Server code exists in the APK only
  because the same Accessory Service runs on BOTH ends and supports SWITCH_ROLE
  (doSwitchRole / onSwitchRoleRequested, auth mValue==2) where a client can be
  asked to become server. Our phone app is pure client — correct for the
  companion flow; a watch-initiated role switch is an unlikely, capture-checkable
  edge case. Dropping Server was right.
All tests + app build PASS.

## 27. Role switch implemented (2026-11-22)

Implemented the watch-initiated role switch (the one edge case that justified the
Server role). Still behind WsmCrypto; blob still only in WsmBlobCrypto.
- Verified signal: accessory-auth body = [messageType][authType][securityPacket];
  authType==1 on the request = SWITCH_ROLE (the received securityPacket is the
  peer's commitment fed into the server flow).
- wsm-min: re-added minimal Server + ServerNative (generateClientChallenge,
  checkAndGenerateClientResponse, confirm, getESAPKey, destroy) + AppCipher(Server)
  ctor. Surface now 27 native methods / 11 files — the minimal set for ALL needed
  roles (client fresh+reauth, server/switch, app cipher).
- WsmCrypto: switchToServer(), serverClientChallenge(), serverClientResponse();
  WsmBlobCrypto holds Client xor Server; confirm/export/openChannel dispatch on
  the active role (lazy: Server only built if a switch actually occurs).
- SapConnection.authenticate(): sends auth with the authType byte; on authType==1
  switches to server and runs generateClientChallenge->checkAndGenerateClientResponse.
Exact post-switch message sequence is capture-confirmable; the crypto + detection
are grounded in the decompiled SASecurityUtil/SAAuthFrameUtils. All tests+app build PASS.

## 28. Static-RE exhaustion pass (2026-11-22)

Checked what else is extractable before the capture:
- NEW: device-description FIELD ORDER (from SAFrameworkAccessory ctor: ...tlMode,
  clMode, authMode(byte), peerId, devCategory, version(int)) — lets us locate
  authMode in the peer frame fast. Saved to capture/DECODE-HINTS.md with all
  verified layouts.
- CONFIRMED CAPTURE-ONLY (not worth chasing statically): the authMode/version
  byte OFFSET (buried in multi-class binary MEX capability negotiation; the Frida
  hook on shouldSkipSecurity logs the values directly); profileId strings
  (framework-registered at runtime); exact reauth/post-switch message sequences
  (runtime); health RECEIVE wire format (partly in the Samsung Health app).
- Call command int codes + fuller notification JSON schema: buried / passthrough,
  low static ROI; the Frida plaintext dump reads them trivially.
Conclusion: the codecs already hold everything cleanly static. Remaining TODO
items are genuinely runtime/binary-negotiated -> the capture is the right tool.
capture/DECODE-HINTS.md speeds interpretation.

## 29. Online research: sapd + the SAP service registry (2026-11-22)

PRIOR ART
- sapd (javispedro, git.javispedro.com/cgit/sapd.git): Qt phone-side SAP daemon.
  Its closed-crypto files (wmscrypt.cc/wmspeer.cc + white-box key tables incl. a
  PSK table) are NOT published — same wall we hit; confirms our black-box approach.
  WMSPeer uses ECDH (OpenSSL EC_KEY) + SHA-256 + PSK from white-box tables.
- GearBridge (zavxoz234-create, Nov 2026): Gear Sport BLE diagnostics only; no SAP.
- galaxy-watch-revive: no commits since 2026-10-21. Gadgetbridge: no Tizen support.

STATIC WIN: decoded the binary XML service declarations (plugin res/XpG.xml,
res/ACh.xml; Accessory Service res/m8.xml) -> authoritative registry of every
profile ID / role / channel / QoS. See services/SAP-REGISTRY.md. CaptureConfig now
filled: notification ch104 "/system/NotificationService", "/system/callhandler",
"/system/fmp", "/system/musictransfer". Corrections: camera = ch 127; health from
watch = "/system/watch_pedometer" ch 999 (phone CONSUMER).

TRANSPORT CORRECTIONS from sapd (not yet applied to SapConnection):
1. Pre-auth messages (peer description + security frames) are RAW: [u16 len][body],
   no SAP header, no CRC. CRC-16 + SAP header only AFTER auth.
2. Peer description: watch sends type 5; phone must REPLY type 6. Layout: u8 type,
   u16 protoVersion, u16 swVersion, u8 status, [u8 err if type 6], u32 APDU,
   u16 SSDU, u16 sessions, u16 timeout, u8 tlMode, u16 tlWindow, u8 clMode,
   [authMode? newer], 4 ';'-strings (product, manufacturer, name, profile).
   -> CaptureConfig PEER_VERSION_OFFSET=1, PEER_AUTHMODE_OFFSET=20 (tentative).
3. Security frame: u8 type(0x10/0x11/0x12), u8 authType, then AuthPacket
   [version][dataType][len][data] — matches our AuthPacket payload. In old protocol
   (v1, peer version <773) the WATCH sends REQUEST first (no INIT); v2 adds the
   phone's INIT/commitment. Must branch on peer version.
4. Capability discovery on "/System/Reserved/ServiceCapabilityDiscovery", ch 255,
   agent 0xFFFF, control session 0x3FF: phone must ADVERTISE its providers.
5. Phone is PROVIDER for most services -> the WATCH sends ServiceConnectionRequest;
   phone must ACCEPT (not initiate). Request: u8 type=1, u16 acceptorId,
   u16 initiatorId, profile';', u16 N, N*sessionId, N*channelId, N*(qos type,
   rate, prio), N*payloadType. Response type=2 adds u8 status.
6. Data frame body per channel reliability: [u16 seq][u8 frag][data] (+acks) if
   enable; [u8 frag][data] if disable.
7. RFCOMM: phone LISTENS on a49eb41e-...-aa80a90cdf4a (watch connects to phone);
   bb80...cdf00 is the "nudge" the phone connects to. Matters for silent reconnect.

## 30. Transport corrected per sapd + Samsung code (2026-11-22)

Applied all 7 fixes; extra details confirmed in Samsung's code while doing it:
- CRC: isCrcEnabled defaults false; enabled iff version==513 || clMode==1
  (SAConnection.setCrcEnabled / SAConnectivityManager.reconfigureConnection).
  Length field becomes 1 byte iff version>=1025 && CSDU<=256 (then the "length
  CRC" is the length byte repeated). CSDU position unknown -> default 2
  (CaptureConfig.LENGTH_SIZE_OVERRIDE).
- Service message = [flags][data]; flags 0x04 = data encrypted (AppCipher over
  the bytes AFTER the flag, len+1), 0x10 = compressed (SAFrameworkConnection.write,
  FCInstanceHelper.encryptMessage). Cipher keyed by (providerAgentId, consumerAgentId).
New/changed code:
- SapFrame.write/read(lenSize, crc) — raw / CRC-2B / CRC-1B framing.
- SapMessages (pure): PeerDescription (sapd layout; EXTRA bytes after clMode
  auto-detected -> authMode), reply type 6; security frames; service connection
  request/response/termination; capability query/response; QoS data bodies;
  BlockAck; flags byte.
- SapService: phone registry (hostmanager, NotificationService, callhandler, fmp,
  musictransfer, watch_pedometer[consumer]) + capability agent 0xFFFF/ch255.
- SapConnection rewritten: RAW phase (peer desc + reply, auth v1/v2 by peer
  version<773, role switch), FRAMED phase (reconfigure, reader thread, accept
  watch-opened connections, capability both ways, initiate our consumer services,
  per-QoS seq/frag + BlockAck, flags/encryption, inflate for compressed).
- SapListener on aa80 UUID; WatchService accepts incoming watch connections from
  remembered watches. WsmBlobCrypto takes the auth protocol version.
Tests: +54 byte-exact unit tests (SapMessagesTests). Suite: 145 unit tests +
crypto integration + app build = PASS.
Known gaps (capture): CSDU position (1-byte length switch), exact capability query
contents the watch expects, componentId/agentId conventions, fragmentation of
>max-size messages (not implemented), compression codec (assumed zlib).

## 31. Simulated-watch integration test — PASS (2026-11-22)

sim-test/: the REAL phone-side SapConnection + real libwsm2 client (PhoneActivity
process) vs a SIMULATED watch (SimWatchService, separate ":watch" process, real
libwsm2 SERVER role), over a LocalSocket in the emulator. SimWatch is written from
the protocol layouts, independently of SapConnection's state machine.
All 10 stages PASS: peer desc 5->6 with authMode extra byte; raw-framed WSM v2 auth
(confirm codes equal); capability discovery both ways; watch-opened
NotificationService accepted; phone->watch reliable+flags 0x04+AppCipher decrypted
by watch; watch->phone decrypted + delivered; BlockAck; phone-initiated consumer
service (watch_pedometer).
BUG FOUND + FIXED: createAppKey returned rc=0 on both sides because the session key
was never finalized. Samsung's FSMs call updateEsapKey() (getESAPKey) on BOTH roles
right after auth; WsmBlobCrypto now does the same (finalizeSession() after
verifyResponse / serverClientResponse / reauthVerify). Without the sim this would
have failed silently on the first real watch session.
Limits: the sim encodes OUR reading of the protocol (sapd + Samsung code), so it
proves internal consistency + the real crypto, not the real watch's exact bytes.
Suite (run-all-tests.sh): 145 unit + crypto loopback + sim integration + app build = PASS.

## 32. Endpoint (component/agent) ID convention — resolved (2026-11-22)

Sources: sapd sapmanager.cc (sequential from 1 — sapd's own choice) and, decisively,
Samsung SACapabilityServiceHandler.getCandidateUid():
  do { id = SecureRandom.nextInt(65279) + 1; } while (id <= 255);
-> ordinary service component IDs are RANDOM in 256..65279, unique (mUidList),
   persisted in the ServiceDescription DB (agentId column) => stable across sessions.
   <=255 reserved (RESERVED_LITE_LIMIT; <=50 RESERVED_LIMIT); >=65280 system;
   remote services with id > 65279 are ignored (updateServices); 65535 = capability
   discovery (createServiceConnectionForCapabilityDiscovery uses acceptor=initiator=65535,
   channel 255). Provider "ALE id" = appPackage.hashCode() & 0xFFFF (getUniqueALEId).
   aspVersion decoded as ((v&0xFF00)>>8).(v&0xFF) — confirms our maj<<8|min encoding.
BUG FIXED: our registry used IDs 1..6 (reserved range). SapService now derives stable
IDs in 256..65279 from profile+role (collision-free); capability response provider
uuid = aleId(package); remote providers > 65279 ignored. SimWatch enforces the range.
+5 unit tests (59 in SapMessagesTests). Suite: 150 unit + crypto loopback + sim + app build PASS.

## 33. 1-byte length field + peer description — resolved from Samsung code (2026-11-22)

Flavour is chosen by the first byte of the watch's message (t0.n.h): 5..7 -> CLASSIC
(s0.i n=1, parser h0.b.F, serializer h0.b.j); 1..4 -> TLV "offer" (f0.a.a0);
19..22 -> flavours 3/4; 48 -> legacy. Gear/Galaxy Watch over RFCOMM sends type 5.
LENGTH FIELD: rule is 1 byte iff version>=1025 && CSDU<=256 (SAConnectivityManager).
CSDU is only parsed in the TLV *lite* path (configCode 1..3, f0.a.a0). Classic never
carries it: the phone keeps its own CSDU = SSDU = 65531 (Config.MAX_SSDU_SIZE_SUPPORTED;
500 only for connectivity 4 = BLE, still >256). => 2-byte lengths for the Watch 3. Done.
CLASSIC LAYOUT (corrects the sapd reading):
  u8 type, u16 ver, u16 sw, [u8 status: type 6/7 only], u8 configCode (sapd's
  "status"/"errorCode" byte; phone sends 2), u32 APDU, u16 SSDU, u16 sessions,
  u16 timeout, u8 tlMode, u16 tlWindow, u8 clMode, 4x ';' strings (max 32),
  then >=518: 36-byte unique id; >=769: devCategory; >=771: compression, svc count.
  NO authMode byte and NO CSDU. Negotiation (s0.i.h/e): numerics=min, tlMode kept if
  equal else 0, clMode=min, version=min(1025, watch) if watch>=512; authMode stays
  the phone's 3 -> classic watches with version>512 ALWAYS authenticate.
BUGS FIXED: (1) our parser required the message to end at the 4th ';' — a real
Watch 3 (trailer after the strings) would have been rejected; (2) we used the watch's
raw version for CRC / auth-protocol / length decisions instead of the negotiated one;
(3) reply now mirrors Samsung (v1025, sw513, config 2, negotiated mins, unique id,
devCategory 0), but advertises compression=0 to avoid the unknown codec;
(4) the sapd-era "extra authMode byte" guess removed (capture overrides kept).
Non-classic first bytes now fail loudly. +8 unit tests (67). Sim updated to the
Samsung layout. Suite PASS.

## 34. All peer-description flavours + graceful failure (2026-11-22)

New sap/src/.../PeerHandshake.java (pure Java), mirroring Samsung's two PD state
machines (t0.n phone-waits, t0.z phone-opens):
  5 classic -> 6, then watch 9 (success) / 8 <code> (error) when watch v>=769
     [WAS A BUG: we went straight into auth and would have misread the 9]
  '0' legacy text (s0.b) -> text reply; optional following classic 5 -> 6 w/o trailer
  1 probe -> 2 offer (all TLVs) -> 3 answer -> 4(status) | 4 from watch
  2 offer -> 4(0) (lite config 1..3 rejected, as Samsung)
  19 probe -> 22(3 "no cache") -> 20 offer -> 21 answer;  20 -> 21
  phone opened + watch silent 1.5 s -> phone sends classic 5, reads 6, sends 9.
TLV codec (SapMessages.TlvPd): modes byte tl<<4|auth<<2|cl; tags 1..12; LITE fixed
layout carries CSDU -> 3.3-lite can negotiate 1-byte lengths. Negotiation = Samsung
s0.i.h: numerics min + counter-offer list, cl differ->0, tl/auth AND (mismatch fails
2.x answers). TLV watches advertising authMode 0 at v>=1025 skip auth (Samsung rule).
8 error codes: 0 category not allowed, 1 max connections, 2 in progress, 3 version.
Failures throw PeerHandshake.Rejected(reason, permanent); malformed bytes never
crash. WatchService: permanent -> one "Watch not supported" notification + retry
every 30 min; transient -> normal backoff.
Tests: PeerHandshakeTests 45 (every flavour, error codes, truncated/garbled input,
silent watch); sim integration now runs twice (classic with 9, TLV 3.3) — all PASS.
Best effort / unverifiable statically: the legacy chain (Samsung's t0.n.j is not
decompilable), the lite answer's trailing byte, framing after legacy. Out of scope:
BLE-only accessories (we use RFCOMM) and Wear OS watches (not SAP at all).

## 35. Scope narrowed to the watches Samsung dropped (Tizen) (2026-11-22)

Target: Tizen watches only (Gear 2, Gear S/S2/S3, Gear Sport, Galaxy Watch, Active,
Active2, Watch3). Removed from PeerHandshake (now refused with a permanent,
readable "not a Tizen watch" reason):
- '0' legacy text flavour: Samsung's hard-coded identity there is hex
  532d42616e64... = "S-Band" (a fitness accessory), not a watch. LegacyPd deleted.
- SAP-Lite accessories (config codes 1..3): separate lite protocol
  (SALiteProtocolConstants / SALiteRetransmitter / lite session ids) for small
  devices such as bands; lite negotiation + CSDU removed. => length field is
  ALWAYS 2 bytes for our scope.
Kept: classic 5/6 + 9/8 (all Tizen watches; sapd + Gear S3 evidence), phone-opened
classic, 3.3 19/20/21/22 (used by Samsung for paired accessories v>=771, i.e. late
Tizen watches), 2.x 1..4 (small; device generation unconfirmed).
Tests: PeerHandshakeTests 41; sim classic + tlv33 PASS; suite PASS.

## 36. Compression — fully resolved from Samsung code, now supported (2026-11-22)

Codec: com.samsung.accessory.utils.SACodec = java.util.zip Deflater()/Inflater()
(default level, zlib wrapper, output buffer 65531). No other codec in the path.
Socket/service data (SAFrameworkConnection.write ~1387): if link compression is on
and (mode 1 = sendCompressed, or mode 3 = plain send() and flags+data > 512 B),
deflate the bytes AFTER the flags byte, set flag 0x10 (SAP_PROTOCOL_FRAME_TYPE_MASK
= 16; our MSGFLAG_COMPRESSED was right), keep only if not larger, THEN encrypt (0x04).
Receive (SAFCServiceConnectionHelper.sendDataToApp — recovered with jadx
--show-bad-code): decrypt, then if compression on && flag 0x10 inflate after the
flags byte; failure -> packet dropped ("Corrupt packet"). (MEX layer uses a
separate 1-byte compressed header; not used by our services.) The 0x08 bit seen in
formLiteProtocolHeader is SAP-Lite only (out of scope).
Negotiation: Samsung phone always advertises 1; classic: on iff watch offers 1;
TLV: min, an answer without tag 11 = offer accepted.
Implemented: SapCompression (deflate/inflate, 512 B rule, 65531 cap = bomb guard,
corrupt -> drop), SapConnection send compress->encrypt / receive decrypt->inflate,
advertise compression=1 like Samsung (the configuration watches were tested with).
Tests: +13 unit (negotiation + codec incl. corrupt/truncated/bomb); sim sends
>512 B compressed+encrypted both ways (2035 B -> 148 B on the wire) — PASS.

## 37. Fragmentation — from Samsung code; fixes a wire-layout bug (2026-11-22)

Two levels in Samsung:
- TRANSPORT (com.samsung.accessory.transport): governed by negotiated tlMode bits
  (bit0 fragmentation, bit1 retransmission). The phone negotiates tlMode 2 =
  retransmission only, so transport fragmentation is never used; frag bits in
  header byte1 stay 0. Data body (parseDataPayload / determineFrameProcedure):
  [u16 seq][message] iff QoS 5 && (tlMode&2 || version 513), else [message].
  THERE IS NO FRAGMENT BYTE.
- SDK (com.samsung.android.sdk.accessory SAFragmenter/SAReassembler,
  SAServiceConnection.generateHeader): the per-message header byte carries
  bits0-1 fragment (00 whole, 01 first/middle, 11 last) + 0x04 encrypted + 0x10
  compressed. Pieces = SSDU - 100 (Config.ENCRYPTION_PADDING_LENGTH) when
  encrypted, else SSDU; each piece compressed (>512) + encrypted independently;
  receiver decrypts + inflates per piece, reassembles up to APDU.
BUG FIXED: our sapd-derived body was [seq][frag byte][flags][data] — one byte too
many (sapd's "frag byte" IS Samsung's header byte); every service message would
have been misparsed by a real watch. Also seq/acks now depend on negotiated tlMode.
New SapFragments (split, bits, Reassembler with APDU cap; whole-during-reassembly
and orphan last piece handled without crashing). SapConnection: send split ->
compress -> encrypt per piece (contiguous); receive decrypt -> inflate ->
reassemble. Tests: SapFragmentsTests 21 + updated layout tests; sim SSDU 1024:
2035 B -> 3 pieces (2 compressed) both ways, all acked, classic + tlv33 PASS.

## 38. Incoming watch messages routed to handlers (2026-11-22)

services/router/WatchRouter (pure Java, 19 tests) routes every complete message
by profile and produces protocol replies; app/WatchActions does the phone side:
- NotificationService (v4 JSON header byte): 1 dismissed -> cancelNotification(key),
  9 clear all, 4/7 open -> contentIntent, 10 action -> Notification.Action (+
  RemoteInput quick reply from "value"). Outgoing notifications now carry "key".
  msgId JSON on this service (MGR_NOTIFICATION_GEAR_APP_*) -> host-manager path.
- callhandler: identifier_call_control_command -> TelecomManager accept/end
  (ANSWER_PHONE_CALLS added; codes still CaptureConfig TODO), identifier_reject_call.
- fmp: protocol decoded from the plugin (SAFindMyPhoneProviderServiceImpl):
  fmp-startalert-req{time} -> ring (alarm stream, max volume, notification with
  "Found it") + fmp-startalert-rsp{result 0|1, reason}; fmp-stopalert-req ->
  fmp-stopalert-rsp{"success","0"}; phone "Found it" -> fmp-founddevice-req.
  New services/findphone/FmpCodec.
- hostmanager: msgId -> latest-status map + log. musictransfer: SAFT opcode log.
- watch_pedometer + anything unhandled: logged and raw bytes saved under
  files/watch-data/ (for decoding once the format is known).
Routing runs on a single-thread executor (off the reader, in order).
BUG FOUND BY THE SIM + FIXED: SapConnection matched sessions by SapService object
identity, but the app builds fresh instances from SapService.defaults() -> every
app send (notifications, call state, replies) would have failed with "watch has
not connected ... yet". Now matched by profile+role; SapConnection.service(profile).
Sim: watch opens /system/fmp, sends startalert; phone's real WatchRouter rings and
replies encrypted+sequenced on ch103 (FMP_OK) — classic + tlv33 PASS. Suite PASS.

## 39. Reliability: acks, window, retransmission, NAK, duplicates (2026-11-22)

From Samsung SASmartAcknowledger/SASmartAckFsm + SASmartRetransmitter/Fsm +
SAProtocolFrameUtils.composeControlFrame (control frames on the session id):
  0/1 ack: [type][u16 seq]   2 NAK: [2][n][n x (u16 start, u16 end)]   seq 1..65535 wraps to 1
Receive: expected -> deliver, BlockAck after 1.5 s idle or 10 unacked; duplicate ->
not delivered, immediate BlockAck(last); gap -> hold (<= 10 ahead), NAK missing
ranges every 1 s (max 100), fill holes in order.
Send: window 10 unacked; BlockAck(n) frees <= n (stale acks ignored); NAK ->
frames before the first range acknowledged, listed frames resent; 10 s without
ack -> resend all in flight; > 10 retries -> transmit failure.
BEFORE: we acked every frame immediately, ignored all control frames, kept no
retransmit buffer and delivered duplicates. NOW: new SapReliability (pure) +
SapConnection wiring (timer thread; sender blocks up to 30 s when the window is
full; retries exhausted -> link failed -> normal reconnect).
Tests: SapReliabilityTests 30; sim drops the phone's frame seq 3 once and NAKs
it -> phone resends -> 2035 B reassembled; sim sends a duplicate -> delivered
once. classic + tlv33 PASS. Suite PASS.

## 40. Weather, alarm, calendar, music control (2026-11-22)

Protocols decoded from the plugin by four parallel research passes; specs in
services/{weather/WEATHER,alarm/ALARM,calendar/CALENDAR,music/MUSIC-CONTROL}.md
(file:line cited). All four: plain UTF-8 JSON, plain send (not secureSend).
Registered in SapService with Samsung's declared QoS: weather2 ch109 v1, alarm ch100,
calendar ch101, music ch100 (all reliable, v2).
- WEATHER: no msgId; request {WEATHER_ACK_SEQ, WEATHER_REQUEST:{FLAG:1}} -> echo ack,
  then DATA {SETTING_INFO, WEATHER_INFO:[city ~90 keys + DAY[7] + HOUR[24]]}; >= 6
  days required. Source: Open-Meteo (no key/account; location rounded to 0.01 deg),
  WMO -> TWC + Samsung 0..23 icon mapping (ours). Live fetch validated (10.7 KB DATA).
  Hourly push while the weather session is open.
- ALARM: mirrors the RINGING phone alarm (not list sync). alarm-notification-req ->
  rsp + state replay; alarm-alert-ind on/off; alarm-action-req -> always acked.
  Phone side: any clock app's CATEGORY_ALARM notification; snooze/dismiss press its
  buttons; mute = alarm-stream volume (approx); enable/disable impossible (ack only).
- MUSIC: silent until music-mediachanged-req value=true, then snapshot (media,
  state, queue, volume, appcount) and pushes on change; remotecontrol -> media keys;
  setattribute volume/mute. MediaSessionManager via our notification listener; album
  art 320 px JPEG q50 base64 NO_WRAP.
- CALENDAR: sequence/change/listwithoption(x3)/datechanged; vcs bodies byte-exact
  (property order, CRLF, local time + literal Z, 101-char texts, one per instance,
  no RRULE); diff -> update-ind (edit = deleted old + added new) with 5 s x3 retry
  until ack. CalendarContract.Instances. Watch-side edits replied "failure" (not
  applied yet); event-reminder alerts not implemented yet.
Tests: router 55 (all four services), weather 17 (codec + Open-Meteo sample). Suite PASS.
GAP: the stock phone OPENS provider connections itself to push (weather after a
refresh, alarm when ringing, calendar with queued changes). We only push on sessions
the watch opened -> next: phone-initiated service connection.

## 41. Phone-initiated service connections (2026-11-22)

Samsung's phone opens provider connections itself to push (weather after refresh,
alarm when ringing, calendar changes). Implemented:
- capability discovery now records the watch's CONSUMER agents too (role 1);
- SapConnection.openService(svc, timeout): ConnRequest acceptor = watch consumer
  (provider services) or watch provider (consumer services), initiator = our agent;
  AppCipher key (provider=phone, consumer=watch) for provider services; waits for
  the response; concurrent opens of one profile share one request; rejection and
  timeout reported as exceptions; waits for discovery first.
- send() opens the service when no session exists, so every push path works.
- ServiceChannel.send is now asynchronous + ordered (a single "watch-send" thread),
  since opening can take seconds and many pushes come from the main thread.
- Session ids: random 1..992 (1021 for v770, 1022 below), unused, as Samsung
  SASession.generateUniqueId — instead of 1,2,3...; an incoming request reusing an
  id we hold is rejected instead of overwriting our session.
Sim: watch advertises an alarm consumer; phone pushes a ringing alarm without the
watch opening the service -> phone opens /system/alarm to the advertised consumer,
watch decrypts alarm-alert-ind on (PHONE_OPENED_ALARM, ALARM_PUSH_OK). classic + tlv33 PASS.

## 42. Call button "codes" — resolved from the plugin: there are none (2026-11-22)

Plugin sacallhandler (SACallHandlerModel, SACallHandlerCallModelImpl,
SACallJSONForNoModem — reject handler recovered with jadx --show-bad-code,
SACallHandlerService.onDataAvailableOnChannel). Plain JSON, plain send, ch 104,
dispatch by substring: reject, then request, then control command, then general.
  answer: identifier_call_control_command + call_control_command "answer_call"
          ("answer_as_voice_call" -> acceptRingingCall(0)); other values ignored
  reject/end: identifier_reject_call + reject_call_number -> TelecomManager.endCall()
  dial: identifier_request_call + request_call_number -> ACTION_CALL
  general_command_id + general_command: SILENCE_RINGER, CLS_MISSED_NOTI_WITHOUT_DB,
          GET_INFO_DURING_CALL, GET_CALL_IMAGE, MUTE_BUTTON_STATUS, REQ_CNAP_INFO,
          REQ_HDVOICE_*_STATUS, RSP_RAD_POPUP, UPDATE_SMARTCALL_ITEM
  phone -> watch state: call_state_change STRING "ringing"|"waiting"|"offhook"|"idle",
          call_state_change_number, acceptable (bool: ANSWER_PHONE_CALLS granted).
BUGS FIXED: our guessed CALL_CMD 1/2/3 integers and integer call states would
never have matched. SaCallCodec rewritten; router answer/reject/dial/general;
CallControl (answer, voice-answer, end, dial, silence ringer, clear missed);
CallMonitor sends string states incl. "waiting"; CALL_PHONE added. Tests updated.

## 43. Health / step data (2026-11-22)

Plugin side (services/health/HEALTH-WIRE.md): for a Watch3 (device type 10050) the
plugin only RELAYS ch-999 WearableMessage envelopes {message, sender, receiver,
version, device, sequence_num, type, body} to Samsung Health
(com.sec.android.app.shealth) without reading type/body. The legacy Gear S-S3 record
parser is never used for 10050 (jadx default output dropped a `return`; verified in
fallback mode). Plugin-handled parts, now implemented (HealthWireCodec):
- in-payload "COMP" header (gzip/zlib; separate from SAP 0x10) -> inflate;
- message kind by key field (SyncManager.parseIncomingMessage order);
- capability for receiver "wearable_manager" -> the plugin's RESPONSE_CAPABILITY
  (status/health_version; we report "uninstalled" by default:
  CaptureConfig.HEALTH_REPORT_SHEALTH_INSTALLED = false);
- tile-viewer daily summary: phone REQ_ACTION_MESSAGE/REQUEST_DATA every 30 min,
  watch summary_data (steps+goal, floors, last HR, sleep ms, kcal, exercises) ->
  RES_ACTION completed. HealthBridge turns totals into deltas -> Health Connect.
- Envelopes/legacy/other capability messages are logged + saved for decoding.
HEALTH CONNECT: HealthConnectWriter.kt was never built (no Kotlin/AndroidX in our
build). New HealthWriter uses the PLATFORM API android.health.connect (Android 14+):
steps, heart rate, active calories, exercise sessions. Permission-rationale intent
filter + WRITE_EXERCISE added; runtime health permissions requested.
Samsung Health 6.24.1.031 (2023) downloaded from APKMirror; file SHA-256 and signing
cert (Samsung, b9a42dd5...) match APKMirror's listing; wearable stack present
(classes5/6.dex, 220 files decompiled). Samsung Health side being analysed ->
services/health/SHEALTH-SIDE.md.
Tests: router 66 (+8 health, incl. COMP gzip/zlib). Suite PASS (one intermittent sim
failure seen once, not reproduced in 4 reruns; suite now prints failing stages).

## 44. Full health history: Watch Bridge plays Samsung Health (2026-11-22)

From decompiled Samsung Health 6.24.1.031 (services/health/SHEALTH-SIDE.md, cited):
the watch sends rows of Samsung Health's own DB tables as JSON {"<table>":[row..]}
(column names = keys; schemas in the APK's assets/datamanifest). Conversation:
WearableMessage type "DATA"; body {"SYNC_REQUEST"|"SYNC_RESPONSE":[device_info,
message_info, tables..., deleted_data]}, base64(gzip(JSON)) when negotiated (msg
version >= 5.01 && watch message_compression, or < 5.01), else plain (decoder tries
both). Actions SYNC_DATA / REQUEST_DATA / CHECK_STATUS / LOG_DATA; every REQUEST
answered with RESPONSE echoing sequence_num, result SUCCESS; paging by
device_info.is_last_chunk; no time range sent (watch decides). Capability: answer
receiver "shealth" with Samsung Health's RESPONSE_CAPABILITY (4.51 / 5.03 /
message_support / sync_address.common_sync), store the watch's (strings or objects).
Implemented: services/health/ShealthSync (capability, codec, envelopes, sync bodies,
rows -> records for step bins (count/distance/calorie), heart rate (+binning_data
samples), sleep + stages (40001..40004 by sleep_id), exercise (+distance), floors,
stress). Router answers capability, sends REQUEST_DATA, answers every REQUEST,
follows a watch REQUEST_DATA with an empty last-chunk SYNC_DATA. App: HealthWriter
upserts every record by clientRecordId "wb:<kind>:<datauuid>" (re-sent rows update,
no duplicates); daily summary is a fallback written as one upserted record per day,
deleted once step bins arrive for that day, and stopped after the first full sync.
Raw tables are saved too. CaptureConfig.HEALTH_REPORT_SHEALTH_INSTALLED = true
(claims versionCode 6241031). Periodic history request every 30 min.
Correction (SHEALTH-SIDE §3): COMP header length is big-endian u16 (00 0B); our
writer fixed (reader already compatible). HealthConnectWriter.kt is obsolete.
Tests: router 76 (+10 Samsung Health role); sim: capability, SYNC_DATA step row
decoded, RESPONSE seq 5 SUCCESS, REQUEST_DATA — classic + tlv33 PASS. Suite PASS.
UNKNOWN (needs a real watch): which tables a Watch3 sends, first-sync depth, which
capability fields the watch requires, some blob formats, step bin width (1 min inferred).

## 45. Host manager connect sequence + WSM identity fix (2026-11-22)

HOST MANAGER (services/hostmanager/HOSTMANAGER.md, cited): every HM payload starts
with a 2-byte LE header (00 00 = whole; >65527 B split: bit0 frag, bit1 last, idx<<2)
— our codec lacked it, so every HM message would have been misread. New HmFraming
(frame + Reader). New HostManagerSession runs the plugin's connect sequence for a
SET-UP watch: watch_info_req -> (is_initialed_watch => STOP + user alert) ->
wearable_status_req(connect, fresh token) -> answer host_status_req (secure, our
DeviceStatus XML) -> status_exchange_done -> [sync_required 1/2: apps_info + icons]
-> ready_for_restore_req -> _res = CONNECTED -> time zone / date-time / 12-24 +
initial-done (apps/widgets/clocks order) + sync_init_setting_req (secure). Answers
systemtime/time (SNTP pool.ntp.org, as the plugin), auto_sync_date_time, phone
battery, data network (+monitor), user agreement, noti indicator, EULA-state tunnel,
account_info (failure). Samsung's "reset your watch" prompt (no saved data) skipped.
NEVER-SEND list enforced in code (guard throws): factory/reset device, reactivation
lock, remote lock, SA logout / 3g_connection_setting (empty tokens) / login / tokens,
setup-wizard EULA, restore / bnr_*, FMM config, eSIM profile changes, auto-pairing,
silent disconnect, app uninstall. SapConnection.send(..., secure) = Samsung's
send() vs secureSend(); HM uses Samsung's choice per message.
WSM IDENTITY BUG FIXED (Samsung SASecurityUtil): remote identity = the watch's PEER
ID (peer-description unique id) when negotiated version >= 770 (Watch3), not its BT
address; local = BluetoothAdapter.getAddress() (02:00:00:00:00:00 on non-Samsung —
what Samsung itself uses there). WSM puts the SERVER's identity first:
Client(remote, local) / Server(local, remote) — our role-switch Server had them
swapped. SapConnection.wsmRemoteIdentity(); WsmBlobCrypto.switchToServer fixed.
The sim followed our old assumption; it now uses Samsung's convention.
Tests: HostManagerTests 30 (framing, sequence, reset stop, sync_required path,
requests, never-send guard); sim: WSM with peer-id identity + full HM sequence over
the link with correct plain/secure flags (HM_CONNECTED_OK), classic + tlv33. Suite PASS.
UNKNOWN: what the watch does if a step is unanswered, which message it treats as
"connected", which init-setting fields it needs, whether it checks btMac/hmVer.

## 46. Pre-pairing hardening (2026-11-22)

- Per-service plain/secure send, from the plugin's providers: plain send() for
  notifications, calls, find-my-phone (location replies secure), music control and
  transfer, alarm, calendar, weather; secureSend for health (Watch3); host manager per
  message. SapService.secure + SapConnection.send default. Sim expectations updated
  (also: plain pieces are SSDU-sized, so the loss test drops seq 2).
- Main screen rebuilt: status (link flavour/version/compression, host-manager state +
  watch model, health capability, reset alert), setup buttons (notification access,
  battery-optimisation exemption, Health Connect permissions), per-feature switches
  (Features: incoming dropped + pushes suppressed when off; health full/summary
  mode), diagnostics export (zip: own logcat + files/watch-data + status; no keys),
  companion-device association + presence (WatchPresenceService starts the service
  when the watch is in range). Verified on the emulator: launches, Health Connect
  permission sheet works, all controls render.
- SAFETY: the old capture plan ("Connect to new phone") RESETS a Galaxy watch.
  capture/FIRST-SESSION.md is the safe route: Watch Bridge on the phone the watch is
  already paired with; Samsung's apps disabled (reversibly, pm disable-user / enable);
  diagnostics export afterwards. PRECAPTURE.md + capture.sh are now LAB-WATCH ONLY
  (capture.sh requires typing "LAB WATCH").

## 47. Calendar: watch-side edits and reminder alerts (2026-11-22)

Implemented per CALENDAR.md §2.10–2.13 on the public CalendarContract API (details in its §7).
Reply-first ordering as Samsung (success unless malformed JSON; permission missing = ignored).
Platform EVENT_REMINDER replaces Samsung Calendar's alert broadcast — verified it reaches us.
New test hook `DebugInject` (receiver guarded by android.permission.DUMP: only system/adb shell)
runs a fake watch message through the app's real router with replies logged; used to verify the
edits and the dismiss on the emulator. Router tests 86/86.

## 48. Location for the watch (/system/lbs-server) (2026-11-22)

Spec services/location/LOCATION.md (from SALbsServer*). Implemented: LbsCodec + router branch
(substring dispatch, connect-time status per method, START/STOP/CHANGE_INTERVAL/CHANGE_BATCHING,
setting-check, switch → 3 NOTSUPPORTED, NTP) + LocationBridge (platform LocationManager; GPS,
network or platform fused; Samsung's 1003 ms factor; batching timer fires immediately). Opt-in
feature switch (default OFF); off/no permission = silent as Samsung. FGS gains the location type
while tracking. Verified on the emulator (DebugInject + `adb emu geo fix`): fixes and batches in
Samsung's format. Needs ACCESS_BACKGROUND_LOCATION ("allow all the time"): without it Android
withheld fixes from the background app. Router tests 97/97.

## 49. Internet for the watch (/system/webproxy) (2026-11-22)

Spec services/webproxy/WEBPROXY.md (Accessory Service sawebproxy). Implemented as a plain-Java engine
services/webproxy/WebProxy.java: 8-byte BE frame, CONNECT tunnels (synthetic "200 Connection
established", TLS passes through), absolute-form HTTP rewritten to origin-form (also for keep-alive
follow-ups; Samsung drops those), FIN = type 4 + 0x01, watch close = no FIN back, 30720-byte chunks,
special host opens nothing. Hardening Samsung lacks: only public unicast destinations (loopback,
RFC1918, CGNAT, link-local, multicast, IPv6 ULA/link-local, mapped IPv4 blocked), ports 80/443,
TRACE refused, 32 connections max, 15 s connect / 120 s idle timeouts. Registered on ch 502 (v2.1);
one engine per watch connection, own executor, direct blocking send = back-pressure. Feature switch
(default on). Tests: 27 (local server) + a real-internet check (example.com:443 tunnelled, LAN blocked).
Sub 2 (mobile data) is treated as sub 1.

## 50. Messages: reply/compose SMS from the watch (/app/minimessage) (2026-11-22)

Spec services/messages/MESSAGES.md. Samsung's own plugin on a non-Samsung phone (isSecDevice()
false) only honours send_message; SMS alerts reach the watch through notifications. We do the
same (no double alerts, no UNKNOWN sync fields): peer_attached → support_features [] +
InitialSyncTimeInd; send_message → immediate ack → SmsManager (one SMS per recipient, no delivery
reports) → respond_message_status (2/5/7/8/9, itemId = platform sent row) retried 40 s x3 until
acked; send_retry_message; show_on_device_request. Mark-read/delete/MMS/RCS: ignored as Samsung.
Verified on the emulator (DebugInject → SMS to own number → status 2, itemId found).
Email (/system/emailnotification): spec only (services/email/EMAIL.md); Samsung disables it on
non-Samsung phones and email alerts already come through notifications → not implemented.

## 51. Notifications: Samsung's real wire format (binary TLV v2), rewritten (2026-11-22)

CORRECTION of §11-era work: NotificationCodec sent v4 JSON for new notifications. Samsung's plugin
sends them as binary TLV with version nibble 2 ("B3"); v4 JSON is only for msgId control messages,
and the watch opens with an INIT (v15). Spec: services/notification/NOTIFICATION-WIRE.md (supersedes
the JSON section of NOTIFICATION.md).
- NotificationCodec rewritten: 8-byte header (source, 3-byte seq 229378.., appId, category, count),
  [id:1][len:3] attributes in Samsung's order, TITLE+BODY 500-byte budget, 2048-char cap, image packs
  cached by content://notification/N, ACTIONS / WEAR_EXTENDER / EXTRA_EXTENDER / MESSAGING_STYLE JSON,
  READ (phone dismiss), ACTION_ACK/NACK, BLOCK_APP ack, MESSAGE-after-INIT; parser for INIT, REMOVED/
  READ, ADDITIONAL_INFO, SHOW_ON_DEVICE, LAUNCH_APP, READ_ALL/CLEAR_ALL, ACTION_REQUEST, BLOCK_APP, v4.
  appId = Samsung's formula + its predefined ids (package names there are SHA-256: matched 19 apps).
- NotificationForwarder (app): nothing before INIT; INIT → MESSAGE + re-sync (silent) + READ for
  unknown/gone seqs; app name + 144x144 icon with an app's first notification per connection or on
  ADDITIONAL_INFO; small/large icons (≤360 w) and big picture; RemoteInput replies; BAL-allowed
  PendingIntents. Our choices: group summaries/children follow Android's group alert behaviour (no
  double buzz); blocking an app on the watch does not clear the phone's copies; the dialer's call
  notification is left to the call service.
- Tests: codec 43 (incl. the spec's example bytes), router updated. Emulator (DebugInject): INIT →
  re-sync, new notification popup, watch dismiss cancels the phone notification.
- Still UNKNOWN (needs the watch): which attributes the watch requires, TITLE/BODY vs CONTENT_*.

## 52. File transfer (SAFT) and the services on it (2026-11-22)

CORRECTION: the early SaftCodec/MediaTransfer (OpCode JSON on the app channel) were guessed and
wrong; deleted. Real protocol (services/filetransfer/SAFT-WIRE.md): its own SAP connection to
/system/filetransfer with TWO channels (100 JSON {"msgId":"filetransfer-*"}, 101 [0x01]+bytes),
sender = provider and initiator, receiver = consumer; setup-req (8 mandatory keys) -> setup-rsp ->
chunks of 32767 every 180 ms -> receiver's complete-req -> complete-rsp; matched by fileName; data
uncompressed for zip/mp3/jpeg/jpg/tar/gz/rar/7z (sendUncompressed), else compressed.
- Transport: SapService.extraChannels (one session per channel on open), `initiate` flag (SAFT
  consumer waits for the watch), incoming connections matched by agent id first, per-send compress
  flag. Engine services/filetransfer/Saft.java (25 tests). Sim: both directions on the real
  SapConnection with two channels (SAFT_W2P/RX/CONN/SETUP/P2W/TX_DONE/JPG_UNCOMPRESSED, both modes).
- App: SaftHub (engines per role; incoming routed by announcement -> peerId agent -> file type),
  MediaSaver (MediaStore: Recordings/Sounds/Gear, Recordings/Emergency, Documents/Watch transcript,
  Pictures/Watch, Movies/Watch; replace our own same-name copy; verified on the emulator).
- Voice memo (/system/voicememo, 5 channels, replies 2738): autotransfer/cnt/filesize (rest =
  free - size - 30 MiB)/emergency; transcript from the watch saved as .txt; "get now" button.
- Gallery: receiver (watch pictures -> Pictures/Watch: cnt-ack, cmd-res, gear-manual-start-rsp);
  transfer (Photo Picker -> resize as Samsung: long side 720 / panorama short 360, GIF untouched,
  JPEG q100 + EXIF, <base>_<size>.ext; send-start, manual-start, face-data empty, SAFT, stop, end);
  auto-sync answered "disable".
- Music transfer (/system/musictransfer): capability -> setting-ind off; manual-start-ind with
  tracks -> duplicates -> SAFT per track -> send-stop-ind; cancel handling; auto-sync "disable".
- Reminders (/system/reminder): exactly Samsung's no-Reminder-app answer {support:false, reason:2}.
- Contacts (/system/b2contacts, §53).

## 53. Contacts (2026-11-22)

Spec services/contacts/CONTACTS.md. Samsung's plugin syncs contacts on non-Samsung phones too.
Implemented: key "key :"+AES-256 (secure) on connect and on Request_Encryption_Key, per-watch key;
crypt/zip mode re-decided by every watch message ("crypt" or "msgId"); getfeature-rsp 1.35;
Request_Initial_Sync_Contact -> bare response, then SAContactJSONFile files (1001 per chunk,
file_index) + photo files (≤200, thumbnails as stored); Request_Resume_Sync_Contact -> delta by
contact_last_updated_timestamp + raw-id set difference (or Initial_Sync_Required for another watch);
live deltas (ContentObserver, 2 s); getphoto (display_photo, size², JPEG q100); addcontacts (local
account); createcontact (phone UI); message-logs "true"; call-log requests answered empty (no
call-log permission). Files: Base64.DEFAULT(AES/CBC/PKCS5, zero IV) zipped as one .dat entry, sent one
at a time over SAFT with one retry. Codec tests 12, router 131; emulator: initial file built from
real ContactsContract data (phone-only and email-only included, neither excluded).
UNKNOWN: whether the watch's Request_* tokens carry "crypt" (decides the file mode), profile file
(not sent: most phones have no profile row).

## 54. Call history for the watch (2026-11-22)

How accessories get call logs: cars/headsets use Bluetooth PBAP (served by the system Bluetooth app,
not available to us); watch companion apps get the permission. Measured on the Android 17 emulator:
- READ/WRITE_CALL_LOG are hard-restricted. Plain `adb install` marks them RESTRICTION_INSTALLER_EXEMPT
  (grantable); `--restrict-permissions` (Play-style) leaves APPLY_RESTRICTION and the grant fails.
- A CompanionDeviceManager association with DEVICE_PROFILE_WATCH (role COMPANION_DEVICE_WATCH)
  GRANTS them anyway (RESTRICTION_SYSTEM_EXEMPT, GRANTED_BY_ROLE), together with SMS, contacts,
  calendar, phone, nearby devices and notifications. Our association now requests that profile
  (+ REQUEST_COMPANION_PROFILE_WATCH): one system dialog covers all of Watch Bridge's permissions.
Call-log sync implemented as SAContactB2LogsModelLoader on non-Samsung phones: CallLog.Calls newest
first up to callMaxCount (from getfeature, default 500); rows all strings, logtype "100",
date = start + duration*1000, is_emergency via PhoneNumberUtils; Initial_Sync_Logs -> bare rsp +
SALogsJSONFile; deltas (newer rows -> insert/update, else id set difference -> delete, cached-name
change -> update; 2 s observer); Request_get_all_log_ids; Request_get_log_records_for_ids -> "REQUEST"
file; logs-activatesync. Watch uploads (SALogsJSONFileUpload, plain JSON) -> delete by _id / insert;
updates dropped (as Samsung off-Samsung). Verified on the emulator with real CallLog data.

## 55. Watch-profile setup flow (2026-11-22)

- The system association dialog lists an ALREADY PAIRED / connected device only for a single-device
  request with a MAC-address filter (system CompanionDeviceManager app,
  CompanionDeviceDiscoveryService:284; checked in the emulator's own APK). A name-pattern request
  only scans, and a connected watch doesn't answer a scan. So "Set up your Galaxy watch" = ask
  BLUETOOTH_CONNECT (one prompt) -> bonded Galaxy watch -> associate(address, DEVICE_PROFILE_WATCH);
  several -> chooser; none -> name scan (watch in pairing mode).
- Measured: the watch role grants 13 runtime permissions AND notification-listener access; not
  the battery exemption, location or Health Connect. The app no longer prompts at launch before
  setup; after setup it asks once for what's left (Health Connect); location only from its button.
- Presence monitoring by association id (ObservingDevicePresenceRequest); connect right after.
- Verified on the emulator: real system dialog opens ("Choose a watch to set up", watch profile,
  8 permission groups); post-setup screen. The bonded-address path needs the real phone.

## 56. Pre-pairing hardening round 2: tooling, safety audit, code review (2026-11-22)

Tooling for the first session:
- Compatibility options (Compat; app screen "Compatibility"): login identity (peer id / BT address),
  notification TITLE/BODY (Samsung-empty / filled), contacts files (Samsung rule / always crypt /
  plain), SAFT agent-id format (decimal / hex), accId (1 / 0). Defaults = Samsung; in diagnostics.
- Raw frame capture (FrameRecorder via SapConnection.FrameTap at every raw/framed read+write; off by
  default because plain frames carry message contents; sim: TAP_OK from the first handshake frame).
- capture/switch-to-watchbridge.sh / restore-samsung.sh (record + restore which Samsung apps were
  enabled; plain adb install; --dry-run; never touch the watch).
Safety audit: every host-manager send goes through HostManagerSession.guard (builder) and now also a
second check at WatchRouter.sendHm; ServiceChannel refuses /system/hostmanager. Destructive messages
of other services (contacts delete-gear-contacts, messages ResetMsgReq, ...) are never built.
Code review (3 independent reviewers) — fixed:
- Transport: per-connection terminate (was: every session of the profile, orphaned retransmit timers
  -> link failure ~110 s later; sim stage added); sessions of failed/timed-out opens dropped, late
  accepts terminated; opens keyed by profile+role; provider/consumer ids correct for watch-opened
  connections to our consumer (SAFT) services; no auto-open of passive services; onDisconnected
  once; RACE: opener woken before sessions were active -> "watch has not connected" on immediate
  sends (the old intermittent sim failure; 8/8 soak runs after the fix).
- SAFT: send on a closed engine completes; failed setup-rsp doesn't leave the receiver busy; last-
  chunk/complete-req race; queue drained once; SAFT off the SAP reader thread; engine reset on
  service close; MediaPush temp cleanup + watch cancel.
- Notifications: package visibility (QUERY_ALL_PACKAGES + app info from the notification); null
  text no longer drops a notification; Samsung's exact text conversion (lines: marker on line 0,
  <span> stripped; plain toString for actions/choices/messages); packet built before swapping maps;
  no live seq reuse after wrap; Android's group-alert semantics; truncated INIT still counts; stale
  cards cleared when an update is no longer forwarded / becomes an alarm; small icon capped.
- Data sync: contacts pending files re-sent on resume / dropped on initial sync; watch photoSize
  clamped and off the router thread; key never regenerated without a watch; call-log deltas no longer
  miss late-logged calls and survive reconnects; SMS retry per failed recipient; calendar: incomplete
  new events skipped (not the whole batch), exception alarms kept, default calendar only on insert;
  location stops when switched off, no contents in logs; activate flag parsed as JSON; NTP async;
  web proxy: phone's own networks blocked (on-link routes + own addresses: IPv6 LAN), per-connection
  writer with a 2 MB queue cap, unknown type closes the tid, no connect after closeAll, [v6]:port.
Tests: transport 201, SAFT 27, notification codec 46, router 134+, proxy 31, contacts 19, sim (both
modes) incl. terminate + tap stages; full suite green.

## 57. Setting up a brand-new watch: feasibility (2026-11-22)

Specs: services/hostmanager/OOBE.md (plugin / host-manager side) and OOBE-WEARABLE.md (Galaxy Wearable:
discovery, pairing, plugin install, server calls). Verdict: feasible offline for Watch Bridge, with
one hard blocker: Reactivation Lock ON (watch_info isReactivationlocked) needs a Samsung account +
server unlock code -> must be refused.
- Galaxy Wearable: recognition by BT name table (no server); bonding = createBond(TRANSPORT_BREDR),
  system numeric-comparison dialog, no pre-bond GATT/SAP step; the only blocking network call is
  downloading the plugin/Accessory Service from a store (irrelevant: Watch Bridge replaces both);
  update checks time out to "no update"; no account, registration or region gate for Tizen watches.
- Plugin: OOBE = the normal handshake + ready_for_restore right after status_exchange_done, apps
  info/icons, initial-done bundle incl. sync_init_setting, then exactly two end messages:
  mgr_app_user_agreement_req {S-Voice, ErrorLog, HERE} and mgr_setupwizard_eula_finished_req
  {isOld:1, btMac}. Terms text bundled; Samsung account page skippable and after the end; restore
  needs an account (not offered). DANGER: the setup screen's "reset your watch" popup sends
  mgr_reset_device_req -> stays forbidden.
- Watch-side unknowns: dummy btMac 02:00:00:00:00:00 accepted?, factory sync_required value, whether
  apps/icons are required first, own watch screens, restart after an early disconnect.
Not implemented yet: needs an explicit separate "new watch" mode and a disposable test watch.

## 58. New-watch setup mode implemented (2026-11-22)

Opt-in at three levels: (1) the user picks "Set up a NEW watch" (system scan dialog -> watch-role
association -> createBond with Android's code dialog -> connect); the chosen address is stored and is
the only one connected in setup mode; (2) the watch must report is_initialed_watch=true (a set-up
watch just runs normal mode); (3) isReactivationlocked must be explicitly false (true -> STOPPED_LOCKED;
absent -> refused unless the Compatibility override). Normal mode still stops on a reset watch.
Sequence (OOBE.md §7): handshake, ready_for_restore right after status_exchange_done, time sync,
apps_info/icons (sync_required 1/2; 120 s icon timeout), initial-done bundle with secure
sync_init_setting_req -> OOBE_WAIT_USER -> user taps Finish -> mgr_app_user_agreement_req
{S-Voice:true, ErrorLog:false, HERE:false} + mgr_setupwizard_eula_finished_req {isOld:1, btMac} via a
one-shot per-session release checked at the router's send point (consumed; any other session or a
second finish is refused) -> watch _res -> OOBE_DONE, setup flag cleared. mgr_reset_device_req and the
other forbidden ids stay forbidden in setup mode.
Tests: 19 host-manager unit tests (refusals, sequence, one-shot release, sync 0, icon timeout); new sim
mode "oobe" end to end over the real transport (OOBE_WAIT_USER, OOBE_FINISH_OK plain + once,
OOBE_DONE, no forbidden id); full suite green. Guide: capture/NEW-WATCH.md. Needs a resettable watch.

## 59. Privacy audit of the WSM libraries (2026-11-23)

User-facing write-up: SAMSUNG-BLOB.md; reproducible with re/wsm_audit.py.
- libwsm2.so imports only memory/string/lock/log functions plus open/read/write/
  dup/fcntl/close and syscall. No network, dlopen/dlsym, exec, or svc instructions;
  no import is used through a function pointer.
- syscall(): 3 sites, all constant 278 (getrandom). open(): /dev/urandom and
  /dev/random, O_RDONLY. write(): fd 2, BoringSSL's fixed entropy warning.
- libwsm2_jni.so: JNI use limited to byte/int arrays and strings of its own
  arguments plus StringBuilder.append (confirm code). No FindClass/static calls.
- Runtime (wsm-test on emulator): tag WSM logs only step codes, version 2.2.13
  and c./s.identity.<8 hex> fingerprints. Redaction script now masks those.
- app/build-app.sh refuses library builds whose SHA-256 is not in env.sh
  WSM_AUDITED (override WSM_ALLOW_UNAUDITED=1).

## 60. Open-source replacement for libwsm2_jni.so (2026-11-23)

app/wsm-jni/wsm_jni.c re-implements the 23 JNI entry points app/wsm-min uses,
from the disassembly of Samsung's bridge (JNIEnv offsets 0x548 GetStringUTFChars,
0x558 GetArrayLength, 0x5c0/0x600 Get/ReleaseByteArrayElements, 0x5d8/0x618 int
arrays; release mode 2 for input-only arrays). Recovered prototypes:
WSM_Client/Server_init(s, c, esap|NULL) -> long; generateCommitment(id, out);
Client_checkAndGenerateServerChallenge(id, in, out) with length checks
in>=70/136, out>=102/200 (protocol v1/v2); Server_generateClientChallenge(id, buf)
buf>=70/136; Reauth_Client_checkAndGenerateServerChallenge(id, in, out, &updated)
-> 2 when updated; generateConfirmMessage(id, char[7]); getESAPKey(id) -> malloc'd
buffer (copy caller's length, free); createAppKey(wsmId, provider, int*, n);
encrypt2/decrypt2(appId, buf, off, len) in place. Init strings are never released
(as Samsung). Build: WSM_JNI=open (env.sh wsm_libs, NDK r30). Sim test with it:
119/119 PASS. Default stays Samsung's bridge until confirmed on a real watch.

## 61. libwsm2.so interface refined: types, handles, error codes (2026-11-23)

app/wsm-jni/wsm.h now holds the recovered interface (used by wsm_jni.c).
- Return types from every ret path (incl. the v1/v2 implementations): WSM_destroy
  and WSM_destroyAppKey return int (1; -17 unknown session / -18 unknown key; -20).
  encrypt2/decrypt2 return a 32-bit value sign-extended (sxtw) -> long.
  WSM_set_protocol_version(unsigned): returns 1 for 0/1, 2 for 2, else -20; it
  sets the global flag every dispatcher uses to pick the v1 or v2 implementation
  (the two-way dispatch is protocol version, not daemon vs in-process).
- is_WSM_connected() is hard-wired to return 0: no daemon code in this build.
- Handles are integers, not pointers: init takes 32 random bits, abs(), widens to
  64 bits, retries while in use; lookups walk a linked list comparing the stored
  int32 (ldrsw) with the 64-bit argument. Sessions and app keys are separate lists.
- Error codes are consistent library-wide constants, passed to the internal logger
  (format "%s_%s> %d %d" = version_build> code line) and returned. Ranges found:
  -1..-27, -42, -112, -200..-261, -500, -503, -901..-908. No names in the binary.
Sim with the open bridge built against wsm.h: 119/119 PASS.

## 62. WSM error codes: no human names in Samsung's apps (2026-11-23)

Searched all three APKs (decompiled Java and native libs, incl. the armeabi-v7a
libwsm2.so) for names or descriptions of the native WSM error codes:
- Samsung's Java wrapper (com.sec.android.WSM) only formats "error code : N".
  SASecurityManager.onAuthenticationError maps framework-level auth errors
  (-1, -4, -5, -3 from its own state machines, not WSM codes) to three discovery
  callback codes.
- One hint: Client.checkClientResponse has `if (ret > 0) { if (ret == -1) throw
  "NOT identical HMAC. authentication error!!" }` (unreachable as written) ->
  -1 from WSM_Client_checkClientResponse = response didn't verify.
- The native error logger is called with tag "WSM", version, build, code and
  source line only (no message); info logs carry short function codes ([d], [da]).
- CORRECTION to §8: libSAP_sconeW_masi.so / _M.so are NOT the white-box crypto.
  They are "Scone", a networking library (ACE framework, STUN/TURN proxy, enet
  sockets), likely Samsung's remote-connection relay. Watch Bridge doesn't use or
  ship them; the white-box AES is inside libwsm2.so itself.
Possible next sources: the watch firmware's own WSM build (server side) may log
or name codes differently.

## 63. WSM libraries across Samsung packages (2026-11-23)

re/compare-plugin-wsm.sh checks plugin APKs (direct libs and the Accessory
Service APK they embed in assets/GearModuleApks/) against the audited hashes.
- gearnplugin 2.2.09.24012551 embeds SAccessoryService 3.1.96.41110 (older than
  the standalone 3.1.96.61123), Samsung-signed. Its libwsm2.so and
  libwsm2_jni.so are byte-identical to the audited ones in all three ABIs.
- All four other Tizen plugins (from APKMirror, all Samsung-signed):
  gearoplugin 2.2.03.23121551 (Gear S2/S3/Sport), geargplugin 2.2.05.24020151
  (Galaxy Watch), gearpplugin 2.2.07.24020151 (Watch Active), gearrplugin
  2.2.08.24012551 (Watch Active2). Each embeds the byte-identical
  SAccessoryService_signed.apk (3.1.96.41110, sha256 dc2f2a6edfbe87d0...) that
  gearnplugin embeds, so the WSM libraries (all ABIs) are the audited ones and
  the whole SAP/WSM stack is the same for every Tizen watch. Gear S plugin also
  embeds callprovider_signed.apk (com.samsung.accessory.callprovider 2.0.41, no
  WSM libraries).

## 64. Service protocol across the Tizen watch plugins (2026-11-23)

re/compare-plugin-services.sh compares each plugin with the Watch3 plugin
(gearnplugin 2.2.09.24012551): the declared SAP service profiles, then the
service classes at bytecode level (dexdump, normalized by re/plugin_classes.py).
jadx output is unusable for this: identical bytecode decompiles differently per
APK (stripped parameter names, constants inlined from unrelated classes).

- **Service profiles** (accessoryservices + hmaccessoryservices_new: service
  IDs, channel IDs, roles, transports): **identical** to Watch3 for Galaxy
  Watch (geargplugin), Watch Active (gearpplugin) and Watch Active2
  (gearrplugin). Gear S (gearoplugin, S2/S3/Sport) lacks
  /system/BixbyVoiceSAPService (channel 301) and /sample/filetransfersender
  (stickers, channel 107), neither implemented by Watch Bridge, and uses other
  class names for the notification and weather providers (same IDs/channels).
- **Watch Active2 = Watch3 plugin** with another package name: no class missing
  on either side, 142 service packages byte-identical; the differing classes
  only carry the package/GearR name, a default settings-XML version (1.0 vs 1.1,
  local), a Tizen-5.5 watch-face category list choice (CategoryLists_55.xml,
  not used by Watch Bridge) and Watch3's OOBE restore-list request (bnr_, which
  Watch Bridge never sends).
- **Galaxy Watch and Watch Active** plugins are the same code (differences are
  package names). Against Watch3 about a third of service classes differ: an
  older music-transfer implementation, call forwarding / eSIM / mobile-network
  messages for the LTE models (mgr_esim_activation_*, mgr_setting_call_forward*,
  mgr_auto_switch_connection_req, mgr_update_sim_info_*), and no FirstNet
  number sync, wearable TAC or mgr_silent_disconnect_req. Every mgr_ message
  Watch Bridge sends exists in these plugins except ones on its FORBIDDEN list.
  The setup handshake receiver (ConnectionExchangeJSONReceiver) uses the same
  keys bar one `result`.
- **Gear S plugin** differs most but keeps the same handshake keys, minus eSIM,
  fall-detection and widget keys (features those watches lack). It has no
  Runestone (optional setup step 3.9.3) or mgr_fmm_set_config_req (forbidden).
- Watch Bridge's watch picker matches "galaxy watch|gear|watch3" in the
  Bluetooth name, so all these models are already offered.

Conclusion: the protocol Watch Bridge speaks should work unchanged on Galaxy
Watch, Watch Active and Watch Active2; Gear S2/S3/Sport very likely, with
older-firmware differences on the watch side still unverified (no device).
LTE features (call forwarding, eSIM) are not implemented for any model.

## 65. WSM handshake and AppCipher formats, measured with wsmcli (2026-11-23)

re/wsm-cli/ is an arm64 Android command-line tool linked against libwsm2.so
(audited build). It runs a phone-side and a watch-side session in two processes
(the watch side re-executes the binary, so library state isn't shared), then
encrypts and decrypts chosen payloads. It runs on the x86_64 test emulator via
ARM translation; there the translated linker ignores LD_LIBRARY_PATH (the binary
carries an $ORIGIN runpath) and /proc/self/exe names the translator (the tool
re-executes argv[0]). It cannot decrypt real captures: keys stay in the library.

- WSM_createAppKey returns 0 until WSM_getESAPKey has been called on that side
  after authentication (as Samsung's FSMs do; already handled in WsmBlobCrypto).
- **Protocol v2** handshake: 67, 136, 200, 67 bytes, header [02][type][len],
  types 6, 0, 1, 2. Over 5 runs only the header bytes and a 04 at offset 3 of
  messages 2 and 3 (plus 01 at offset 4 of message 3) stay constant.
- **Protocol v1**: no commitment (WSM_Client_generateCommitment returns -20); the
  server builds its 70-byte challenge from a zeroed buffer; then 102 and 35
  bytes, header [00][type][len]. Confirmation codes match as in v2.
- **AppCipher v2**: output = payload + 84 bytes for any length 1..40 (empty
  payloads are refused, rc 0). A 32-bit little-endian message counter sits in
  clear at offset payload length + 16 and counts every encryption with that
  key; all other bytes change on every encryption, even for the same payload.
  Every byte is authenticated: flipping any one bit makes decryption fail.
- **AppCipher v1** is much weaker: 16-byte blocks with padding (1 byte -> 16,
  16 -> 32), deterministic (same payload, same ciphertext; identical plaintext
  blocks don't repeat, so blocks are chained, i.e. CBC-like with a fixed IV),
  and no MAC: bit flips in most positions are accepted and change the
  plaintext; only some flips in the last block are rejected (padding check).
- In both versions the receiving side accepts replays and older messages after
  newer ones (no replay or ordering check in AppCipher itself).
- Watch Bridge uses v1 only with watches whose SAP version is below 773
  (SapProtocol.AUTH_V2_MIN_VERSION, older firmware), so those links get the
  weaker cipher. This is Samsung's protocol; nothing to change in Watch Bridge,
  but worth knowing for the Gear S models (§64).

## 66. Version- and model-dependent messages across all Tizen watches (2026-11-23)

Four read-only passes over the five plugins (and Samsung Health 6.24 for
health) looked for every place where the phone's messages depend on the
watch: Tizen/platform version, protocol or message version, advertised
features, or model. Each claimed gap was checked against Samsung's code
before changing anything. Decompiles are kept in private/re/ (plugin-src,
accessory-src, wm-src, shealth, gear?plugin-src).

Now handled:
- Transport: the watch's service profile versions from capability
  discovery are kept and logged ("watch service versions"). Gallery manual
  send uses the duplicate check (manual-start-ind) only for gallery >= 3.0.
- Health (Samsung Health WearableDeviceCapability, sync/m.java): without
  wearable_message the message version is protocol_version and compression
  comes from protocol_feature; REMOTE_* renaming at exactly 4.01; Gear S2
  (10032) fixed sync receiver; below protocol 4.51 the reply is
  {"SYNC_RESPONSE":"SUCCESS_REQUEST"}, every request is SYNC_DATA, no
  REQUEST_DATA, and no sync without long_term_sync; out-of-range values and
  envelope edge cases (§65 follow-ups).
- Host manager: legacy user agreement below Tizen 3.0;
  mgr_first_connection_res as a reset flag; standalone_mode stop;
  sync_required 2 flow; acks only older plugins send; list and locale
  replies; release.version echo; time zone / time / locale pushes while
  connected; platform version and per-app features kept for other services.
- Calls (Gear S): reject with a text (SMS) and contact-name lookup.
- Notifications (Gear S): MESSAGE after INIT with the 8-byte create time,
  once per watch (needs the model from mgr_watch_info_res before INIT;
  otherwise the Watch3 form is used for that connection).
- Messages: status resends only for Messaging/ProtocolVer >= 2.
- Contacts: photo rows without data_id/version below platform 4.0.

Checked, no change needed:
- SAFT app-alive keepalive: only armed for a peer profile null/0.1/1.0;
  Watch Bridge advertises 2.0 and already answers appalive-req.
- Music control, music transfer, voice memo, LBS, web proxy, weather, alarm,
  calendar, find my phone: same on the wire in all five plugins (music
  transfer's "older implementation" is phone UI and bookkeeping only).
- Notification v2 wire format, INIT layout, call_state_change: identical.

Open (not implemented):
- Health history on watches below protocol 4.51 (Gear S2/S3/Sport era):
  Samsung Health pulls it through the legacy Gear_SHealth_Sync /
  Gear_Sync_Cmd path (HealthSAgent, GearS2DataParser), whose reply layout is
  only partly known. Such watches' legacy messages are saved as
  watch-data/unhandled-* for a capture.
- Quick replies / text templates are never pushed (format depends on
  support.quickmessage.sync: mgr_text_template_update_req vs legacy
  mgr_text_template_db_sync_req).
- Weather GEO_* life-index keys (-999) that the Gear S plugin sends for
  non-Korean providers (low confidence that the watch needs them).
- messages support_features only when the watch's peer_attached has
  "feature": not confirmed in Samsung's sender; Watch Bridge always replies.
- Per-message images in MessagingStyle notifications (INIT feature bit 2):
  not sent to any watch.

## 67. libwsm2.so call sites and trap proofs (2026-11-24)

re/WSM-CALLSITES.md: a static map of every way code reaches each of the 752 exports
(re/wsm_callsites.py), and a run-time proof (re/wsm-trap-test.sh: `brk` at the entry of chosen
functions, a control run, then wsm-test and the simulated watch with both bridges).
- The library calls its own exports through the PLT (2,844 calls; 1 direct branch), so
  "no direct bl" proves little; capstone also stops at data inside .text (0x709f8) unless
  skipdata is set. Earlier scans for direct calls were incomplete for both reasons.
- is_WSM_connected / WSM_connect_to_daemon / WSM_disconnect_daemon: constant stubs, no site
  inside the library, never called with traps in place; is_WSM_connected's only caller is the
  bridge's isDaemonReachable (unused by Samsung's app and ours). They can't affect results.
- 418 exports have no static site at all (including WSM_encrypt/decrypt[_V3] and the exported
  white-box entry points); all trapped, the tests ran clean.
- White-box AES is used only to wrap the exported session key (WSM_getESAPKey) and unwrap it
  in createAppKey; the whole handshake runs with every white-box function trapped. The WSM
  code's own crypto is BoringSSL through the PLT (EC keys and ECDH, SHA-256/512, HMAC,
  AES-GCM/CTR/CBC, RAND_bytes, BN_div/dec2bn), so it can be traced by interposing those
  functions.
- set_test_suite_identity: a setter for two globals (built-in -1, -2) whose only reader is an
  unexported getter that nothing calls: an unused test hook, no effect on keys. The
  c./s.identity.%08x log lines are crc32-style fingerprints from other code (around 0x17730).

## 68. WSM protocol v2 reconstructed (2026-11-24)

re/WSM-PROTOCOL.md; reference model re/wsm_model.py; tracer re/wsm-cli/trace.c and trace.sh.
Tracing libwsm2.so's own BoringSSL calls (interposed through its PLT) gave every input and
output; an independent model reproduces 17 traced runs byte for byte: the 4 handshake messages,
the confirmation code, the session key, AppCipher keys and AppCipher v2 ciphertexts.
- Handshake: P-521 ECDH with a commitment (SHA-512 of the client's key) and HMAC-SHA-512 key
  confirmation over the two identity strings; a 6-letter code (SHA-512-derived, mod 52^6) the
  user compares. No embedded secret: every input is a message, a random number or an identity.
- Session key HMAC-SHA-256 over the shared secret, both keys and identities; AppCipher key
  HMAC-SHA-256(SK, SK | provider | consumer).
- AppCipher v2: iv16 | AES-256 (GCM counter mode, no tag) | counter4 | HMAC-SHA-512.
- This overturns section 8's estimate ("months, may not succeed", master secret in white-box
  tables): the white-box only wraps the exported key locally (section 67), and the protocol
  itself is standard. Left for our own implementation: re-authentication with a stored key,
  protocol v1 and AppCipher v1, and interoperability tests against the library and a watch.
- Protocol v1 (added the same day): P-256, 2-byte nonces, HMAC-SHA-256 MACs keyed with
  SHA-256(Z | T(nonce) | S | C), where T maps a nonce through a secret table decrypted by the
  library's white-box AES (128 x 16 bytes, function 0x12c14). So v1, unlike v2, depends on an
  embedded Samsung secret; it is not extracted. Confirmation code SHA-256(Z | Ns | Nc | S | C);
  session key PBKDF2-HMAC-SHA-256(Z, Nc | Ns | C | S, 1000); AppCipher key SHA-256(SK | ids).
- AppCipher v1 in wsmcli's flow: AES-128-CBC with an all-zero key and IV = AppCipher key[0:16].
  One known plaintext block reveals the IV and with it the whole channel (re/WSM-PROTOCOL.md).
  To confirm in the app's flow.
- v2 re-authentication (reconnect from a stored key): a fresh ephemeral P-521 ECDH bound by
  HMAC-SHA-512 MACs keyed from SK (RK1=SHA512(SK|S|C)[:32], RK2=SHA512(SK|C|S)[:32]); messages
  mirror handshake 2/3/4 with type high-bit set (0x83/84/85); a new SK' is derived and the stored
  key rotates. No embedded secret: the white-box only unwraps the library's own stored blob to
  recover SK, which equals the SK from first pairing. So pure-Java v2 (including reconnect) is
  feasible; traced with wsmcli's new "reauth" command, modelled and verified in wsm_model.py.


## 69. Two third-party tools: TizenInstaller and WatcherManager++ (2026-11-24)

Read statically (unpacked, not run); neither touches pairing or WSM.

- **TizenInstaller 1.0** (Windows, by Vilementar; a PyInstaller bundle of a Python 3.13 script
  and Samsung's `sdb.exe`). Over Wi-Fi debugging it pushes the package to
  `/opt/usr/apps/tmp/` and runs `pkgcmd -i -t tpk|wgt -p <file> -w` ("mount install"), falling
  back to `pkgcmd -i`, `pkgcmd -i -G` and uninstall + reinstall. Nothing bypasses signatures:
  its own messages map -32 to "Certificate not registered for this watch DUID" and -3 to
  "Invalid Root CA chain". So it installs store-signed packages only, as our host-manager
  install does over Bluetooth (services/packages/INSTALL.md). It shows a face with
  `launch_app com.samsung.w-home watchface wf_set wf_id "<id>"`.
- **WatcherManager++ 1.5.1** (`fi.fluid.watchermanager`): Fluid's "Watcher" phone companion
  re-signed by a third party (`CN=matias, L=montevideo`). It provides calendar, weather
  (forecast.io, long dead) and location to a watch face over SAP `/system/watcher`, channel 131,
  through Samsung's Accessory SDK, and carries a different watch app in `assets/watcher.wgt`
  ("classy_watch", 2014, Tizen 2.1).
  - **Third-party companions need Samsung's framework interface.** The SDK binds to Samsung
    Accessory Service (`com.samsung.accessory.api.ISAFrameworkManager`: makeFrameworkConnection,
    registerComponent(Ext), createServiceConnection, serviceConnectionResponse, write,
    sendAppAuthenticateRequest and others; `ISAFTManager` for file transfer). With only Watch
    Bridge installed such apps find no framework. Hosting them would mean implementing that
    binder interface (service side decompiled in private/re/accessory-src). In this 2014 SDK
    `write()` has no secure flag: apps of that era send in the clear.
  - **Watch apps bundled in phone apps.** Galaxy Wearable installs `assets/*.wgt` from phone
    apps that declare `com.samsung.WATCH_APP_TYPE.Integrated`; Watch Bridge could offer the same
    through its install path (store-signed packages only).
  - **Expired store signatures.** The bundled watch app's distributor chain is `GEAR2 PROD
    Public Signer Class` / `GEAR2 PROD Public CA Class`, both valid 2013-2020. TizenPackage
    classifies it STORE ("should install on any watch") without looking at dates. Whether
    watches accept an expired store chain is not known yet (to try on a watch).

## 70. Session number clashes (2026-11-24)

Both sides of a SAP link pick session numbers for the connections they open at random from the
same space (Samsung's `SASession.generateUniqueId`: 1..limit, checked only against its own
sessions), and a request reusing a number the receiver holds is refused
(`SASessionManager`: "Session ID collision detected. Rejecting the service connection
request!"). So when both open connections at the same moment, as just after the capability
exchange, a clash is possible and the opener has to try again.

- Found as an intermittent simulated-watch failure: the phone had just picked 15 for the ECG
  connection when the simulated watch asked for 14/15 for a file transfer, and the phone
  (correctly) refused. The simulated watch used fixed numbers; it now avoids numbers in use and
  reopens with new ones after a refusal, and it refuses clashes itself, as Samsung does.
- The phone already retried connections it opens on demand (at the next send). The consumer
  services it opens once at connect (health sync, ECG) were never opened again after a refusal;
  they now are (twice at most). The simulated watch refuses the first ECG request on every run
  to exercise this (ECG_CONN_OK).
- The runner (sim-test/build.sh) keeps the full log of a failing run in sim-test/out/failed/,
  which is how this was found.
