# ECG: the watch's ECG app and the phone

The Galaxy Watch3 (and other Tizen watches with ECG) records a single-lead ECG in its own ECG app.
On Samsung phones the other end is "Samsung Health Monitor" (`com.samsung.android.shealthmonitor`);
Watch Bridge can take its place. Code: `EcgProtocol.java` (pure Java: envelope, messages, the phone's
side of the conversation in `EcgProtocol.Phone`, CSV and FHIR export), `EcgTests.java`, and in the
app `EcgConsent` (switch and consent), `EcgBridge` (the conversation, storage, notification),
`EcgStore` (files/ecg/), `EcgActivity`, `EcgConsentActivity`, `EcgRecordingActivity`,
`EcgWaveView` (ECG paper), `EcgExport` (PDF, CSV), `EcgHealthConnect`.

Source: Samsung Health Monitor 1.5.3.011 (phone), decompiled with jadx into
`private/re/shm-src/` (not in the repository). Status: matches the decompiled code; unit tests
(`EcgTests`); the simulated watch's ECG stage (`ECG_OK`: the watch opens the service, the phone answers
`information`, sends terms/profile/wrist and acknowledges a 30 s recording, all encrypted); the
screen tests (`app/test/ui-smoke.sh`: consent gate, a recording, its screen, export,
withdrawal; also in CI on Android 13); Health Connect writes checked by hand on the Android 17
emulator. **On a real watch:** the Galaxy Watch3 we test with first had no ECG app and announced
no ECG service (FINDINGS §71): its app had disabled itself (see Unknowns). After a factory reset
set up through Watch Bridge (vendor "samsung"), the watch's ECG app works with Watch Bridge: the
watch opens the ECG service and asks for the phone app (2026-12-11). A first real recording is
still to come.

**Watch Bridge is not a medical device.** It does not analyse ECGs. It stores and shows what the
watch recorded, with the watch's own classification label, and exports it. The feature is off by
default and can only be turned on after the user reads and accepts the terms (below).

## Service

| item | value |
|---|---|
| SAP profile | `/app/health/samd/ecg` (blood pressure is `/app/health/samd/bp`, channel 991) |
| channel | 992, reliability off, low rate, low priority (`res/xml/accessoryservices.xml`) |
| roles | the watch provides, the phone consumes; the watch opens the connection |
| encryption | `secureSend` (AppCipher), like the health service |
| ids | phone `com.samsung.mobile.app.health.samd.ecg.common`, watch `com.samsung.wearable.app.health.samd.ecg.common` |

Watch Bridge advertises the service only while ECG is turned on, so with it off the watch behaves
as if no ECG phone app were installed. The watch's ECG service opens the connection itself
on every reconnect. When the phone also opened it at once, the watch's own attempt failed with
`CONNECTION_IN_PROGRESS` (seen on a Watch3, 2026-12-11; unlike health it then accepted ours).
So the phone leaves it to the watch: it opens the connection only when it has something to
send, and within 30 s of a reconnect it first waits for the watch's open
(`SapService.watchOpensMs`). If the watch refuses the phone's open (a session number clash,
FINDINGS §70), the phone opens it again. `ECG_CONN_OK` in the simulated watch checks the watch's open
every run.

## Envelope (every message)

```json
{"message": "REQUEST"|"RESPONSE", "sender": "<id>", "receiver": "<id>", "version": 0.1,
 "sequence_num": <int>, "type": "MESSAGE"|<data type>, "body": "<Base64(gzip(JSON))>"}
```

(`sj.a`; the phone gzips its bodies, and reads a body as JSON after Base64 + gunzip.) A reply
keeps the request's `sequence_num`, `version` and `type`, and swaps sender and receiver.

## Control messages (`type: "MESSAGE"`)

Body: `{"type": "request"|"response", "action": "<action>", "data": {...}, "result": ""}` (`dk.a`).

| when | direction | action | data |
|---|---|---|---|
| the watch connects | watch → phone | `information` | `device_id`, `device_name`, `device_nick_name`, `device_type`, `platform_version`, `app_version`, `bt_address`, **`tnc`** (terms accepted on the watch), `wrist_position`, `system_wrist` |
| reply | phone → watch | `information` (`type: response`) | `ecg_app_version`, `reset` (true would make the watch redo its onboarding) |
| terms accepted on the phone | phone → watch | `terms_and_condition` | `{"status": "complete"}` |
| after `information` | phone → watch | `update` | `is_valid_profile` (22 or older), `birth_year`, `birth_month` (**0-11**), `birth_date` |
| the watch has no wrist yet | phone → watch | `onboarding` | `wrist_position`: `left` / `right` |

