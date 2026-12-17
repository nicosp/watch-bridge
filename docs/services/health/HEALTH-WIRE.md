# Health wire format on `/system/watch_pedometer` (ch 999): what the plugin shows

Source: decompiled `gearnplugin.apk` (jadx). All paths below are relative to
`re/plugin-src/sources/com/samsung/accessory/goproviders/shealthproviders/`
(abbreviated `SP/`), unless prefixed `HC/` =
`re/plugin-src/sources/com/samsung/android/sdk/healthconnectivity/`.
(`re/` = the session scratchpad `re/` directory.) Line numbers are from the default jadx
output, except where marked **[fallback]**. Those were re-checked with
`jadx --decompilation-mode fallback`, because the default output dropped a `return`
(see section 3).

## 0. Bottom line (read this first)

* **The plugin does not parse the Galaxy Watch3's health records.** For a Watch3 it
  acts as a **relay** between the SAP socket and the Samsung Health app
  (`com.sec.android.app.shealth`). It forwards over the "HealthConnectivity" binder IPC
  (bound service `com.samsung.android.app.shealth.wearable.service.WearableService`,
  `HC/privileged/core/ServiceBinder.java:14,86`).
  The envelope is fully visible as JSON (section 1). The `type` and `body` fields that
  carry the actual health payload are **opaque strings** to the plugin. It copies them
  through without looking inside.
* The earlier guess in `HEALTH.md` is **confirmed, with one correction**: the
  serialization lives in Samsung Health. The package is `com.sec.android.app.shealth`,
  not `com.samsung.android.service.health`.
* The plugin **does** contain a full JSON record parser (`GearDataBaseParser`,
  `SPedoResultRecord`, ...), but only the **legacy Gear S/S2/Fit2/S3 pull-sync** uses
  it. For the Watch3 that path is dead code (section 3). Section 4 documents it anyway,
  because it is the only step-record layout in the APK, and Tizen 5.5 *may* still
  speak it (UNKNOWN).
* One more path is **parsed by the plugin itself and needs no Samsung Health**: the
  "tile viewer" `ActionMessage`. It carries **today's summary**: steps and goal,
  floors, last heart rate, sleep duration, calories, and that day's exercise list
  (section 4.3). Whether a Watch3 emits it is UNKNOWN. (Answered 2026-12-14 from the
  watch's own log: the Watch3's `shealth-service` logs "UNKNOW MESSAGE!! :
  com.samsung.health.REQ_ACTION_MESSAGE" for the phone's tile request and never answers it;
  no Watch Bridge report shows a tile summary. Watch Bridge now sends it only to a watch that
  has not sent the full-sync capability.)
* Net: per-interval step/HR/sleep **history** is **not recoverable from the plugin**.
  It needs a capture of real ch-999 traffic between a Watch3 and a phone running real
  Samsung Health. The envelope, the capability handshake, the compression framing and
  the daily-summary JSON **are** recoverable.

## 1. Framing on channel 999

### 1.1 Text JSON, optionally "COMP"-compressed
Below the SAP layer (decrypted and defragmented), each message is one UTF-8 JSON
document:
* Sending: `sendMsgExternal(new Gson().toJson(wearableRequestData))`. Strings go out
  as `str.getBytes("UTF-8")` (`SP/wearableconnection/WearableSAPDataConnection.java:140,179`).
* For a Watch3 the bytes go out via **`secureSend`**. `isSupportSecureSend()` returns
  `true` for every type except 0/1000/1001/1002/1004 (`SP/util/FunctionUtil.java:110-122`;
  call at `WearableSAPDataConnection.java:222-228`).
* Receiving: `onReceive(int i, byte[] bArr)` -> `SyncManager.incomingMessage`
  (`WearableSAPDataConnection.java:62-68`). That method calls
  `str = new String(bArr, "UTF-8")` unless the payload is compressed
  (`SP/sync/SyncManager.java:60-75`).

There is an **in-payload compression header** (`SP/util/DataCompressor.java`):
```
offset 0  "COMP"                       (4 ASCII bytes)        checkCompress  :250-253
offset 4  u8 versionInfo                                       :277
offset 5  u8 a, offset 6 u8 b  -> headerLen = a*10 + b  (decimal digits as raw bytes!) :281
offset 7  ASCII coding name, length headerLen-7: "gzip" | "zlib"   :285
offset headerLen .. end: compressed stream (GZIPInputStream / java.util.zip.Inflater) :187, 66-72
```
Example: `COMP 01 01 01 "gzip" <gzip>` gives headerLen 11. The zlib branch asserts
`inflate(out) == compressedLength` (`:196-198`), which looks like a Samsung bug and
should not be relied on.

