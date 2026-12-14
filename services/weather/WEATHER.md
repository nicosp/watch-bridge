# SAP service: Weather (`/system/weather2`)

Phone role: **PROVIDER**. Channel **109**, reliable. Service version 1.
Implementation: `com.samsung.accessory.saweather.SAWeatherAgent` (extends `SAAgentV2`).

All citations are relative to the jadx output root
`.../scratchpad/re/plugin-src/sources/`. Abbreviations:

| Tag | File |
|---|---|
| `Agent` | `com/samsung/accessory/saweather/SAWeatherAgent.java` |
| `Sock` | `com/samsung/accessory/saweather/SAWeatherSocket.java` |
| `Trans` | `com/samsung/accessory/saweather/transport/SAWeatherTransport.java` |
| `SockMgr` | `com/samsung/accessory/saweather/connection/SAWeatherSocketManager.java` |
| `Cmd` | `com/samsung/accessory/saweather/network/entity/SAWeatherCommandGSon.java` |
| `Req` | `com/samsung/accessory/saweather/network/entity/SAWeatherRequestGson.java` |
| `Mapper` | `com/samsung/accessory/saweather/network/mapper/SAWeatherJSonMapper.java` |
| `Rcv` | `com/samsung/accessory/saweather/SAWeatherReceiver.java` |
| `Pub` | `com/samsung/android/weather/gear/provider/content/publish/WXGByteArrayPublisher.java` |
| `Conv` | `com/samsung/android/weather/gear/provider/content/publish/converter/jsonobj/WXGJsonConverter.java` |
| `F/xxx` | `com/samsung/android/weather/gear/provider/content/publish/converter/jsonobj/filter/WXG<xxx>JsonFilter.java` (Location, Daily, Hourly, Index, Current, Setting) |
| `Key` | `.../converter/jsonobj/filter/WXGJsonFilterKey.java` |
| `Inj` | `com/samsung/android/weather/gear/provider/WXGInjectionImpl.java` |
| `Act` | `com/samsung/android/weather/ui/common/content/action/WXConsumerAction.java` |
| `Utils` | `com/samsung/android/weather/gear/provider/util/WXGUtils.java` |
| `Time` | `com/samsung/android/weather/domain/entity/location/WXTime.java` |

The decompiled code for the plugin's `com.samsung.accessory.saweather.*` and `WXG*` classes covers only the **phone** side. The watch (Tizen) side is not available, so anything about how the watch parses or renders the data is inferred. Those points are marked UNKNOWN.

Watch side (added 2026-12-14): the Watch3 firmware R850XXU1DWK2 parses this channel in `com.samsung.weather/bin/weather-consumer` (`SAPMessageParser` in `SamsungAppcessoryProtocol`, JSON via json-glib), and its own log over sdb shows the parse of Watch Bridge's data. Points answered from it say so in place and in §7.

---

## 1. Payload framing

- The payload is **plain JSON text** (no prefix, header byte or length field), passed to `SASocket.send(109, bytes)`.
  - Outgoing: `SAWeatherSocketManager.get().send(jsonObject.toString(3).getBytes());` (Trans:25). `toString(3)` means the JSON is **pretty-printed with a 3-space indent** (`SPACE_INDENT = 3`, Key:133). The watch presumably does not care about whitespace (UNKNOWN, but any JSON parser accepts it).
  - Acks are sent compact: `ackToJson(timeStamp).toString().getBytes()` (Trans:35).
  - `getBytes()` with no charset is UTF-8 on Android.
  - Send loop: `it.next().send(109, data);` (SockMgr:57).
- **Not encrypted at this layer.** The plugin uses `send()`, not `secureSend()`: `super.send(channelId, data);` (Sock:27). `secureSend` appears nowhere in `saweather/` or `android/weather/`.
- Incoming: `String str = new String(arg0);` then Gson into `SAWeatherCommandGSon` (Sock:32, 36; Mapper:13).
- There is **no "msgId"-style type key.** The phone tells messages apart by structure:
  - Watch→phone requests carry an object `WEATHER_REQUEST` whose int flags (value `1`) select the action (Mapper:17-36).
  - Phone→watch data messages have top-level `SETTING_INFO` / `WEATHER_INFO`.
  - Error messages have `ERROR_STATE`.
  - Acks have only `WEATHER_ACK_SEQ`.
- **Sequence/ack key:** `WEATHER_ACK_SEQ` (a long). A Watch3 (R850XXU1DWK2) sends it as a JSON string, `"WEATHER_ACK_SEQ": "1797010893"`; Gson reads that into the long, so the echo is a number. Every phone data/error message gets `WEATHER_ACK_SEQ = System.currentTimeMillis()` (Trans:24, 78-81). Every watch request is acked by echoing the watch's `WEATHER_ACK_SEQ` (Sock:43, Trans:50-53).
- Ultra power saving mode on the phone suppresses all sends: `if (SAWeatherPreferences.isUltraPowerSavingMode()) { ... return; }` (SockMgr:46-48). This is not relevant to us.

## 2. Messages

### 2.1 Watch → Phone: request (`SAWeatherCommandGSon`)

```json
{ "REVISION": <int>, "WEATHER_ACK_SEQ": <long>, "WEATHER_REQUEST": { "<FLAG>": 1 } }
```

Fields (Cmd:5-7): `int REVISION; long WEATHER_ACK_SEQ; SAWeatherRequestGson WEATHER_REQUEST;`
- `REVISION` is parsed but never read anywhere in the phone code. (Answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 and its log, VERIFIED: a Watch3 always sends `"REVISION":1`; the request also carries `"PP_VERSION":2` and a fixed `"CP_LIST":["Accuweather","TWC","WeatherNews","cmaweather","Kweather","WCN","HUA"]` inside `WEATHER_REQUEST`, from one format string in `weather-consumer`. Neither changes what the phone must send.)
- `WEATHER_REQUEST` flags are all `int` (Req:5-10). Mapper:19-35 checks them in this priority order; the first one equal to `1` wins:

| Flag (`== 1`) | Internal action string (Act) | Phone behaviour | What we must do |
|---|---|---|---|
| `SHOW_SETTING_ON_DEVICE` | `gear_provider_gear_request_launch_search` (SEARCH) | Opens the city search/settings UI on the phone (`WXGSearchConsumer`) | Optional: open our own location settings |
| `REMOVE_NOTIFICATION_ON_DEVICE` | `gear_provider_gear_request_remove_notification` | Sends intent `com.samsung.android.weather.intent.action.REMOVED_NOTIFICATION_FROM_GEAR` to the weather daemon (`WXGNotificationConsumer`) | Ignore |
| `SHOW_ON_PHONE` | `gear_provider_gear_request_launch_detail` (DETAIL) | Opens the phone weather app detail for `"cityId:current"` (`WXGDetailConsumer`) | Optional: open our weather UI |
| `ADD_CURRENT_CITY` | `gear_provider_gear_request_current_location` | Sets privacy agreement, saves the current location, then **publishes full data** (`publish(1)`) or **error** (`publishError(1)`) (`WXGCurrentLocationConsumer`) | Enable current location, then send data (2.2) or error (2.3) |
| `UPDATED_BY_GEAR` | `gear_provider_gear_request_refresh` (REFRESH) | Triggers a network refresh of the weather. The data is pushed later, when the refresh completes (`WXGRefreshConsumer`) | Refresh, then send data (2.2) |
| `FETCH_REQ` | `gear_provider_gear_request_fetch` (FETCH) | **Publishes the cached data immediately** (`WXGDataSyncConsumer.accept → publish(1)`) | Send data (2.2) |

Action→consumer registration is at Inj:271-283, for example: `wXActionManager.register(WXConsumerAction.GearProvider.GearRequest.FETCH, new WXGDataSyncConsumer(this.mContext));` (Inj:280).

