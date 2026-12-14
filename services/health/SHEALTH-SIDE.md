# Samsung Health side of the Watch3 health sync (ch 999 `WearableMessage` payloads)

Companion to `HEALTH-WIRE.md` (plugin side). That file established the envelope, the
relay and the "COMP" framing. This file answers its section-7 UNKNOWNs from the
**Samsung Health** side: decompiled `com.sec.android.app.shealth` 6.24.1.031
(classes5/classes6 plus a few single classes re-decompiled).

## Path abbreviations (all under the session scratchpad `shealth/`)

| tag | path |
|---|---|
| `W/` | `src/sources/com/samsung/android/app/shealth/wearable/` (default jadx output) |
| `SRC/` | `src/sources/` (other packages from classes5/6, e.g. `q50/`, `j50/`, `s50/`) |
| `BAD/<cls>/` | `bad/<cls>/sources/com/samsung/android/app/shealth/wearable/...` (same class re-decompiled with `--show-bad-code`) |
| `FB/` | `bad/cap_fb/...`, `bad/m_fb/...` (`--decompilation-mode fallback`) |
| `MF/` | `assets_x/assets/datamanifest/` (data-manifest XML extracted from the APK's `assets/`) |
| `CONST/` | `const/<Class>/sources/com/samsung/android/app/shealth/constant/` (decompiled from classes2.dex) |

Line numbers refer to those exact files. Where the default jadx output was "not
decompiled", the `BAD/` or `FB/` file is cited instead.

---

## 0. Bottom line

* **Yes, the history format is now recoverable, except for some blob internals.** The
  watch does not send a bespoke binary or record format. It sends **rows of Samsung
  Health's own database tables**, as JSON objects keyed by the **data-manifest id**
  (table name, e.g. `com.samsung.shealth.tracker.pedometer_step_count`). The JSON keys
  of each row are the **column names** of that manifest. Samsung Health inserts them
  generically, without any per-type parser:
  `getManifestName(data.keys().next(), ...)` then `(JSONArray) data.get(manifestName)`
  then `dataManifest.getProperty(next)` then `setHealthData(...)`
  (`BAD/data.aggregator.WearableUnificationDataSetter/.../WearableUnificationDataSetter.java:605,622,832,938`).
  The schemas (column names, types, units, value ranges) ship in the APK as
  `assets/datamanifest/*.xml`. They are dumped in section 4.
* The conversation is the "Enhanced/Common sync" protocol. Each WearableMessage has
  `type:"DATA"`. Its `body` is JSON `{"SYNC_REQUEST":[...]}` or `{"SYNC_RESPONSE":[...]}`,
  and it is base64(gzip) when the watch's capability says `message_compression:true`.
  `body.SYNC_REQUEST` is an array of one-key objects: `device_info`, `message_info`,
  and then one object per manifest id. The `message_info.action` values are `SYNC_DATA`,
  `REQUEST_DATA`, `CHECK_STATUS` and `LOG_DATA`.
* No Samsung server, Samsung account, signature check or encryption is involved
  **between the watch and the phone app** at this layer (section 7).

---

## 1. Capability exchange (Samsung Health <-> watch)

### 1.1 What Samsung Health accepts from the watch
* A capability is accepted only if `receiver == "shealth"`
  (`W/device/o.java:177`: `if (WearableCapabilityConstants.Common.SenderReceiverValues.SHEALTH.equals(string2)) { return string; }`)
  and `sender == "wearable"`
  (`W/device/n.java:664`: `if (k2.equals(WearableCapabilityConstants.Common.SenderReceiverValues.WEARABLE)) {`).
  The plugin rewrites these two fields on the way (HEALTH-WIRE section 2).
* Parsed keys (`W/capability/WearableDeviceCapability.java:15`, array `L`):
  `protocol_version, shealth_version, model_name, model_number, device_id, device_type,
  device_manufacturer, device_feature, binning, gear_health_version, protocol_feature,
  2way_data, compression, device_category, sync_address, tracker_feature, config,
  data_sync_support, wearable_message, bluetooth_name, capability_type,
  wearable_health_version, request_data_manifest, ble_profiles`.
  The sub-objects (`protocol_feature`, `wearable_message`, `sync_address`, `2way_data`,
  `request_data_manifest`, ...) are read with `getString` and re-parsed as JSON objects
  (`FB/cap_fb/.../WearableDeviceCapability.java:548,653`: `a.e(r7)` = `new JSONObject(str)`).
  Either a nested object or a JSON-encoded string therefore works.
* **Hard gates:**
  * `device_type != -1` and `device_id != ""`, or the capability is rejected
    (`WearableDeviceCapability.java:491`: `if (this.r != -1 && !"".equals(this.q)) {`;
    `:366` for saving).
  * **Wearable-message support.** For device types outside 10032..10043 (the Watch3 is
    10050), a message is sent only if the node reports wearable-message support
    (`W/message/f.java:299-302`: `if (NodeUtil.getWearableMessageSupport(node)) {` ...
    `if (10043 < node.getType() || node.getType() < 10032) {`). The phone-side source of
    that flag is `wearable_message.message_support` (or
    `protocol_feature.wearable_messaging` as the fallback,
    `WearableDeviceCapability.java:292`).
  * **Sync manager.** It is created only if `protocol_version >= 4.01`
    (`W/sync/g.java:180`) and Samsung Health's own OOBE (first-run setup) is done (`:184`).
* **Negotiated versions:**
  * The "protocol version" is `min(4.51, protocol_version)`
    (`WearableDeviceCapability.java:488`: `V(Math.min(4.51d, this.n));`).
    `>= 4.51` selects the action-based protocol described below (`W/sync/m.java:121,208,694`).
  * The "message version" is `min(5.03, wearable_message.message_version)` (`:116`).
    It selects the body codec (section 2.2).
* **Other fields the phone reads:**
  * `wearable_message.message_compression` (`:221`), `message_compression_format`, and
    `message_size` (`:260`).
  * `protocol_feature`: `wm_body_key` (`W/sync/h.java:276`; the string `"false"`
    removes the `SYNC_REQUEST`/`SYNC_RESPONSE` wrapper), `sync_duration`
    (`BAD/sync.f/.../f.java` in `b()`), `long_term_sync` (only for protocol < 4.51,
    `W/sync/m.java:531`), and `blob_compression` (`W/capability/a.java:346`).
  * `sync_address.common_sync`: the **receiver** address the phone uses for its sync
    requests (`W/sync/m.java:503`).
  * `request_data_manifest` / `2way_data`: which tables the watch wants **from** the
    phone (`BAD/sync.f/.../f.java:83,85,411,426`).
* If the incoming capability is a REQUEST, Samsung Health answers with its own RESPONSE
  (`W/device/n.java:679`: `N(str, w.u(), 202);` -> `SRC/j50/f.java:351`: `b2 = wearableDeviceCapability.b(false);`).

### 1.2 What Samsung Health sends (verbatim builder `W/capability/a.java:39-108,355-402`)
```json
{"protocol_version":4.51, "shealth_version":<versionCode>,
 "message_type":"com.samsung.android.app.shealth.RESPONSE_CAPABILITY",
 "capability_type":"com.samsung.shealth.RESPONSE_CAPABILITY",
 "sender":"shealth", "receiver":"wearable",
 "binning":{"pedometer":4},
 "protocol_feature":{"wearable_messaging":true,"compression":true,"sync_duration":30,
                     "wm_chunk_size":10000,"blob_compression":true},
 "compression":{"format":"gzip"},
 "sync_address":{"common_sync":"com.samsung.android.app.shealth.wearable.syncmanager"},
 "tracker_feature":{ ...see below... },
 "config":{"os":"android","os_version":"<SDK_INT>","country_iso":"<cc>","one_ui_version":<n>},
 "wearable_message":{"message_version":5.03,"message_support":true,"message_compression":true,
                     "message_compression_format":"gzip","message_size":10000},
 "launch_support":{...}, "ble_profiles":{"fitness_program":{},"hr_extension":{}}}
```
(`a.java:48` `protocol_version 4.51`; `:360` `"pedometer", 4`; `:366` `sync_duration 30`;
`:368` `blob_compression`; `:374` `common_sync`; `:383` `message_version 5.03`; `:387`
`message_size` = `JExerciseInfo.ExerciseType.CATEGORY_WALKING` = 10000,
`W/wearablecomm/socket/JExerciseInfo.java:45`.) The request variant uses
`REQUEST_CAPABILITY` (`a.java:51-52`).

`tracker_feature` (`a.java:75-108`) contains:
* `goal_support:{"pedometer":1,"floor":1,"water":0}` (`SRC/c50/d.java`).
* `goal_backsync`:
  * `{"pedometer":{"back_sync_support":true,"default_target":6000},`
  * `"floor":{"back_sync_support":true,"default_target":10},`
  * `"water":{"back_sync_support":true,"default_target":8}}`
  * Sources: `CONST/PedometerDataConstants.java:104-106,75`,
    `CONST/FloorDataConstants.java:33-36`, `CONST/WaterConstants.java:50-53`.
* `pedometer_sync:{"support_wearable_all_step":true}` (`CONST/PedometerDataConstants.java:77,97-99`).
* `sleep_message:{"sleep_message_version":1001,"sleep_library_version":..,"sleep_snore_detection_support":true,"sleep_snore_detection_option_support":true}`
  (`CONST/SleepConstants.java:15-24,159-164`).
* `wm_caloric_balance:{"formula":"dcn"}` (`CONST/CaloricBalanceConstants.java:11-12,58`).
* `daily_activity:{"support":false}` (`CONST/DailyActivityConstants.java:19`).
* `sport_status_sync:{"protocol_version":2000,...}` (`CONST/ExerciseCapabilityConstants.java:30-34`).
* Plus `common_program_sync:2000`, `water_minus_support`, `water_amount_support`,
  `mindfulness`, `sound_relay`, `social_message`, `gear_plugin_version` (the versionCode of
  `com.samsung.android.gearoplugin`, -1 when not installed; Watch Bridge sends -1), `launch_support`,
  `cycle_message`, `gender_extended`, `dashboard_config_sync` and `deep_link`.
  Several of these values were not resolved (they live in classes2-4).

**Which of these fields the Tizen watch checks before it syncs is not visible in the
phone APK (U3, partly answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2,
`shealth-service`).** The safe choice is to send the object above verbatim, with one
exception:
* `tracker_feature.sleep_message` is read by `SleepFeatureController::OnHostTrackerFeatureCapabilityUpdated`.
  It stores `sleep_message_version` and whether the key **`sleep_library_version` is present**
  ("mobile has sleep library %d"). With the key, the watch switches to `SleepAnalyzerController`,
  which keeps the raw sleep data for the phone's own sleep library (`com.samsung.shealth.sleep_raw_data`);
  without it, the watch stages sleep itself (`SleepStageController`, `libsleepstageanalysis.so`) and
  writes `com.samsung.shealth.sleep` + `com.samsung.health.sleep_stage`. **A phone without Samsung's
  sleep library must leave `sleep_library_version` out** (VERIFIED in watch code; Watch Bridge does).
  Without `sleep_message` the watch logs "can not found [sleep_message] capability" and does not
  send its sleep start/stop notifications (section 2.4).
* Steps, floors and goals sync without any phone `user_profile` or goal rows (VERIFIED on the real
  watch, FINDINGS §72).

---

## 2. The WearableMessage conversation

### 2.1 Envelope values used by Samsung Health
* **Sync messages use `type:"DATA"`.** The phone sends them via
  `e.v(...)` -> `x(TYPE_REQUEST, ..., "DATA")` (`W/message/e.java:675`).
  Incoming `"DATA"` requests go to the sync module (`e.java:554`;
  `W/message/f.java:38` `com.samsung.android.app.shealth.wearable.sync.g.j(str, intent)`).
  `"MESSAGE"` is a separate channel for other feature listeners (`e.java:552-553`,
  `270`), which are not needed for history.
* **Watch -> phone REQUEST:**
  * `receiver` **must** be `"com.samsung.android.app.shealth.wearable.syncmanager"`.
    Anything else is dropped (`W/sync/g.java:63`).
  * For version >= 5.03, `destination_node` must be `"com.sec.android.app.shealth"`,
    otherwise the message is relayed elsewhere (`e.java:597`; `f.java:261`).
* **Phone -> watch REQUEST:**
  * `sender:"com.samsung.android.app.shealth.wearable.syncmanager"` and
    `receiver` = the watch's `sync_address.common_sync` (`W/sync/m.java:562`, `:503`).
  * `device` = the device type as a string, e.g. `"10050"` (same line).
  * `version` = the negotiated message version (`f.java:490`).
  * `source_node:"com.sec.android.app.shealth"` and `destination_node` = the watch's
    node id (`f.java:488-489`).
  * `sequence_num` comes from a counter that starts at 1 (`e.java:321`).
* **RESPONSE (both directions)** swaps sender/receiver and source/destination, and
  echoes `sequence_num`, `type`, `version` and `device`
  (`W/message/WearableMessageData.java:97-111`:
  `setMessage(...TYPE_RESPONSE); setSender(intent.getStringExtra("receiver"));`).
* **ERROR:**
  * The phone sends ERROR with `body` = an exception name, e.g. `EXCEPTION_INITIALIZE`
    when Samsung Health's OOBE (first-run setup) is not done (`e.java:571`; builder
    `f.java:334-347`).
  * A watch ERROR for a phone request is delivered as
    `onResult("FAIL_REQUEST", seq, body)` (`f.java:199`).
  * Samsung Health then does `FinishCode.valueOf(body)` (`W/sync/h.java:122`), so the
    body is expected to be a bare FinishCode name such as `EXCEPTION_TIME_OUT`
    (enum at `W/sync/WearableSyncUtilForBackward.java:36-71`).
  * RESPONSE maps to `SUCCESS_REQUEST` (`f.java:206`).