**Who inflates:** the plugin itself decodes "COMP" only for Gear S (type 1002). For
every other device, including the Watch3, it forwards the raw bytes to Samsung Health:
```java
if (wearableType == 1002) { str = this.mDataCompressor.getCompressedMessage(bArr); }
else { ... "[7] Receive compressed data"); MobileConnectionManager.getInstance().sendDataToShealth(bArr); return; }
```
(`SyncManager.java:63-72`). From there they go out over a LocalSocket named
`HEALTH_SERVICE_SOCKET` / `HEALTH_SERVICE_SOCKET_2WAY<md5(nonce)>`
(`HC/privileged/backwardcompatibility/socket/WearableExternalConstants.java:9-10`,
`WearableCommClientSocket.java:109-114`), but **only if `useSocket` is true**
(`SP/mobileconnection/MobileConnectionManager.java:58-87`). Otherwise byte arrays are
silently dropped: the non-socket branch handles only `Intent` (`:121-130`).
**A replacement must inflate "COMP" payloads itself.** This is separate from the SAP
service-message flag 0x10 compression that is already handled below this layer.

### 1.2 One port, many JSON shapes: detection is "try every class"
`SyncManager.parseIncomingMessage` (`SyncManager.java:89-234`) first checks whether
the text is a JSON **object** or **array** (`:94-103`). For an **object** it then
Gson-decodes the *same* string as each of the following classes in turn and acts on
whichever key field is non-null:

| order | class | discriminator field | handler | lines |
|---|---|---|---|---|
| 1 | `WearableMessageHeader` | `message` | `WearableMessageAdapter` -> relay to SHealth | :110-120 |
| 2 | `WearableResponseData` | `responseMessage` | `DataParserAdapter` (legacy records) | :126-135 |
| 3 | `WearableRequestData` | `requestMessage` | barometer / `DataParserAdapter` | :141-160 |
| 4 | `SACapability` | `capability_type` or `message_type` | `CapabilitySyncConnector` | :167-175 |
| 5 | `ActionMessage` | `action_message_type` | `ActionMessageConnector` | :182-187 |
| 6 | `Gear1Message` | `requestMessage`/`responseMessage` | Gear 1 only | :193-201 |

A JSON **array** is decoded as `ArrayList<SADeviceInfo>` (`[{"device_info":[{...}]}]`,
`:216-229`) and forwarded verbatim as a string (`SP/dataparser/GearS2DataParser.java:65`).
Gson's default naming is used everywhere (`new Gson()`), so **JSON keys are the Java
field names exactly as listed here**. None of these models has a `@SerializedName`
annotation.

### 1.3 The WearableMessage envelope (the Watch3 health path)
`SP/wearablemessage/WearableMessageHeader.java:7-17`:
```java
private String body; private String destination_node; @Deprecated private String device;
private String message; private String receiver; private String sender;
private int sequence_num; private String source_node; private String type; private double version;
```
* `message` ∈ `"REQUEST" | "RESPONSE" | "ERROR" | "REQUEST_ONLY"` (v5.x). Legacy
  values are `"com.samsung.tizengear.shealth.REMOTE_REQUEST"` / `..._RESPONSE` (from
  the watch) and `"com.samsung.android.shealth.REMOTE_REQUEST"` / `..._RESPONSE` /
  `..._REMOTE_ERROR` (from the phone)
  (`SP/wearablemessage/WearableConstants.java:57-68`; `HC/object/WearableMessage.java:27-32`).
  The adapter accepts `REMOTE_REQUEST`/`REMOTE_RESPONSE`/`REQUEST`/`RESPONSE`/`ERROR`/
  `com.samsung.android.shealth.ERROR` (`SP/sync/DataAdapterFactory.java:451-462`).
* `sequence_num` must be > 0 (`HC/HealthConnectivityMessage.java:129-131`).
  `REQUEST_ONLY` is sent with 0 (`:67`).
* `version`: the SDK rejects anything below 4.01 (`HC/HealthConnectivityMessage.java:144-146`).
  Known values are 4.01, 5.01, 5.02 and 5.03 (`SP/wearablemessage/WearableMessageManager.java:25-28`).
  For 4.01 the plugin rewrites `REQUEST` to `com.samsung.android.shealth.REMOTE_REQUEST`
  and anything else to `REMOTE_RESPONSE` (`:120-126`).
