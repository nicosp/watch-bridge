# BP: the watch's blood-pressure app and the phone

**Status: beta, untested.** Watch Bridge takes Samsung Health Monitor's (SHM) place on the Galaxy
Watch3's blood-pressure (BP) link, as it does for ECG (`docs/services/ecg/ECG.md`). Everything below was
read from SHM and the watch's strings; no calibration or reading has gone through Watch Bridge yet.
Code: `BpProtocol.java` (pure Java, tests in `services/src/test/java/BpTests.java`); the app side is
`BpBridge`, `BpConsent`, `BpStore`, `BpHealthConnect` and the `Bp*Activity` screens.

**Sources.** Phone: SHM 1.5.3.011 (versionCode 1503011), jadx output in `private/re/shm-src/sources`
(the paths below are relative to that folder). Watch: package `com.samsung.health.samd.bp` 1.1.0053
(release-date-utc 2022-08-24) from firmware `R850XXU1DWK2/csc/bp/t`, read with `strings` only. The
binaries cited are `bp-service` (`bin/health-samd-bp-service`) and `bp-home` (`bin/health-samd-bp-home`).

**Markings.** **V** = read in code (or found as a string in the watch binary). **I** = inferred.
**U** = unknown.

**Caution: version mismatch.** SHM 1.5.3 is about two years newer than the watch's BP app.
Several actions the phone sends never appear in the watch binaries: `do_measure`, `do_calibration`,
`calibration_reminder`, `bp_module_disable_state`, `bp_measure_by_deep_link`, `is_valid_profile`,
`birth_*`, and the id suffix `.reminder` (**V**, `grep -c` = 0). The watch logs
`unknown message %s` (**V**, bp-service), so it probably ignores them (**I**). One limit applies
to that search: the linker merges string tails, so a missing *short* key (such as `update`) proves
nothing. The keys listed above are long enough that their absence counts.

Watch Bridge is not a medical device. This spec covers transport and data fields only. It does
not interpret readings.

---

## 1. Connection

| item | value | mark / source |
|---|---|---|
| SAP profile | `/app/health/samd/bp`, channel **991**, low data rate, low priority, reliability off | V `resources/res/xml/accessoryservices.xml:3-19`; `TizenChannel.java:30` |
| phone role | consumer, `serviceImpl …tizen.agent.BPAgent`, profile version 2, timeout 300 | V accessoryservices.xml:3-10 |
| watch role | provider, `serviceImpl com.samsung.health.samd.bp.service`, version 1.0, BT and BLE | V watch `res/xml/BP/appcessoryservices.xml` |
| who opens | the phone (`findPeerAgents` → `requestServiceConnection`). It also accepts a connection the watch opens | V `rk/f.java:66,121,140` (the same base class as ECG) |
| encryption | secure send, as for ECG | V watch string `SAP sendSecureData` (bp-service); I for the phone (same `tk.f` socket as ECG) |
| package gate on the watch | the same package also holds ECG, and it disables itself in standalone mode or when the host vendor ≠ `samsung` | V bp-service: `standalone mode is set. Disable package`, `VconfHostVendorChangeListener`; ECG.md "Unknowns" |

### Envelope: identical to ECG

`{"message","sender","receiver","version":0.1,"sequence_num","type","body":Base64(gzip(JSON))}`.
**V** `sj/a.java:63,76`. The phone numbers its requests with a process-wide counter that starts at 1
(**V** `ek/i.java:41-42`). A reply keeps the request's `version`, `sequence_num` and `type`, and
swaps sender and receiver (**V** `gk/h.java:520`). Control messages use `type:"MESSAGE"`. The phone's
own sync requests use `type:"DATA"` (**V** `tj/a.java:27`). This also answers ECG.md's open question
about the sync `type`, at least for phone-sent requests.

Control body: `{"type":"request"|"response","action","data":{…},"result"}` (**V** `dk/a.java`).
Messages the phone builds with flag 8 carry `result:""`. Flag 4 gives `data:{}` and
`result:"success"` (**V** `dk/a.java:40-42`). The watch reports success or an error code in `result`
(section 3).

