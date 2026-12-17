# SAP service: Location / LBS server (`/system/lbs-server`)

Phone role: **PROVIDER**. The watch (consumer) connects to us. Channel **169**, reliable, rate/priority low/high, version 2 (`docs/services/SAP-REGISTRY.md` line 29).
Implementation: `com.samsung.accessory.saproviders.salbsserver.SALbsServerProviderImpl` (extends `SAAgentV2`), in the Watch3 plugin (`gearnplugin.apk`).

All citations are relative to the jadx output root
`.../scratchpad/re/plugin-src/sources/com/samsung/accessory/saproviders/salbsserver/`. Abbreviations:

| Tag | File |
|---|---|
| `Impl` | `SALbsServerProviderImpl.java` |
| `Model` | `SALbsServerModel.java` (constants) |
| `JDM` | `SALbsServerjSonDataModel.java` (JSON classes and key names) |
| `LIS` | `service/SALbsServerLocationInfoService.java` |
| `NTP` | `service/SALbsServerNtpTimeService.java` |
| `GPP` | `service/SALbsServerGpsPlusDownloadService.java` |
| `HMD` | `service/SALbsServerHereMapDownloadService.java` |
| `FTS` | `service/SALbsServerFileTransferService.java` |
| `EXS` | `service/SALbsServerExerciseInfoService.java` |

Only the **phone** side is decompiled. Watch-side behavior is inferred and marked UNKNOWN.

Despite its name, this service is a multiplexer for eight request types: location tracking, location-settings query, location-settings switch, NTP time, GPS assistance data download, HERE static map, exercise info, and "PDC" (pressure scale factors). For location, only the first two matter. NTP is cheap and useful too.

---

## 1. Service, channel, framing

- Channel: `public static final int LBSSERVER_CHANNEL_ID = 169;` (`Impl:42`).
- Accept: `onServiceConnectionRequested(...) { acceptServiceConnectionRequest(sAPeerAgent); ...}` (`Impl:1293-1294`). Every connection request is accepted with no consent step.
- **Framing: plain UTF-8 JSON text, one object per SAP message, no header, no length prefix.**
  - Send: `lbsServerProviderConnection.send(169, str.getBytes());` (`Impl:1098`). This is plain `send()`, not `secureSend()`, and the default charset is UTF-8 on Android.
  - Receive: `SALbsServerProviderImpl.this.onDataAvailableonChannel(new String(bArr));` (`Impl:1262`).
- The JSON is compact (`toJSON().toString()`), and Android's `org.json` keeps insertion order. Key order is presumably irrelevant to the watch (UNKNOWN).
- **Dispatch is by substring** of the raw text, not by parsing `msgId` first: `if (str.contains(SALbsServerModel.LOC_REQ_MSGID)) ...` and so on, in the order loc, gps-plus, loc-setting, exercise, switch, here-map, ntp, pdc (`Impl:1120-1234`). Unknown messages are silently ignored.
- Single watch: only the most recent socket is used for sending. `connectedPeerId` is a static string set to `(int)(System.currentTimeMillis() & 255)` (`Impl:1396-1397`, `Impl:1087-1098`).

### 1.1 Connection lifecycle

- **On connect** (`Impl:1374-1429`): the handler thread is started and `initLbsServerProvider()` runs `checkPreCondition("gps")` and `checkPreCondition("network")` (`Impl:599-610`). This **sends two unsolicited status `lbs-tracking-location-rsp` messages**, one per method (§2.2.1).
- **On `onServiceConnectionLost`**: `removeCurrentService` calls `removeLocation(1)` and `removeLocation(2)`, which stops all tracking (`Impl:1343-1349`). A self-stop is scheduled 60 s later: `message.what = 70; ... sendMessageDelayed(message, 60000L)` (`Impl:1278-1280`). Reconnecting cancels it (`Impl:1413-1416`).
- **On `onError`**: the same `removeCurrentService("onError")`, and the socket is forgotten (`Impl:1248-1255`).
- **Direct boot**: before the user unlocks the phone, connection events are ignored, so nothing works (`Impl:1376-1378`, `Impl:1269-1272`).

---

## 2. Messages

Every message carries `"msgId"` (`JDM:69`, key `MSG_ID = "msgId"`). Integer enums come from `Model`.

### 2.1 `lbs-tracking-location-req` (watch to phone)