If no flag is `1`, or `WEATHER_REQUEST` is missing (for example the watch's own ack), `getAction` returns `""` and the phone **does nothing and sends no ack** (Sock:38-40).

### 2.2 Phone → Watch: ack

```json
{"WEATHER_ACK_SEQ": <the watch's WEATHER_ACK_SEQ>}
```

The phone sends this right after dispatching any recognised request: `this.mAgent.sendMessage(action); this.mAgent.sendAck(gSon.getWEATHER_ACK_SEQ());` (Sock:42-43). The action runs asynchronously on a Handler/Rx thread, so **the ack usually goes out before the data**.

### 2.3 Phone → Watch: weather data (the main message)

This is built by `WXGJsonConverter.produce` (Conv:48-73):

```json
{
  "SETTING_INFO": { ...settings, see 2.3.1... },
  "WEATHER_INFO": [ {city 0}, {city 1}, ... ],
  "WEATHER_ACK_SEQ": <phone System.currentTimeMillis()>
}
```

- `SETTING_INFO` is always present (Conv:64).
- `WEATHER_INFO` is **omitted** when the notification-state pref equals 2 (REMOVE): `if (WXGNotiManager.getType(this.mContext) != 2) { jSONObject.put(..WEATHER_INFO, jSONArray); }` (Conv:65-67). This is a phone-internal quirk. **Always include it.**
- City order is the list order from `WXUForecast.get().getInfos()` (Pub:53). Each city also carries `CITY_ORDER_NUMBER`. When the UI mode is "current only", only the current-location city is sent (Pub:76-89).
- Each city object is the merged output of five filters, applied in order Location → Daily → Hourly → Index → Current (Conv:54).
- `-999` / `"-999"` / `999` are sentinels for "no data": `JSON_ERROR_STATE_INTEGER = -999`, `JSON_ERROR_STATE_STRING = "-999"` (Key:105-106). `999` is the internal "missing temperature" value (Utils:12-13).

#### 2.3.1 `SETTING_INFO` object (F/Setting:29-71)

| Key | Type | Value / meaning |
|---|---|---|
| `SETTING_TEMP_SCALE` | int | **Temperature unit: 1 = Celsius, 0 = Fahrenheit** (`WXTempUnit.CENTIGRADE = 1; FAHRENHEIT = 0`, `domain/content/type/setting/WXTempUnit.java:9-10`) |
| `SETTING_AUTO_REFRESH_TIME` | int | Auto-refresh interval setting. The units/enum are UNKNOWN (DB column `int autoRefreshTime`) |
| `SETTING_AUTO_REF_NEXT_TIME` | long | Next auto-refresh time, epoch ms (set from `calendar.getTimeInMillis()`, `persistence/source/local/room/entities/WXSettingRoomEntity.java:47`) |
| `SETTING_AUTO_SCROLL` | int | Always `0` (F/Setting:36) |
| `SETTING_REFRESH_ENTERIN` | int | Refresh-on-opening flag (0/1). **The key really is spelled `SETTING_REFRESH_ENTERIN`**, without the trailing G (Key:126) |
| `SETTING_CHECK_CURRENT_CITY_LOCATION` | int | `1` if any city in `WEATHER_INFO` is the current location, else `0` (Conv:55-57, 63; F/Setting:38) |
| `SETTING_LAST_SEL_LOCATION` | string | Location key of the last selected city (for example `"cityId:current"`) |
| `SETTING_CURRENT_LOCATION_ERROR` | int | Copies the `LOCATION_SERVICES` setting (F/Setting:40) |
| `SETTING_CP_TYPE` | string | Weather provider, mapped (F/Setting:74-93): `JPN`/`JPN_V4`→`"WeatherNews"`, `CMA`→`"cmaweather"`, `HUA`→`"HUA"`, `KOR`→`"Kweather"`, `TWC`→`"TWC"`, `WCN`→`"WCN"`, **anything else (including `ACC` = AccuWeather) → `""`** |
| `SETTING_SHOW_USE_LOCATION_POPUP` | int | `1` if the privacy agreement is accepted, else `0` (F/Setting:42) |
| `SETTING_NOTIFICATION` | int | Always `1` (F/Setting:43) |
| `SETTING_NOTIFICATION_SET_TIME` | long | Probably epoch ms (DB `long notificationSetTime`) |
| `SETTING_NOTIFICATION_POPUP` | int | `WXGNotiManager.getType`: 0 NONE, 1 ADD, 2 REMOVE (`gear/provider/app/notification/WXGNotiManager.java` Type) |
| `SETTING_LOCATION_ON` | int | `1` if location services are on, else `0` (F/Setting:46) |
| `SETTING_DAEMON_TYPE` | string | Always `"RI_DAEMON"` (F/Setting:52) |
| `SETTING_GEAR_WEATHER_MODE` | int | `1` if Android API is 26-27, **`3` if API ≥ 28**, otherwise the config's gear mode (F/Setting:53-61). **Send `3`** |
| `IS_SUPPORT_BMANUAL_REFRESH` | bool | Always `true` (F/Setting:62) |
| `SETTING_WCN_API_VERSION`, `SETTING_WNI_API_VERSION`, `SETTING_WJP_API_VERSION`, `SETTING_HUA_API_VERSION` | int | Always `1`: every branch of `WXDaemonManager.getRemoteApiVersion` ends in `return 1;` (`gear/provider/util/WXDaemonManager.java:187-207`) |
| `SETTING_ANDROID_API_LEVEL` | int | Phone `Build.VERSION.SDK_INT` |

#### 2.3.2 City object: location fields (F/Location:14-22)

| Key | Type | Meaning |
|---|---|---|
| `CITY_NAME` | string | City display name |
| `CITY_NAME_ENG` | string | **Same value as `CITY_NAME`** (F/Location:15) |
| `CITY_STATE` | string | State/admin district |
| `CITY_STATE_ENG` | string | Same as `CITY_STATE` |
| `CITY_LOC` | string | Location key, or `" "` if empty. The current location's key is **`"cityId:current"`** (`WXLocation.isCurrentLocation(): "cityId:current".equals(this.L.key)`, `domain/entity/location/WXLocation.java:113-114`). For TWC, other cities use the TWC placeId (`TwcMapperImpl.java:135`) |
| `CITY_REAL_LOCATION` | string | Location id (TWC placeId) |
| `CITY_ORDER_NUMBER` | int | Priority/order |
| `CITY_THEME_CODE` | string | Always `" "` (one space) (F/Location:21) |
| `SETTING_CHECK_CURRENT_CITY_LOCATION` | **bool** | `true` if this city is the current location. This is a JSON boolean here but an int in `SETTING_INFO` |

There is no explicit locale field. `CITY_LOCALE` is declared (Key:20) but never written. Text such as `CITY_TODAY_WEATHER_TEXT` arrives already localised by the provider.

#### 2.3.3 City object: daily forecast (F/Daily:16-44)

`"DAY"`: array, one entry per daily observation (uses the **day** condition, `getCondition(true)`):

| Key | Type | Meaning |
|---|---|---|
| `DAY_INFO_DATE` | string | `"yyyyMMdd"` in the city's timezone (Utils:29-33, `Locale.US`) |
| `DAY_INFO_TEMP` | int | Day temperature, rounded, in the `SETTING_TEMP_SCALE` unit. For China providers it is a raw float instead (F/Daily:26) |
| `DAY_INFO_ICON_NUM` | int | Provider ("external") icon code, see 4.3 |
| `DAY_INFO_ICON_NUM_CONVERTED` | int | Samsung ("internal") icon code 0-23, see 4.3 |
| `DAY_INFO_HIGH_TEMP` | int | Max temperature, rounded, in the user unit |
| `DAY_INFO_LOW_TEMP` | int | Min temperature, rounded, in the user unit |
| `DAY_INFO_PROBABILITY_OF_PRECIPITATION` | double | Precipitation probability in %, or `-999.0` |

Also added: `"DAY_INFO_SIZE"` (int, the array length), and `"DAY_INFO_TEMP_SCALE"` (int) only if the size is > 0.

#### 2.3.4 City object: hourly forecast (F/Hourly:17-54)

`"HOUR"`: array, one entry per hourly observation:

| Key | Type | Meaning |
|---|---|---|
| `HOUR_INFO_DATE` | string | `"yyyyMMdd"`, city timezone |
| `HOUR_INFO_HOUR` | string | `"HH"` (00-23), city timezone |
| `HOUR_INFO_TEMP` | int | Temperature, rounded, in the user unit |
| `HOUR_INFO_ICON_NUM` | int | External icon code |
| `HOUR_INFO_ICON_NUM_CONVERTED` | int | Internal icon code |
| `HOUR_INFO_RAIN_FORECAST` | int | Precipitation probability %, default 0 (index type 0) |
| `HOUR_INFO_WIND_SPEED` | int | Wind speed, default 0 (index type 18). Unit UNKNOWN; provider APIs are called with metric units (`units=m` / `metric=true`), so it is probably km/h. **A Watch3 reads it and throws it away** (answered 2026-12-14 from the firmware R850XXU1DWK2: `weather-consumer`, `SAPMessageParser::ParseHourlyInfo`, VERIFIED in the decompiled code: the value is never stored) |
| `HOUR_INFO_HIGH_TEMP` | double | **Raw, unconverted** `getMaxTemp()` (F/Hourly:37). Hourly conditions are not built with max/min temperatures (`AccuMapperImpl.java:98`), so this is likely `0` |
| `HOUR_INFO_LOW_TEMP` | double | Same caveat as `HOUR_INFO_HIGH_TEMP` |
| `HOUR_INFO_IS_DAY` | bool | `dayOrNight == 1` |

Also added: `"HOUR_INFO_SIZE"` (int), and `"HOUR_INFO_TEMP_SCALE"` (int) only if the size is > 0.

#### 2.3.5 City object: index fields (F/Index:21-148; jadx could not fully decompile this method, but the bytecode listing is readable)

| Key | Type | Meaning |
|---|---|---|
| `TODAY_UV_INDEX` | double | UV value (index type 1), `-999.0` if absent or for China providers |
| `TODAY_UV_INDEX_TEXT` | string | UV level text for TWC/Accu/HuafengAccu, else `"-999"` |
| `CITY_PRECIPITATION_TYPE` | int | Accu/TWC/WN-China only: `index.getType()+1` for index 0 (0 if absent). Others: `-999` |
| `CITY_PROBABILITY_OF_PRECIPITATION` | int | Accu/TWC/WN-China only: `(int)` value of index 0. Others: `-999` |
| `CITY_TODAY_WINDSPEED` | double | Index 18 value, or `-999.0` |
| `GEO_*` (`GEO_UV_INDEX`, `GEO_PM10_INDEX`, `GEO_POLLEN_INDEX`, plus 7 others always `-999`) | number | Only for WeatherNews Korea/Japan (F/Index:132-148). `GEO_PM10_INDEX` is also written for China providers |

#### 2.3.6 City object: current conditions (F/Current:34-178)

| Key | Type | Meaning |
|---|---|---|
| `CITY_TIMEZONE` | string | **GMT offset string, `"GMT+hh:mm"`** (for example `"GMT+02:00"`), built by `WXMapperUtil.createGmtOffsetString(true, true, offsetMs)` (`persistence/source/remote/service/WXMapperUtil.java:145-170`). Phone-side formatting passes it to `TimeZone.getTimeZone(str)` (Utils:31) |
| `CITY_SUMMER_TIME` | int | 1 if DST, else 0 |
| `CITY_TEMP_SCALE` | int | 1 = °C, 0 = °F |
| `CITY_UPDATE_DATE` | long | Epoch ms when the data was fetched (TWC: `setUpdateTime(System.currentTimeMillis())`, `TwcMapperImpl.java:510`) |
| `CITY_TODAY_DATE` | **string** | Observation epoch **ms** as a decimal string: `String.valueOf(...getEpochTime())` (F/Current:42) |
| `CITY_TODAY_TEMP` | int | Current temperature, rounded, in the user unit |
| `CITY_TODAY_HIGH_TEMP` | int | Today's max |
| `CITY_TODAY_LOW_TEMP` | int | Today's min |
| `CITY_TODAY_ICON_NUM` | int | External icon code |
| `CITY_TODAY_ICON_NUM_CONVERTED` | int | Internal icon code 0-23 |
| `CITY_TODAY_WEATHER_TEXT` | string | Condition text (provider-localised) |
| `CITY_TODAY_REALFELL` | int | Feels-like temperature, rounded, in the user unit (the key really is spelled `REALFELL`) |
| `CITY_TODAY_SUNRISE_TIME` | string | `"HH:mm"`, city timezone |
| `CITY_TODAY_SUNSET_TIME` | string | `"HH:mm"`, city timezone |
| `CITY_TODAY_IS_DAY` | bool | `getDayOrNight() == 1`. **Caveat:** the TWC and Accu mappers set `setDayOrNight(3)` (UNSPECIFIED) for the current observation (`TwcMapperImpl.java:510`, `AccuMapperImpl.java:48`), and the filter checks the raw field (F/Current:37), not `isDayOrNight(now)`. So stock data probably sends `false` here even in daytime. We should send the real value |
| `CITY_TODAY_DAY_PRECIPITATION_PROBABILITY`, `..._DAY_RAIN_PROBABILITY`, `..._DAY_SNOW_PROBABILITY`, `..._DAY_HAIL_PROBABILITY` | number | From index 0. `index.level` picks which key holds the value: 0 → `PRECIPITATION`, 1 → `RAIN`, 2 → `SNOW`, 3 → `HAIL`. The other three are 0. If the index is absent: PRECIPITATION = 0.0 (999.0 for CMA) and the rest are 0 (F/Current:65-118) |
| `CITY_TODAY_DAY_*_AMOUNT` (same four types) | number | Same scheme, from index 47 |
| `CITY_TODAY_NIGHT_*_PROBABILITY` | number | Same scheme, from index 46 |
| `CITY_TODAY_NIGHT_*_AMOUNT` | number | Same scheme, from index 48 |
| `CITY_{ONE,TWO,THREE,FOUR,FIVE,SIX}DAY_HIGH_TEMP` | **string** | `String.valueOf(rounded int)` (F/Current:126, 132) |
| `CITY_xDAY_LOW_TEMP` | **string** | Same as `_HIGH_TEMP` |
| `CITY_xDAY_ICON_NUM` | int | External icon code |
| `CITY_xDAY_ICON_NUM_CONVERTED` | int | Internal icon code |
| `CITY_xDAY_DATE` | string | `"yyyyMMdd"` |
| `CITY_TODAY_PM10`, `_PM10_LEVEL`, `CITY_TODAY_PM25`, `_PM25_LEVEL`, `CITY_TODAY_AQI`, `_AQI_LEVEL` | number | Korea/China/Japan providers only, else `-999` (F/Current:140-176) |
| `CITY_TODAY_HUMIDITY` | double | Index 27 value, or `-999.0` (F/Current:177) |

Notes on the six flat `CITY_xDAY_` blocks:
- They are prefixed `CITY_ONEDAY_` … `CITY_SIXDAY_` (Key:10-15).
- Each uses the day *or night* condition according to the current `CITY_TODAY_IS_DAY`: `wXDailyObservation.getCondition(z)` (F/Current:125).
- `ONEDAY` is `dailyObservations.get(0)`, which is most likely **today**. **At least 6 daily entries are required.** The loop is `for (i2 = 0; i2 < 6; i2++) dailyObservations.get(i2)` (F/Current:123-124), and only `JSONException` is caught, so fewer than 6 days throws and nothing is sent.

### 2.4 Phone → Watch: error

```json
{"ERROR_STATE": "ERROR_STATE", "WEATHER_ACK_SEQ": <ms>}
```

`jSONObject.put(WXGJsonFilterKey.JSON_KEY_ERROR_STATE, WXGJsonFilterKey.JSON_KEY_ERROR_STATE);` (Conv:39). **The value is literally the string `"ERROR_STATE"`.** The error-code argument is ignored, and `ERROR_ID` (Key:107) is never sent.

The phone sends an error when:
- the weather daemon broadcasts `...ACTION_SEND_ERROR_MESSAGE_TO_CLOCK` (Rcv:34-36), or
- `ADD_CURRENT_CITY` handling fails (`publishError(1)` in `WXGCurrentLocationConsumer`).

## 3. Conversation flow

The connection model is **short-lived sessions**:

- **The phone (provider) usually initiates the SAP service connection.** Phone-side triggers (`SEND_INFO_TO_GEAR` and `SEND_ERROR_TO_GEAR`) do not use an existing socket. They store the command and call `findPeerAgents()` (Agent:183-207, "need connection with gear to send message"). `onFindPeerAgentsResponse` then calls `requestServiceConnection(peer)` (Agent:127-129). On success, `onServiceConnectionResponse(result==0)` registers the socket and replays the stored command (Agent:248-253). That publishes the data.
- **Watch-initiated connections are also accepted.** `SAAgentV2.onServiceConnectionRequested` accepts by default (`com/samsung/android/sdk/accessory/SAAgentV2.java:259-264`), and the success callback goes through the same `onServiceConnectionResponse(peer, socket, 0)` (`SAAgentV2.java:1377`). An incoming connection with no stored command therefore just registers the socket, and the watch then sends a request (2.1).
- **Idle close:** every send (re)arms a 10 s timer that closes all sockets: `timer2.schedule(... SAWeatherSocketManager.this.close(); ..., WorkRequest.MIN_BACKOFF_MILLIS)` (SockMgr:73-89; `MIN_BACKOFF_MILLIS` = 10000 ms; `CLOSE_CONNECTION_DELAY = 10000`, SockMgr:16).
- Connection failure codes 1025, 1033, 1037 and 1280 are retried up to 3 times (Agent:255-272; `SAWeatherConnectionManager` RETRY_COUNT = 3).

Typical sequences:

```
A) Phone push (phone data changed / periodic refresh / locale change):
   phone: findPeerAgents -> requestServiceConnection(/system/weather2)
   phone -> watch : DATA (2.3)  {SETTING_INFO, WEATHER_INFO, WEATHER_ACK_SEQ=t}
   (watch may reply with something; if it has no WEATHER_REQUEST flag the phone ignores it)
   ~10 s idle -> phone closes socket

B) Watch pull (user opens weather on watch / pull-to-refresh):
   watch: connects (or reuses socket)
   watch -> phone : {"WEATHER_ACK_SEQ":n, "WEATHER_REQUEST":{"FETCH_REQ":1}}       (or UPDATED_BY_GEAR:1)
   phone -> watch : {"WEATHER_ACK_SEQ":n}                                           (ack)
   phone -> watch : DATA (2.3)        (immediately for FETCH; after network refresh for UPDATED_BY_GEAR)
   ~10 s idle -> close
```

- **Periodic pushes:** nothing is periodic on the wire. The plugin pushes when Samsung's weather daemon broadcasts `com.sec.android.widgetapp.ap.accuweatherdaemon.action.SEND_INFO_TO_CLOCK` or `com.samsung.android.weather.gear.internal.SEND_INFO_TO_CLOCK` (Rcv:56-58), usually after its own auto-refresh. Broadcasts `...saweather.UPDATE_BY_GEAR`, `...SAWEATHER_AUTO_REFRESH` and `LOCALE_CHANGED` trigger a REFRESH (Rcv:29-32). **Our app should push after every successful weather fetch and on unit/locale change.**
- **Acks from the watch:** the phone never waits for or checks a watch ack. `mLastTimeStamp` / `getLastKnownTimeStamp` are stored but never compared with anything (Trans:74-76). `isCached`/`sha256` dedup exists but is never called (Trans:41-48).

## 4. Units and encodings

### 4.1 Temperature
- Temperatures are stored internally in **°C**. Every converted value is `convertTempScaleRound(1 /*from C*/, userScale, t)` (F/Current:43; Utils:10-37).
  - Conversion: `(f * 1.8d) + 32.0d` for C→F. Same unit → unchanged. Result `Math.round`.
  - `999.0` passes through as `999` (missing).
- The unit is in `SETTING_INFO.SETTING_TEMP_SCALE`, `CITY_TEMP_SCALE`, `DAY_INFO_TEMP_SCALE` and `HOUR_INFO_TEMP_SCALE`: **1 = Celsius, 0 = Fahrenheit**.
- **The phone converts.** Send temperatures already in the unit you announce.
- **Which unit (Watch Bridge).** Android's own preference first: Settings > System > Languages >
  Regional preferences > Temperature, stored as the format locale's `mu` extension (`celsius` or
  `fahrenhe`). Without it, Fahrenheit only where it is the everyday unit (US, LR, MM, BS, KY, PW, FM,
  MH), else Celsius (`WeatherSource.usesCelsius`). Verified on a real Watch3 (FINDINGS §71).