### Differences from ECG: four id pairs instead of one

All ids start with `com.samsung.mobile.app.health.samd.bp` (phone) or
`com.samsung.wearable.app.health.samd.bp` (watch).

| suffix | used for | mark / source |
|---|---|---|
| `.common` | `information` (both directions), `update` (profile), `force_update`, `check_update` | V `pa/i.java:40`, `hc/c.java:44`, `la/a.java:97`; watch strings `.common` |
| `.measuring` | `terms_and_condition`, every calibration action, `do_measure`, `do_calibration`, `bp_module_disable_state` | V `bk/b.java:12`, `gc/c.java:232`, `lr/d.java:616`, measurement activity :357; watch `.measuring` |
| `.syncmanager` | `SYNC_DATA` | V `cf/a.java:23`; watch `.syncmanager` |
| `.reminder` | `calibration_reminder` | V `xq/c.java:216-218`; **not in the watch** |

The watch binary holds the base ids and the three suffixes as separate strings (bp-service). The
watch builds the full id at run time (**I**). For watch-sent requests, the phone's dispatcher routes
by channel and `action`, not by sender id (**V** `ma/a.java:20`, `df/b.java:27`, `gk/h.java:545`).
Because the reply swaps the ids, it echoes whatever the watch sent.

Watch-sent control messages the phone handles on the BP channel: **only `information` and
`check_update`** (**V** `df/b.java:27`). Every calibration exchange is therefore a phone request
followed by a watch response. The watch sends no unsolicited progress events.

---

## 2. On-connect control messages

### 2a. Watch → phone `information` (on `.common`)

The watch sends it (**V** bp-service `CreateRequestInformation`). The phone reads these keys:

| key | type | use | mark / source |
|---|---|---|---|
| `device_id` | string | required. If it is empty, the phone sends no reply | V `oj/c.java:101-105` |
| `tnc` | bool | required (`getBoolean`): the watch already has the terms accepted | V `oj/c.java:107` |
| `need_to_recal` | bool | true → the phone resets to "calibration needed". The watch sets it when its BP library version changes | V `gc/c.java:77,106`; bp-service `Version which affects to calibration is changed` |
| `calibration_time` | long ms | the watch's last calibration, −1 if none | V `gc/c.java:79` |
| `bt_address` | string | with `calibration_time == -1` and an address different from the stored one → the phone resets its calibration | V `gc/c.java:84-91` |
| everything else | — | stored as `InformationJsonObject`: `device_name`, `device_nick_name`, `app_version`, `platform_version`, `metadata`, `package_name`, `permission`, `bp_measure_by_deep_link`, … | V `data/InformationJsonObject.java`, `gc/c.java:212` |

Keys present in the watch: `device_id device_nick_name device_type platform_version bt_address tnc
need_to_recal library_version release_date_utc app_version_code is_bp_measuring` (**V** bp-service
strings). Their exact membership in `information` is **I**.

### 2b. The phone's reply (`type:"response"`, `action:"information"`)

| field | value | mark |
|---|---|---|
| `data.reset` | bool, normally **false** | V `oj/c.java:144-146`; BP `f()` returns `{}` (`gc/c.java:145`), so `reset` is the only key (ECG also sends `ecg_app_version`) |
| `result` | `""` | V (flag 8) |

The terms logic is shared with ECG (**V** `oj/c.java:106-132`):

| phone terms | watch terms | the phone does |
|---|---|---|
| no | no | if the phone app is set up, it sends `terms_and_condition` anyway |
| yes | no | sends `terms_and_condition` |
| no | yes | `reset:true` |
| yes | yes | `reset:true` if this watch is not in the phone's history, otherwise sends `terms_and_condition` again |

`reset:true` makes the watch wipe its BP data (**V** bp-service: `mobile is reset`,
`ResetAllDataAndStopController`, `reset_bp`). **A replacement should send `false`** unless it means to
wipe the watch.

### 2c. What the phone then sends (each a 30 s request)