* **`REQUEST_ONLY`** is treated as a REQUEST (`e.java:608`).

### 2.2 `body` encoding (two layers; at most one of them compresses)
1. **Message layer.** If negotiated version >= 5.03 and the **watch's**
   `wearable_message.message_compression` is true:
   `body = Base64.NO_WRAP( gzip( UTF-8 JSON ) )` (`f.java:223,227` -> `W/message/g.java:31-36`;
   gzip `W/base/m.java:64`).
   * Decode is the reverse (`f.java:238,242` -> `g.java:67-70`).
   * If base64/gunzip fails, the raw string is used unchanged (`g.java:73-76`).
   * For 5.01 <= v < 5.03 the same rule applies, via `capability.C()` (`g.java:60,94`).
2. **Sync layer.** Only when the message version is < 5.01: `Base64(gzip(json))`
   (`W/sync/WearableSyncUtilForBackward.java:105-115` compress, `:146-157` decompress).
   For >= 5.01 the sync layer passes the string through.

**Consequence:** for the Watch3, `body` is either plain JSON or base64(gzip(JSON)). A
receiver should try base64+gunzip and fall back to plain JSON, as Samsung Health does.

* The 200 000-byte splitting in `e.java:386-412` / `f.java:164` is **only** for the
  in-process binder hand-off. It is not on the wire.