### 4.2 Time
| Field | Encoding |
|---|---|
| `WEATHER_ACK_SEQ` | long, epoch ms (phone clock) |
| `CITY_UPDATE_DATE` | long, epoch ms |
| `CITY_TODAY_DATE` | string of epoch ms |
| `SETTING_AUTO_REF_NEXT_TIME`, `SETTING_NOTIFICATION_SET_TIME` | long, epoch ms (probably) |
| `*_DATE` (day/hour/xDAY) | `"yyyyMMdd"` in the city zone |
| `HOUR_INFO_HOUR` | `"HH"` |
| sunrise/sunset | `"HH:mm"` |
| `CITY_TIMEZONE` | `"GMT±hh:mm"` |

All formatters use `Locale.US` and `TimeZone.getTimeZone(CITY_TIMEZONE)` (Utils:29-33).
- Day/night: `WXTime.DAY = 1, NIGHT = 2, UNSPECIFIED = 3` (Time:5-8).

### 4.3 Weather condition / icon codes

Each condition is sent twice:
- `*_ICON_NUM` = the provider's native code ("external").
- `*_ICON_NUM_CONVERTED` = Samsung's unified code ("internal"), from `WXIconNumConverter.getCode(cp, ext)`. Unmapped codes give `-1` (`persistence/source/remote/service/forecast/util/WXIconNumConverter.java:7-13`).