| action (id) | data | when | mark / source |
|---|---|---|---|
| `bp_module_disable_state` (`.measuring`) | `{"state": bool}`, true when the saved SIM country is **not** among 101 supported codes | always, in `executeOnboarding`. The phone's own log says the watch never replies | V `gc/c.java:72-75`, `qa/b.java:19`, `util/o.java:109,562`. **Not in this watch** |
| `terms_and_condition` (`.measuring`) | `{"status":"complete"}` | per the table above, and from the phone's onboarding | V `bk/b.java:24`, `gc/c.java:232`, `lr/d.java:616`. On `result:"success"` the phone sets its BP terms flag (`ea/t.java:52-57`) |
| `update` (`.common`) | `is_valid_profile` (true when 22 or older), `birth_year`, `birth_month` (0-11, per ECG.md), `birth_date` | when `reset` is false | V `gc/c.java:168`, `hc/c.java:26-35,44`. **The watch BP service has no `is_valid_profile` string**, so it is probably ignored |
| version check → `force_update` (`.common`) | `{"app_version_code": long}` from Samsung's update server | only when the server reports a newer watch app | V `gc/c.java:185-190`, `la/a.java:93-99`, `hc/a.java:20-30`; watch `CreateResponseForceUpdate`. A replacement can skip it |

### 2d. Other control messages

- Watch → phone `check_update`. The phone replies `data:{}`, `result:"success"` and runs its
  server version check (**V** `aj/a.java:129-134`; watch `CreateRequestCheckUpdateMessage`).
- Phone → watch `information` request (`.common`, data `{"status":"complete"}`). The watch answers
  with its information in `data`, which the phone stores (**V** `pa/i.java:33-44`, `ea/t.java:59-65`;
  watch `CreateResponseInformation`). SHM sends it from `BloodPressureController` (`sendInformationRequest`).

---

## 3. Calibration

Calibration is driven by the phone's UI. It runs **3 rounds** (**V** `q9/*.java` states FIRST_*,
SECOND_*, THIRD_*). All messages go on `.measuring`, are sent by the phone, and get a response from
the watch. The default reply timeout is 30 s (**V** `ek.i.a(…, 30000L)` at each sender).

| # | phone → watch | data sent | watch response | phone UI step | mark / source |
|---|---|---|---|---|---|
| 0 | (round 2 and 3 only) `prepare_calibration` | `{}` | `result:"success"`; anything else shows a "try again" toast and continues | "ready for next round" screen | V `ai/o.java:374-386` (view `ea/z.java:107`), `ea/y.java:36-50` |
| 1 | `ready_calibration` | `{}` | `success`, `lock_screen` (asks the user to unlock the watch), else retry | "put on the cuff" screen (`ea/u`, `ea/p`) | V `ai/o.java:345-366` (view `ea/u.java:49`), `ea/s.java:58-79` |
| 2 | (no message) | — | — | 15 s on-screen countdown, then opens the measurement screen | V `ea/w.java:29,48-57` |
| 3 | `start_calibration` | `{}` | arrives **when the watch's measurement ends**. Timeout **120 s**. `result:"success"` with `data.datauuid` (string, the watch's id for this round), or an error code (below) | the user measures with the cuff at the same time | V `SHealthMonitorMeasurementActivity.java:91,357-361`; `y9/e1.java:46-64`; watch `CreateResponseCalibrationSuccess` |
| 4 | (no message) | — | — | "enter now?" → input screen with a 60 s timer. The user types the cuff's systolic and diastolic (mmHg integers). Out-of-range values (systolic outside 80–170, diastolic outside 50–110) get a dialog and are not sent. **No pulse is entered** | V `y9/y.java:73,82,113-137`, `ka/f.java:38` |
| 5 | `update_calibration` | `ref_systolic` int, `ref_diastolic` int, `nth` int (1, 2 or 3 = the round), `datauuid` (from step 3, when known) | `result:"success"` (then the phone clears the uuid and moves to the next round), else an error dialog | — | V `qa/a.java:25-41`, `y9/y.java:171-193`, `ja/b0.java:43-63`; watch `CreateResponseUpdateCalibrationInfoSuccess` |
| 6 | after round 3 only: `initial_calibration`, or `re_calibration` when a previous calibration exists | `{"status":"complete"}` | `success` with `data.calibration_time` (long ms) | — | V `ja/e0.java:40-50`, `ja/b0.java:66-88` |