`Model:144` `LOC_REQ_MSGID`. Parsed by `LocReq.fromJSON` (`JDM:169-195`).

| Key | Type | Req? | Meaning |
|---|---|---|---|
| `msgId` | string | yes | `"lbs-tracking-location-req"` |
| `method` | int | yes | `1` GPS (`LOC_REQ_METHOD_GPS`), `2` WPS/network (`LOC_REQ_METHOD_WPS`) (`Model:142-143`) |
| `cmd` | int | yes | `1` START, `2` STOP, `3` CHANGE_INTERVAL, `4` CHANGE_BATCHING_INTERVAL (`Model:136-139`) |
| `interval` | int s | no | Default 5 for GPS, 20 for WPS: `if (!jSONObject.has("interval")) { if (i == 1) this.mInterval = 5; else if (i == 2) this.mInterval = 20; }` (`JDM:177-183`, `Model:141,145`) |
| `batchingInterval` | int s | no | Default 0, meaning no batching (`JDM:187-191`, `Model:140`) |

`cmd` is read last: `this.mCmd = jSONObject.getInt("cmd");` (`JDM:192`).

Handling (`Impl:683-742`, `LIS:266-398`):

- **START (1)**:
  - Runtime permission check. On API 23+ the phone checks `ACCESS_FINE_LOCATION` for GPS (`LIS:271`) and `ACCESS_COARSE_LOCATION` for WPS (`LIS:334`). If the permission is missing it logs `"GPS Location is not permitted"` and returns **without sending anything** (`LIS:299-302`).
  - If that method is already running, the request is ignored (returns -1, `LIS:272-275`).
  - Otherwise `checkPreCondition(...)` runs, which **sends a status rsp**, then the platform `LocationManager` is used:
    - GPS: `this.locationManager.requestLocationUpdates("gps", i2 * 1003, 0.0f, this.gpsLocationListener, (Looper) null);` (`LIS:280`). The factor 1003 is not a typo on our side.
    - WPS: `this.locationManager.requestLocationUpdates("network", i2 * 1000, 0.0f, this.wpsLocationListener, (Looper) null);` (`LIS:343`, where `XDB_NETWORK_TABLE = "network"` in `com/accessorydm/interfaces/XDBInterface.java:208`).
    - Updates are requested even if the provider is disabled. `checkPreCondition` returns -1 only when the provider is *missing* (`LIS:145-165`, `LIS:199-207`).
  - If `batchingInterval > 0`, a `java.util.Timer` flushes the batch every `batchingInterval` s, **starting immediately** (delay 0): `this.mGpsTimer.schedule(gpsbatchingtimertask, 0L, this.mGpsBatchingInterval * 1000);` (`LIS:286-291`).
- **STOP (2)**: `removeLocation(method)`, which removes updates and flushes any pending batch first (`Impl:706-709`, `LIS:231-264`). No ack is sent.
- **CHANGE_INTERVAL (3)**: only if that method is running. The phone removes and re-requests updates with the new `interval`, keeping the batching interval (`Impl:726-741`). This re-sends a status rsp via `checkPreCondition`.
- **CHANGE_BATCHING_INTERVAL (4)**: only if GPS or WPS is running. The current batch is flushed and the timer rescheduled, and a value of `0` disables batching (`Impl:712-722`, `LIS:400-461`).

GPS and WPS are tracked independently and can run at the same time (`LIS:46-53`).

### 2.2 `lbs-tracking-location-rsp` (phone to watch)

`Model:154` `LOC_RSP_MSGID`. There are three shapes.

**(a) Single fix.** Sent from `onLocationChanged` when not batching (`LIS:681-689`, `LIS:712-720`), then `Impl:270-273`:

```java
locRsp2 = new SALbsServerjSonDataModel.LocRsp(1, i3, i2, location.getTime(), location.getLatitude(), location.getLongitude(), location.getAltitude(), location.getSpeed(), location.getBearing(), location.getAccuracy(), -1.0d);
```

Serialized by `LocRsp.toJSON` (`JDM:261-274`):