* `message_size` 10000 is used only to size the phone's own query batches:
  `G()*1000*3`, then `*0.8` (`SRC/s50/a.java:62`;
  `BAD/data.provider.f/.../f.java:308`). Paging is done at the application level with
  `is_last_chunk` (section 2.4), not by byte-chunking the body.

### 2.3 Decoded body structure (protocol >= 4.51)
```
REQUEST : {"SYNC_REQUEST":  [ {"device_info":[{...}]}, {"message_info":[{"action":A}]}, {"<manifest id>":[row,row,..]}, ..., {"deleted_data":[..]} ]}
RESPONSE: {"SYNC_RESPONSE": [ {"device_info":[{...}]}, {"message_info":[{"action":A,"result":R, ...}]} ]}
```
* The wrapper key is skipped when the watch sets `protocol_feature.wm_body_key:"false"`.
  The body is then the bare array (`W/sync/m.java:175`; `BAD/sync.h/.../h.java:262`;
  wrap `W/sync/m.java:436-446,484-493`).
* **Phone `device_info`** (`W/sync/s.java:221-237`, `W/data/provider/o.java:235-242`):
  `{"device":Build.MODEL,"device_type":0,"version":4.51,"last_sync_time":<ms>}`.
  When the message carries phone data it also has
  `"start_time":<ms>,"end_time":<ms>,"is_last_chunk":<bool>`.
* **Watch `device_info`.** The keys Samsung Health reads are `is_last_chunk`,
  `start_time`, `end_time` and `last_sync_time`
  (`BAD/sync.m/.../m.java:164,171,189`; `W/sync/s.java:318-336`).
* **`message_info`:**
  * The keys read are `action` and `result`. Any other key is logged as unknown
    (`W/sync/s.java:73-165`, bad-code body).
  * In responses, `result` is one of `SUCCESS`, `OOBE_ERROR`, `PARSING_ERROR`,
    `VALIDATION_ERROR`, `OOM_ERROR`, `IO_ERROR` or `UNKNOWN_ERROR`
    (`s.java:168-189`; `W/sync/m.java:423,516-518`).
  * With `VALIDATION_ERROR` the response adds `"detailed_result":{"datauuid":"uuid1#uuid2"}`
    (`s.java:204-219,246-247`).
  * With `SUCCESS` or `VALIDATION_ERROR` it adds
    `"unknown_data":[{"type":"<manifest>","field":["col",..]}]`, listing unknown tables
    or columns (`s.java:249-250,271-289`).

### 2.4 Actions and who starts what

| action | sent by | phone behaviour | refs |
|---|---|---|---|
| `SYNC_DATA` (watch->phone REQUEST) | watch, whenever it has data | inserts the rows, then replies RESPONSE `{"action":"SYNC_DATA","result":"SUCCESS"}` | `W/sync/m.java:634-643,363-380,296-305` |
| `REQUEST_DATA` (watch->phone) | watch, to ask the phone for its data | replies `SUCCESS`, then starts a two-way sync (phone sends its own `SYNC_DATA`) | `m.java:354-361,644-653`; `W/sync/h.java:680-690` |
| `CHECK_STATUS` | watch | replies `SUCCESS` | `m.java:339-344,654-663` |
| `LOG_DATA` | watch | stores a log, replies `SUCCESS` | `m.java:346-352,630-633` |
| `REQUEST_DATA` (phone->watch REQUEST) | phone, at the start of a phone-triggered sync | waits 120 s for the watch's `SYNC_DATA` | `W/sync/h.java:332-351` (`z(WEARABLE, SYNC_DATA, 120000L)`), `m.java:462-471` |
| `SYNC_DATA` (phone->watch REQUEST) | phone, carrying the tables the watch asked for (section 5) | expects `result:"SUCCESS"`, then saves its `lastSyncTime` | `W/sync/h.java:731-760`, `m.java:228-293` |

* **Who sends first.** Both sides can. A phone-triggered sync calls `B()`, which first
  sends `REQUEST_DATA` (`h.java:452-453`) and then its own `SYNC_DATA` (`h.java:455-476`).
  The watch can also push a `SYNC_DATA` REQUEST at any time; it is handled in
  `m.y()` -> `z()` (`m.java:597-665`).
* **Phone triggers.** The phone starts syncs on app or module requests, and from a
  periodic JobScheduler job (`W/service/WearableSyncScheduler.java:131-134,166`; floor
  `p = 900000` ms at `:38`). The interval comes from the SDK policy (`:174-190`).
  When the user-visible sync fires in the UI is UNKNOWN; we do not need it.