The order of rounds is 1-3-5 (round 1), then 0-1-3-5 (rounds 2 and 3), then 6. After a
successful step 6 the phone stores `calibration_time` as its "last calibration" and sets
`initial_calibration_done`. **That is how SHM decides calibration is done** (state
`CALIBRATION_DONE`) (**V** `ja/b0.java:72-81`, `q9/e.java`).

**Pulse.** The phone never sends a pulse value during calibration. The watch's own calibration
records carry `hr` (section 5) (**V** `qa/a.java`).

**Time limit.** Round 1's completion time is saved as the "step time" (**V** `q9/h.java:55-62`).
Rounds 2 and 3 must finish within **30 min** of it (`1800000`, **V** `k9/b.java:172-181`). At
15 min the phone posts a notification and sends the watch `calibration_reminder` (`.reminder`) with
`next_action:"calibration_reminder_notification"`, `calibration_end_time_utc` (ms),
`calibration_end_time` (`"hh:mm a"`) and `calibration_remaining` (2 or 1). **V** `k9/b.java:259`,
`BpAlarmReceiver.java:37-41`, `xq/c.java:194-220`. That message does not exist on this watch. When
the 30 min run out, the phone resets its own state: it keeps an old calibration if there is one,
otherwise it returns to FIRST_READY (**V** `k9/b.java:724-733`, `BpAlarmReceiver.java:44-55`). The
phone sends the watch nothing on that timeout (**I**). How the watch times out on its side is **U**.

**Errors in `start_calibration.result`** (**V** `SHealthMonitorMeasurementActivity.java:568-610`):
`sqi`, `low_sqi`, `nobeat`, `detect_move`, `wearoff`, `low_battery`, `not_enough_space`,
`cancel_calibration`, `no_permission` (watch sensor permission), `lock_screen`, and anything else
is a generic failure. Watch-side strings include `low_sqi nobeat detect_move wearoff no_permission`
and `FAIL_SQI FAIL_LOW_SQI FAIL_NOBEAT FAIL_TIMEOUT …` (**V** bp-service). A transport error
(timeout or no connection) shows the timeout or no-connection dialog (**V** `y9/e1.java:143-165`).

**Cancel.** The phone sends `cancel_calibration` with
`{"next_action":"prepare_calibration"}`, or `{}` when it has no next action. It does this on
back, stop, a 120 s timeout or a pause (**V** `SHealthMonitorMeasurementActivity.java:160-178`,
`ea/g0.java:35-52`, `ea/x.java:57-75`). The watch replies `success` (**V** `y9/e1.java:20-29`) and
logs `next action %s by cancel calibration` (**V** bp-service). The phone then goes back one state
(**I** from `q9/*.c()`).

**What the watch sends back for calibration.** It sends `datauuid` in the `start_calibration`
response and `calibration_time` in the `initial_calibration`/`re_calibration` response. It later
syncs one `com.samsung.health.bp.configuration` record per round (section 5); 3 rounds are **I**,
based on the emulator's 3 records in `ce/a.java:198-215`.

**Watch → phone launch.** bp-home holds `?type=BP&target=SHealthProDeeplinkActivity&action=calibration_done`
(**V**). That target is not one SHM routes to, so it only opens the BP tab (**I**, section 6).

---

## 4. Re-calibration