Samsung's phone app handles only `information` from the watch on this channel (`df.b` mode 1 →
`gc.c`). Its decisions (`oj.c`): terms accepted on the phone but not the watch → send
`terms_and_condition`; both accepted → send it again; accepted on the watch only → `reset`. Then
the profile `update`, and `onboarding` if the watch has no wrist position.

**Consent.** Sending `terms_and_condition` tells the watch the user accepted the ECG terms, so
Watch Bridge sends it only after the user has read and accepted them in Watch Bridge
(`EcgConsentActivity`), and asks the date of birth there (the feature is for adults 22 and over).

## Recordings (data sync)

The watch pushes recordings after each measurement; there is no live stream of samples.

Request (watch → phone, `type` other than `MESSAGE`):

```json
{"message_info": {"action": "SYNC_DATA", "type": "REQUEST", "id": <int>},
 "device_info": {"device", "device_type", "version", "last_sync_time", "start_time", "end_time", "is_last_chunk"},
 "data": [ {"com.samsung.health.ecg": [ <recording>, ... ]} ]}
```

A recording (`ElectroCardioGramData(JSONObject)`, `EcgChartData(JSONObject)`):

| field | meaning |
|---|---|
| `datauuid`, `deviceuuid` | ids |
| `start_time`, `create_time`, `update_time`, `time_offset` | ms; `time_offset` is the time-zone offset |
| `sample_rate` | Hz |
| `avg_hr` | average heart rate |
| `classification` | the watch's result: 0 poor recording, 1 sinus rhythm, 2 AFib, 3 inconclusive, 11 sinus rhythm with high heart rate, 12 AFib with high heart rate (`EcgConstant$ClassificationType`) |
| `symptoms` | the user's symptoms, if entered |
| `ecg_app_version` | the watch app's version |
| `report` | a JSON string whose `value` is the waveform: an array of samples in mV |

(Samsung's app stores the waveform as the text `[v1,v2,…]`, zlib-compressed.)

Reply (phone → watch, same `type`):

```json
{"message_info": {"action": "SYNC_DATA", "type": "RESPONSE", "id": <same>, "result": "SUCCESS"|"FAIL"},
 "device_info": {"device": "<phone model>", "device_type": 0, "version": "<app version>",
                 "last_sync_time": <now>, "is_last_sync": true}}
```

The phone may also ask the watch to sync with a `REQUEST_DATA` request (`tj.b`); Watch Bridge
relies on the watch pushing.

### When a sync goes wrong

From the watch's `health-samd-ecg-service` (R850XXU1DWK2, `SyncFeatureController.cpp`; read in the
decompiled code, not tried on a watch). The watch keeps a queue of sync messages and the time of the
last successful sync.

| the phone | the watch |
|---|---|
| answers `SUCCESS` with the message's `id` | sends the next message; after the last one, moves its sync time on |
| answers `FAIL` (or anything else) with the `id` | empties the queue and keeps its sync time: the same recordings go again at the next measurement or connection |
| answers with an unknown `id` | ignores the answer |
| doesn't answer | the queue stays, so new syncs are refused ("sync is busy") until the connection ends; that empties it, and the next connection sends everything since the last successful sync |
| sends `REQUEST_DATA` | answers `SUCCESS` and pushes at once, even when busy; with `last_sync_time` 0 ("mobile has been reset"), everything it has |

A message whose body can't be unpacked can't be answered with `FAIL`: the `id` is in the body.
Samsung's app logs it and doesn't answer (`sj.a`, `gk.h`), and Watch Bridge does the same
(`EcgProtocol.damaged`), so its recordings come again with the next connection.

## Health Connect (Android 16+)

Health Connect has no ECG record type, but its Medical Records API (Android 16+, platform API)
accepts a FHIR R4 Observation with category `vital-signs`: tested on the Android 17 emulator,
including a 30 s, 15,000-sample waveform (~98 KB). Category `procedure` is rejected. Watch Bridge
writes, when the user allows it: an Observation, LOINC 11524-6 (EKG study), the waveform as a
`SampledData` component (MDC lead I), the average heart rate as a component, and the watch's
classification as text. Older Android versions keep recordings in Watch Bridge only, with export
to PDF and CSV.