* **Paging.**
  * Watch to phone: each watch `SYNC_DATA` REQUEST carries `device_info.is_last_chunk`.
    While it is false, Samsung Health answers each chunk but does not close the flow:
    `"IsLastChunk is false"` (`W/sync/h.java:393-398`) and
    `"Wearable last chunk is false"` (`h.java:308-310`).
  * Phone to watch: if the query was not the last chunk, the phone sends another
    `SYNC_DATA` (`h.java:634-637` `B(WEARABLE_FRAMEWORK_REPEAT)`).
* **Sync complete.** The phone finishes when it has answered a watch `SYNC_DATA` that
  had `is_last_chunk:true` (`h.java:594-595,393-411`). It then broadcasts `DATA_UPDATED`
  internally (`h.java:353-391`). There is no separate "SYNC_DONE" message.
* **Timeouts.** Each message-type timer is 120 s (`h.java:799-801`). Each per-node flow
  timer is 300 s (`W/sync/WearableSyncFlowManager.java:232,266`).

### 2.5 Time ranges and "last sync time" bookkeeping
* **No query range is sent to the watch.** The watch decides what to send and labels it
  with `device_info.start_time` and `end_time`. Samsung Health only records those
  values (`BAD/sync.m/.../m.java` `u()`; `W/sync/m.java:326-337`).
* **The phone sends `last_sync_time`** = pref `dp_wearable_lastSyncTime_<type>_<id>`
  (`W/base/k.java:72`). That pref is set when the watch accepts the phone's `SYNC_DATA`
  (`W/sync/h.java:746-751` -> `k.java:157`). It is 0 on first contact
  (`h.java:197-199`).
* **The watch's `last_sync_time`** is stored as `dp_wearable_lastReceiveTime_...`
  (`k.java:162`; `FB/m_fb/.../m.java:308`).
  * **If it is 0, Samsung Health treats the watch as factory-reset.** It sets
    "first sync after OOBE" and resets its per-table marks, so all phone data is resent
    (`FB/m_fb/.../m.java:310-320`: `k.l0(...)` then `r1.d()`).
  * It also sets `requestAllData` for the next query (`W/sync/m.java:625-628,262`).
* **Phone-side per-table marks** (what to send to the watch next) are kept in prefs
  `dp_wearable_manifestName_<type>_<id>_<manifest>` (`W/base/k.java:294-297,490-493`).
  * With `request_data_manifest`, each table starts `duration` days back
    (`BAD/sync.f/.../f.java:411-426`, `W/sync/s.java:261-269`).
  * Otherwise all tables start `sync_duration` (default 30) days back
    (`W/sync/e.java:29,105`).
  * A mark is committed only on a SUCCESS response (`W/sync/e.java:193-217`).