| Key | Type | Value / source |
|---|---|---|
| `msgId` | string | `"lbs-tracking-location-rsp"` |
| `result` | int | `1` OK (`LOC_RSP_RESULT_OK`, `Model:161`) |
| `reason` | int | `0` NO_PROBLEM |
| `method` | int | `1` GPS, `2` WPS (`Model:152-153`) |
| `timestamp` | long | `Location.getTime()`, UTC ms since epoch |
| `latitude` | double | degrees |
| `longitude` | double | degrees |
| `altitude` | double | `getAltitude()`, m (0.0 if none) |
| `speed` | double | `getSpeed()`, m/s (float widened; 0.0 if none) |
| `bearing` | double | `getBearing()`, degrees (0.0 if none) |
| `h_accuracy` | double | `getAccuracy()`, m |
| `v_accuracy` | double | always `-1.0` |

Key strings: `ALTITUDE = "altitude"`, `SPEED = "speed"`, `BEARING = "bearing"`, `H_ACCURACY = "h_accuracy"`, `V_ACCURACY = "v_accuracy"` (`JDM:22,79,33,52,89`). The model's "unknown" defaults are `LOC_RSP_SPEED = -1.0`, `LOC_RSP_BEARING = -1.0`, `LOC_RSP_H_ACCURACY = -1.0` (`Model:147-148,162`), but the real code passes the raw `Location` getters. No `provider` string is sent; `method` takes its place.

Example:

```json
{"msgId":"lbs-tracking-location-rsp","result":1,"reason":0,"method":1,"timestamp":1763800000000,"latitude":52.37,"longitude":4.89,"altitude":12.0,"speed":0.0,"bearing":0.0,"h_accuracy":8.5,"v_accuracy":-1.0}
```