## In the app

- **Off by default.** The switch opens the consent screen (terms, date of birth, wrist) until the
  terms are accepted; under 22 it stays off. `Consent.TERMS_VERSION` asks everyone again when
  the terms change. "Withdraw consent" turns ECG off and forgets the acceptance and date of birth.
- **Not advertised while off.** WatchService leaves the ECG service out of the capability
  exchange, so the watch sees no ECG phone app; turning ECG on or off reconnects.
- **"Install Samsung Health Monitor on your phone."** Before it offers anything, the watch's
  ECG (and blood-pressure) app asks the host manager `mgr_validate_hostpackage_req
  {packagename: "com.samsung.android.shealthmonitor"}`; without an answer it shows that download
  screen, even with the ECG service connected. Watch Bridge answers `installed: true` with
  Samsung Health Monitor's versionCode (1503011) while ECG or blood pressure is on
  (`AndroidHost.packageVersion`); the watch stores it as `is_installed_mobileapp` and refreshes.
  Seen on the Watch3 on 2026-12-11. The watch's "open the phone app" button then opens Watch
  Bridge's own screen (`mgr_launch_remote_browser_req` with a `shealthmonitor://` link).
- **Wear time.** After a reset the watch's ECG app asks to wear the watch for 10 minutes before
  the first recording (its own rule, not the phone's).
- **Storage:** `files/ecg/<datauuid>.json`, the record as the watch sent it; a repeated sync is
  acknowledged but stored once. Never in diagnostics or reports; the notification shows no result.
- **Waveform:** 25 mm/s, 10 mm/mV, 5 s per row on the phone, 10 s per row in the PDF (A4
  landscape). The result shown is the watch's classification label (Samsung's names), nothing else.
- **Health Connect** (Android 16+, opt-in, after consent): `WRITE_MEDICAL_DATA`, a data source
  "Watch Bridge ECG", one Observation per recording with a stable id (writing again replaces it).
  Turning it on also writes the recordings already on the phone. A recording that fails to save
  (permission removed, Health Connect error) is remembered and retried when the app starts, when
  the ECG screen opens and when a new recording arrives; a failure on arrival posts a
  notification, and the ECG screen says what is pending or that the permission was removed.
  Deleting in Watch Bridge, or withdrawing consent, leaves the Health Connect copies (the dialogs
  say so), so users can keep them there.
- **Test hook:** `adb shell am broadcast -n io.github.nicosp.watchbridge/.app.DebugInject --es ecg
  <id> [--ei classification N]` feeds a synthetic 30 s recording through `EcgBridge` (stored only
  while ECG is on).

## Unknowns

- Whether the watch's ECG app records with Watch Bridge at all. The watch app has no country
  list: it only notices country changes (the watch's CSC and country, the phone's network country). The
  country check (`isSupportCountry`: phone CSC and SIM country against a list) is in Samsung Health
  Monitor's own screens and is never sent to the watch, so Watch Bridge has nothing to answer there.
  What did stop it on the Galaxy Watch3 we test with: the app (package `com.samsung.health.samd.bp`,
  which holds both ECG and blood pressure, installed by the watch's CSC) disables its own package
  (`package_manager_request_disable_packages`) when its service starts and either the watch is in
  standalone mode (`db/setup_wizard/standalone`) or the phone's vendor (`db/wms/host_status/vendor`, the
  host manager's device status) is set and is not exactly `samsung`. That watch was set up while Watch
  Bridge reported the phone's real maker, so the app disabled itself, silently. Nothing enables it again:
  a disabled app can't start, and sdb's user can't enable it (`pkgcmd -A` is refused). Watch Bridge
  therefore reports "samsung" by default (Developer options → "Phone maker told to the watch"); a
  watch set up with another vendor needs a factory reset to get the app back. (That is how the test
  watch got it back: after a reset set up through Watch Bridge, its ECG app connects and asks for
  the phone app. Whether it records with Watch Bridge is still to be seen.)
- The `type` value of sync envelopes (Watch Bridge accepts any non-`MESSAGE` type).
- Whether `report` holds more than `value`.