**A Watch3 uses `_CONVERTED` whenever it is present and not empty** (answered 2026-12-14 from the firmware R850XXU1DWK2: `weather-consumer`, `SAPMessageParser::ParseCurrentInfo`, VERIFIED in the decompiled code and in the watch's log). It maps the internal code to its own icon set (log: `CITY_TODAY_ICON_NUM_CONVERTED : [1]->[2]`) and sets the preference `is_weather_icon_converted_to_common_resource`. Only when `_CONVERTED` is missing does it fall back to `ICON_NUM` read through `SETTING_CP_TYPE` (`GetMappingIconNumForTWC` / `ForAccuWeather` / `ForCMAWeather`). So the internal-code mapping below is what matters; `ICON_NUM` is a fallback. **Send both.**

**Internal code meaning.** This is inferred from the phone-side icon chain `internal → WXIconConvertMap [day, night] → WXGIcon drawable`:
- `ui/common/content/resource/icon/WXIconConvertMap.java:12-35`
- `gear/provider/content/resource/icon/WXGIcon.java:13-35`

It is cross-checked against the AccuWeather table (`domain/content/forecastprovider/code/AccuCodeTable.java`) and the TWC table (`.../code/TWCCodeTable.java`).

| Internal | Meaning (day / night drawable) | AccuWeather codes | TWC codes |
|---|---|---|---|
| 0 | Sunny / Clear | 1,2,33,34 | 31,32,33,34 |
| 1 | Partly sunny / Mostly clear | 3,4,5,6,35,36,37,38 | 27,28,29,30 |
| 2 | Cloudy | 7,8 | 26 |
| 3 | Fog | 11 | 20,21,22 |
| 4 | Rain | 18 | 12 |
| 5 | Showers | 12 | 9,11 |
| 6 | Showers (mostly cloudy) | 13,39,40 | – |
| 7 | Partly sunny w/ showers / (night) showers | 14 | 39,45 |
| 8 | Thunderstorm | 15,16,41,42 | 3 |
| 9 | Partly sunny w/ thundershowers / (night) thunderstorm | 17 | 37,38,47 |
| 10 | Flurries | 19 | 14 |
| 11 | Flurries (mostly cloudy) | 20,43 | 13 |
| 12 | Partly sunny w/ flurries / (night) flurries | 21 | 41,46 |
| 13 | Snow | 22 | 42,43 |
| 14 | Snow (mostly cloudy) | 23,44 | 16 |
| 15 | Rain and snow mixed | 29 | 5,6,7,8,10,35 |
| 16 | Ice / sleet / freezing rain | 24,25,26 | 15,17,18 |
| 17 | Hot (night: clear) | 30 | 36 |
| 18 | Cold | 31 | 25 |
| 19 | Windy | 32 | 23,24 |
| 20 | Hail drawable (TWC maps "thunderstorms" here) | – | 4 |
| 21 | Heavy rain | – | 40 |
| 22 | Sandstorm / dust | – | 19 |
| 23 | Hurricane / tornado / tropical storm | – | 0,1,2 |

The meanings are phone drawable names. The watch's rendering of each code is UNKNOWN but very likely the same set. Watch Bridge maps Open-Meteo's WMO codes to these internal codes and to TWC codes (`WeatherCodec.icon`).

With `SETTING_CP_TYPE` = `"TWC"`, `ICON_NUM` should hold TWC codes. With `""`, AccuWeather codes are implied. Sending `"TWC"` and TWC codes in `ICON_NUM` is the safest fit for the stock non-Samsung-phone default: `PROVIDERS.put("", ... setName("TWC") ...)` (`domain/content/forecastprovider/ForecastProviderManager.java:41`).

### 4.4 Forecast lengths
- `DAY`: the full daily list. The stock TWC request is `v2fcstdaily7s` (**7 days**); Accu is `daily/10day`.
- `HOUR`: `v2fcsthourly24` / `hourly/24hour` (**24 hours**). Both from `persistence/source/remote/...` URL strings.
- **The flat `CITY_ONEDAY..SIXDAY` fields need ≥ 6 days** (see 2.3.6).
- How many entries the watch actually shows is UNKNOWN. It parses all of them: the watch's log shows 7 `DAY` and 24 `HOUR` entries parsed from Watch Bridge's data (2026-12-11). It reads the flat fields too: the key names are built as `"CITY_"` + `ONE`..`SIX` + `DAY_HIGH_TEMP` / `DAY_LOW_TEMP` / `DAY_ICON_NUM` / `DAY_ICON_NUM_CONVERTED` (firmware R850XXU1DWK2, `weather-consumer`, `ParseForecastinfo`).

## 5. Minimum viable phone implementation

We don't have the watch parser, so "minimum" here means: send exactly the keys the stock phone always sends (every key below is unconditionally written by the filters), with `-999` for unsupported extras. Don't omit keys: a Tizen JSON getter on a missing key may fail the whole parse (UNKNOWN).

Behaviour:
1. Accept incoming `/system/weather2` connections on ch 109. Parse JSON. If `WEATHER_REQUEST` has any flag = 1, reply `{"WEATHER_ACK_SEQ": <echo>}`, then for `FETCH_REQ`/`UPDATED_BY_GEAR`/`ADD_CURRENT_CITY` send DATA.
2. After each weather refresh, connect to the watch's peer agent (we are provider but may initiate, as stock does) and send DATA. Close after ~10 s idle.
3. If there is no data or the location fails, send `{"ERROR_STATE":"ERROR_STATE","WEATHER_ACK_SEQ":<now>}`.

DATA skeleton (one city, current location, Celsius):

```json
{
  "SETTING_INFO": {
    "SETTING_TEMP_SCALE": 1, "SETTING_AUTO_REFRESH_TIME": 1, "SETTING_AUTO_REF_NEXT_TIME": 0,
    "SETTING_AUTO_SCROLL": 0, "SETTING_REFRESH_ENTERIN": 0, "SETTING_CHECK_CURRENT_CITY_LOCATION": 1,
    "SETTING_LAST_SEL_LOCATION": "cityId:current", "SETTING_CURRENT_LOCATION_ERROR": 1,
    "SETTING_CP_TYPE": "TWC", "SETTING_SHOW_USE_LOCATION_POPUP": 1, "SETTING_NOTIFICATION": 1,
    "SETTING_NOTIFICATION_SET_TIME": 0, "SETTING_NOTIFICATION_POPUP": 0, "SETTING_LOCATION_ON": 1,
    "SETTING_DAEMON_TYPE": "RI_DAEMON", "SETTING_GEAR_WEATHER_MODE": 3, "IS_SUPPORT_BMANUAL_REFRESH": true,
    "SETTING_WCN_API_VERSION": 1, "SETTING_WNI_API_VERSION": 1, "SETTING_WJP_API_VERSION": 1,
    "SETTING_HUA_API_VERSION": 1, "SETTING_ANDROID_API_LEVEL": 36
  },
  "WEATHER_INFO": [{
    "CITY_NAME": "Athens", "CITY_NAME_ENG": "Athens", "CITY_STATE": "Attica", "CITY_STATE_ENG": "Attica",
    "CITY_LOC": "cityId:current", "CITY_REAL_LOCATION": "37.98,23.73", "CITY_ORDER_NUMBER": 0,
    "CITY_THEME_CODE": " ", "SETTING_CHECK_CURRENT_CITY_LOCATION": true,

    "DAY": [{"DAY_INFO_DATE":"20261122","DAY_INFO_TEMP":18,"DAY_INFO_ICON_NUM":30,"DAY_INFO_ICON_NUM_CONVERTED":1,
             "DAY_INFO_HIGH_TEMP":19,"DAY_INFO_LOW_TEMP":11,"DAY_INFO_PROBABILITY_OF_PRECIPITATION":10.0} /* ... >=6, ideally 7 */],
    "DAY_INFO_SIZE": 7, "DAY_INFO_TEMP_SCALE": 1,

    "HOUR": [{"HOUR_INFO_DATE":"20261122","HOUR_INFO_HOUR":"14","HOUR_INFO_TEMP":18,"HOUR_INFO_ICON_NUM":30,
              "HOUR_INFO_ICON_NUM_CONVERTED":1,"HOUR_INFO_RAIN_FORECAST":10,"HOUR_INFO_WIND_SPEED":12,
              "HOUR_INFO_HIGH_TEMP":0.0,"HOUR_INFO_LOW_TEMP":0.0,"HOUR_INFO_IS_DAY":true} /* ... 24 */],
    "HOUR_INFO_SIZE": 24, "HOUR_INFO_TEMP_SCALE": 1,

    "TODAY_UV_INDEX": 3.0, "TODAY_UV_INDEX_TEXT": "Moderate",
    "CITY_PRECIPITATION_TYPE": 1, "CITY_PROBABILITY_OF_PRECIPITATION": 10, "CITY_TODAY_WINDSPEED": 12.0,

    "CITY_TIMEZONE": "GMT+02:00", "CITY_SUMMER_TIME": 0, "CITY_TEMP_SCALE": 1,
    "CITY_UPDATE_DATE": 1795000000000, "CITY_TODAY_DATE": "1795000000000",
    "CITY_TODAY_TEMP": 18, "CITY_TODAY_HIGH_TEMP": 19, "CITY_TODAY_LOW_TEMP": 11,
    "CITY_TODAY_ICON_NUM": 30, "CITY_TODAY_ICON_NUM_CONVERTED": 1, "CITY_TODAY_WEATHER_TEXT": "Partly cloudy",
    "CITY_TODAY_REALFELL": 17, "CITY_TODAY_SUNRISE_TIME": "07:12", "CITY_TODAY_SUNSET_TIME": "17:09",
    "CITY_TODAY_IS_DAY": true,
    "CITY_TODAY_DAY_PRECIPITATION_PROBABILITY": 10.0, "CITY_TODAY_DAY_RAIN_PROBABILITY": 0,
    "CITY_TODAY_DAY_SNOW_PROBABILITY": 0, "CITY_TODAY_DAY_HAIL_PROBABILITY": 0,
    "CITY_TODAY_DAY_PRECIPITATION_AMOUNT": 0.0, "CITY_TODAY_DAY_RAIN_AMOUNT": 0,
    "CITY_TODAY_DAY_SNOW_AMOUNT": 0, "CITY_TODAY_DAY_HAIL_AMOUNT": 0,
    "CITY_TODAY_NIGHT_PRECIPITATION_PROBABILITY": 0.0, "CITY_TODAY_NIGHT_RAIN_PROBABILITY": 0,
    "CITY_TODAY_NIGHT_SNOW_PROBABILITY": 0, "CITY_TODAY_NIGHT_HAIL_PROBABILITY": 0,
    "CITY_TODAY_NIGHT_PRECIPITATION_AMOUNT": 0.0, "CITY_TODAY_NIGHT_RAIN_AMOUNT": 0,
    "CITY_TODAY_NIGHT_SNOW_AMOUNT": 0, "CITY_TODAY_NIGHT_HAIL_AMOUNT": 0,
    "CITY_ONEDAY_HIGH_TEMP": "19", "CITY_ONEDAY_LOW_TEMP": "11", "CITY_ONEDAY_ICON_NUM": 30,
    "CITY_ONEDAY_ICON_NUM_CONVERTED": 1, "CITY_ONEDAY_DATE": "20261122",
    "...": "same 5 keys for CITY_TWODAY_ .. CITY_SIXDAY_",
    "CITY_TODAY_PM10": -999, "CITY_TODAY_PM10_LEVEL": -999, "CITY_TODAY_PM25": -999,
    "CITY_TODAY_PM25_LEVEL": -999, "CITY_TODAY_AQI": -999, "CITY_TODAY_AQI_LEVEL": -999,
    "CITY_TODAY_HUMIDITY": 60.0
  }],
  "WEATHER_ACK_SEQ": 1795000000000
}
```

(The `/* */` comments and the `"..."` entry are placeholders, not valid JSON. Expand them in real output.)

If cutting further: the fields the watch most plausibly needs to show current weather and a forecast are:
- `SETTING_INFO.SETTING_TEMP_SCALE`, `SETTING_CP_TYPE`
- per city: `CITY_NAME`, `CITY_LOC`, `CITY_TIMEZONE`, `CITY_UPDATE_DATE`, `CITY_TODAY_DATE`, `CITY_TODAY_TEMP`, `_HIGH_TEMP`, `_LOW_TEMP`, `_ICON_NUM`, `_ICON_NUM_CONVERTED`, `_WEATHER_TEXT`, `_IS_DAY`, `CITY_TEMP_SCALE`
- `DAY[]` + `DAY_INFO_SIZE`, `HOUR[]` + `HOUR_INFO_SIZE`, and `CITY_ONE..SIXDAY_*`

This reduced set is a guess and needs on-device testing.

## 6. Samsung server / account dependencies

- **None in the wire protocol itself.** No tokens, account IDs or server URLs are carried in any message.
- The *data source* on stock is Samsung Weather (`WXUForecast`, provider APIs TWC/AccuWeather/etc. with Samsung partner API keys, for example `ForecastProviderManager.java:41-48`). REFRESH on stock delegates to the Samsung weather daemon via `com.samsung.android.weather.daemon.REQUEST_LOCATION_WEATHER_DATA_REFRESH` (`WXGRefreshConsumer`). We replace all of that with our own source (Open-Meteo).
- **Sales code:** the provider choice (and thus `SETTING_CP_TYPE` / `ICON_NUM` code space) is driven by the watch's sales code from HostManager `DeviceInfo.getSalesCode()` on non-Samsung phones (Agent:79-101). This is phone-local and is not sent on this channel.
- Privacy-policy agreement (`WXUPrivacyAgreement`) controls `SETTING_SHOW_USE_LOCATION_POPUP`. This is local, not a server call.

## 7. UNKNOWN (not determinable from phone-side source)

1. Watch-side parser: which keys are mandatory, and whether missing keys or extra whitespace break parsing. (Partly answered 2026-12-14 from the firmware R850XXU1DWK2, `weather-consumer`: these keys are **not read at all** by a Watch3, since the binary has no such strings: `CITY_TODAY_IS_DAY`, `HOUR_INFO_IS_DAY`, `DAY_INFO_SIZE`, `HOUR_INFO_SIZE`, `CITY_TEMP_SCALE`, `DAY_INFO_TEMP_SCALE`, `DAY_INFO_TEMP`, `CITY_ORDER_NUMBER`, `CITY_THEME_CODE`, `CITY_PRECIPITATION_TYPE`, `SETTING_AUTO_REF_NEXT_TIME`, `SETTING_CURRENT_LOCATION_ERROR`, `SETTING_LOCATION_ON`, `SETTING_AUTO_SCROLL`, `SETTING_REFRESH_ENTERIN`. It reads `SETTING_TWC_API_VERSION`, `SETTING_ACCUWEATHER_API_VERSION` and `SETTING_CMA_API_VERSION`, which the stock phone does not send; missing, they log as 9999 and matter only for the `ICON_NUM` fallback. A temperature of 9999 means "no value". Whether other missing keys break the parse is still UNKNOWN.)
2. ~~Whether the watch renders `*_ICON_NUM_CONVERTED` or `*_ICON_NUM`.~~ Answered: `_CONVERTED` when present (§4.3).
3. ~~Meaning of `REVISION`.~~ Answered: always 1 on a Watch3, next to `PP_VERSION` 2 and `CP_LIST` (§2.1); nothing for the phone to do.
4. ~~Whether the watch sends its own ack for phone DATA messages.~~ Answered (watch log and Watch Bridge frame recordings, VERIFIED): after parsing DATA the watch sends `{ "WEATHER_ACK_SEQ": "<the phone's sequence>" }` (a string). The phone needs to send nothing back. The watch compares the phone's ack to its own request sequence as text (`mSendWeatherAck != mReceiveWeatherAck`); a mismatch only leaves its 1 s fetch timer running, so data still arrives.
5. ~~Whether the watch sends `FETCH_REQ` on connect.~~ Answered (watch log, VERIFIED): yes. When the watch opens `/system/weather2` and gets no data within about a second, `FetchRequestTimeoutCb` sends `FETCH_REQ` (log: "we wait a second but send message type still remained as MESSAGE_FET_REQUEST").
6. Units/enum of `SETTING_AUTO_REFRESH_TIME`, `SETTING_CURRENT_LOCATION_ERROR` semantics, and `CITY_PRECIPITATION_TYPE` values beyond "`index.getType()+1`".
7. Wind speed unit (probably km/h, from `units=m` / `metric=true` provider queries). (Partly answered 2026-12-14, firmware R850XXU1DWK2: `HOUR_INFO_WIND_SPEED` is ignored; `CITY_TODAY_WINDSPEED` goes into the watch's life-index data (log: `Windspeed:[12.2]`), and `LifeIndexData::GetWindSpeedString` in `weather-widget` prints the number as it is with a fixed " m/s" suffix. Whether a Watch3 fed by a non-China provider ever shows that string is UNKNOWN; if it does, a km/h value would show as m/s, as it would with the stock phone. Watch Bridge therefore sends m/s, one decimal, from 2026-12-14.)
8. How many `DAY`/`HOUR` entries the watch displays (still UNKNOWN), and whether it uses `DAY[]` or the flat `CITY_xDAY_*` fields (answered: it reads both, §4.4).
9. ~~Whether `CITY_TODAY_IS_DAY=false` on stock affects the watch icon choice.~~ Answered: a Watch3 never reads `CITY_TODAY_IS_DAY` or `HOUR_INFO_IS_DAY` (no such strings in `weather-consumer`); it works out day or night itself from the sunrise and sunset times (`ParseCityInfo`).
10. `SETTING_GEAR_WEATHER_MODE` meaning (1 vs 3). Stock always sends 3 on Android ≥ 9.
11. The byte-array converters under `.../converter/bytearray/` (`WXGMessageConverter`, `WXGLightMessageConverter`) are not wired to `SAWeatherAgent`, which uses `WXGJsonConverter` (Agent:72). They look like they are for other devices (Gear Fit) and are out of scope; not verified further.
12. How a Watch3 reads `CITY_TIMEZONE`. Its `ParseCityInfo` passes the string through three substring replacements and a string-to-double conversion (firmware R850XXU1DWK2, `weather-consumer`; the replaced substrings were not recovered), and its log printed `GmtOffset : 0.0` for Watch Bridge's `"GMT+hh:mm"` while the phone was in a zone with a non-zero offset (2026-12-11). Watch Bridge sends the stock phone's format, so the stock phone would get the same. Whether the watch uses this offset for anything visible is UNKNOWN.

## 8. Several cities (weather locations)

The DATA message carries a list of cities (`WEATHER_INFO`, §2.3). Samsung's phone sends the
current location and the cities added in its weather app. Watch Bridge sends the current location
first (key `cityId:current`), then the cities the user added under Settings, Weather locations.
Each added city's key (`CITY_LOC`) is its coordinates rounded to 2 decimals (`"51.51,-0.13"`); on
Samsung's phone it is the provider's place id. `SETTING_LAST_SEL_LOCATION` names the first city,
and `SETTING_CHECK_CURRENT_CITY_LOCATION` is 0 when the phone has no location and only added
cities are sent. A Watch3 doesn't read `CITY_ORDER_NUMBER` (§7, item 1), so the list order is
what counts. All cities come from one Open-Meteo request (comma-separated coordinates; the answer
is an array in request order). City names are looked up with the phone's `Geocoder`, or with
Open-Meteo's place search (`geocoding-api.open-meteo.com`, only the typed name and the language
sent) when the phone has none or it fails.

From the Watch3 firmware R850XXU1DWK2 (`com.samsung.weather`, binary `weather`), VERIFIED in the
decompiled code:
- The weather app keeps a city table (`CITY_TABLE`), shows one page per city
  (`GetIndexOfDisplayCity`) and ends with an "Add location" page (`mLocationIdOfDisplayCity` ==
  `"addCity"`, button `WDS_AW_BUTTON_ADD_LOCATION`).
- `MainViewData::GetIsReachedMaxNumberOfCities` counts the list full only above 10 cities (and on
  a further condition not identified). With WPC mode on (`IsWPCModeOn`, meaning not identified),
  or a host vendor of `"LO"`, one city is the limit. Watch Bridge reports vendor `"samsung"` and
  keeps the total at 10 (the current location and 9 more).
- `weather-consumer` logs `numberOfOldCities` when DATA arrives; that it replaces its list with
  the phone's is INFERRED.

The "Add location" button sends `SHOW_SETTING_ON_DEVICE` (VERIFIED in the watch log, Watch3
firmware): `MainView::Clicked` shows a toast for 2 s (`weather_toast_popup_show_on_device`, i.e.
"continue on the phone"), closes it, and only then starts `weather-consumer` with
`SHOW_ON_DEVICE`, which sends the request. The watch does not wait for the phone after that.
Watch Bridge opens its weather locations for that flag (with its "Add a city" box already
open) and for `SHOW_ON_PHONE`. On a phone that
stops the start from the background without an error (seen on Android 17), it posts a pop-up
notification about a second later instead. Each change to the list sends the watch fresh
weather data at once; whether a city added on the phone then shows on the watch is not yet
confirmed on the real watch. Whether removing a city on the watch tells the phone is UNKNOWN.