* `sender`/`receiver`: free strings. Constants in the code are `"shealth"`,
  `"wearable"`, `"wearable_manager"`
  (`HC/privileged/backwardcompatibility/capability/WearableCapabilityConstants.java`),
  plus the URIs `"com.samsung.android.app.shealth.provider"` and
  `"com.samsung.android.app.shealth.wearable.syncmanager"`
  (`WearableConstants.java:69-70`). Which values the watch uses is UNKNOWN.
* `device`: parsed with `Integer.parseInt` and looked up as the health device type
  (`WearableMessageManager.java:73`). For a Watch3 that is **`10050`**
  (`SP/constants/Constants.java` enum `DeviceInformation`:
  `GalaxyWatch3(10050, 10050, "Galaxy Watch3", "Galaxy Watch3", 5800001, 4.51d, 3006)`).
* `type`: `HC/object/WearableMessage.java:34-37` declares `TypeValue { DATA = "DATA";
  MESSAGE = "MESSAGE"; }`. Whether health records use `type:"DATA"` is UNKNOWN (likely).
* `body`: a **String**. The plugin never decodes it. Encoding (plain JSON, base64,
  gzip) is UNKNOWN. In the plugin-to-SHealth capability the plugin advertises
  `"message_compression": true, "message_compression_format": "gzip",
  "message_size": 10000` (`SP/capability/ManagerToShealthCapability.java:75-78`). That
  hints the body may be gzip-compressed or chunked at 10000. The plugin-to-SHealth IPC
  session gzips and base64-encodes whole messages (`HC/privileged/core/ClientSession.java:501,587`;
  `HC/privileged/core/a.java:23,41`), but that happens on the phone's local IPC, not
  on the watch wire.

Relay, watch to SHealth: `WearableMessageAdapter.adaptMessage` -> `sendMessageToSHealth`.
If `isSupportHealthConnectivity()` (Samsung Health versionCode > 5750000 on API>24,
`SP/util/FunctionUtil.java:327-337`), the message goes to
`SessionManager.sendWearableMessage(deviceId, header)` (`WearableMessageManager.java:72-80`).
That calls `HealthConnectivityMessage.requestMessage/responseMessage`, which re-packs
the same fields (`HC/HealthConnectivityMessage.java:41-102`).
Relay, SHealth to watch: `mDeviceMessageListener.onReceived` -> `onReceiveWearableMessage`
(`SP/healthconnectivity/SessionManager.java:170-183`) -> Intent -> `SyncManager.parseSyncIntent`
-> `serializeRequestWearableMessage` -> Gson JSON -> `secureSend` on ch 999
(`SyncManager.java:261-269`; `WearableMessageManager.java:207-245`).
**Note:** on this direction the plugin serializes only `message, sender, receiver,
version, device, sequence_num, type, body`. It drops `source_node`/`destination_node`
(`WearableMessageManager.java:233-242`).
Pairing is by `sequence_num`: a RESPONSE echoes the REQUEST's number
(`WearableMessageManager.java:143`). Timeouts and retries live in Samsung Health
(UNKNOWN).

## 2. Conversation flow (what the plugin shows)