* **How far back the watch sends is decided on the watch, from the phone's `last_sync_time`
  (U2, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, `shealth-service`
  `CommonSyncController::CheckHostReset`, and the watch's own log).** On every phone
  `REQUEST_DATA` or `SYNC_DATA` the watch reads `device_info.last_sync_time`. If it is 0 or
  missing, it logs "Mobile SHealth was reset", recalculates all its per-table sync marks and
  sends **everything from its sync-duration start, 30 days back** (table
  `shealth_common_sync_duration`), in chunks, then one extra chunk with the most recent goal and
  profile rows older than that ("sync time exception"). It clears the reset flag only after the
  phone answers the last chunk. So a phone that always sends `last_sync_time:0` gets the full
  30 days again on every sync (VERIFIED: watch log "hostLastSyncTime : 0.000000,
  mIsMobileSHealthReset : 1", and the step-row count growing with each sync). A non-zero value
  keeps the normal incremental marks (INFERRED). Samsung Health sends the time at which the watch
  last accepted one of its `SYNC_DATA` (above).

---

## 3. "COMP" blobs on the LocalSocket
* `HEALTH_SERVICE_SOCKET` / `..._2WAY` (`W/wearablecomm/socket/WearableExternalConstants.java:9-10`).
  The receiving side accumulates the stream until the 11-byte trailer `END_OF_DATA`
  (`:12`; `BAD/wearablecomm.socket.WearableCommServerSocket/...:265-299`).
* **Header parse** (`SRC/q50/c.java:354-392`):
  * bytes 0-3 are `"COMP"` (`:362`);
  * byte 4 is a version byte;
  * bytes 5-6 are a **big-endian u16 header length**:
    `this.c = (bArr[5] << 8) + bArr[6]` (`:372`);
  * the ASCII coding name runs from byte 7 to the header length;
  * the payload follows.
* **Samsung Health's own encoder writes** `"COMP" 0x01 0x00 0x0B "gzip"`
  (`:410` `Byte.valueOf("1")`, `:415` `(byte) 11`).
  **Correction to HEALTH-WIRE section 1.1:** the example `COMP 01 01 01` is wrong. The
  plugin's `a*10+b` reading gives the same result (11) only because the real bytes are
  `00 0B`. The decoders are `gzip` -> `GZIPInputStream` and `zlib` -> `Inflater`
  (`q50/c.java:184-212,275-300,558-566`).
* **Contents.** After inflating, on a two-way socket, the bytes go
  `q50.b.e(bytes,true)` (`:587`) -> `n.x()` (`SRC/q50/b.java:36`;
  `W/sync/n.java:688`) -> `TRANSLATE_UNIFICATION_DATA_FROM_BYTE`
  (`W/data/aggregator/WearableAggregator.java:261`). This parses
  **`new JSONArray(utf8)`** (`BAD/data.aggregator.WearableAggregatorHandler/...:579`).
  * The array is the same unification structure as section 2.3: a `device_info` object
    plus one object per manifest id.
  * In this path `device_info` has
    `{device, version, last_receive_time, last_send_time, pedometer_reset_time, is_last_chunk, device_type, reset_time}`
    (`...Handler.java:614-670`).
  * One-way sockets carry legacy `JWearableData` Gson (`...Handler.java:416`).
* This socket path is the protocol-4.01 "long-term sync" route. For a Watch3 with
  wearable messaging, data arrives as WearableMessage `DATA` instead (section 2).
  **A replacement should still accept both**, because the row format is identical.

---

## 4. Record layouts (watch -> phone), with Health Connect mapping

### 4.1 Generic rules (apply to every table)
* **Row = one JSON object; key = column name.**
  * If a column is not in the child manifest, it is looked up in the `import`ed parent
    and stored as `<parent>.<col>` (`BAD/data.aggregator.WearableUnificationDataSetter/...:832-847`).
    The watch can therefore send bare names like `count` and `start_time` for
    `pedometer_step_count`.
  * Unknown columns or tables are reported back in `unknown_data` (`:477,847`).
* **Value types follow the manifest** (`...:901-945`): `text` is a string, `int`/`long`
  is a number, `float`/`double` is a number or a numeric string, and `blob` is a string.
* **Blob encoding.** If the watch's own `protocol_feature.blob_compression` is true, the
  blob is `Base64.NO_WRAP(gzip(JSON))`. Otherwise it is the plain JSON string and the
  phone gzips it. Either way the stored blob must gunzip to valid JSON
  (`W/data/aggregator/WearableUnificationDataSetterUtil.java:41-75`; flag read
  `W/capability/a.java:342-346`).
* **Time base.**
  * Every `start_time`, `end_time`, `create_time` and `update_time` is declared
    `subtype="epoch_time_ms"` (e.g. `MF/com.samsung.health.step_count.xml:120-138`).
  * `time_offset` is `subtype="time_offset"` (`:144`). It is the zone offset in **ms**,
    computed by Samsung Health as `TimeZone.getDefault().getOffset(t)`
    (`W/device/p.java:191`).
  * So times are epoch ms UTC, and local wall time = UTC + time_offset.
* **Identity.**
  * `datauuid` is the row's unique id, used for upsert (`insertOrUpdate`, `...:158`).
  * The `deviceuuid` column, if present, becomes the source device. Otherwise the
    watch's device uuid is used (`...:828,888`).
* **Deletes:** `{"deleted_data":[{"data_type":"<manifest>","datauuid":"..","update_time"|"delete_time":<ms>}]}`
  (`...:276-287,461`).
* **Sign-in note:** for some account states Samsung Health skips some tables
  (`...:578,702` "Current account not support data type"). This is Samsung Health
  internal and has no wire effect.

The tables below are dumped from `MF/*.xml` (`type`, `mandatory`, validation range,
documented unit). The ids are the most likely Watch3 tables (see UNKNOWN U1). Every
table also has `datauuid, deviceuuid, pkg_name, create_time, update_time` (and
`time_offset`, `custom` blob where shown).

### 4.2 Steps: `com.samsung.shealth.tracker.pedometer_step_count`
This table `import`s `com.samsung.health.step_count`
(`MF/com.samsung.shealth.tracker.pedometer_step_count.xml:2`).

| column | type | unit / meaning (manifest) | Health Connect |
|---|---|---|---|
| `start_time`, `end_time` | long | epoch ms (`step_count.xml:132,138`) | record interval |
| `time_offset` | long | ms (`:144`) | `startZoneOffset`/`endZoneOffset` |
| `count` | int | total steps in the bin, 0..12000 (`:151`) | **`StepsRecord.count`** |
| `walk_step` / `run_step` | int | walking/running steps (`pedometer_step_count.xml:15`) | (none; keep `count`) |
| `distance` | float | **meters**, 0..18000 (`step_count.xml:158`) | **`DistanceRecord`** |
| `calorie` | float | **kcal**, 0..1200 (`:178`) | `ActiveCaloriesBurnedRecord` (UNKNOWN U9 whether active-only) |
| `speed` | float | m/s, 0..10 | `SpeedRecord` (optional) |
| `sample_position_type` | int | 230001 unknown, 230002 wrist, ... | ignore |
| `duration` | int | "Duration of total step" | ignore |
| `version_code` | int | data version | ignore |

* **Bin width** is not in the manifest. Evidence for **1-minute** bins:
  * Samsung Health advertises `binning:{"pedometer":4}` (`W/capability/a.java:360`).
  * Its legacy setter maps version 4 to 60 000 ms and other versions to 600 000 ms:
    `return i == 4 ? 60000L : 600000L;`
    (`W/data/aggregator/WearablePedoDataSetter.java:65`).
  * In that setter, `end_time = start + width - 1` (`:111,129`).
  * Use the row's own `end_time`. Do not assume a width (UNKNOWN U7).
* **Values are per-bin deltas, not running totals.** The legacy mapping writes the
  per-record `count` straight into the bin (`WearablePedoDataSetter.java:119-129`), and
  the manifest caps a bin at 12000.
* Related tables:
  * `com.samsung.shealth.tracker.pedometer_day_summary`: per-day totals, with
    `binning_data` described as "10 minutes binning data (Compressed Json)"
    (`MF/...pedometer_day_summary.xml:202`). **Do not write it to Health Connect**,
    because it duplicates the bins. Use it only as a cross-check.
  * `com.samsung.shealth.tracker.pedometer_event`: `healthy_step`. Ignore it.

### 4.3 Heart rate: `com.samsung.shealth.tracker.heart_rate`
This table `import`s `com.samsung.health.heart_rate` (`MF/...tracker.heart_rate.xml:2`).
* Columns:
  * `heart_rate` float bpm, 0..300 (`heart_rate.xml:158`);
  * `heart_beat_count` int;
  * `min`, `max` float;
  * `start_time`, `end_time`, `time_offset`;
  * `binning_data` blob, "Detailed binning data of continuous heart rate which is JSON
    formatted and ZIP compressed" (`:188`);
  * child columns `tag_id` and `source`.
* Health Connect: **`HeartRateRecord`**. Use one sample `(start_time, heart_rate)`,
  or expand `binning_data` into samples.
* **What the watch puts in this table depends on its own heart-rate setting** (Watch3 firmware
  R850XXU1DWK2, `shealth-service`). Manual measurements always land here (81 bpm, FINDINGS §71).
  Continuous-HR rows are written only while `ContinuousHrFeatureController` is on; when it is off
  the watch logs "cont hr is off" at each sync. The "every 10 minutes" mode drives the resting-HR
  sensor (`AutoMeasuringHeartrateSensor` "set interval 10"). The watch's sync query for this table
  filters only by the sync time window (`HeartRateDataJsonBuilder::MakeHeartRateJsonArray`), so an
  empty table in a sync means the watch had no rows: on the real watch every sync of
  2026-12-12..14 logged "HeartRate is empty" and "cont hr is off" (VERIFIED in the watch log).
  Whether the 10-minute readings become rows here is still open.
* The `binning_data` element schema is **not** in the APK for this table. The APK only
  ships the schema for `alerted_heart_rate.binning_data`
  (`assets/jsonschema/com.samsung.shealth.alerted_heart_rate.binning_data.json`):
  `[{"heart_rate":num,"heart_rate_min":num,"heart_rate_max":num,"start_time":int,"end_time":int}]`.
  Treat this as the likely format (UNKNOWN U4).

### 4.4 Sleep
* **`com.samsung.shealth.sleep`** (imports `com.samsung.health.sleep`,
  `MF/com.samsung.shealth.sleep.xml:2`) is the session.
  * Columns: `start_time` (bedtime), `end_time` (wake time), `time_offset`, plus
    `efficiency`, `quality`, `sleep_score` 0..100, `sleep_duration` (**minutes**,
    0..1440), `sleep_cycle`, `physical_recovery` (deep %), `mental_recovery` (REM %),
    `movement_awakening`, `sleep_type`, `data_version`, `extra_data` blob
    (schema `{"sleep_result_type":string}`, `assets/jsonschema/com.samsung.shealth.sleep.extra_data.json`).
  * Health Connect: **`SleepSessionRecord`**.
* **`com.samsung.health.sleep_stage`** holds the stages.
  * Columns: `start_time`, `end_time`, `time_offset`, `sleep_id` (= the sleep row's
    `datauuid`, `MF/com.samsung.health.sleep_stage.xml:240`), and `stage` int:
    "**40001: awake, 40002: light, 40003: deep, 40004: REM**" (`:250`).
  * Health Connect: `SleepSessionRecord.Stage`
    (`STAGE_TYPE_AWAKE`/`LIGHT`/`DEEP`/`REM`), grouped by `sleep_id`.
* **How the Watch3 makes sleep rows** (Watch3 firmware R850XXU1DWK2, `shealth-service`,
  VERIFIED in watch code unless marked):
  * Sleep detection runs in the sensor hub (`SleepDetectSensor`). It is registered only while
    `SleepServiceEnabler::IsAvailable` holds: the health sensor privacy permission is allowed, golf
    mode is off and no workout is running. Nothing the phone sends takes part.
  * The detected start is kept in memory only. An end without a start (after a sensor-hub reset or
    a restart of `shealth-service`) is dropped: "invalid sleep end without sleep start". The
    controller can rebuild a session from its stored monitor samples (`Recover`), but only with at
    least 60 of them.
  * At the end, `IsAvailableSleepSession` accepts any session of 1 hour or more; shorter ones
    need an extra check. Then the record is created ("Create sleep(by stage)").
  * It also sends the phone a `sleep_request` `notify_status` (`start`/`stop`) REQUEST to receiver
    `com.samsung.tizengear.app.shealth.sleep` (body e.g. `{"version":1000,"message":"sleep_request",
    "action":"notify_status","status":"stop","has_sleep":1,...}`), if the phone advertised
    `sleep_message`. This is not a sync message. Watch Bridge logs it ("watch sleep stop (has
    sleep 1)") and doesn't answer it; until 2026-12-14 it answered it as a sync, with
    `PARSING_ERROR`. It treats the other feature messages the same way (a body naming itself in
    `message`, e.g. sound relay's `AskSoundRelayStatus`), without the log line.
  * The sleep tables are always in the watch's `SYNC_DATA` (as empty arrays when there is nothing).
    Rows are sent when they exist in the sync window ("send sleep data, <uuid>" in the watch log).
* **`com.samsung.shealth.sleep_data`** (older or other watches):
  * Columns: `sleep_uuid`, a `sleep_status` blob ("Binning (10 or 20 min) data during
    sleep which is JSON formatted and ZIP compressed", `MF/...sleep_data.xml:78`), and
    `json_version`.
  * The inner format is UNKNOWN (U4). Use it only if no `sleep_stage` rows arrive.

### 4.5 Stress: `com.samsung.shealth.stress`
* Columns:
  * `start_time`, `end_time`, `time_offset`;
  * `score` float 0..100 (`MF/com.samsung.shealth.stress.xml:77`);
  * `min`, `max`;
  * `algorithm` (null = HeartMath/TTT, 1 = PeASE);
  * `tag_id`;
  * `binning_data` blob with schema
    `[{"score","score_max","score_min","flag","level"(v2),"start_time","end_time"}]`
    (`assets/jsonschema/com.samsung.shealth.stress.binning_data.json`).
* Related: `com.samsung.shealth.stress.histogram` (`{"version","values":[int],"pwa":[int]}`).
* **Health Connect has no stress record.** Keep these rows locally.

### 4.6 Exercise: `com.samsung.shealth.exercise`
This table `import`s `com.samsung.health.exercise` (`MF/com.samsung.shealth.exercise.xml:2`).
* **Session columns** (from `MF/com.samsung.health.exercise.xml`):
  * `start_time`, `end_time`, `time_offset`;
  * `duration` long **ms** (`:254`);
  * `exercise_type` int;
  * `calorie` float, plus child `total_calorie`;
  * `distance` float (meters by Samsung SDK convention; the manifest does not state the
    unit);
  * `count`/`count_type` (30001 stride, 30002 stroke, 30003 swing, 30004 repetition);
  * `max_speed`/`mean_speed` (m/s);
  * `max_heart_rate`/`min_heart_rate`/`mean_heart_rate`;
  * `altitude_gain`/`altitude_loss`, `max_altitude`/`min_altitude`;
  * `max_cadence`/`mean_cadence`, `max_power`/`mean_power`;
  * `vo2_max`, `sweat_loss` (mL);
  * blobs `location_data` (`:431`), `live_data`, `additional`, plus the child's
    `live_data_internal`, `location_data_internal`, `pace_live_data`, `sensing_status`
    and `subset_data` (text JSON);
  * `source_type` (4 = auto-detected by the wearable).
* **`exercise_type` codes** seen in Samsung Health code: `1001` walking, `1002` running,
  `11007` cycling, `13001` hiking (`W/data/aggregator/WearableExerciseDataSetter.java:26-29,92-97`).
  The full table is UNKNOWN (U8).
* **Location layout**, as Samsung Health writes it from legacy data (and very likely
  what the watch sends): a JSON array of
  `{"start_time":ms,"latitude":f,"longitude":f,"altitude":f,"accuracy":f}`
  (`WearableExerciseDataSetter.java:61-87`, with Gson `@c("latitude")` at `:72`).
  `live_data` items have `{"start_time","heart_rate"}` or `{"start_time","speed"}`
  (`:33-55`).
* **If the user has not accepted Samsung's location terms, Samsung Health drops
  location columns** (`W/data/aggregator/WearableDataBaseSetter.java:42-69,173-176`).
  This is a phone-side choice; our app may keep them.
* Health Connect:
  * **`ExerciseSessionRecord`** (map the type);
  * `DistanceRecord` and `ActiveCaloriesBurnedRecord`/`TotalCaloriesBurnedRecord` over
    the session;
  * `ExerciseRoute` from `location_data`;
  * `HeartRateRecord` samples from `live_data`;
  * `SpeedRecord`.
* Related tables: `com.samsung.shealth.exercise.recovery_heart_rate`,
  `.max_heart_rate`, `.weather`, `.route` (these exist in the APK but were not dumped
  in full).

### 4.7 Other likely tables
* **`com.samsung.health.floors_climbed`**: `floor` float, 0..10000
  (`MF/...floors_climbed.xml:151`), with `start_time`/`end_time`/`time_offset`.
  Health Connect: **`FloorsClimbedRecord(floors)`**.
* **`com.samsung.shealth.calories_burned`** (one row per day):
  * `day_time` = "Start time of the day on UTC in millisecond" (`MF/...calories_burned.xml:139`);
  * `active_calorie` and `rest_calorie` (BMR applied), `tef_calorie`;
  * `active_time` (ms).
  * Health Connect: `TotalCaloriesBurnedRecord`/`ActiveCaloriesBurnedRecord` for the
    day. **Choose either this or the per-bin step calories, not both.**
* Other manifests that exist and that a Watch3 may send:
  * `com.samsung.health.oxygen_saturation` / `com.samsung.shealth.tracker.oxygen_saturation`
    -> `OxygenSaturationRecord`;
  * `com.samsung.health.weight` -> `WeightRecord`;
  * `com.samsung.health.water_intake` -> `HydrationRecord`;
  * `com.samsung.health.caffeine_intake`;
  * `com.samsung.shealth.stand_day_summary`, `com.samsung.shealth.activity.day_summary`;
  * `com.samsung.health.device_profile` (the watch registers itself, `...UnificationDataSetter.java:787`);
  * `com.samsung.shealth.wearable_settings`;
  * `com.samsung.health.user_profile` (`key`/`*_value` rows; mirrored into the weight
    and height tables, `...UnificationDataSetter.java:123,209,351`).
  * Full list: `ls MF/`.

---

## 5. What Samsung Health sends to the watch
* **Content.** The tables named in the watch's `request_data_manifest` (or `2way_data`)
  capability (`BAD/sync.f/.../f.java:83-86`), plus `deleted_data` and
  `com.samsung.shealth.wearable_settings` (`:101-108`). They go in a phone
  `SYNC_DATA` REQUEST, with rows in the same column-keyed format
  (`W/data/provider/o.java:523-548` writes floats, longs, strings and blobs).
  Special cases are handled in `BAD/data.provider.f/.../f.java:184-217`:
  * **`com.samsung.health.user_profile`:** one row per key
    `{"datauuid":"00000000-0000-0000-0000-0000000000NN","key":"<k>","<type>_value":v,...}`
    (`W/data/provider/g.java:202-219,358-364`).
    * Keys and types (`SRC/com/samsung/android/sdk/healthdata/privileged/UserProfileConstant$Property.java`,
      types at `:61-93`): `gender` (text), `weight` (float), `height` (float),
      `birth_date` (text), `activity_type` (int), `distance_unit`, `weight_unit`,
      `height_unit`, `temperature_unit`, `water_unit` (text), and others.
    * The value column is `text_value`/`float_value`/`int_value`/`long_value`/`blob_value`
      (`UserProfileConstant$Type.java:5-10`).
    * Exact gender strings and units are UNKNOWN (U12). Samsung convention is kg and cm.
  * **`com.samsung.shealth.tracker.pedometer_recommendation`:** step goal, `value`
    int (`MF/...pedometer_recommendation.xml`).
  * `com.samsung.shealth.floor_goal`, `com.samsung.shealth.food_goal` (water and
    caffeine goals), `com.samsung.shealth.exercise.pacesetter`,
    `com.samsung.shealth.calories_burned`.
* **`device_info`** is `{"device":<phone model>,"device_type":0,"version":4.51,"last_sync_time":..,"start_time":..,"end_time":..,"is_last_chunk":..}`
  and `message_info` is `[{"action":"SYNC_DATA"}]` (`W/data/provider/o.java:333-344,509-521,235-242`).
* **Whether the watch needs any of this before it uploads is UNKNOWN (U3).** If the
  watch lacks a profile it probably falls back to on-watch defaults for calorie maths
  (unverified).

---

## 6. Minimum conversation for Watch Bridge (receive history)

The examples show decoded bodies. Apply section 2.2: when the watch's
`message_compression` is true, `body` = base64(gzip(JSON string)).

1. **Capability.**
   * On ch 999, answer the plugin-level `wearable_manager` capability as in HEALTH-WIRE
     section 5.3.
   * When a capability addressed to Samsung Health arrives
     (`com.samsung.wearable.app.shealth.REQUEST_CAPABILITY`, or `capability_type`
     `com.samsung.shealth.REQUEST_CAPABILITY`), store it.
   * Keep `device_id`, `device_type`, `protocol_version`, `wearable_message.*`,
     `protocol_feature.*` and `sync_address.common_sync`.
   * Reply with the section-1.2 JSON (`capability_type:"com.samsung.shealth.RESPONSE_CAPABILITY"`,
     `sender:"shealth"`, `receiver:"wearable"`). Use the sender/receiver/capability_type
     spelling the plugin would emit (HEALTH-WIRE section 2.2).
   * Negotiate `msgVer = min(5.03, wearable_message.message_version)`.
2. **Optionally trigger** a sync by sending:
   ```json
   {"message":"REQUEST","sender":"com.samsung.android.app.shealth.wearable.syncmanager",
    "receiver":"<watch sync_address.common_sync>","version":<msgVer>,"device":"10050",
    "sequence_num":1,"type":"DATA",
    "body":{"SYNC_REQUEST":[{"device_info":[{"device":"<phone model>","device_type":0,"version":4.51,"last_sync_time":0}]},
                            {"message_info":[{"action":"REQUEST_DATA"}]}]}}
   ```
   (`body` shown decoded.) Expect a RESPONSE with `message_info.result:"SUCCESS"`.
3. **Receive the watch's REQUESTs** (`type:"DATA"`,
   `receiver:"com.samsung.android.app.shealth.wearable.syncmanager"`):
   * Decode the body: try base64+gunzip, else plain. Unwrap `SYNC_REQUEST`.
   * Read `message_info[0].action`.
   * For `SYNC_DATA`, take every element whose key is not `device_info`,
     `message_info` or `deleted_data` as `manifestId -> rows[]`. Persist the rows raw,
     keyed by `datauuid`, then map them to Health Connect (section 4).
   * Apply `deleted_data`.
4. **Reply to every REQUEST.** Use RESPONSE with the same `sequence_num`, `type`,
   `version` and `device`, and swap sender/receiver (and source/destination nodes):
   ```json
   {"SYNC_RESPONSE":[{"device_info":[{"device":"<phone model>","device_type":0,"version":4.51,"last_sync_time":<ms or 0>}]},
                     {"message_info":[{"action":"<same action>","result":"SUCCESS"}]}]}
   ```
   This works for `SYNC_DATA`, `CHECK_STATUS`, `LOG_DATA` and `REQUEST_DATA`. For
   `REQUEST_DATA`, Samsung Health follows up with its own `SYNC_DATA` REQUEST. Our app
   may send one with only `device_info` (`is_last_chunk:true`) and `message_info`, or
   with a `com.samsung.health.user_profile` array (UNKNOWN U3 whether this is needed).
5. **Loop** until a `SYNC_DATA` whose `device_info.is_last_chunk` is true has been
   answered. That ends the sync.
6. **Bookkeeping.**
   * Our `last_sync_time` stays 0 until the watch has accepted one phone `SYNC_DATA`
     (its RESPONSE with `message_info` `SYNC_DATA` / `SUCCESS`); then it is the time of that
     answer, kept per watch and forgotten with the watch (Watch Bridge since 2026-12-14; before,
     it always sent 0, section 2.5). Store the watch's reported `last_sync_time`.
   * Upsert by `datauuid`. The watch resends rows it considers unsynced.
7. If our app has not finished its own setup, Samsung Health would answer `OOBE_ERROR`.
   We never need to send that.

---

## 7. Servers, accounts, signatures, encryption
* **No server or account step is involved in the watch-to-phone sync messages**
  (sections 2-4 contain no network calls).
  * Samsung Health does fetch a "wearable signature list" from a Samsung server for
    its own app whitelist (`W/server/application/WearableServerSyncHelper.java:106-129`).
    That list is phone-side only.
  * Samsung-account state only filters which tables get inserted
    (`...UnificationDataSetter.java:578,702`).
* **The signature checks are phone-local IPC checks** between Samsung Health and the
  plugin/HealthConnectivity packages: the Samsung release, downloadable and debug certs
  (`W/wearablecomm/wearablemessage/WearableMessageLibSignatureCheckerLib.java:22-71`).
  They are irrelevant once Watch Bridge replaces both apps. The watch is never
  signature-checked here.
* **Encryption:** none at this layer. Bodies are only gzip+base64; the SAP
  `secureSend` underneath is covered in `services/SAP-REGISTRY.md`.
  `assets/wearable/publickey/wearableDumpLog.pub` is for log dumps (`LOG_DATA`), not
  for sync.

---

## 8. UNKNOWNs (explicit)
* **U1. Which tables the Watch3 actually sends** (answered 2026-12-14 from real syncs). Every
  `SYNC_DATA` lists the same 37 manifest ids, empty ones as `[]`: `user_profile`,
  `tracker.heart_rate`, `alerted_heart_rate`, `tracker.pedometer_step_count`, `pedometer_event`,
  `pedometer_recommendation`, `activity.daily_goal`, `active_calories.goal`, `water_intake`,
  `food_goal`, `exercise`, `exercise.weather`, `sleep`, `sleep_stage`, `sleep_data`,
  `sleep_raw_data`, `sleep_combined`, `floors_climbed`, `floor_goal`, `food_info`, `food_intake`,
  `height`, `weight`, `stress`, `stress.histogram`, `breathing`, `preferences`,
  `stand_day_summary`, `daily_activity.goal`, `device_profile`, `wearable_settings`, the four
  `cycle.*` tables, `tracker.oxygen_saturation` and `insight.message_notification`. The last
  chunk carries the 8 goal/profile tables only.
* **U2. History depth on first sync** (answered 2026-12-14, section 2.5): 30 days whenever the
  phone's `last_sync_time` is 0.
* **U3. Which Samsung Health capability fields the watch requires** before syncing, and
  whether it needs user-profile or goal rows first. Partly answered (section 1.2): steps sync
  without any profile or goal rows; `sleep_message` selects the sleep path. The rest is open.
* **U4. Inner JSON of some blobs:** `tracker.heart_rate.binning_data` (assumed equal to
  the alerted-HR schema), `sleep_data.sleep_status`,
  `pedometer_day_summary.binning_data`, `exercise.additional`, the `*_internal` blobs
  and `custom`.
* **U5. Whether the watch's capability has `message_compression:true`**, which decides
  whether bodies are base64(gzip). Handle both. (Answered: yes; the watch log shows
  "isBodyDecompressNeeded[1]" for every sync message from the phone.)
* **U6. Exact watch `sender` address and `sync_address.common_sync` value.** Echo what
  arrives. (Answered from the watch log: the watch's sync receiver is
  `com.samsung.tizengear.app.shealth.wearable.syncmanager`; its sleep feature uses
  `com.samsung.tizengear.app.shealth.sleep`.)
* **U7. Step bin width in this path.** 1 min is inferred (section 4.2). Use each row's
  `end_time`.
* **U8. The full `exercise_type` code table.** Only 1001, 1002, 11007 and 13001 are
  seen.
* **U9. Whether step-bin `calorie` and `calories_burned.active_calorie` overlap**, which
  decides the double-count policy.
* **U10. Whether a Watch3 ever uses the "COMP" LocalSocket path.** It is only used when
  the plugin's `useSocket` flag is set.
* **U11. The `type:"MESSAGE"` feature channels** (sleep_message, sport, social,
  mindfulness) are not analysed. They are not needed for history. Known so far: the sleep
  feature's `sleep_request` `notify_status` REQUESTs (section 4.4); the watch only logs a
  RESPONSE to them ("MessageString:RESPONSE"). What Samsung Health answers is not in the
  decompiled classes.
* **U12. Profile value conventions:** gender strings, height/weight units, and the
  `birth_date` format (probably `yyyyMMdd`; compare `W/data/provider/o.java:356-365`).
* **U13. Decompiler caveats.**
  * The default jadx output of `h.h()` concatenates every `message_info` value into
    one buffer. The real code splits `action` and `result`
    (`BAD/sync.h/.../h.java` `h()`, cf. `W/sync/s.java:73-165`).
  * In `m.t()`, the line `if (str3 != null) fail` is an inversion artefact.
  * The semantics given above follow the fallback/bad-code bodies.
* **U14. Unresolved values:** the `sender` value on phone-originated ERRORs
  (`WearableConstants.Message.Error.Address.MOBILE`, lives in another dex), and several
  `tracker_feature` values.