| item | value | mark / source |
|---|---|---|
| validity | **28 days** from the last calibration (local midnight of that day + 28 days) | V `k9/b.java:118-125`, `ql/b.java:836-845` |
| reminder window | from day 24 to day 28 the home card shows a reminder (dismissible for a day). After day 28 the state is `EXCEEDED_TIME` | V `k9/b.java:104-150` |
| notifications | at 09:00 on day +24, day +27 and day +28 (expired) (`L(n) = day n-1 + 9 h`) | V `k9/b.java:195-197,263-272`, `BpJobService.java:30-50` |
| watch's own view | bp-home: `IsCalibrationExpired`, `CalibrationDayUtil`, "your watch calibration has expired" text | V (strings) |
| forced re-calibration | `information.need_to_recal == true`, or `calibration_time == -1` with a new `bt_address` | V `gc/c.java:77-111` |
| a watch calibrated elsewhere | `information.calibration_time` differs from the phone's → the phone adopts the watch's time | V `gc/c.java:92-105` |
| message | no special start message. The same 3-round flow runs, and step 6 sends `re_calibration` instead of `initial_calibration` | V `ja/e0.java:40` |
| watch preference keys | `bp_initial_calibration_time`, `bp_re_calibration_time` | V bp-service |

---

## 5. Measurement sync

The user measures on the watch alone. The watch pushes results with `SYNC_DATA` on `.syncmanager`
(**V** bp-service `SyncFeatureController::RequestPush`, `push request is success`). The structure is
the same as ECG's (**V** generic handler `hp/v.java`, the same one ECG uses).

| part | content | mark |
|---|---|---|
| request | `{"message_info":{"action":"SYNC_DATA","type":"REQUEST","id"},"device_info":{device, device_type, version, last_sync_time, start_time, end_time, is_last_chunk},"data":[{"<type>":[records]}]}` | V `vj/b.java:29-35`, `vj/c.java:25-27`; watch `message_info`, `is_last_chunk`, `last_sync_time` |
| accepted types | `com.samsung.health.bp`, `com.samsung.health.bp.configuration` | V `bf/a.java:52`, `DataRoomConstants.java:13,21` |
| other types on the watch | `com.samsung.health.bp.deleted_data`, `com.samsung.health.bp.wearable_settings` (the phone does not list them) | V bp-service; whether they are sent is U |
| reply | `message_info {action, type:"RESPONSE", id, result:"SUCCESS"|"FAIL"}`, `device_info {device, device_type:0, version:<app version>, last_sync_time:<now>, is_last_sync}` | V `gk/h.java:405-425`, `hp/v.java:99` |
| chunks | `is_last_chunk` per request; each chunk gets its own reply | V keys; I for the chunk size |
| pull | the phone can send its own `SYNC_DATA` request (`type:"DATA"`, `data:[]`, `last_sync_time` = the last stored sync) | V `cf/a.java:27-35`, `tj/a.java:27`; used by the history and card refresh |

**`com.samsung.health.bp` record** (`BloodPressureData(JSONObject)`, **V**
`BloodPressureData.java:121-127`, `CommonData.java:140-149`; the watch's table holds the same
columns, **V** bp-service SQL strings):

| field | type | note |
|---|---|---|
| `datauuid`, `deviceuuid`, `pkg_name` | string | `pkg_name` = `com.samsung.health.samd.bp` (emulator, `ce/a.java:226`) |
| `start_time`, `create_time`, `update_time` | long ms | |
| `time_offset` | long ms | time-zone offset |
| `systolic`, `diastolic` | int | mmHg (**I** from UI units) |
| `hr` | int | pulse |
| `calibration_datauuid` | string | which calibration the reading used |
| `comment` | string | |