1. **Who connects first:** the phone. It is the SAP consumer:
   `findPeerAgents()` -> `onFindPeerAgentsResponse` -> `requestServiceConnection(peer)`
   (`SP/wearableconnection/HealthSAgent.java:197-212`). The plugin also accepts
   watch-initiated connections (`:275-286`). It *rejects* them if Samsung Health
   versionCode < 25337 (`Constants.SHEALTH_BR_SYNC_VERSION`, `FunctionUtil.isSHealthSyncVersion`
   `:129-132`). Connecting is triggered whenever a "gear-bound" intent is queued
   (`SP/sync/protocolstrategy/HealthServiceMessageActionStrategy.java:340-345`).
   After connecting, the phone sends whatever is queued (`HealthSAgent.sendDataToGear`).
   It sends **no fixed hello**.

   **On a Galaxy Watch3 (R850XXU1DWK2), 2026-12-11:** the watch's health service
   (`SHealthServiceCommon`) opens the connection itself, about 7 s after the link comes up
   (`SAP.cpp: Connect`). Watch Bridge used to open it from the phone as soon as discovery
   finished, which collided with the watch's own attempt on every connect:
   * the watch's attempt failed (`SAPNotiOnServiceCreateConfirm: Connection Failed :
     wStatusCode[7]`, sometimes `[1]`);
   * its error handling reset the health connection (`TerminateServiceConnection: Reset
     Connection`), once or twice;
   * when the watch accepted our connection before that reset, what we sent next couldn't
     be decrypted. The watch's WSM log dumps its history, and the health service gets a
     0-byte payload or "parsing is faild". This happened 4 times on 2026-12-11, losing our
     capability answer or our replies to the watch's sync requests.

   Watch Bridge now leaves it to the watch, as Samsung's phone does. The phone opens it only
   when it has something to send, and within 30 s of a reconnect it first waits for the
   watch's open (`SapService.watchOpensMs`). Samsung's plugin also opens it on a 3/6/12/24 h
   sync timer (`PedometerUtil.setAlarm`); Watch Bridge has no such timer.
2. **Capability exchange** (JSON `SACapability`, `SP/datainfo/SACapability.java:12-44`):
   * Watch asks the manager: if `capability_type` is set and `receiver ==
     "wearable_manager"`, the plugin itself answers `RESPONSE_CAPABILITY`
     (`SP/sync/CapabilitySyncConnector.java:40-41,108-112`). The answer is built by
     `getWdWmCapability` (`:77-105`) and serialized with
     `new GsonBuilder().setVersion(1.2d)`. That emits only `@Since(1.2)` fields;
     `message_type`/`shealth_version` are `@Until(1.0)` and dropped. The result is:
     ```json
     {"capability_type":"com.samsung.shealth.RESPONSE_CAPABILITY",
      "gear_plugin_version":0,"health_version":<SHealth versionCode or -1>,
      "message_feature":"{\"notification\":true,\"storeLink\":true,\"tileViewer\":true}",
      "os":"android","receiver":"wearable","sender":"wearable_manager",
      "status":"installed"|"uninstalled"}
     ```
     (`message_feature` is a JSON *string*; `status` comes from whether
     `com.sec.android.app.shealth` exists, `:96-104`). The plugin also sends this
     unsolicited as `REQUEST_CAPABILITY` after its own package update
     (`HealthServiceMessageActionStrategy.java:126-130`).
   * Watch asks Samsung Health (`receiver` != wearable_manager, e.g.
     `com.samsung.wearable.app.shealth.REQUEST_CAPABILITY`): the plugin rewrites
     `capability_type`/`sender`/`receiver` and forwards the JSON to SHealth via
     `HealthConnectivityCapability.request` (`CapabilitySyncConnector.java:116-173`).
     It answers locally only for SHealth versionCode <= 3899999 (`:60-71`).
   * SHealth to watch: SHealth builds the capability string itself. The plugin relays it
     as `com.samsung.shealth.REQUEST_CAPABILITY`/`RESPONSE_CAPABILITY` (and the
     `com.samsung.android.app.shealth.*` variants for Gear S2)
     (`SessionManager.java:139-169`; `SyncManager.java:272-277`).
     **The content of Samsung Health's capability JSON is not in the plugin (UNKNOWN).**
3. **Health data:** for a Watch3, data flows as WearableMessage REQUEST/RESPONSE
   pairs between the watch and Samsung Health (section 1.3). The plugin has no sync
   request, time range or data-type list for the Watch3. Which side sends the first
   REQUEST, the request `type` strings, paging and "sync complete" all live in the
   `type`/`body` fields: **UNKNOWN**.
4. **Legacy pull-sync (not used for the Watch3, see section 3):** phone sends `WearableRequestData`
   `{"requestMessage":"Gear_SHealth_Sync", "requestCode":<ms>, "startTime":<ms>,
   "version":<d>, "device":"<name>", "deviceType":<int>, "lastReceiveTime":<ms>,
   "pedoTimeSlot":<int>, "sleepTimeSlot":<int>, "period":0}`
   (`WearableSAPDataConnection.java:85-105`; fields `SP/datainfo/WearableRequestHeader.java:8-17`).
   The watch answers `WearableResponseData` with `"responseMessage":"Gear_SHealth_Sync"`
   (section 4.1). It finishes with a request whose `requestMessage` is
   `"com.samsung.android.shealth.GEAR.SYNC_DONE"` (or `...GEAR2.SYNC_DONE`)
   (`SP/dataparser/GearDataBaseParser.java:84-96`). The watch can itself start a sync
   with `"requestMessage":"Gear_Sync_Cmd"` (`SP/dataparser/GearSDataParser.java:103-107`).
   The response header also has `responseCode` (long) and `responseCmd` (String)
   (`SP/datainfo/WearableResponseDataHeader.java:10-14`). There is a `lastChunk`/
   `lastSendTime` in the SHealth-side `JWearableData`
   (`HC/privileged/backwardcompatibility/jdata/JWearableData.java:14-16`), but the
   plugin never sets either field (UNKNOWN chunking).
5. **Tile summary (plugin-parsed):** see section 4.3. Phone to watch:
   `{"action_message_type":"com.samsung.health.REQ_ACTION_MESSAGE",
   "action_message_feature":"tileViewer",
   "data":{"message_info":{"action":"REQUEST_DATA","version":1000}},"timeStamp":0}`
   (`SyncManager.java:298-306`; `HealthServiceMessageActionStrategy.java:132-135`).
   Watch to phone: `action_message_type` = REQ_ACTION_MESSAGE with feature `tileViewer`
   and `data.summary_data[]`. The phone replies
   `{"action_message_type":"com.samsung.health.RES_ACTION_MESSAGE",
   "action_message_feature":"tileViewer","action_message_result":"completed"|"bad_request","timeStamp":0}`
   (`SP/sync/ActionMessageConnector.java:35-69,114-139`). The plugin ignores an
   incoming RES_ACTION_MESSAGE; only REQ is handled (`:35`).

## 3. Which strategy/parser applies to a Galaxy Watch3 (traced)

* **Device type.** `GearTypeFinder.getConnectedGearType()` (re-decompiled with
  `--show-bad-code`, `re/rejadx-util_GearTypeFinder/.../GearTypeFinder.java:100-160`)
  reads `content://com.samsung.android.uhm.framework.appregistry.BaseContentProvider.provider/Device`
  and matches `device_fixed_name` against `DeviceInformation.getModelName()`. For
  `"Galaxy Watch3"` the result is **wearableType 10050**.