**(a') Status / error, same shape.** `Impl:274-275`:

```java
locRsp2 = new SALbsServerjSonDataModel.LocRsp(2, i3, i2, 0L, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, -1.0d);
```

This gives `result: 2` (NOK), `reason: <code>`, `method: 1|2`, all numbers 0, and `v_accuracy: -1`. It comes from `checkPreCondition` (`LIS:142-229`):

| reason | Constant (`Model:155-159`) | When |
|---|---|---|
| 2 | `LOCATION_SERVICE_DISABLED` | Provider exists but `isProviderEnabled()` is false |
| 3 | `LOCATION_SERVICE_ENABLED` | Provider enabled. This is a status notice that still carries `result: 2`. |
| 4 | `LOCATION_NO_SERVICE` | `getAllProviders()` is null or lacks `"gps"` / `"network"` |
| 1 | `TIME_OUT` | Defined, but never produced by this code |

**These are sent on every SAP connect (once for each method) and on every START or CHANGE_INTERVAL.** So after a START the watch typically receives `{result:2, reason:3, method:1}` first and then fixes with `result:1`. How the watch interprets `reason:3` is UNKNOWN. Samsung always sends it, so we should too. (Answered 2026-12-14 from the real Watch3's log, firmware R850XXU1DWK2, `lbs-server` with its consumer plugin, VERIFIED: `result:2, reason:3` is read as `CONSUMER_ERR_LOCATION_SETTING_ON` and logged "Provider device's GPS setting is turned on" (or WPS for method 2); `reason:2` becomes `CONSUMER_ERR_LOCATION_SETTING_OFF`, "... setting is turned off".)

**(b) Batch.** `flushLocationInfo` (`LIS:622-653`), then `Impl:288-302`, `LocRsp.batchingToJSON` (`JDM:282-294`):

```json
{"msgId":"lbs-tracking-location-rsp","result":1,"reason":0,"method":3,
 "locationInfo":[{"method":1,"timestamp":...,"latitude":...,"longitude":...,"altitude":...,"speed":...,"bearing":...,"h_accuracy":...,"v_accuracy":-1.0}, ...]}
```

- `method: 3` = `LOC_RSP_METHOD_BATCHING` (`Model:151`). Each entry carries its own `method` (`JDM:394-406`, `LIS:692`, `LIS:723`).
- `reason` is 0 if the provider is enabled and 2 otherwise (`LIS:630-634`). `result` is 1 if `reason == 0` and 2 otherwise (`Impl:290-298`).
- The array may be empty, since the first flush fires immediately.

### 2.3 `lbs-location-setting-check-req` / `-rsp`

- Request: `{"msgId":"lbs-location-setting-check-req"}` (`Model:130`, `JDM:516`). It has no other fields.
- Response (`Impl:781-795`, `Impl:387`, `JDM:543-545`):

```json
{"msgId":"lbs-location-setting-check-rsp","gpsSettings":2,"wpsSettings":1}
```

- `gpsSettings` is `isProviderEnabled("gps")`, and `wpsSettings` is `isProviderEnabled("network")`. In both, `1` = DISABLED and `2` = ENABLED (`Model:131-135`).

### 2.4 `lbs-switch-location-setting-req` / `-rsp`

- Request: `{"msgId":"lbs-switch-location-setting-req","method":N}`. N is `1` LOCATION_OFF, `2` HIGH_ACCURACY, `3` BATTERY_SAVING, `4` GPS_ONLY (`Model:185-189`, `JDM:983-992`).
- Samsung writes `Settings.Secure "location_mode"`, and **only on Samsung phones**: `if (MANUFACTURER.equalsIgnoreCase("samsung")) ... else return 3` (`LIS:539-617`, partly decompiled).
- Response: `{"msgId":"lbs-switch-location-setting-rsp","result":R}`. R is `1` DONE, `2` FAILURE, `3` NOTSUPPORTED (`Model:190-193`, `Impl:435`, `JDM:1015-1016`).
- **A third-party app cannot write secure settings, so always answer `result: 3`.** This matches what Samsung's own code returns on non-Samsung phones.

### 2.5 `lbs-ntp-time-req` / `-rsp`

- Request: `{"msgId":"lbs-ntp-time-req","method":1,"timeout":T}` (`JDM:1179-1190`). Method `1` = NTP (`Model:166`). T is the timeout in **ms**: it is used directly in `postDelayed(this.mNtpTimeoutTask, r0.getTimeout())` (`Impl:515`), default `NTP_REQ_DEFAULT_TIMEOUT = 3000` (`Model:165`). Only one request at a time is handled (`Impl:507-512`).
- The phone queries `"2.android.pool.ntp.org"` (`Impl:1029`) with a hand-rolled SNTP client (`NTP:73-85`): `mNtpTime = j2 + (((t2 - t1) + (t3 - j2)) / 2)`, giving UTC ms. `uncertainty` is the wall time the query took, in ms (`Impl:1044`).
- Success: `{"msgId":"lbs-ntp-time-rsp","result":1,"reason":1,"method":1,"ntptime":<ms>,"uncertainty":<ms>}` (`Impl:530`, `JDM:1225-1230`).
- Failure or timeout: `{"result":2,"reason":2|3,"method":1,"ntptime":-1,"uncertainty":-1}`, where reason 3 means no network (`Impl:542-543`, `Model:170-174`).

### 2.6 Other request types (not needed for location)

| msgId (req, rsp) | Purpose | Samsung / third-party dependency |
|---|---|---|
| `lbs-gps-plus-req` / `-rsp` (`Model:109,112`) | Download GNSS assistance data and push it to the watch as `gpsPlus.dat` through **SAP file transfer** (`Impl:370-373`, `FTS:85-98`). Request `{method, timeout(s)}` (`JDM:432-444`, `Impl:323`). Response `{method, reason, result}` (`JDM:478-481`). | Vendor servers (`GPP:31-54`): QCT `http://xtra{1,2,3}.gpsonextra.net/xtra2.bin`, BRCM `http://gllto{1,2}.glpals.com/4day/v5/latest/lto2.dat`, LSI (method 3) `http://1.ssiloc.com/p2/22F3`. Needs our `/system/filetransfer` implementation. |
| `lbs-here-map-req` / `-rsp` | Static map image `map.jpg` pushed by file transfer (`Impl:492-495`) | HERE API `https://image.maps.api.here.com/mia/1.6/mapview` (`HMD:16`). The watch supplies `appId` and `appCode` (`JDM:1079-1087`). This API is probably retired (UNKNOWN). |
| `lbs-exercise-info-req` / `-rsp` (`Model:58,81`) | Phone-side GPS exercise tracking: start/stop/pause/... (`Model:31-41`), with a large stats array (`JDM:928-957`) | Bundled Samsung library `com.samsung.exercise.wearable.LocationMonitor` (`EXS:14-16`) |
| `lbs-pdc-info-req` / `-rsp` | Pressure "scale factors" SF1..SF20 during exercise (`JDM:1331-1335`), refreshed every 150 s (`Impl:224`) | Exercise service |

---

## 3. Flow summary

1. The watch opens `/system/lbs-server`. The phone accepts and immediately sends two status rsps: `{result:2, reason:2|3|4, method:1}` and the same for `method:2`.
2. Optionally, the watch sends `lbs-location-setting-check-req` and the phone answers with gps/wps enabled flags.
3. The watch sends `{cmd:1, method:1|2, interval, batchingInterval?}`. The phone sends a status rsp, then **continuous updates**: one `result:1` rsp per platform `onLocationChanged`, roughly every `interval` s with minDistance 0, or batched arrays every `batchingInterval` s.
4. The watch sends `cmd:3` / `cmd:4` to retune and `cmd:2` to stop. There is no ack, though a stop flushes any batch.
5. On SAP link loss, all tracking stops.

There is **no one-shot "get fix" request**. A one-shot is START followed by STOP once the watch has a fix (watch-side behavior UNKNOWN). There is **no permission or consent exchange over SAP**. If the phone lacks the permission it stays silent apart from the status messages.

How often and when the watch starts tracking: answered 2026-12-14 from the real Watch3's log (firmware R850XXU1DWK2, `lbs-server`, tags `LBS_SERVER_COMPANION` / `LBS_CONSUMER_PLUGIN`, 2026-12-10 to 12-14, VERIFIED). On **every** SAP connection to the phone, about 2 s after the host manager connects, `lbs-server` takes one position on its own ("START COMPANION-GPS from [lbs-server/self updating]"): it sends `{"msgId": "lbs-tracking-location-req","cmd":1, "method":1, "interval":1, "batchingInterval":0}`, then the same with `"method":2, "interval":1` (no `batchingInterval`), and stops both (`cmd:2`) as soon as it has a fix or gives up, typically 5 to 20 s later (it arms a 31 s alarm). Every one of the 11 starts in the logs was this self-update; none came from a watch app. Tracking for apps (maps, exercise) presumably goes the same way when an app asks, but was not seen.

---

## 4. Implementing it in a third-party Android app

1. Register `/system/lbs-server` as provider (channel 169, reliable, version 2) and accept the connection. Exchange UTF-8 JSON over `send(169, …)`.
2. Use the **platform `LocationManager`** with no Play Services:
   - method 1: `GPS_PROVIDER`.
   - method 2: `NETWORK_PROVIDER` if it is in `getAllProviders()`. Otherwise, on API 31+, `FUSED_PROVIDER`, which is the platform fused provider and not GMS. If neither exists, send status reason 4 as Samsung does.
   - Use `requestLocationUpdates(provider, interval*1000, 0f, listener, looper)`, or the API 31+ `LocationRequest` overload.
3. Map each fix to the 12-key JSON in §2.2(a) and keep `v_accuracy = -1.0` for fidelity. Sending `getVerticalAccuracyMeters()` would be possible, but the watch's use of it is UNKNOWN.
4. Implement the status rsps exactly as `checkPreCondition` does (on connect, START and CHANGE_INTERVAL), and implement batching with a timer that fires immediately and then every `batchingInterval` s.
5. Android 17 constraints (our requirements, not from Samsung code):
   - Permissions: `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`, and `ACCESS_BACKGROUND_LOCATION`, because the watch can start tracking while our UI is not visible.
   - Run tracking inside a foreground service with `foregroundServiceType="location"` (plus `FOREGROUND_SERVICE_LOCATION`). Our CompanionDeviceManager association should allow starting it from the background (to be verified on Android 17).
   - Show a notification while tracking is active.
   - Add a user toggle "share phone location with watch". (Watch Bridge: the toggle is opt-in, off by default; with it off the connect-time and settings-check statuses report 2 (disabled), and a START is ignored silently (`LocationBridge.permitted()`, `WatchRouter`).)
6. Settings check: `isProviderEnabled("gps")` / `isProviderEnabled("network")` gives 1 or 2. If `NETWORK_PROVIDER` is missing, report `isLocationEnabled()` for WPS.
7. Switch: always respond `result: 3`. Optionally open `Settings.ACTION_LOCATION_SOURCE_SETTINGS` on the phone.
8. NTP: a ~40-line SNTP client over `DatagramSocket` UDP/123, or simply answer with `System.currentTimeMillis()`. We cannot read `SystemClock.currentNetworkTimeClock()` without privileges (API 33+ needs `NETWORK_TIME` / system access).

## 5. Minimum useful set

- `lbs-tracking-location-req` START/STOP/CHANGE_INTERVAL for methods 1 and 2, with single-fix `lbs-tracking-location-rsp` and status rsps on connect and start.
- `lbs-location-setting-check-req` / `-rsp`.
- Cheap extras: `lbs-switch-location-setting-rsp` with result 3, `lbs-ntp-time-rsp`, and batching (`cmd:4`, `method:3`).
- `lbs-gps-plus-req` (implemented 2026-12-10, `GpsPlus.java`): download the vendor file, answer
  `{"msgId":"lbs-gps-plus-rsp","method":M,"reason":R,"result":1|2}` (Samsung's key order), then send
  `gpsPlus.dat` by file transfer on `/system/lbs-server`. Differences from Samsung: HTTPS instead of
  HTTP, with Qualcomm's `xtrapathN.izatcloud.net` for the HTTP-only `xtraN.gpsonextra.net`, which serve
  the same files (REMOTE-SERVICES.md), the file is reused for 6 hours (the watch asks on many connects), and
  one download at a time. The file is offered 500 ms after the answer: the watch accepts it only
  after handling the answer (FINDINGS §72). The servers are Samsung's Watch3-plugin set: Broadcom **v5** LTO, since
  the Watch3 plugin is `gearnplugin` (other plugins fetch v4).
- Skip: here-map (dead API), exercise and PDC (Samsung library).

## 6. Security, privacy and dependencies

- The phone's precise location goes to whatever is on the authenticated SAP link. Only serve the bonded watch, gate this behind an explicit user opt-in, and show the foreground notification while tracking.
- There is no rate limit in Samsung's code. Clamp `interval` to at least 1 s (and at least 5 s for WPS) and cap `batchingInterval`.
- Samsung dependencies for the core location path: **none.** It uses only `android.location.LocationManager`. Samsung-only pieces are the switch-setting (manufacturer check plus a secure-settings write), the exercise and PDC features (`com.samsung.exercise.wearable`), and the HERE and vendor assistance URLs.

## 7. UNKNOWNs

- ~~When the watch starts and stops tracking, and its typical `interval` / `batchingInterval` values.~~ Answered 2026-12-14 (§3): on each connection, a one-shot self-update with `interval` 1 and `batchingInterval` 0 (GPS) and `interval` 1 (WPS), stopped after the first fix. App-driven tracking not seen.
- How the watch treats `result:2, reason:3` ("enabled" status sent as NOK), and whether it needs the connect-time status messages. (First half answered 2026-12-14: it means "the phone's location setting is on" to the watch, §2.2. Whether it needs them is still UNKNOWN.)
- Whether the watch tolerates `speed` / `bearing` = 0.0 for "unknown" (Samsung sends raw getters) versus -1.0 (the model default).
- ~~Which `gps-plus` method the Watch3 requests.~~ Answered: `{"msgId": "lbs-gps-plus-req", "method":2}` (Broadcom), with no `timeout` (so 60 s). A Galaxy Watch3 sent it 38 times on 2026-12-10 between 09:25 and 15:33, mostly right after opening `/system/lbs-server`, then stopped asking. The watch's own log explains it: its Broadcom GPS plugin (`gps_plugin_brcm.c`) recorded a fresh LTO download at 15:38 that day (`nLTO_LastDownloadTime`; probably over its own Wi-Fi, as the phone's proxy was refusing connections then) and afterwards logs `LTO data valid for One day. Not allowing forceful injeciton` [sic]. So the watch asks the phone only while its LTO data is missing or older than a day. Its GPS
daemon can also fetch the file itself: `/etc/gps-manager/brcm/gpsd.xml` has `HttpSyncLto="true"`,
`LtoDir="/opt/gnss/data/"`, `LtoFileName="lto2.dat"`, `LbsSyncLtoThresholdDays="1"` and
`LbsServer="BCMLS2.glpals.com"` (`/opt/gnss` is not readable over sdb), which is the likely source of
the 15:38 download over the watch's Wi-Fi.
- ~~Whether any watch app uses `lbs-ntp-time-req` in practice.~~ Answered 2026-12-14 (real Watch3 log, VERIFIED): yes, `lbs-server` sends `{"msgId": "lbs-ntp-time-req","method":1,"timeout":10000}` (a 10 s timeout, not Samsung's 3 s default), seen several times in the logs (two requests a few seconds apart). Which watch component asks for it is not in the log.
- The exact JSON of `lbs-exercise-info-req`: its `toJSON` writes `"msgId", 7` (an int, `JDM:619`), while `fromJSON` expects a string. Exercise is out of scope.