**`com.samsung.health.bp.configuration` record** (`CalibrationConfig(JSONObject)`, **V**
`CalibrationConfig.java:104-110`): the common fields plus `ref_systolic`, `ref_diastolic`, `hr`
(int) and `feature` (an opaque string of numbers, the watch's calibration features: store it,
don't parse it). There are no flags fields (**V**: none are read).

---

## 6. Deep links

| URI | SHM does | mark / source |
|---|---|---|
| `shealthmonitor://shealthmonitor.samsung.com/deepLink?type=BP&target=…` (also http/https on the same host) | `target` `SHealthMonitorBpHowToUseDetailActivity` or `SHealthMonitorBpCalibrateFirstPrerequisiteActivity` opens that screen. Optional `action` and `extra=key=int` are passed as extras. Any other target opens the BP tab | V `ui/activity/MainActivity.java:59-110`, `bp/ui/activity/SHealthMonitorDeepLinkActivity.java:15-44`, manifest :964-980 |
| `shealthmonitor://shealthmonitor.samsung.com/actionRequest?type=BP&action=BP_Measure` (exact string) | if the app is set up and the user is ≥22: sends **`do_measure`** `{}` when calibration days remain (`F() >= 0`), otherwise **`do_calibration`** `{}`, on `.measuring` | V `ActionRequestActivity.java:24-28`, `BloodPressureController.java:118-148` |
| `bp_measure_by_deep_link` | a boolean in the watch's `information`: "the watch supports `do_measure`". It is used only by `BpContentProvider.isMeasurePossible`, which only Samsung Health (`com.sec.android.app.shealth`) may call | V `InformationJsonObject.java:12,35`, `BpContentProvider.java:38-74` |

The watch has none of `do_measure`, `do_calibration` or `bp_measure_by_deep_link` (**V**), so this
whole path is out of scope for the Watch3. The deep link is phone-local. Watch Bridge doesn't need
to handle it.

---

## 7. Gates and checks

| gate | where | effect | mark |
|---|---|---|---|
| host vendor ≠ `samsung`, or standalone mode | watch | the package disables itself, permanently (see ECG.md) | V |
| terms (`tnc`) and initial calibration | watch | the watch logs `tnc %d initical cal %d`. Home text tells the user to calibrate in SHM | V strings; I that measuring is blocked until both are done |
| `reset:true` in the `information` reply | watch | wipes the watch's BP data | V |
| `need_to_recal` / version change | watch → phone | the calibration must be redone | V |
| 28-day expiry | both | the watch shows "expired". The phone requires re-calibration | V |
| age ≥22 | phone | onboarding, deep link and `is_valid_profile`. This watch's BP service seems not to receive the age | V phone; I watch |
| country | phone | SIM country not among the 101 codes → `bp_module_disable_state{state:true}` (unknown to this watch). SHM's own screens also check the country | V |
| app version | phone ↔ watch | `check_update` / `force_update` (optional) | V |
| sensor permission, lock screen, battery, storage | watch | error codes in calibration responses | V |

---

## 8. Minimal replacement: checklist (in order)

1. Advertise the consumer profile `/app/health/samd/bp`, channel 991, only while BP is turned on and
   consented. Open the connection after the capability exchange and accept the watch's. Use secure
   send. Keep the vendor `samsung`.
2. Envelope: reuse `EcgProtocol.Envelope`, with per-message sender/receiver ids from the four
   suffixes above. Number requests from 1 upward. Replies swap the ids and keep `sequence_num`.
3. On `information`: require `device_id`, read `tnc`, `need_to_recal`, `calibration_time`, `bt_address`,
   store the rest, and reply `{"reset": false}`, `result:""`.
4. On `check_update`: reply `data:{}`, `result:"success"`.
5. After the user has read and accepted terms in Watch Bridge (as for ECG), send `terms_and_condition`
   `{"status":"complete"}` on `.measuring`. Optionally send `update` (profile) on `.common`, and
   `bp_module_disable_state {"state": false}` (no reply expected).
6. Calibration screen, 3 rounds:
   round 1: `ready_calibration` → `start_calibration` (wait up to 120 s, keep `datauuid`) → the user
   enters cuff values → `update_calibration {ref_systolic, ref_diastolic, nth:1, datauuid}`.
   Rounds 2 and 3: `prepare_calibration` first, then the same with `nth:2` and `nth:3`, all within
   30 min of round 1. Then send `initial_calibration` (or `re_calibration`) `{"status":"complete"}`
   and store the returned `calibration_time`. On abort, send
   `cancel_calibration {"next_action":"prepare_calibration"}` or `{}`. Show the error codes as plain
   messages.
7. Sync: accept `SYNC_DATA` on `.syncmanager`. Store `com.samsung.health.bp` and `.configuration`
   records, deduplicated by `datauuid`, and reply `SUCCESS` per chunk.
8. Track the 28-day expiry from `calibration_time`. Remind at day 24, block or flag at day 28, and
   restart calibration when `need_to_recal` is set.

---

## 9. Open questions

1. The watch's exact `information` key set and types, and whether it sends `information` on every
   connect. Capture it with the sdb log method (memory: "Watch log over sdb").
2. Whether the watch checks `result` of the `information` reply or any phone `version` and app-version
   values (ECG uses `EcgProtocol.Phone.APP_VERSION`).
3. Whether `datauuid` must be present in `update_calibration` for this watch build, and what the
   watch does with `nth` out of order or a repeated `nth`.
4. The watch's own calibration timeout and whether it expects `cancel_calibration` when the 30 min
   expire.
5. Whether the watch accepts `prepare_calibration` before round 1 (SHM never sends it there), and
   what `prepare` changes on the watch (bp-home has a `…/view/calibration/prepare` app control).
6. The exact contents of the `start_calibration` success `data` beyond `datauuid`, and of the
   `initial_calibration` response beyond `calibration_time`.
7. The sync envelope `type` the watch uses (`DATA` like the phone?), the chunk size, and whether the
   watch sends `deleted_data` / `wearable_settings`.
8. Whether this watch acts on the BP `update` (profile) message at all. No `is_valid_profile`
   string was found.
9. Whether `terms_and_condition` and the calibration actions are accepted from any sender id or only
   from `…bp.measuring`.
10. The calibration has not been tried on a watch. The Watch3 used for testing has the BP app enabled
    (after a factory reset set up with vendor `samsung`, ECG.md), so the next step is one real
    calibration with a cuff and the watch log recorded over sdb.

---

## 10. What Watch Bridge does

* **Off by default.** The BP service is advertised only while BP is on (the user accepted the terms
  and is 22 or older, `BpConsent`), as for ECG. With it off, the watch sees no BP phone app.
* **"Is the phone app installed?"** The watch's ECG and BP apps ask the host manager
  `mgr_validate_hostpackage_req {packagename: "com.samsung.android.shealthmonitor"}` before they
  offer anything; without a yes they show "install Samsung Health Monitor on your phone". Watch
  Bridge answers `installed: true` with SHM's versionCode while ECG or BP is on
  (`AndroidHost.packageVersion`, HOSTMANAGER.md).
* **The watch's "open the phone app" button** sends `mgr_launch_remote_browser_req` with a
  `shealthmonitor://shealthmonitor.samsung.com/deepLink` URL. Watch Bridge opens its own BP screen
  (the ECG screen for an ECG link).
* **Connection:** as for ECG, after a reconnect the phone leaves the open to the watch for 30 s
  (`SapService.watchOpensMs`, ECG.md "Service") and otherwise opens it only when it has something
  to send.
* **On connect:** answers `information` with `reset: false` and `check_update` with `success`, then
  sends `terms_and_condition`. It does not send `update` (profile), `bp_module_disable_state` or
  `force_update`: this watch has no strings for the first two, and the third needs Samsung's server.
* **Calibration** (`BpCalibrationActivity`) follows §3: 3 rounds of `prepare_calibration` (rounds 2
  and 3) → `ready_calibration` → `start_calibration` (up to 120 s) → the user types the cuff's
  values → `update_calibration`, then `initial_calibration` or `re_calibration`. It keeps SHM's value
  limits and its 30-minute window, and sends `cancel_calibration` on a timeout or when the user
  leaves mid-way. It never fills in or adjusts a value.
* **Sync:** stores `com.samsung.health.bp` readings and `.configuration` records as sent (files in
  the app's private storage), replies SUCCESS, and writes readings to Health Connect as
  `BloodPressureRecord` (wrist, the ECG wrist setting) when the user turns that on.
* **Not done:** reminders before the 28-day expiry (the screen shows the dates), and the
  `do_measure`/`do_calibration` deep-link actions this watch doesn't have.