* **Strategy.** `HealthServiceMessageActionContext.createStrategy()` **[fallback]**
  loops over `DeviceInformation` and, on a match, does
  `r7.actionStrategy = new HealthServiceMessageGearS3Action(); return`. The default
  jadx output (`SP/sync/protocolstrategy/HealthServiceMessageActionContext.java:20-25`)
  **omits that `return`** and wrongly suggests a fall-through to the default strategy.
  So the Watch3 gets **GearS3Action** (extends GearS2Action extends GearSAction).
* **Legacy sync request: not sent for 10050.** In `HealthSAgent.sendDataToGear` the
  `ACTION_GEAR_REQUEST_SYNC_INTERNAL` branch has `switch(r5) { case 1002 ...; case
  1003/1005/1006 ...; default: goto Lc4 }`, where `Lc4` logs "There is no the matched
  device type" **[fallback]** (`HealthSAgent.java:365-421` in the default output).
  `SendSAPOnSyncWithDelay` has no case for the Watch3's start code 3006 (cases
  3001-3005 only, `MobileConnectionManager.java:159-193`). The periodic alarm also hits
  `default: "No matched device"` (`SP/alarmreceiver/PedometerSyncAlarmReceiver.java:73`).
* **Legacy parser is useless here anyway.** `DataParserFactory` would pick
  `GearSDataParser` for 10050 (`default:` in `SP/dataparser/DataParserFactory.java:133-147`).
  Every `add*Data` in `GearDataBaseParser` is gated on `ShealthProvidersSettingVariables.useSocket`
  (e.g. `:128`). That flag is only set true when Samsung Health's
  `ACTION_GEAR_REQUEST_SYNC` intent carries `EXTRA_CRYPTOGRAPHIC_NONCE`
  (`HealthServiceMessageGearSAction.java:75-90`). The result goes **to Samsung Health**
  as `JWearableData` JSON (`GearDataBaseParser.java:76-79`; `SP/sync/DataCommunicationUtil.java:254-261`).
* **Conclusion:** for a Watch3 the live paths on ch 999 are WearableMessage (relayed),
  SACapability (partly answered locally), ActionMessage (parsed locally) and
  "COMP" blobs (relayed raw). Message protocol: `DeviceInformation.mSupportedProtocolVersion = 4.51`,
  min Samsung Health 5800001 (Constants enum).

## 4. Record layouts that ARE in the plugin

### 4.1 Legacy `WearableResponseData` (Gear S/S2/S3 era; Watch3 use UNKNOWN)
Top-level keys (`SP/datainfo/WearableResponseData.java:6-22` + header):
`device, responseCmd, responseCode, responseMessage, version, coachVarsResult,
coachingEnergyExercise, coachingExerciseResultRecords, coachingProfileRecord2,
coachingProfileRecords, coachingResultRecords, coachingRunningExerciseResult,
goalProfiles, heartRateResult, pedometerProfile, pedometerResetTime,
pedometerResults, sleepResults, stressResults, userProfile, uvProfile, uvResult`.

**Steps:** `"pedometerResults":{"SPedoResult":[ {...}, ... ]}` (`PedometerResult.java:8`).
Each record (`SP/datainfo/SPedoResultRecord.java:20-33`):

| key | Java type | mapped to (SHealth JPedometer, `GearDataBaseParser.java:134-147`) |
|---|---|---|
| `mtimeCreated` | long | `time` |
| `mWalkStepCount` | int | `walkStep` |
| `mRunStepCount` | int | `runStep` |
| `mTotalStepCount` | int | `totalStep` |
| `mDistance` | float | `distance` |
| `mCalory` | float | `calories` |
| `mSpeed` | float | `speed` |
| `mHealthyStep` | int | `healthyStep` |
| `mActiveTime` | long | `activeTime` |
| `devicePKId` | String | `devicePkId` |
| `mCRUD` | int | `crud` |
| `mUpStep` / `mDownStep` | int | `upStep` / `downStep` |
| `mVersionCode` | int | `versionCode` |

The plugin copies the values with no conversion, so units and time base are whatever
Samsung Health expects. **Not stated in the plugin:** the epoch unit of `mtimeCreated`
(ms is likely, because every other plugin timestamp is `System.currentTimeMillis()`
ms), UTC versus local time, the bin width (the request's `pedoTimeSlot` is
presumably the bin size, unit UNKNOWN), distance/calorie units (m and kcal by Samsung
convention, unverified), and whether counts are per-bin deltas or running totals.
`mCRUD` suggests per-bin upsert/delete records (codes UNKNOWN). A daily reset time
comes separately: `"pedometerResetTime":{"mTimeStamp":<long>}` (`PedometerResetTime.java:6`),
and the goal comes as `"pedometerProfile":{"mGoal":int,"mTimeStamp":long}`.

**Heart rate:** `"heartRateResult":{"heartRateResultRecords":[{"mTimeStamp":long,
"mHeartRateResultRecord":int(bpm),"mTagging":String,"mTagIndex":int,"devicePKId":String,
"mCRUD":int,"mTagIcon":int}]}` (`HeartRecord.java:8`, `SHeartRateResultRecord.java:7-13`).

**Sleep:** `"sleepResults":{"sleepResult":[{"mStartTime":long,"mEndTime":long,
"mEfficiency":float,"mRating":int,"mTagging":String,"mTagIndex":int,"devicePKId":String,
"mCRUD":int,"mTagIcon":int,"mJsonVersion":int,
"sleepResultRecord":{"SSleepInfo":[{"mLevel":int,"mTimeStamp":long,"mStartTimeStamp":long,"mEndTimeStamp":long}]}}]}`
(`SleepResults.java:8`, `SleepResult.java:7-17`, `SSleepResultRecord.java:7`, `SSleepInfo.java:5-8`).
Stage samples: if `mJsonVersion==0` use `mTimeStamp` (point samples). If `>=1`, use
`mStartTimeStamp`/`mEndTimeStamp` (intervals) (`GearDataBaseParser.java:198-210`).
The `mLevel` stage codes are UNKNOWN.

**Stress:** `"stressResults":{"stressResultRecords":[{"mStressState":int,"mTimeStamp":long,
"mStressValue":float,"devicePKId":String,"mCRUD":int}]}` (`StressResult.java:8`, `SStressResultRecord.java:7-11`).

**Exercise:** `"coachingResultRecords":{"sCoachingResultRecords":[{"mTimeStamp","mDuration":long,
"mCalorie","mHeartRate","mDistance":double,"mType":int,"mMaxSpeed","mAverageSpeed":float,
"mMaxAltitude","mMinAltitude":double,"mMaxHeartRate":float,"id":long,"mTE":float,
"mRecoveryTime","mFatBurnTime":long,"mFitnessLevel":int,"devicePKId","mCRUD",
"Locations":[...],"heartRateMonitors":[...],"Goals":[...]}]}` (`SCoachingResultRecord.java:8-28`).
The mapping method `addAllResultRecordRecords` was not decompiled
(`GearDataBaseParser.java:390-396`).
Also present: `coachingExerciseResultRecords.sExerciseResultRecords[]{devicePKId,mDistance,mETEmaximalMET,
mETEresourceRecovery,mETEtrainingLoadPeak,mEndTime}`, `userProfile{mActivate,mAge,mBirthday,
mDistanceUnit,mGender(0/1),mHeight,mHeightUnit,mName,mTimeStamp,mWeight,mWeightUnit}`,
and `uvResult.uvResultRecords[]{mTimeStamp,mIndex,devicePKId,mCRUD}`.

### 4.2 SADeviceInfo array
`[{"device_info":[{"device","responseCmd","responseCode","responseMessage","version","message",...}]}]`.
The plugin forwards the whole string to SHealth unparsed (`SyncManager.java:216-229`;
`GearS2DataParser.java:61-66`).

### 4.3 Tile-viewer daily summary (parsed by the plugin; no Samsung Health needed)
`SP/datainfo/ActionMessage.java`:
```
{ "action_message_type":"com.samsung.health.REQ_ACTION_MESSAGE",
  "action_message_feature":"tileViewer", "action_message_result":String, "timeStamp":long,
  "data":{ "message_info":{"action":String,"version":Integer,"result":String},
           "summary_data":[ {
              "id":String, "time":Long, "time_offset":Integer,
              "steps":{"steps":Integer,"goal":Integer},
              "floor":{"floors":Integer,"goal":Integer},
              "hrm_last_value":Integer, "sleep_duration":Long, "sum_calorie":Integer,
              "water":{"water_value":Integer,"goal":Integer},
              "caffeine":{"caffeine_value":Integer,"goal":Integer},
              "units":{"distance_unit":String,"height_unit":String,"weight_unit":String,"temperature_unit":String},
              "exercise_results":[{"id":String,"start_time":Long,"end_time":Long,"time_offset":Integer,
                 "exercise_type":Integer,"calorie":Float,"distance":Float,"count":Integer,"duration":Long}] } ] } }
```
Semantics shown by the consumer (`re/rejadx-summary/.../WearableSummaryActivity.java`,
re-decompiled):
* `summary_data[0].steps.steps` is today's step total (`:276`).
* `sleep_duration` is in **ms** (`/ 3600000` -> hours, `% 3600000 / 60000` -> minutes,
  `:281,296-297`).
* `time` is epoch **ms**. It is checked for "same calendar day as now" in local time
  (`isValidDiskCache`, `SP/plugintracker/WearableSummaryActivity.java:722-729`).
* Exercise `start_time`/`end_time` are epoch **ms UTC**. `time_offset` is an **ms**
  offset that is added to UTC to get the watch-local wall clock
  (`SP/util/WearableViewerUtil.java:216-231`). Duration is shown as
  `(end_time - start_time)/1000` s (`WearableViewerUtil.java:300-306`).
* Distance unit is compared with `"km"` (`SP/plugintracker/data/WearableViewerConstants.java:44`).

This is a **daily snapshot** (total so far today), **not** a time series. It is enough
for one Health Connect `StepsRecord` spanning midnight-to-now, written as a "delta
since last snapshot" by our own bookkeeping. It does not provide minute/hour bins.

## 5. Minimum the phone must do (best evidence; untested)

1. As SAP consumer, open `/system/watch_pedometer` and accept the ch-999 socket. Use
   the SAP reliability "disable" framing (see `docs/services/SAP-REGISTRY.md`).
2. Inflate any payload that starts with `"COMP"` (section 1.1), then parse it as UTF-8
   JSON, trying the shapes in section 1.2.
3. Answer every `SACapability` with `receiver:"wearable_manager"` and
   `capability_type:"com.samsung.shealth.REQUEST_CAPABILITY"` with the
   `RESPONSE_CAPABILITY` JSON in section 2.2.
   `status`/`health_version` probably decide whether the watch syncs to "Samsung
   Health" at all. Sending `"status":"installed"` with a plausible versionCode
   (>= 5800001) is a guess (UNKNOWN effect).
4. **Today's steps (cheapest):** send the `REQ_ACTION_MESSAGE`/`tileViewer`/`REQUEST_DATA`
   JSON (section 2.5). Parse incoming `ActionMessage` `summary_data[0].steps.steps`, then
   reply `RES_ACTION_MESSAGE` `completed`. Whether a Watch3 honours this is UNKNOWN. (Answered
   2026-12-14: it doesn't, see section 0.)
   The Gear Fit2-era viewer (`requestSyncToGearFit2`) is its only sender in the
   plugin (`WearableSummaryActivity.java` `requestSyncToGearFit2()`).
5. **History (steps/HR/sleep/stress/exercise):** these need the Samsung Health side
   of the WearableMessage conversation. We would have to reply to the watch's
   `REQUEST`s with the same `sequence_num` and the right `type`/`body`. **This cannot be
   derived from the plugin.** To get there: log every envelope (`sender, receiver,
   version, type, sequence_num, body`) and capture a real Samsung Health sync. The
   optional next step is to decompile `com.sec.android.app.shealth`
   (`...wearable.service.WearableService` and the `wearable.syncmanager` package).
   Also check whether the watch falls back to the legacy `Gear_Sync_Cmd`/`Gear_SHealth_Sync`
   exchange (section 4.1) when told Samsung Health is absent or old. That is untested
   and would be a way in.

## 6. Dependencies on Samsung Health / Samsung servers

* **Samsung Health app (`com.sec.android.app.shealth`) is the counterpart for all
  Watch3 health records.** The plugin binds to it
  (`HC/privileged/core/ServiceBinder.java:86`), forwards capability and messages to it,
  and forwards "COMP" blobs to its LocalSocket.
  Intents to it are signature-checked (`SP/mobileconnection/IntentDataConnection.java:45-54`).
* The capability the plugin sends to the watch reports whether Samsung Health is installed
  and its version (`CapabilitySyncConnector.java:96-104`). The watch's behaviour depends
  on that (UNKNOWN how much).
* Without Samsung Health the plugin only offers the tile summary (section 4.3) and an
  "install Samsung Health" store notification (`ActionMessageConnector.java:73-112`).
* **No Samsung server or Samsung account appears anywhere on the ch-999 path.** Any
  account or cloud dependency would sit inside Samsung Health, outside this APK.
  Not observed here.

## 7. UNKNOWNs (explicit)

1. The `type` values and `body` encoding/schema of WearableMessages for steps, HR,
   sleep, stress and exercise (the core question), including whether `body` is
   gzip/base64 or chunked at `message_size` 10000. (Answered: SHEALTH-SIDE.md sections 2
   and 4, confirmed on the real watch, FINDINGS §71-72; bodies are base64(gzip), the watch
   log shows "isBodyDecompressNeeded[1]".)
2. Which side sends the first health REQUEST, plus sync triggers, time-range
   parameters, paging/chunk markers, the "sync done" signal, and timeouts. (Answered:
   SHEALTH-SIDE.md section 2.4; the time range is chosen by the watch from the phone's
   `last_sync_time`, SHEALTH-SIDE.md section 2.5.)
3. The content of Samsung Health's own capability JSON sent to the watch, and which
   fields the watch requires before it syncs. (Content: SHEALTH-SIDE.md section 1.2.
   Required fields: partly answered there; steps sync without profile or goal rows.)
4. Whether a Watch3 (Tizen 5.5) still answers the legacy `Gear_SHealth_Sync` request
   or emits `Gear_Sync_Cmd`. The plugin never sends it to type 10050.
5. Whether a Watch3 answers the `tileViewer` `REQUEST_DATA` ActionMessage. (Answered
   2026-12-14: no, see section 0.)
6. For the legacy records: the epoch unit, UTC or local time, `pedoTimeSlot`/`sleepTimeSlot`
   units and the bin width, deltas versus totals, `mCRUD` codes, sleep `mLevel` codes,
   and distance/calorie units.
7. The `COMP` `versionInfo` meaning, and whether the watch uses gzip or zlib.
8. The values the watch puts in `sender`/`receiver`/`source_node`/`destination_node`.
   (Partly answered from the watch log: its sync address is
   `com.samsung.tizengear.app.shealth.wearable.syncmanager`, its sleep feature's
   `com.samsung.tizengear.app.shealth.sleep`.)

## 8. Corrections to `HEALTH.md`

* The Samsung Health package is `com.sec.android.app.shealth`. Its service is
  `com.samsung.android.app.shealth.wearable.service.WearableService`.
* `DEFAULT_SAP_CHANNEL_ID = 4562` exists (`Constants.java:127`), but the socket
  hard-codes 999 (`WearableSAPDataConnection.java:29`) and the service XML says 999.
* The records are Gson JSON with `m`-prefixed field names (section 4.1). They are not
  Parcelables on the wire, and they belong to the legacy path that the Watch3 does not use.
* `shp_mobile_samsung_health_capability_*` is a SharedPreferences key prefix
  (`SP/util/SharedPreferencesHelper.java:16`). It is not a wire field.
