# Host Manager (HM) protocol — `/system/hostmanager`, channel 103

Reverse-engineered from the Watch3 companion plugin (`gearnplugin.apk`, jadx output).
Scope: what our phone app ("Watch Bridge") must say on the HM JSON bus so an
**already set-up** Galaxy Watch3 stays connected, without Samsung apps or servers.

The watch's own firmware is **not** in the sources. Everything below is the phone's
side of the conversation. What the watch does is inferred from what the phone expects;
those inferences are marked **(inferred)**, and open questions are collected in §8.

**Implementation:** `services/hostmanager/HostManagerSession.java` (the connect sequence, the
watch's requests, the never-send guard), `HmFraming.java` (header and fragments) and
`HmJsonCodec.java`, routed by `WatchRouter`; tests `HostManagerTests` and the simulated watch.
Beyond the connect sequence it also answers `mgr_setting_mobile_network_state_req` (encrypted)
and `mgr_update_appinfo_after_sync_locale_req`, pushes the phone's time zone, time and locale
when they change while connected (`phoneTimeZoneChanged` / `phoneDateTimeChanged` /
`phoneLocaleChanged`), and the phone's GPS and network-location switches (`phoneGpsChanged` /
`phoneWpsChanged`, §3.10), and reads the watch's platform version and `deviceFeature` map
(`platformVersion`, `appFeatures`) for other services. First-time setup: OOBE.md; watch faces:
WATCHFACES.md; package install: INSTALL.md.

### Citation conventions

* `P:` means `$RE/re/plugin-src/sources/com/samsung/android/hostmanager/`.
  For example, `P:jsonmodel/JSONUtil.java:37` is line 37 of that file.
* `R:<dir>` means a method that jadx could not decompile in `P:`. It was decompiled again with
  `jadx --show-bad-code --single-class <fqcn>` into
  `$RE/<dir>/sources/...`.
  The scratchpad is temporary. To rebuild a file, re-run the command from the task brief.
  "Bad-code" output can invert `if` conditions. Where that matters, the text says so.
* `G:` means `$RE/re/gearrplugin-src/sources/com/samsung/android/`, an older plugin whose host-manager
  code matches `P:` but decompiled in places where `P:` did not.
* `msgId` strings and the field lists come from the `HMMessage` enum in
  `P:jsonmodel/JSONUtil.java:31-391`. Each entry reads `NAME("msgId", "type name", ...)`.
  `toJSON()` writes the fields in that order, taking the values from varargs
  (`P:jsonmodel/JSONUtil.java:432-445`).

---

## 1. Wire format at the SASocket level

### 1.1 Sending (phone to watch)

* Every HM JSON message goes out on **channel 103**, through either `send()` or `secureSend()`:
  * `socketByDeviceId.send(103, str3.getBytes(Charset.defaultCharset()));` — `R:hm-JSONSender` `JSONSender.java:109`
  * `socketByDeviceId.secureSend(103, str3.getBytes(Charset.defaultCharset()));` — `R:hm-JSONSender` `JSONSender.java:134`
* Which method is used depends on the caller:
  * `sendNotSecureMessage()` posts code 4096, which leads to `send`.
  * `sendSecureMessage()` posts code 16384, which leads to `secureSend`.
  * Source: `P:service/JSONSender.java:97-116`.
  * The secure path is used for `mgr_host_status_res`, `mgr_sync_init_setting_req`, the runestone request and SA tokens (each is cited below).
  * Everything else is non-secure.
* **The JSON is preceded by a 2-byte HM fragment header.** This header is inside the
  payload handed to `SASocket.send()`. It is **not** part of the lower SAP layer.
  * `HMSAPSASocket.send(ch, data)` calls `send_data(...)` (`P:connection/HMSAPSASocket.java:260-264`).
  * `send_data` does this:
    ```java
    if (length <= 65527) { ... byte[] bArr = new byte[data.length + 2]; bArr[0] = 0; bArr[1] = 0;
        System.arraycopy(data, 0, bArr, 2, data.length);
    ```
    (`R:hm-sock` `HMSAPSASocket.java:262-266`)
  * A single (unfragmented) message is therefore `00 00` followed by the UTF-8 JSON.
  * A JSON payload larger than **65527** bytes (`MAX_SAP_BUFFER_SIZE = 65527`, `P:connection/HMSAPSASocket.java:74`) is split.
    Each chunk is a 2-byte header plus up to 65527 bytes. The header is little-endian:
    `int i2 = ((((i & 65535) << 1) | (this.isLast ? 1 : 0)) << 1) | 1;`
    (`P:connection/HMSAPSASocket.java:475`). The bits are:
    * bit 0 = fragmented (1)
    * bit 1 = isLast
    * bits 2..15 = 1-based fragment index
  * Fragmentation starts at `new FragmentHeader(true, false, i2)` with `i2 = 1` (`R:hm-sock` `HMSAPSASocket.java:281`).
  * Watch Bridge adds this header and fragments long messages in `services/hostmanager/HmFraming.java` (`frame()`), tested in `HostManagerTests`.
* The charset is `Charset.defaultCharset()`, which is UTF-8 on Android.
* No HM-level sequence number, ACK or keep-alive exists. A search for heartbeat, keepalive or "ping" under `P:` found nothing in HM code.

### 1.2 Receiving (watch to phone)

* `onReceive(int ChannelId, byte[] buf)` reads the same header:
  `byte[] bArr = {buf[0], buf[1]}; ... parseFragmentHeader(bArr);` (`P:connection/HMSAPSASocket.java:276-278`).
* If the message is not fragmented, it strips 2 bytes:
  `byteArrayOutputStream.write(buf, 2, buf.length - 2);` (`P:connection/HMSAPSASocket.java:289`).
* If it is fragmented, it collects the fragments until `isLast` is set (`:347-366`). The parse rule is
  `isFragment = (header[0] & 1) == 1`, with `isLast = bit1` and `index = LE16 >> 2` (`:484-492`).
* The reassembled bytes are passed as a `String` to `JSONController.onDataAvailable` (`P:service/HMSAPProviderService.java:421`).
* Watch Bridge strips the header and reassembles fragments in `HmFraming.Reader` (used by `WatchRouter`).

### 1.3 JSON envelope

* The envelope is `{"msgId": "...", <fields>}`.
* Most messages also carry `"deviceid"`. The phone fills in the watch's BT MAC, which is the key it uses internally for the device.
  * `JSONSender` reads it for routing: `str = jSONObject.getString("deviceid");` (`R:hm-JSONSender` `JSONSender.java:61`).
  * If the field is missing, it falls back to the connected device.
  * We should always include `"deviceid": "<watch BT MAC, AA:BB:..>"` because the original phone always does. The watch never reads it: the string `deviceid` does not occur in w-manager-service, the watch's host-manager (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service; **U5**).
* A `null` field value is dropped (org.json `put(k, null)` removes the key), so optional fields can simply be left out.
* **General-message tunnel.** Four msgIds are wrappers (`P:jsonmodel/JSONUtil.java:428-430`):
  * `mgr_app_message_delivery_req/res`
  * `mgr_host_message_delivery_req/res`
* The tunnelled message is a JSON **string** in `"data"`. The receiver unwraps it and dispatches on the inner `msgId`:
  * `String str5 = (String) JSONUtil.fromJSON(jSONObject, "from"); String str6 = (String) JSONUtil.fromJSON(jSONObject, "data");` (`R:hm-JSONController` `JSONController.java:185-186`)
  * `data` may also be a JSON array. In that case the receiver stores it as `json_array_data` (`:219`).
* Phone-to-watch tunnelled messages are built by `toJSONForGeneral` (`P:jsonmodel/JSONUtil.java:463-485`):
  `{"msgId":"mgr_host_message_delivery_req" | "mgr_app_message_delivery_res", "to":<from-of-request, optional>, "data":"{\"msgId\":\"<inner>\",...}"}`
* **Unknown msgIds are ignored silently.** The dispatcher looks up `this.mMsgMap.get(str2)` and does nothing when no receiver is registered (`R:hm-JSONController` `JSONController.java:245`).
  Our app can do the same for anything it does not implement.

---

## 2. Who opens the connection

* The watch opens it. The phone is the provider and only accepts:
  `protected void onServiceConnectionRequested(SAPeerAgent peerAgent) { ... acceptServiceConnectionRequest(peerAgent); }` (`P:service/HMSAPProviderService.java:203-208`)
* When the socket is up, `processServiceConnectionResponse` registers it and then calls `startSendingJson(btAddress)` (`:337`).
* `startSendingJson` then calls `JSONController.getInstance().onWearableConnected(deviceId)` (`:357`).
* That reaches `ConnectionExchangeJSONReceiver.onWearableConnected`, which sets `isReConnected = true; getWatchInformation(deviceId);` (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:492-496`).
* **The phone speaks first.**
* **Seen on a real Watch3 (FINDINGS §71):** the watch opens this connection only after the phone
  has run the Bluetooth feature exchange on `/system/bcmservice` (docs/services/BCMSERVICE.md).
  Without it, the watch never connects.
* Every connection-exchange step runs on one serial `CommandQueue` (`P:jsoncontroller/commands/CommandQueue.java:21-32`). Steps never overlap.

---

## 3. PRIORITY 1 — the connection-time conversation (already set-up watch)

### 3.0 Sequence diagram

The flags that decide the branches are:

* `is_initialed_watch` and `sync_required`, both from `mgr_watch_info_res`.
* Whether the phone already holds data files for this watch. **Our app never has them**; see the reset warning in step 7.

```
 #  dir  msgId                                   notes
 1  P→W  mgr_watch_info_req                      phone opens
 2  W→P  mgr_watch_info_res                      model/sw/flags; is_initialed_watch MUST be false
 3  P→W  mgr_wearable_status_req  (type=connect) capability exchange request
 4  W→P  mgr_wearable_status_res                 DeviceStatus XML of the watch
 5  W→P  mgr_host_status_req                     watch asks for phone capabilities
 6  P→W  mgr_host_status_res      (secureSend)   DeviceStatus XML of the phone ("HostStatus.xml")
 7  W→P  mgr_status_exchange_done (result=connect)
 8  P→W  sync_required 0/-1 : mgr_wearable_ready_for_restore_req
         sync_required 1/2  : mgr_apps_info_req → W→P mgr_apps_info_res → P→W mgr_apps_icon_req
                              → W→P mgr_apps_icon_res   (then ready_for_restore after step 11)
 9  W→P  mgr_wearable_ready_for_restore_res      ← phone marks device "connected" here
10  P→W  mgr_sync_time_zone_req                  (+ clocks datestring, settings etc., optional)
    P→W  "initial done" bundle: mgr_apps_order_req, mgr_widgets_order_req, runestone req,
         mgr_clocks_order_req, then mgr_sync_init_setting_req (secureSend, +300 ms)
11  W→P  mgr_sync_init_setting_res               watch's settings snapshot
         (if ready_for_restore_req not yet sent → send it now)
```

The order of steps 4 and 5 is decided by the watch. The phone handles both whenever they
arrive. `HandleWatchInformation` only *prepares* the HostStatus file in advance
(`iStatusManager.getHostDevice().requestGetHostStatus();`, `P:.../connectionexchange/HandleWatchInformation.java:264-266`).
`requestGetHostStatus()` only writes `HostStatus.xml`:
`StatusParser.SaveDeviceStatusToXML(this.mContext, deviceInfo3, "HostStatus.xml");` (`R:hm-HostDevice` `HostDevice.java:152`).

### 3.1 Step 1 — P→W `mgr_watch_info_req`

* Enum: `MGR_WATCH_INFO_REQ("mgr_watch_info_req", "String deviceid", "String btMac", "String hmVer", "int dp_lastapp", "String locale", "String fbe_mode", "boolean watchResourceTransferDone")` (`P:jsonmodel/JSONUtil.java:37`).
* Built in `P:.../connectionexchange/GetWatchInformation.java:77`:
  `JSONUtil.toJSON(JSONUtil.HMMessage.MGR_WATCH_INFO_REQ, this.mDeviceId, BluetoothAdapter.getDefaultAdapter().getAddress(), CommonUtils.getHMVersion(), 1, locale, sendDirectBootMode(...), Boolean.valueOf(z))`
* It is sent with `send` (non-secure).

| field | type | value / meaning |
|---|---|---|
| deviceid | string | watch BT MAC |
| btMac | string | **phone** BT MAC. Android 6+ returns `02:00:00:00:00:00` to normal apps; the watch accepts it (new-watch setup on a real Watch3, OOBE.md U-O1), so sending the real address isn't needed (**U5**). The watch does not validate it, but it uses it as a key: `handle_mgr_watch_info_req` looks it up in `db/wms/eula_passed_devices` (written by EULA-finished) and reports `is_initialed_watch:true` when it is not there; with no `btMac` it sends no `mgr_watch_info_res` at all (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service). |
| hmVer | string | plugin `versionName` (`P:utils/CommonUtils.java:783-793`). It falls back to `"none"`. The gearoplugin BuildConfig has `"2.2.09.24012551"`. Not checked against any value: the watch stores it in `db/wms/host_status/gm_version`; when it differs from the stored one it only starts a store update check for w-manager-service (`package_manager_stub_check_update`). No gating (**U6**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service, `handle_mgr_watch_info_req`). |
| dp_lastapp | int | always `1` (literal in the call) |
| locale | string | Java `Locale.toString()`, e.g. `en_US`, with zh/es remaps (`P:sharedlib/utils/SharedCommonUtils.java:179-195`) |
| fbe_mode | string | `"disable"` (user unlocked / no FBE) or `"enable"`. `return "disable"` is the default (`GetWatchInformation.java:126-141`). |
| watchResourceTransferDone | bool | true if the phone already holds the watch-face preview resources. **Our app: `false`.** With `false` the watch pushes nothing: it only stores the flag (`wms_event_handler_set_watch_resource_sent`; `true` also sets the preference `watch-full-resource-transfer-status`). While it is false, the watch holds back its watch-face preview-update results ("watch resource not sent yet") (**U7**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service; the effect on previews is INFERRED). |

* Reply: `mgr_watch_info_res`.
* If no reply arrives, the phone has no timer: `resetReadyForRestoreTimer` is an empty stub (`P:service/ICHostManager.java:98-99`).

### 3.2 Step 2 — W→P `mgr_watch_info_res`

* Parsed by `WatchInfo.fromJson` (`P:jsonmodel/connectionexchange/WatchInfo.java:243-266`). The field keys are in `:42-72`.
* All fields are optional to the parser. A missing `is_initialed_watch` defaults to `false`:
  `Boolean bool = booleanFromJson == null ? false : booleanFromJson;` (`:258`).

| field | type | use |
|---|---|---|
| model_number, model_name, software_version, android_version (Tizen ver), sales_code, serial, peer_id | string | identity. Keep them for our UI. |
| bt_mac_address | string | the phone switches its deviceId to this when it is present (`HandleWatchInformation.java:97-100`) |
| **is_initialed_watch** | bool | **true means the watch is in factory/OOBE state.** Our watch must report `false`. More exactly, on a Watch3 it is true when the `btMac` the phone sent is not in the watch's EULA-passed list (`db/wms/eula_passed_devices`): a reset watch, or one set up from a phone that sent another `btMac` (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service, `handle_mgr_watch_info_req`; U5). |
| **sync_required** | int | -1 (absent), 0 = normal, 1 = full data sync, 2 = info only (`GetWearableStatus.java:14-17` constants). It picks the branch in step 8. |
| isReactivationlocked, accountReactivationlock | bool/string | RL state. **Read only.** Stored at `HandleWatchInformation.java:157-159`. |
| standalone_mode | int | 1 = LTE standalone. Samsung shows a dialog and sends no status request (`:238-248`); Watch Bridge stops the session (`STOPPED_STANDALONE`) and asks the user to switch the watch back to phone mode. |
| battery_level, battery_capacity, battery_rated_current/voltage | int/string | info |
| watchface, default_clock_pkgname, default_pd_classname, default_font_familyname, default_ime_classname | string | info |
| one_ui_version, knox_* | string | info |
| sim_attached, profile_count, eID, esimProfileList, imei | | eSIM info (LTE models) |
| device_contact_count | int | info |

* Decision, from `P:.../connectionexchange/HandleWatchInformation.java:249-286` and `P:service/SAPHolder.java:245-249`:
  * `isGearFirstConnection()` is true when the socket is **not** "initialed" (the name is backwards).
  * In that case the phone continues:
    `this.mConnectionExchangeJSONReceiver.requestGetWearableStatus(GlobalConst.CAPABILITY_EXCHANGE_TYPE_CONNECT, this.mDeviceId);` (`:257`), where `CAPABILITY_EXCHANGE_TYPE_CONNECT = "connect"` (`P:constant/GlobalConst.java:90`).
  * If the watch *is* initialed, the phone stops:
    `HMLog.d(str3, "CM::Gear is first connection!!Stop Json Message");` (`:268`), followed by setup-wizard / "RESET Gear Reconnecting" UI.
  * **Our rule: if `is_initialed_watch == true`, send nothing further and alert the user**, unless
    first-time setup mode is on: then `HostManagerSession` sets the reset watch up after its checks
    (Reactivation Lock reported and off), as described in OOBE.md.
* The original phone also does a lot of local work when `is_initialed_watch` is true (`:193-210`, and `setWearableInitialConnection`, `ConnectionExchangeJSONReceiver.java:1025-1033`: `resetWatchAppList(...); resetSOSData(); ...clearSCSPref()`).
  That work is phone-side only, and it does not apply to a set-up watch.

### 3.3 Step 3 — P→W `mgr_wearable_status_req`

* Enum: `MGR_WEARABLE_STATUS_REQ("mgr_wearable_status_req", "String deviceid", "String type", "String timestamp")` (`P:jsonmodel/JSONUtil.java:32`).
* Sent with `send`.
* `type` is `"connect"` at connect time. Other values exist (for example `"sync"`, see step 4); they are not needed.
* `timestamp` is a cache token: `String str2 = Long.toString(System.currentTimeMillis()) + str;` (`R:hm-GetWearableStatus` `GetWearableStatus.java:67`).
  * `str` is the watch MAC with the colons removed, and **each character shifted by +10**:
    `sb.append((char) (replace.charAt(i) + '\n'));` (`:61`).
  * On reconnect the phone reuses its stored timestamp ("this is re-connection. keep this timestamp!").
  * **(inferred)** The watch probably compares it with the token it got last time and may omit or shorten the XML when the token matches.
  * **Our app: send a fresh token every connect**, so the watch always sends the full status. The watch does not parse it: `handle_mgr_wearable_status_req` compares it as a plain string with `db/wms/internal/status_sync_timestamp` (saved after a good `mgr_host_status_res`). Equal, and EULA finished: it sends `mgr_status_exchange_done` at once and asks no host status. Otherwise it sends `mgr_host_status_req`. A request with no `type` or no `timestamp` is ignored silently (**U8**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service).
* Reply: `mgr_wearable_status_res`.

### 3.4 Step 4 — W→P `mgr_wearable_status_res`

* Enum: `("mgr_wearable_status_res", "String deviceid", "String data", "String type")` (`P:jsonmodel/JSONUtil.java:33`).
* `data` is the watch's **DeviceStatus XML**. The phone saves it as `WearableStatus.xml` when it is non-empty (`R:hm-HRGWS-fallback` `HandleResponseGetWearableStatus.java:35-36,139`), then calls `syncWearableStatus()` (`:257`).
* If `type` is `"sync"` the phone refreshes its setup info (`:260`).
* This XML holds the watch's `deviceFeature` map (for example `support.backuprestore`, `voicecall`, `support.widgets`). The phone reads it everywhere through `StatusUtils.isSupportFeatureWearable(...)`.
* **Our app should parse and keep `deviceFeature`.**
* XML schema (writer `P:status/StatusParser.java:516-682`, reader `:184-470`):
  `<DeviceStatus><device><deviceID/><deviceName/><devicePlatform/><devicePlatformVersion/><deviceType/><modelNumber/><swVersion/><salesCode/><countryCode/><MCC/><MNC/><SDKVersion/><Resolution/><connectivity>…</connectivity><deviceFeature><key>value</key>…</deviceFeature><apps><app><name/><packagename/><version/><preloaded/><role/><features>…</features></app>…</apps></device></DeviceStatus>`
  (The reader also parses `security`, `notification` and `settings` sections, `:430-470`.)
* No reply is sent.

### 3.5 Steps 5–6 — W→P `mgr_host_status_req`, then P→W `mgr_host_status_res`

* Request enum: `("mgr_host_status_req", "String deviceid", "String type")` (`P:jsonmodel/JSONUtil.java:35`).
  The handler reads `type` and echoes it back (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:550-567`).
* Response enum: `MGR_HOST_STATUS_RES("mgr_host_status_res", "String deviceid", "String data", "String type", "String preinstalled")` (`:36`).
* It is **sent with `secureSend`**:
  `JSONSender.getInstance().sendSecureMessage(JSONUtil.toJSON(JSONUtil.HMMessage.MGR_HOST_STATUS_RES, new Object[]{this.mDeviceId, sb.toString(), this.mType, r1}).toString());` (`P:.../connectionexchange/SendHostStatusToWearableDevice.java:99`)

| field | type | value |
|---|---|---|
| deviceid | string | watch MAC |
| data | string | the phone's DeviceStatus XML (the schema in 3.4) |
| type | string | echo of the request `type` (e.g. `"connect"`) |
| preinstalled | string | `"true"` or `"false"`, from the PRE_APK_INSTALL pref `finished`, default `true` (`:97-98`). Send `"true"`. |

The `data` XML has these values (`R:hm-HostDevice` `HostDevice.java` `requestGetHostStatus`):

* `deviceID` = phone BT MAC
* `deviceName` = phone BT name (or `"none"`)
* `devicePlatform` = `"android"` (`setDevicePlatform(Constants.OS_ANDROID)`, `:163`; the constant is `"android"`)
* `devicePlatformVersion` = `Build.VERSION.RELEASE`
* `deviceType` = `"Host"` (`:169`)
* `modelNumber` = `Build.MODEL`
* `swVersion` = `Build.DISPLAY`
* `salesCode`, `countryCode`, `MCC`, `MNC`
* `SDKVersion` = SDK_INT
* `Resolution` = `"WxH"`

`deviceFeature` entries:

* `telephony` and `messaging` are `"true"`.
* `tablet` and `vendor` (`samsung` / `samsungMass` / `samsungGED` / manufacturer; `HostDevice.java getVendor`).
* `smartrelay`, `safetyassistance`, `autolock`. Watch Bridge reports `smartrelay` true while "Open on phone" is on, and turns it on or off with `mgr-smartrelay-req` (CONTEXT.md, smart relay).
* `phonenumber` (optional).
* `support.ime.wordstransfer`.
* `support.callforward` (`"true"`), `support.callforward.multisim` (`"false"`), `.primary` (`"false"`), `.carrier` (`"open"`), `.primarynum` (`"none"`). These are the defaults the code uses when no CF table matches.
* `support.doublepressing.lastapp`, `support.watchface.specialedition`, `support.texttemplate.default.vp1`, `support.health.socialnetworksharing` and `support.app.nodisplay` are all `"true"`.
* `support.email.sync`.
* `release.version` is `"unknown"` or `"solis"`.
* `support.esim.activation`, `support.samsungpay` and `support.push` are `"true"`.

The `apps` section lists only packages that the watch's own status names as `RequiredPackage` (`HostDevice.java:68-131`). An empty `<apps/>` is acceptable to the writer.

* **(inferred)** If the watch never gets this answer, it never sends `mgr_status_exchange_done`, and the handshake stalls. **VERIFIED** in the firmware (Watch3 firmware R850XXU1DWK2, w-manager-service, `handle_mgr_host_status_res`): it needs `type` and `data`, and `data` must parse; otherwise it drops the message without an answer. It applies the host status only when `preinstalled` is missing or `"true"`. No timer was found around this step (**U1**).
* Watch Bridge sends `vendor` from its "Phone maker told to the watch" setting (`"samsung"` by default, else this phone's manufacturer or `"Google"`; `AndroidHost.manufacturer`), `tablet` `"false"`, `support.samsungpay`/`support.push`/`support.esim.activation`/`support.callforward` `"false"`, and echoes `release.version` ("solis" or "unknown") (`HostManagerSession.hostStatusXml`). The watch stores the values in `db/wms/host_status/*` (`wms_status_manager_sync_host_status`: telephony, messaging, autolock, smartrelay, support.callforward*, support.esim.activation, support.push, support.samsungpay, support.email.sync, ...; `"true"` means on), and enables or disables watch apps whose metadata names a required `vendor` or `requiredDeviceFeature` ("vendor[...] does not match - disable app"). `telephony` other than `"false"` turns on the host's phone features. Which app reads which key is per app (for vendor: ../reminder/REMINDER.md and ECG.md) (**U9**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service).

* **`<connectivity>` is required (2026-12-15, from the watch's own logs and w-manager-service).** The watch stores the
  phone's XML as `HostStatus.xml` and loads it in `wms_status_manager_get_device_status`; for any vendor but "LO" a
  missing `<connectivity>` element fails the load ("Fail to get tag: connectivity"), so `wms_status_manager_sync_host_status`
  stops ("Status Retrival Fail") and none of `deviceFeature` reaches the watch's `db/wms/host_status/*` keys (telephony,
  messaging, smartrelay, support.*). An empty `<connectivity/>` is enough; Samsung's StatusParser always writes it (empty
  for a phone). Its contents change nothing: no code on the watch reads them, only whether the element is there.
  Until 0.0.25 Watch Bridge left it out; with 0.0.26 the Watch3 loads the status. With it, the sync also checks each
  watch app's `shared/res/features.xml` against the phone: a `requiredPackage` the phone's `<apps>` doesn't list
  (mandatory unless `mandatory` says otherwise), a `vendor` that doesn't match, or a `requiredDeviceFeature` the phone
  lacks disables that app. On the Watch3 no app is affected: Messages and Notifications list protocol versions only,
  and `com.samsung.fota-consumer` keeps its requirement in `shared/features.xml`, where the watch doesn't look (its
  update app kept running after the first accepted sync).
* **Vendor "LO" means an iPhone (2026-12-15, w-manager-service).** It is not a phone maker: Samsung's Android app
  sends `Build.MANUFACTURER` or one of its own values (`samsung`, `samsungMass`, `samsungGED`), never "LO". In
  w-manager-service all eight checks of `db/wms/host_status/vendor` against "LO" choose between the Android (SAP)
  handlers and the iOS ones (BLE, `wms_bap_*`) for a reply: app install and uninstall results, eSIM results, message
  delivery, call-forwarding primary, deep links. Besides skipping the `<connectivity>` check, "LO" changes nothing
  else there. About 80 other watch programs (weather, gallery, music, calls, settings, Health, notifications, watch
  faces and more) read the vendor and hold the string, for iPhone-only behaviour such as weather's one-city limit and
  the gallery hiding "Copy to phone" (WEATHER.md, GALLERY.md). Watch Bridge talks SAP over Bluetooth, so "LO" would
  send the watch's replies down a link it doesn't have: it must never report it.
* **The Samsung vendor values (2026-12-15).** Watch Bridge reports "samsung" by default ("Google" or the phone's
  maker if chosen). In w-manager-service most checks ask only whether the vendor *starts with* "samsung" (any case),
  so "samsung", "samsungMass" and "samsungGED" act alike there. A Samsung vendor:
  - sends watch-face and full watch resources to the phone over Wi-Fi Direct when it can
    (`handle_mgr_watch_face_resource_send_req`, `handle_mgr_watch_full_resource_send_req`); others go over Bluetooth;
  - tells the watch-face service the local and home time zones for dual-clock faces, after
    `mgr_sync_init_setting_req` and `mgr_sync_time_zone_req`;
  - keeps Messages (`com.samsung.message`) in the app and battery lists sent to the phone; for other vendors it is
    left out unless the watch has its own mobile network;
  - skips Wi-Fi networks the phone shares (`mgr_wifi_networks_info_ind`) on frequencies outside 2412–2484 MHz
    (5 GHz); other vendors' networks are all tried.
  Only "samsungMass" matters on its own: with `support.email.sync` missing from the status, it turns off the watch's
  email app (`com.samsung.wemail`, not on the Watch3); Watch Bridge always sends that key. "samsungGED" isn't checked
  by name anywhere on the watch. The Messages app (`msg-consumer-service`, `getConnectedVendorType`) lets the watch
  send MMS only for exactly "samsung" or "samsungMass", and only if the phone listed `supportMMS` in
  `support_features`; Watch Bridge lists none, so this changes nothing today. About 40 other programs hold the string
  "samsung" next to the vendor key; they were not read one by one (ECG and Reminders are known to need it: FEATURES.md).

### 3.6 Step 7 — W→P `mgr_status_exchange_done`

* Enum: `("mgr_status_exchange_done", "String deviceid", "String result", "String reason")` (`P:jsonmodel/JSONUtil.java:180`).
* `result` holds the exchange type. Null means `"connect"` (`P:.../connectionexchange/StatusExchangeDone.java:112-114`).
* If `result` is not `"connect"`, the phone only stores the timestamp. Nothing else happens (`:118-120`).
* For `"connect"` the phone (`:122-233`) does the following:
  * `SamsungAccountController.getInstance().requestTokenFromHM(...)`, and on Samsung phones that are not signed in, `sendSALogOutMessageToWMS(...)` (`:133-136`).
    **Do not copy this.** It sends `mgr_3g_connection_setting_req` with **empty** SA tokens (`P:service/samsungaccount/SamsungAccountController.java:233-251`). See §6.
  * **RESET-NEEDED TRAP (`:146-161`)**: `if (!hasCurrentDeviceDataFiles && !ICHostManager.getInstance().isGearInitialed(...)) { ... HMLog.e(str5, "CM::handleStatusExchangeDone() sendBroadcast to RESET GEAR"); ... "android.intent.watchmanager.action.WEARABLE_RESET_NEEDED" ... return false; }`
    * A phone with **no saved data for a set-up watch** (a fresh phone app, which is our exact situation) tells the *user* to reset the watch, and stops the handshake.
    * This is phone UI only; no reset message is sent.
    * **Our app must skip this branch** and continue as if the data files existed.
  * Wi-Fi profile sync and SCloud auto backup (`:168-182`). Optional / server-dependent.
* The next message depends on `sync_required` (`:196-230`):
  * **0**: sends `mgr_wearable_ready_for_restore_req` (`:203`).
    * One exception: if the phone has no icons yet and the watch is not initialed, it first sends `mgr_apps_icon_req` (`RE_SYNC_AFTER_OOBE_FAILED`) and sends ready_for_restore after the icons arrive (`:200-201`, `ConnectionExchangeJSONReceiver.java:1231,1250`).
  * **1 or 2**, watch not initialed: `this.mCommandQueue.queueCommand(new GetInitialDataRequest(this.mDeviceId, i));` (`:209`). This sends `mgr_apps_info_req` (`GetInitialDataRequest.java:31-36`).
  * **-1** (absent), phone has no data files: sends `mgr_wearable_ready_for_restore_req` (`:216-219`).
  * **-1**, phone has data files: sends `GetInitialDataRequest`, which is `mgr_appinfo_list_req` for -1 (`:228`; `GetInitialDataRequest.java:32`).
* **Our app:** for 0 or -1, send `mgr_wearable_ready_for_restore_req`. For 1 or 2, do the apps-info round trip (3.7) first.

### 3.7 Step 8 (sync_required 1/2 only) — the apps-info round trip

* P→W `mgr_apps_info_req {deviceid, locale}` (`P:jsonmodel/JSONUtil.java:61`).
  For -1 it is `mgr_appinfo_list_req` with the same fields (`:39`).
* W→P `mgr_apps_info_res`. Its fields are `clocklist, wapplist, fontlist, imelist, widgetlist` (XML strings) plus `settingnamearray/settingdataarray/resultnamearray/resultdataarray` (JSON arrays of file names and contents) (`:62`; parser `P:jsonmodel/connectionexchange/AppsInfo.java:120`).
* The phone stores these as files (`HandleAppsInfoList.java:56-63`). Then:
  * **sync_required 1**: it requests icons, `mgr_apps_icon_req {deviceid, sync:"all"}` (`ConnectionExchangeJSONReceiver.java:1231`).
  * **sync_required 2**: it requests icons and also runs "initial done" right away (`HandleAppsInfoList.java:64-73`).
  * In both cases it then sends `mgr_clocks_order_req {deviceid}` (`:74-78`; msgId at `P:message/modules/Watchfaces.java:57-58`).
* W→P `mgr_apps_icon_res {imagenamearray[], imagedataarray[] (base64)}` (`JSONUtil.java:64`).
  Once the icons are in, "initial done" runs for `NORMAL_FULL_SYNC` (`ConnectionExchangeJSONReceiver.java:1243-1246`).
* In this branch, `mgr_wearable_ready_for_restore_req` goes out **after** `mgr_sync_init_setting_res`:
  `if (!readPrefIsSendedReadyForRestoreReq) { ... MGR_WEARABLE_READY_FOR_RESTORE_REQ ... }` (`P:.../connectionexchange/HandleSyncInitSetting.java:50-52`).
  The flag is cleared at the start of every connection (`HandleWatchInformation.java:71`).

### 3.8 `mgr_wearable_ready_for_restore_req` / `_res` — the "connected" milestone

* Enum: `("mgr_wearable_ready_for_restore_req", "String deviceid")` and `_res`, also `{deviceid}` (`P:jsonmodel/JSONUtil.java:43-44`).
* **The name is misleading. This is the normal reconnect handshake, not a backup restore.**
  The original phone sends it on every ordinary reconnect of a set-up watch (`StatusExchangeDone.java:203,213,219,226`).
  The real restore is `mgr_restore_start` (§6).
* When the phone receives `_res`, it declares the device connected:
  `if (JSONUtil.HMMessage.MGR_WEARABLE_READY_FOR_RESTORE_RES.getMsgId().equals(str)) { ... bundle.putInt("connectStatus", 2); ...` (`P:service/HMSAPProviderService.java:422-446`).
  The watch's own "connected" point is `_wms_event_handler_signal_to_systemd` (`memory/wms/wmanager_connected` = true, `db/wms/startunit` = 1, consumer services launched). It runs after a good `mgr_host_status_res`, after a matching timestamp, or after EULA-finished, but only when the phone's `btMac` is in the EULA-passed list and `db/wms/full_sync_checker` is 0 (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service; **U1**).
* The phone's other reactions to `_res`:
  * `handleReadyForRestore` (`ConnectionExchangeJSONReceiver.java:574-640`): with sync_required 0 and data sync complete (default `true`), `JSONControllerUtils.callInitialDoneInternally(deviceId)` (`:600`) starts the "initial done" bundle (3.9).
    With sync_required -1 it only requests watch-face resources (`:611`, optional).
  * `TimeJSONReceiver`: `sendTimeZone(deviceId);` (`P:jsoncontroller/TimeJSONReceiver.java:88-90`), so **P→W `mgr_sync_time_zone_req`** (3.10).
  * HomeScreen: `sendClockDateStringReq` (`P:jsoncontroller/HomeScreenJSONReceiver.java:90-91`), which sends `mgr_clocks_get_datestring_req {deviceid, skeleton, bestpattern, timestamp}` (`P:message/modules/Watchfaces.java:15-16`). Optional; it localises clock date strings.
  * SA, CF, BnR, Settings and Circle receivers do server or optional work (§5). The Circle one may send `mgr_wearable_auto_pairing_req`. Do not send it (§6).

### 3.9 The "initial done" bundle (P→W)

`handleInitialDone` (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:656-671`). This is an internal event (`mgr_initial_done` is never sent on the wire; `JSONControllerUtils.java:187-189`). It sends:

1. `mgr_apps_order_req {deviceid}` (`:659`). Reply: `mgr_apps_order_res {deviceid, data:<apps order XML>}` (`JSONUtil.java:50-51`).
2. If the watch has feature `support.widgets`: `mgr_widgets_order_req {deviceid}` (`:660-663`). Reply: `mgr_widgets_order_res {data: XML}` (`:55-56`).
3. Runestone (Samsung personalisation): `mgr_host_message_delivery_req` with `data`=`{"msgId":"mgr_runestone_supported_applist_req","deviceid":..}`, sent with **secureSend** (`:665`). Optional.
4. `mgr_clocks_order_req {deviceid}` (`:666`). Reply: `mgr_clocks_order_res {deviceid, data}` (`Watchfaces.java:57-60`).
5. Local refresh only (`refreshSetupManagerAllData`, `:667`).
6. **`mgr_sync_init_setting_req`** via `jsonSendInitSyncSettingValue(true, deviceId)` (`:668`; see 3.11).
7. `syncAgreementSOSStatus`: SOS agreement messages over the delivery tunnel. Optional (`:670`).

Items 1, 2 and 4 are requests whose answers feed the phone's app-order and watch-face UI.
They are optional for staying connected (**U2**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service: the watch reaches its connected point at the host-status exchange, before these).

### 3.10 Time, date, timezone, 12/24 h, locale (P→W)

All are sent with `send`. Sources are in `P:jsoncontroller/TimeJSONReceiver.java`.

| msgId | fields (`JSONUtil.java`) | values | when |
|---|---|---|---|
| `mgr_sync_time_zone_req` | deviceid, data, gmt, hometimezone (`:144`) | data = `TimeZone.getDefault().getID()` (e.g. `Europe/Athens`); gmt = `Long.toString(getRawOffset())` in ms; hometimezone = Samsung `homecity_timezone` setting, `""` on others (`:127-130`) | on ready_for_restore_res; TIMEZONE_CHANGED (`P:service/HostManager.java:364-381`); on watch `mgr_auto_sync_date_time` |
| `mgr_only_sync_date_time_req` | deviceid, datetime, datetimeepoch (`:131`) | `"yyyy MM dd HH mm ss"` local time, and epoch ms as a string (`:104`) | DATE_CHANGED/TIME_SET (`HostManager.java:352`), TZ change, `mgr_auto_sync_date_time` |
| `mgr_sync_time_1224_time` | deviceid, data (`:141`) | `"24"` or `"12"` (`DateFormat.is24HourFormat ? "24" : "12"`, `:157`; `MAINLAND_CHINA_CTC_MNC_12 = "12"`) | DATE_CHANGED/TIME_SET (`HostManager.java:353`) |
| `mgr_setting_time_format_req` | deviceid, data (`:174`) | date format: `"MM-dd-yyyy"`, `"dd-MM-yyyy"` or `"yyyy-MM-dd"` (`:165-177`) | date-format setting change (`SettingsJSONReceiver.java:209`) |
| `mgr_only_sync_locale_req` | deviceid, data (`:132`) | locale string (`fil_PH` becomes `tl_PH`) (`:110-115`) | LOCALE_CHANGED (`HostManager.java:392`) |
| `mgr_autotimesync_ind` | deviceid, autotimesync int (`:235`) | Android `auto_time` 0/1 | when the auto-time setting changes (`P:jsoncontroller/SettingsJSONReceiver.java:262`) |
| `mgr_gps_changed_req` | deviceid, gps boolean (`R:JSONUtil.java:227`) | `LocationManager.isProviderEnabled("gps")` | PROVIDERS_CHANGED, only when it differs from the last value (`R:service/HostManager.java:458-466`); not at connect. The watch answers `mgr_gps_changed_res` {result} |
| `mgr_wps_changed_req` | deviceid, wps boolean (`R:JSONUtil.java:229`) | `isProviderEnabled("network")`: network location (Wi-Fi positioning) | as `mgr_gps_changed_req` (`HostManager.java:471-481`); Samsung skips watches with connected type 2. The watch answers `mgr_wps_changed_res` |

### 3.11 `mgr_sync_init_setting_req` (P→W, secureSend) and `mgr_sync_init_setting_res` (W→P)

* The request is built in `SendInitSyncSettingValue` and sent 300 ms later with **secureSend**:
  `JSONSender.getInstance().sendSecureMessage(SendInitSyncSettingValue.this.initSyncJson.toString()); ... }, 300L);` (`R:hm-SendInit` `SendInitSyncSettingValue.java:278-282`).
* The 41 fields follow `JSONUtil.java:41`, with values from the call at `R:hm-SendInit :272`:

| field | type | value used by the original phone (our proposal) |
|---|---|---|
| deviceid | str | watch MAC |
| timezone | str | `TimeZone.getDefault().getID()` |
| dateformat | str | phone date format (see 3.10) |
| date1224 | str | `"24"`/`"12"`. Bad-code line `:129` shows the inverted form `!is24HourFormat ? "24" : "12"`; trust `TimeJSONReceiver.java:157` (is24 means `"24"`). |
| datetime | str | `"yyyy MM dd HH mm ss"` |
| autotimesync | int | `Settings.System auto_time` (`:133`) |
| isfrominitial | bool | `true` (from the initial-done path) |
| locale | str | locale string |
| tablet | str | literal `"true"` in Samsung's call; Watch Bridge sends `"false"`. The watch reads it as Smart Relay support: `"true"` sets `db/wms/smart_relay_support` to 1, anything else to 0 (**U3**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service, `handle_mgr_sync_init_setting_req`) |
| datetimeepoch | str | epoch ms |
| safety, safety_cam, safety_voice, safety_declared | str | SOS settings (`"false"`, `"1"`, `"1"`, `"0"` are safe "off" values per `:139-162`). Condition polarity uncertain (bad code). |
| incomingCall, usingCamera | str | `"false"`, `"false"` |
| safetyVersion | int | Samsung SafetyAssurance app versionCode; `0` if not installed (`getSafetyAssurancehVersionCode`) |
| dualModel | bool | false |
| PhoneTypeSim1/2, PhoneNumberSim1/2 | str | omit (null) unless the host supports CF |
| LastCallForwardingAction, LastCallForwardingActionSim2 | int | `-1`, `-1` (literals) |
| hostcftype | str | CF type (`GlobalConst.FIELD_CF_TYPE_SS` when not voicecall) |
| showautocfd, isautocallforward | str | `"false"` |
| callfwduseragreement | bool | `false` (literal) |
| gmt | str | raw offset in ms |
| editPhoneNumberSIM1/2 | str | omit |
| screenOnOff, gestureDetail | int (declared boolean) | notification "turn on screen" and "show details", each 0/1 |
| smartreply | str | `"true"` default |
| isRoaming | bool | phone roaming |
| show_noti_while_wearing_gear | bool | default `true` |
| safety_delay | int | 0 |
| safety_silent_call, safety_silent_call_name, safety_silent_call_number | str | prefs, default `"0"` |
| hometimezone | str | `""` on non-Samsung |

* Response enum: `MGR_SYNC_INIT_SETTING_RES("mgr_sync_init_setting_res", "String deviceid", "boolean sim_attached", "int noti_onoff", "int wakeup", "int smart", "String powerkeydoublepressing", "String idle_clock", "String orderType", "String incomingcall", "String usingcamera", "String idle_font_familyname", ... "int wear_onoff", ... "int ups_status", ... "boolean error_log", "boolean support_cmc_phase2")` (`JSONUtil.java:42`).
  It is the watch's current settings snapshot. Store it.
* Phone reactions to the response:
  * `HandleSyncInitSetting` sends ready_for_restore if it is still pending, otherwise broadcasts `DATA_EXCHANGE_FINISHED` (`HandleSyncInitSetting.java:39-73`).
  * It may send `mgr_d2d_sync_req` (`:75-77`, optional).
  * `SettingsJSONReceiver` sends primary contacts (`:369-372`).
  * `BatteryStateJSONReceiver` sends `mgr_phone_battery_state_ind {state}` on AOD-capable Samsung phones (`P:jsoncontroller/BatteryStateJSONReceiver.java:79-81`; `state` is the Android `BatteryManager` status, 2 = charging … 5 = full).
  * `PMJSONReceiver` initialises the package manager (`:324-330`).

### 3.12 Reconnect handling

* Every SAP connect repeats the whole sequence from step 1: `onWearableConnected` creates a new `CommandQueue` and queues `GetWatchInformation` (`ConnectionExchangeJSONReceiver.java:517-525`).
* `isReConnected` only adds an SOS-settings fetch over the delivery tunnel (`HandleWatchInformation.java:179-186`).
* On a socket loss the phone only clears its state (`P:service/HMSAPProviderService.java:469-496`). It never sends anything.

### 3.13 Timeouts / no answer

* The phone side has **no** HM-level timeouts or retries. The ready-for-restore timer is an empty stub (`P:service/ICHostManager.java:98-99`).
* The only retry is the transport-level `send_data` re-call on exception, `if (this.number_of_send < 10)` (`R:hm-sock` `HMSAPSASocket.java:317`).
* What the **watch** does when the phone stays silent: w-manager-service has no timer around the handshake; it just stays short of its connected point (no consumer services started). Its only timers are for call forwarding, location, logs, Wi-Fi Direct and watch-face previews (2 min) (**U1**, INFERRED 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service: no handshake alarm found). SAP-level timeouts live in sapd and are not covered.

### 3.14 MINIMUM SET for "connected and quiet" (proposal)

Send:

* `mgr_watch_info_req`
* `mgr_wearable_status_req` (type `connect`)
* `mgr_host_status_res` (secure, a reasonable HostStatus XML)
* `mgr_wearable_ready_for_restore_req`
* `mgr_sync_time_zone_req`
* `mgr_only_sync_date_time_req`
* `mgr_sync_time_1224_time`
* `mgr_sync_init_setting_req` (secure)

Answer: everything in §4 marked **must**.

If `sync_required` is 1 or 2, also do `mgr_apps_info_req`, then `mgr_apps_icon_req` (sync `"all"`), before ready_for_restore.

Probably harmless and recommended: `mgr_apps_order_req`, `mgr_clocks_order_req`, `mgr_widgets_order_req`. Their responses give us the watch's app/face lists.

The watch reaches its connected point at the host-status exchange (§3, U1); the later steps only apply settings (**U2**). Confirm on the device by logging the watch's messages after each step.

---

## 4. PRIORITY 2 — watch-initiated requests during normal use

"must" means the phone always answers and the watch expects the answer. "ack" means the phone only stores the value.

| W→P msgId | fields | phone reply | priority | source |
|---|---|---|---|---|
| `mgr_host_status_req` | deviceid, type | `mgr_host_status_res` (secure, 3.5) | **must** | `ConnectionExchangeJSONReceiver.java:215-218,550-567` |
| `mgr_systemtime_req` | deviceid, long t1 | `mgr_systemtime_res {deviceid, t1 (echo), t2 = recv ms, t3 = send ms}` | **must** (watch clock) | `TimeJSONReceiver.java:81-87`; enum `JSONUtil.java:136-137` |
| `mgr_time_req` | deviceid, long t1 | `mgr_time_res {deviceid, t1, t2, t3, ntp_t2, ntp_t3}`. NTP from `pool.ntp.org` with a 5 s timeout; `ntp_*` = 0 if NTP fails | **must** | `TimeJSONReceiver.java:28,80,180-216`; enum `:134-135` |
| `mgr_auto_sync_date_time` | deviceid, data | `mgr_sync_time_zone_req` + `mgr_only_sync_date_time_req` | **must** | `TimeJSONReceiver.java:76-78` |
| `mgr_host_battery_level_req` | deviceid | `mgr_host_battery_level_res {deviceid, int battery_level}` (`BatteryManager` property 4 = capacity %) | **must** (phone-battery complication) | `SettingsJSONReceiver.java:474-476,786-792`; enum `JSONUtil.java:322-323` |
| `mgr_datanetwork_req` | deviceid | `mgr_datanetwork_res {deviceid, int data}`: 0 none, 1 mobile, 2 wifi | **must** | `SettingsJSONReceiver.java:438-440,2092-2095,108-111` |
| `mgr_datanetwork_monitor_req` | deviceid, int data (1 = start) | `mgr_datanetwork_monitor_res {deviceid, result:"true", reason:0}`, then `mgr_datanetwork_ind {deviceid, data}` on change | should | `:442-444,2097-2107`; enum `JSONUtil.java:264-266` |
| `mgr_wifi_network_monitor_req` | deviceid, is_request | none at once. On a later connect, if Wi-Fi is up: `mgr_wifi_network_monitor_res {deviceid, res:true}` | optional | `:470-472,794-798`; `ConnectionExchangeJSONReceiver.java:642-654` |
| `mgr_app_user_agreement_req` | deviceid, booleans `S-Voice`, `FMD&FMG`, `ErrorLog` (or `data` object) | `mgr_app_user_agreement_res {deviceid}` | **must** (ack) | `SettingsJSONReceiver.java:426-428,2054-2060`; enum `JSONUtil.java:91-96` |
| `mgr_noti_indicator_req` | deviceid, bool state | `mgr_noti_indicator_res {deviceid, result:"success"}` (string, although the enum says boolean) | should | `:386-388,943-958` |
| `mgr_noti_onoff_req` | deviceid, int value | none in the Watch3 plugin (store); the Gear S / Galaxy Watch / Watch Active plugins reply `mgr_noti_onoff_res`, which Watch Bridge sends | ack | `:380-382,859-866` |
| `mgr_gear_wear_onoff_req` | deviceid, int value (-1 means 0) | none (store wear state) | ack | `:450-452,2131-2156` |
| `mgr_clock_set_widget_req` | pkgName (the face the user picked on the watch) | none (store it as the current face) | ack | `P:watchface/messenger/ClockDataJsonMessenger.java:721-732` |
| `mgr_ups_mode_ind` | status int | none (power-saving state) | ack | `:418-420,1364-…` |
| `mgr_FeatureChange_req` | deviceid, feature, bool value | none (update deviceFeature map) | ack | `:376-378,808-815`; enum `JSONUtil.java:34` |
| `gear_setting_mirroring_sync_req`, `tts_setting_mirroring_sync_req`, `input_settings_mirroring_sync_req` | data | none (settings mirror) | ack | `:466-469`; `P:constant/SettingConstant.java:205,208,369` |
| `mgr_wearable_device_status_res` | battery_level, charging_mode, lock_status, memory_* … | none (status card) | ack | `JSONUtil.java:206`; `HandleWearableDeviceStatus.java` |
| `mgr_wearable_battery_state_ind` | state, level, remaining_time | none | ack | `JSONUtil.java:365` |
| `mgr_update_checklist_ind` | clocklist, wapplist, fontlist (XML) | none (store) | ack | `ConnectionExchangeJSONReceiver.java:841-862` |
| `mgr_wapps_list_req`, `mgr_font_list_req`, `mgr_tts_list_req`, `mgr_ime_list_req` | XML lists | `mgr_*_list_res {deviceid, result, reason}`; Watch Bridge answers `result:"success", reason:0`, as Samsung does once it stored the list (other result values **U4**) | should (after app install/locale) | `JSONUtil.java:221-237` |
| `mgr_android_intent_req` | remote_app_id, host_package_name, host_class_name, extra_data, reply_requested, request_type | `mgr_android_intent_res {deviceid, remote_app_id, remote_extra_data, result, error_code}` when reply_requested | optional (watch wants to open a phone app) | `JSONUtil.java:304-305`; `AndroidIntent.java:77-83` |
| `mgr_launch_remote_browser_req` | deviceid, url | none (opens the URL on the phone). Watch Bridge opens only `shealthmonitor://` links, as its own ECG or blood-pressure screen (`docs/services/BP.md` §10) | optional | `ConnectionExchangeJSONReceiver.java:527-538` |
| `mgr_validate_hostpackage_req` | deviceid, packagename | `mgr_validate_hostpackage_res {deviceid, installed, versioncode, packagename}`, not secure; versioncode -1 when not installed. Watch Bridge answers from the package manager, and counts Samsung Health Monitor as installed while ECG or blood pressure is on (`docs/services/ECG.md`) | should: the watch's ECG and BP apps show "install on your phone" without it | `P:message/modules/PMMessage.java:9-10`; `PMJSONReceiver.java:241-253` |
| `mgr_app_message_delivery_req` with inner `mgr_launch_watchface_req` / `mgr_launch_watchface_s_req` ("Edit on phone") | from, data | `mgr_host_message_delivery_req {data:"{msgId:mgr_launch_watchface_res / _s_res, result:\"success\"}"}` after opening the phone's watch faces screen | should (the watch waits for it) | `watchface/messenger/ClockDataJsonMessenger.java` (WATCHFACES.md) |
| `mgr_show_on_device_req`, `mgr_startactivity_req`, `mgr_tts_show_on_device_req` | data / package, class | `mgr_show_on_device_res` / `mgr_startactivity_res {result, reason}` | optional | `JSONUtil.java:97-100,269-270` |
| `mgr_app_message_delivery_req` with inner `samsung_connect_eula_state_req` | from, data | `mgr_app_message_delivery_res {to:<from>, data:"{msgId:samsung_connect_eula_state_res, result:<int 0/1>}"}` | should (send 0) | `ConnectionExchangeJSONReceiver.java:338-340` |
| `mgr_location_set_req` | int state | (host-location toggle) | optional | `ControlMyDeviceJSONReceiver.java:101-102` |
| `mgr-stopalert-rsq` | reason, deviceid | (watch stops find-my-watch alert) | optional | `ControlMyDeviceJSONReceiver.java:82` |
| `mgr_setting_apps_order_type_req` | isSortByRecentsEnabled | none (§5.1, "Last used apps first") | kept | `ControlMyDeviceJSONReceiver.java:95-96` |
| `mgr_account_info_req` | deviceid | `mgr_account_info_res {result:"success"/"failure", errorcode, deviceid}` (`HostManager.java` decompile, case 5048). Answer `"failure"`, errorcode 1 (meaning **U4**) | SA, server | `SAJSONReceiver.java:72-75` |
| `mgr_app_message_delivery_req` with inner `samsung_account_login` (from the watch's Samsung account app, e.g. for Bixby's setup) | from, data | Samsung: `mgr_app_message_delivery_res {to:<from>, data:{msgId:samsung_account_login, dsc, check_mobile_account_exist}}` at once, no `result`, then a sign-in on the phone. Watch Bridge: the same tunnel with `{msgId:samsung_account_login, result:"0", reason}` only | should: without an answer the watch waits about 25 s; a result other than `"1"` (or empty) makes its account app report "not available" at once (`SessionRequestAuthcode` callback, Watch3 firmware) | `SADeviceSecurityCodeMaker.java:68-71`; `SAJSONReceiver.java:76-79` |
| `mgr_push_*_req`, `mgr_samsung_account_login_req` | tokens | none / Samsung server | ignore | `PushJSONReceiver`, `SAJSONReceiver.java:76-106` |

---

## 5. PRIORITY 3 — remaining HM features (P→W unless noted)

`OK` = useful without Samsung servers; `SRV` = needs Samsung servers or account; `RISK` = see §6.

| feature | msgIds | verdict |
|---|---|---|
| Watch status / storage / RAM | `mgr_wearable_device_status_req/res`, `mgr_about_gear_battery_storage_ram_info_req/res`, `mgr_ram_usage_info_req/res`, `mgr_battery_status_req/res` (`JSONUtil.java:205-216`) | OK, read-only. Battery and storage: implemented (§5.1); storage by kind and running apps: implemented (§5.2) |
| RAM / storage clean | `mgr_ram_clean_now_req {applist}`, `mgr_storage_clean_now_req` (`:217-220`) | OK: implemented (§5.2). Storage clean empties app caches only; RAM clean force-closes apps |
| Phone battery to watch | `mgr_phone_battery_state_ind {state}` (`:364`), `mgr_host_battery_level_res` | OK |
| Time / locale | 3.10 | OK (NTP not Samsung). The phone's "Automatic date and time" switch on change: implemented (§5.5) |
| Watch pages opened on the phone | `mgr_show_on_device_req {data}` (W→P), `mgr_show_on_device_res {data, result, reason}` (`:97-98`) | OK: implemented (§5.5) |
| Battery card | `mgr_battery_card_info_req/res {battery_level, battery_charge, remaining_time}` (`:215-216`) | OK, but nothing new: the same three fields come in `mgr_about_gear_battery_storage_ram_info_res`, already shown |
| Notifications settings (implemented: SETTINGS.md) | `mgr_noti_onoff_req`, `mgr_noti_screen_onoff_req`, `mgr_noti_detail_gesture_req`, `mgr_noti_indicator_req`, `mgr_show_noti_while_wearing_gear_req`, `mgr_notification_gear_app_block/unblock_req` (`:121-130,309-316`) | OK (notification *content* uses another service) |
| App list / order / launch / hide | Order: implemented (§5.1). `mgr_apps_order_req/res`, `mgr_wappslist_req/res`, `mgr_application_launch_req {packageName, className}`, `mgr_hide_apps_res`, `mgr_setting_apps_order_type_req` (`:47-54`) | OK |
| Widgets (tiles) | Order, adding and removing: implemented (§5.1). `mgr_widgets_order_req/res`, `mgr_widget_install_req`, `mgr_edit_widgets_req/res` (`:55-60,171-172`) | OK |
| Watch faces | `mgr_clocks_order_req/res`, `mgr_clockslist_req/res`, `mgr_clock_set_idle_req {deviceid, pkgName}`, `mgr_clocks_get_datestring_req`, `mgr_watchface_*` (`P:message/modules/Watchfaces.java:9-101`) | Listing, switching, reordering, "Edit on phone" and removing a face the user installed: implemented (WATCHFACES.md). Installing from the store is SRV; from a file: INSTALL.md. |
| Watch-face gallery (photo face) | `mgr_watch_gallery_add/del/sync/img_send_req/res` (`:181-188`) | OK: add and delete implemented, both ways (§5.4); sync and img_send don't exist on the Watch3 |
| Fonts / IME / TTS | `mgr_font_set_req`, `mgr_ime_set_req`, `mgr_ime_*_file_*`, `mgr_tts_list_*` (`:223-245`) | OK (Swift language files SRV) |
| Text templates (quick replies) | `mgr_text_template_update_req {quick_response[], call_decline[]}`, `mgr_text_template_in_edit_*` (`:250-254`) | OK: implemented (§5.1) |
| Palm / gestures / voice control | `mgr_setting_palm_motion_req`, `mgr_setting_voice_control_req`, `mgr_setting_smartreply_req` (`:115,189,199`) | OK |
| Power saving | `mgr_ups_mode_req {status}`, `_res`, `_ind` (`:224-226`) | OK: implemented (SETTINGS.md) |
| Find my watch (ring) | `mgr-startalert-rsq {alertTime, callstate, deviceid}` / `mgr-stopalert-rsq {reason, deviceid}` / `-res` (`:105-114`) | OK (ring only). Not the lock variant. Tried 2026-12-11 (Watch3, `--es findwatch`): the watch answers `mgr-startalert-res` and `mgr-startactivityalert-res` (success), opens its Find My Gear screen, and stops on `mgr-stopalert-rsq {reason:0}` (`mgr-stopalert-res` success). |
| Watch location | `mgr_wearable_location_req {deviceid, reason}` / `_res {result, latitude, longitude, time}` (`:103-104`) | OK: implemented (§5.2) |
| Network monitor | `mgr_datanetwork_*`, `mgr_wifi_network_monitor_*`, `mgr_wifi_networks_info_ind {WifiData}` (`:264-271,359-360`) | One Wi-Fi network the user gives: implemented (§5.6) |
| SOS / safety | `mgr_setting_safety_req`, `sosrequests-*` (tunnel), `mgr_ns_primary_contactlist_req` (`:149-170,45`); see [SOS.md](SOS.md) | OK in principle, but fall detection / SOS is safety-critical, so leave it untouched |
| Call forwarding / NumberSync | `mgr_setting_call_forward_*`, `mgr_callforwarding_set_primary_*`, `mgr_numbersync_*`, `auto_tac` (`:70-79,282-293`) | SRV/carrier (LTE models) |
| eSIM | `mgr_esim2*`, `mgr_onenumberInfo*` (`:332-353,379-389`) | SRV, RISK (profile changes) |
| Samsung account / tokens | `mgr_3g_connection_setting_req/res`, `mgr_gear_authcode_req/res`, `mgr_account_info_*`, `mgr_generic_apps_token_deliver_req`, `samsung_account_*`, `mgr_samsung_account_login_*` (`:191-197,324-329`) | SRV, RISK |
| Reactivation lock | `mgr_reactivationlock_set/unlock_req/res` (`:272-279`) | SRV, **RISK, never send** |
| Push | `mgr_push_*` (`:294-303`) | SRV |
| Find My Mobile config / lock | `mgr_fmm_config_info_*`, `mgr_fmm_set_config_*`, `mgr_lock_device_req`, `mgr_lockRandom_req` (`:84-90,109-112`) | SRV, RISK |
| Runestone (personalisation) | `mgr_runestone_*` (`:58-59,375-378`) | SRV |
| Backup & restore | `bnr_*` / `MGR_GENERAL_BNR_*` (BnRJSONReceiver), `mgr_restore_start` (`:143`). On the Watch3 the `bnr_*` messages go to `com.samsung.w-samsung-cloud` (its package metadata lists them), which backs up to and restores from Samsung Cloud itself. Samsung's local backup is files the phone already holds (wapplist, clocklist, settings XML, backgrounds), and restore downloads the apps again from the Galaxy Store (`G:hostmanager/br/BackupManager.java`, `RestoreInstallManager.java`). Watch Bridge's own backup (`WatchBackup`, `BackupActivity`) uses none of these: it saves what it already reads (settings, orders, current face, hidden apps) and the package files it installed, and restores with the messages it already sends (install, `mgr_hide_apps_req` with every change at once, the order messages, `mgr_clock_set_idle_req`, setting changes), changing only what differs | SRV (SCloud), RISK |
| Logs | `mgr_wearable_dumpfile_req/res`, `mgr_samsungmembers_dumpfile_*` (`:145-148`) | Beta, works on the Watch3: see §5.5 |
| Ping | `mgr_ping_req {ping_start, ping_interval}` / `_res`, `mgr_ping_ind` | Not for Android: only the iOS (BLE "bap") side of w-manager-service registers `mgr_ping_req`, and the alarm that sends `mgr_ping_ind` logs "PING for iOS-GM". A SAP link has its own keep-alive |
| CMC (call & message continuity) | `mgr_watch_cmc_*` (`:368-370`) | SRV |
| SmartThings / Tracker | `iot-gearAsThing-req`, `geofinder-activate-req` (`:354-358`) | SRV |
| Weather / news | `mgr-weather-res`, `mgr-news-req/res` (`:118-120`) | separate providers |
| Package manager (install/uninstall watch apps) | `PMMessage.MGR_WAPPS_INSTALL_*`, `MGR_WAPPS_UNINSTALL_*` (PMJSONReceiver) | Store downloads: SRV. Installing a file the user has: implemented (INSTALL.md). Uninstall is RISK: forbidden, except removing a watch face the user installed, after a confirmation (WATCHFACES.md). |

### 5.1 Implemented: battery and storage, worn state, quick replies, app and tile order

Code: `HostManagerSession` and `WatchApps`; tests: `WatchAppsTests`. `G:` = the older `gearrplugin`, where
these methods decompiled; the Watch3 plugin has the same code wherever its own copy decompiled.

* **Battery and storage.** P→W `mgr_about_gear_battery_storage_ram_info_req {deviceid}`; W→P `_res
  {battery_level:"39", battery_charge:1, remaining_time:70, storage_total/used/remain: byte strings,
  ram_total/used/remain}` (`P:jsoncontroller/BatteryStateJSONReceiver.java:270-320`). `battery_charge`
  1 = charging; `remaining_time` is minutes, -1 or 0 while the watch is still learning
  (Samsung's watch-status card, `DeviceStatusUtil.java:35-41,115-131` in the plugin's `gearoplugin` package). The Watch3 also sends it unasked.
  Watch Bridge asks while its main screen shows, at most every 5 minutes.
* **Worn.** `mgr_gear_wear_onoff_req {value}`, no reply. Samsung treats -1 as 0 ("unknown") and 0 or 1
  as worn (`P:notification/util/Utils.java:170-178`); the Watch3 sent 2 off the wrist, on connect and on a change.
  Watch Bridge shows 1 as worn, 2 and above as not worn, 0 as unknown.
  Put on and taken off twice on 2026-12-10, the Watch3 sent nothing: its own log showed `wear state[0]`
  throughout (STARTER `scontext_util_handle_lock_state`, logged with `bPossible [0]`, on a watch with no
  screen lock) while it saw the wrist gestures. So the watch only reports what its own wear detection
  decides, and that was not running.
* **Quick replies.** Both ways `mgr_text_template_update_req {quick_response[], call_decline[]}`, plain,
  the watch's order. The watch sends its lists on every connect. Built-in entries are ids such as
  `WDS_IME_MBODY_YES_M_TEMPLATE_ABB` (`P:constant/GlobalConst.java:592-594`), which the watch shows in its
  language and the phone sends back unchanged (`P:...JSonTableModelPOP`); others are plain text. Samsung's
  editor allows 30 replies, 6 call-decline messages and 30 characters each
  (`G:gearoplugin/activity/setting/textinput/SAQuickMessageListActivity.java:52-53`,
  `SAQuickMessageEditActivity.java:147-148`). The watch's built-in ids are longer than 30 and are never cut.
  The Watch3 answers a list from the phone with `mgr_text_template_update_res {result:"success", reason:0}`,
  which Samsung's phone doesn't read (seen 2026-12-10).
* **App order.** The phone sends `mgr_apps_order_res {deviceid, data}` with
  `<?xml…?><data><item><packageName/><className/></item>…</data>`: no `itemperPage`, the task manager
  `com.samsung.w-taskmanager` first, then every app the watch listed
  (`G:hostmanager/jsoncontroller/AppsDataJSONReceiver.java:1123-1384`, `G:hostmanager/setup/SetupManager.java:2668-2694`,
  `G:gearoplugin/activity/reorder/ReorderActivity.java:541-574`). No ack; the watch reports its order when it has taken the new one (below, "Last used apps first").
* **Tile order.** The phone sends `mgr_widgets_order_res {data}`, **without deviceid**, with
  `<data><loadedWidgets><item><packageName/><widgetID/><uid/><order>1…</order></item>…</loadedWidgets><unloadedWidgets/></data>`
  (`G:AppsDataJSONReceiver.java:837-1098`, `G:SetupManager.java:2752-2795`). The list is the watch's
  whole tile set: a tile left out is removed, so Watch Bridge only sends every tile the watch reported, with
  its own `widgetID` and `uid`. When the watch's XML has `widgetEditEnabled` 0, Samsung hides tile editing
  (`G:hostmanager/jsoncontroller/ConnectionExchangeJSONReceiver.java:755-775`) and Watch Bridge sends nothing.
  Samsung's limit is 15 tiles (`G:gearoplugin/activity/widgets/HMWidgetsFragment.java:35`); reordering doesn't change the count.
* **Adding and removing tiles.** There is no add or remove message: Samsung's tile editor sends the same
  full `mgr_widgets_order_res` as a reorder (`P:gearoplugin/activity/widgets/HMWidgetsFragment.java:252-302,499-503`).
  A removed tile is left out; an added one goes in `loadedWidgets` with `<uid>temp</uid>`, and every item is
  renumbered 1..n; `unloadedWidgets` is always sent empty, and the phone never reads the watch's. The tiles that
  can be added come from `mgr_apps_info_res` `widgetlist` (`<item><WidgetName/><AppName/><PackageName/><ClassName/>
  <ImageFileName/><MaxCount/>`; the Watch3 writes `MaxCount` as a number, all.c:77383-77430, and leaves Stress and
  SpO2 out when they are off): each kind while the watch has fewer than `MaxCount` of it (0: no limit; Samsung
  stores a non-number as -1, never addable; `:333-367`), at most 15 tiles, sorted by app then tile name.
  The watch's `handle_mgr_widgets_order_res` doesn't parse the list: it writes it to the home screen's
  `widgetlist_order.xml` and sets `memory/wms/widgets_order` 2; `com.samsung.w-home` applies it and, when done
  (vconf 3), the watch sends the file back as `mgr_widgets_order_res` (all.c:64484-64520, 70201-70226). A question
  (`mgr_widgets_order_req`) sets the same value to 1, on which `w-home` writes its own list over the file
  (`StorageWMSMgr`, `_onDoSync`): right after a change it can wipe the change out. So Watch Bridge asks only after 15 s
  without a report, sends one tile change at a time, and sends a lost move again (`OrderSync`). A list that still has
  `temp` uids isn't the watch's own yet: `WatchApps.tilesSettling` waits for the next one. `mgr_edit_widgets_req` (W→P: the watch asks the phone to open its tile editor) and
  `mgr_widget_install_req` (W→P: an app the watch installed brought tiles) are not this. Tile pictures come with
  the app icons in `mgr_apps_icon_res`, under `ImageFileName`. Not tried on a watch yet.
* **Hidden apps.** The watch's home screen (`com.samsung.w-home`) sends `mgr_app_message_delivery_req
  {from, data: "{msgId: mgr_hide_apps_res, data: [{packageName, className, isHidden: "0"|"1"}, …]}"}` on every
  connect and after an app order from the phone (`G:hostmanager/jsoncontroller/AppsDataJSONReceiver.java:289-330`).
  To hide or show, the phone sends `mgr_host_message_delivery_req {data: "{msgId: mgr_hide_apps_req, deviceId,
  data: [{appid: className, hide: bool}, …every app]}"}`, plain, no deviceid outside (`G:gearoplugin/activity/watchapps/HMAppsAdapter.java:142-180`,
  `G:hostmanager/service/HostManager.java:2298-2301`). The Watch3 doesn't answer; it leaves hidden apps out of its
  app order, updated some seconds later (about 10 s on 2026-12-10). Watch Bridge asks for the order again at 5, 15
  and 30 s to confirm, never offers to hide the task manager, and treats any app in the order as shown.
  Tested on a Watch3: Stopwatch hidden and shown again, each confirmed in about 11 s.
* **Names.** From `mgr_apps_info_res` `wapplist` / `widgetlist` (`<item><AppName/><PackageName/><ClassName/>…`,
  `G:SetupManager.java:1247-1560`), which Watch Bridge asks for with the orders.
  The list takes some seconds after every connection, so the phone keeps the last one (`AppIconCache`) and shows it
  until the watch's comes.
* **App details and icons.** Each wapplist `<item>` also has `ImageFileName`, `SettingFileName`
  ("null" when none), `PreLoad`, and optionally `Version`, `AppCategory`, `IsRemovable`, `NoDisplay`,
  `IsHidden`; booleans are the text "true"/"false", a missing tag counts as false
  (`O:setup/SetupManager.java:1242-1353`, tags `P:aidl/MyAppsSetup.java:21-35`). Icons come in
  `mgr_apps_icon_req {deviceid, sync:"all"}` → `_res {imagenamearray[], imagedataarray[] base64 PNG}`,
  all faces' and apps' icons inline (`P:...ConnectionExchangeJSONReceiver.java:824-838`). On the Watch3
  (2026-12-12) every `ImageFileName` is `<packageName>.png` and matches the icon names; Watch Bridge
  matches it without a folder, then the class, then the package name. The Watch3 sends the icons about
  75 s after the request (all of them in one message), so they appear a while after the list.
  That answer has only preinstalled apps and faces (`w-manager-service`, `handle_mgr_apps_icon_req` skips an
  entry whose `PreLoad` is false), so an app installed later never gets its icon that way. One icon is
  `mgr_get_app_icon_req {packageName, className}` → `mgr_get_app_icon_res {packageName, className, appCategory:
  WATCH_APP|WATCH_CLOCK|WATCH_WIDGET, iconData: base64, result: "success"|"failure"}`; the watch finds the icon by
  `className`. Optional: `clock_type` (a built-in face's `ClockType`) and `applicationType: "widget"` (a tile's
  preview picture). Samsung's phone uses it when it has no icon file (`P:HostManagerInterface.java`,
  `getImageByteArray`). Watch Bridge asks for "all" only when it has no icons, then once per connection for each
  one missing. Confirmed on a Watch3 (2026-12-28): Camera Controller's icon came 0.3 s after the app list.
  It marks every app `PreLoad` true, Outlook included (in its firmware); six are also `IsRemovable`
  (Outlook, Alarm, PPT Controller, Stopwatch, Timer, Voice Recorder), which Samsung's phone would offer
  to uninstall.
* **Last used apps first.** Both ways `mgr_setting_apps_order_type_req {isSortByRecentsEnabled: bool}`; the watch
  answers the phone's with `mgr_setting_apps_order_type_res {result}` and gives the value on connect in
  `mgr_sync_init_setting_res`. It is its vconf `db/private/com.samsung.w-home/apps_sort_type`. Samsung's phone
  sends false when its order editor closes, after the new order, and Watch Bridge does the same. The sequence matters
  (`w-home`, decompiled): while sorted by last used, the watch only notes that a new order came, and shows it when the
  sorting is turned off, then reports its order by itself. Turned off first, it goes back to the last hand-made order
  (`apps_order_custom.xml`) and overwrites the new one; `mgr_apps_order_req` in between has the same effect.
  Both messages reach `w-home` through one value, `memory/wms/apps_order` (2 = a new order came, 1 = write yours), so a
  question right after an order can wipe it out or stay unanswered. On 2, `w-home` loads the file, writes it again,
  sets 3 (the service then sends the file) and 0; an order that comes before it is done is overwritten by the one
  before. It finishes only once the watch's display is on: reports that took 33 and 105 s came just as a phone call
  lit it; with it on, one took 3.5 s (Watch3, 2026-12-29). So Watch Bridge sends one order at a time,
  1.5 s after the last move, waits for the report however long it takes, and sends a lost one again (three times at
  most). It asks after 15 s without a report, three times at most. On 1, `w-home` writes its own list over the file. Tiles and faces have such a value each (`widgets_order`, above; `clocks_order`, WATCHFACES.md) and go through the same `OrderSync`. Setting the value it already has makes the watch skip
  reporting its next own change (`w-manager-service`), so Watch Bridge doesn't. The switch works on a Watch3 (2026-12-29).
* **App size.** `mgr_packageSize_req {package_name}` → `mgr_packageSize_res {package_name, package_size}`: bytes as
  text, app + data + cache; "0" when the watch can't tell. Asked one app at a time. Works on a Watch3 (2026-12-28).
* **Phone companion apps.** `mgr_gear_package_status_update_req {type: "sync", name[], packagename[], version[],
  minVer[], status[], preloaded[]}` (or `type: "update"` with single values, when one is installed or removed)
  tells the watch which phone apps with a watch part are installed, for its apps to look up. The watch only stores
  it in Tizen's capability manager (`capability_manager_add_companion_package_info`; status "removed" deletes) and
  answers `mgr_gear_package_status_update_res {result}`. Watches without `support.companionapplist.syncall` take one
  app per message, without `type`. Such a phone app requests the permission `com.samsung.WATCH_APP_TYPE.Companion`
  and may have the metadata `gear_app_min_version` (`P:CommonUtils.java`, `getCompanionAppInitList`). Watch Bridge
  (`CompanionApps`) sends "sync" on every connection and when such an app comes or goes, with the apps gone since
  the last time as "removed"; nothing when there are none. No watch app that reads the list is known, and it is not
  tried on a watch yet. A watch app can also ask about one phone app: `mgr_validate_hostpackage_req`.
* **The watch's own app changes.** `mgr_wapps_list_req {clocklist: the wapplist XML (sic), wapplistname,
  imagenamearray, imagedataarray, …}` → the phone answers `mgr_wapps_list_res {result:"success", reason:0}`
  (`P:...connectionexchange/HandleWappList.java`); `mgr_update_checklist_ind {wapplist, …}`, no answer;
  an app uninstalled on the watch arrives as a W→P `mgr_wapps_uninstall_req` with the fields of the
  `_res` (the package in `result`), after which Samsung asks for the app order (`P:jsoncontroller/PMJSONReceiver.java:274-281`);
  an install the watch made itself arrives as `mgr_wapps_install_res` without our `reqId`. Watch Bridge
  updates its list from each and asks for the list and order after a watch-made install.
* **`mgr_wappslist_req` (the old app list).** Samsung sends it before a local backup, with the app and
  face orders (`G:hostmanager/br/BackupRestoreManager.java:522-528`). The Watch3 answers
  `mgr_wappslist_res {wapplistname:"wapplist.xml", clocklist: its wapplist XML, settinganmearray (sic),
  settingdataarray, imagenamearray, imagedataarray}`. The four arrays cover each `WATCH_APP` (`AppCategory`
  2): the `SettingFileName`, the app's settings-page strings (`res/wgt/settings/strings.xml` in the
  watch's language), `<ClassName>.png` and the icon as base64. So it is the same list as
  `mgr_wapps_list_req` plus each app's settings-page layout, not the values the user chose; nothing in it
  can be written back (answered 2026-12-15 from the Watch3 firmware R850XXU1DWK2, w-manager-service,
  `handle_mgr_wappslist_req`). Watch Bridge doesn't send it.
* **Open an app on the watch.** `mgr_application_launch_req {deviceid, packageName, className}` →
  `mgr_application_launch_res {result, reason}`, which Samsung reads only as "done"
  (`gearoplugin/activity/watchapps/HMGearAppInfo.java:1186-1208`, `P:jsoncontroller/PMJSONReceiver.java:335-337`).
  Watch Bridge offers it for apps shown in the watch's app screen (`NoDisplay` false).
* **Uninstall an app.** The same one-shot release of `mgr_wapps_uninstall_req {deviceid, packageName,
  companion_packageName:"null"}` as for faces (WATCHFACES.md), only for an app the watch lists with
  `IsRemovable` true, `NoDisplay` false and `PreLoad` false, never the task manager or a watch face.
  Preinstalled apps are refused on purpose: with Samsung's servers going away the Galaxy Store may not
  offer them again, so an uninstalled one could be gone for good. So on a Watch3 only apps the user
  installed can be uninstalled from the phone.
  Samsung offers it on `IsRemovable` and not `NoDisplay` (`gearoplugin/activity/watchapps/HMWatchAppsUninstallFragment.java:205`).
  The answer is `mgr_wapps_uninstall_res {result: the package or "failure", reason, errorcode}`: success
  is reason 1 or 3, or errorcode 3 (`P:jsoncontroller/PMJSONReceiver.java:432-452`). The same message
  also removes fonts and keyboards, which Watch Bridge never offers.
* **Current face.** `mgr_clock_set_widget_req {pkgName}`: the face the user picked on the watch; the Watch3 also sends it on every connect. No reply.

**The catalog in `../hostmanager-messages.txt` is incomplete.** It is missing the
`Watchfaces` module ids (`P:message/modules/Watchfaces.java`), the `PMMessage` ids,
`mgr_watchResourceSend_*`, `mgr-startalert-rsq`, `mgr_screenlock-rsp`,
`mgr_launch_remote_browser_req`, the `sosrequests-*` ids and the `bnr_*` ids.

---

### 5.2 Implemented: watch location, storage by kind, running apps, cleaning up

Code: `DeviceCare`, `HostManagerSession` (`locateWatch`, `requestStorageAndMemory`, `cleanStorage`, `closeApps`); app:
`WatchLocator`, `WatchStorageActivity`; tests: `DeviceCareTests`. `W:` = a function in the Hex-Rays output of the Watch3's
w-manager-service (firmware R850XXU1DWK2). Every request is plain, with deviceid. None of this is tried on a watch yet.

* **Locate the watch.** P→W `mgr_wearable_location_req {reason: "request" | "cancel"}`
  (`P:gearoplugin/activity/findwearable/FindMyWearableLocation.java:414,545`). The watch registers the handler only
  with the platform feature `tizen.org/feature/location` (the Watch3 has it), checks no Samsung account or Find My
  Mobile, and ignores a second request while searching (`W:handle_mgr_wearable_location_req`). If GPS or Wi-Fi
  positioning is off it turns them on for the search and back afterwards (restoring the old state is inferred). It
  answers once, at the first fix or after its own 120 s: `mgr_wearable_location_res {result: "0" ok | "1" failed,
  reason, latitude, longitude, time: epoch seconds}`, no accuracy; "cancel" gets no answer. Samsung reads 0,0 as no
  fix too, and also takes the numbers as strings (`G:hostmanager/jsoncontroller/ControlMyDeviceJSONReceiver.java:230-270`).
  Samsung's phone retired its "Locate" button in March 2021 (a policy on the phone, not the watch).
* **Storage by kind.** P→W `mgr_wearable_device_status_req` → `_res {battery_level, charging_mode, memory_total, memory_used,
  memory_remain, external_memory_*: "0", sys_size, app_size, cache_size, image_size, video_size, audio_size, other_size: byte
  strings, lock_status}`, a few seconds later (the watch scans its media database; `W:handle_mgr_wearable_device_status_req`).
  The watch also sends it after a storage clean. `cache_size` is what a clean would free.
* **Running apps.** P→W `mgr_ram_usage_info_req` → `_res {ram_total, ram_reserved, ram_used, ram_remain, apps: [{app_name,
  class_name, app_icon: a path on the watch, ram_used, cpu_usage_ratio}]}`, at once. KiB is inferred from Samsung's
  MB = value / 1024.
* **Clear app caches.** P→W `mgr_storage_clean_now_req`: the watch calls `package_manager_clear_all_cache_dir()` and
  nothing else, so only app cache folders are emptied (no media, app data or settings), then answers
  `mgr_storage_clean_now_res {result: "success"}` (always, even if the clear failed) and sends the storage again
  (`W:handle_mgr_storage_clean_now_req`).
* **Close apps.** P→W `mgr_ram_clean_now_req {applist: [class_name, …]}` (`P:...HMSmartManagerRAM.java:404`): the watch
  force-closes each one that is running (`app_manager_terminate_app`), skips the rest, deletes nothing, and 5 s later
  answers `mgr_ram_clean_now_res {result, cleaned}` (memory freed). It doesn't check the list, so Watch Bridge sends only
  class names from the latest `mgr_ram_usage_info_res` that the user ticked (none ticked to start with, unlike Samsung)
  after a warning that unsaved work in them is lost.

### 5.4 Implemented: photos for the photo faces

Code: `WatchGallery`, `HostManagerSession` (`addGalleryPhoto`, `deleteGalleryPhotos`, `GalleryListener`); app:
`GalleryStore`, `WatchGalleryActivity` (from the Watch faces screen); tests: `WatchGalleryTests`. Not tried on a watch yet.

* **No SAFT.** Each photo travels whole as base64 in one plain host-manager message, split into fragments like any
  other: P→W `mgr_watch_gallery_add_req {deviceid, clockname, filename, data}` → `mgr_watch_gallery_add_res {result:
  "success" | "failure", reason}`; P→W `mgr_watch_gallery_del_req {deviceid, clockname, filename: [names]}` →
  `_del_res` (`P:wallpaper/WallpaperManager.java:64-89,144-158`). The watch rejects a missing name or one with `../`
  (in a delete it becomes "NULL"), writes the decoded file to w-manager-service's shared data folder and hands it to
  `com.samsung.watchface-service` (`watch-bg-add` / `watch-bg-del`, `bg_type` from clockname); the answer is
  "failure" when that hand-off fails. What watchface-service checks (format, size, count, the face being installed)
  is unknown: its binary isn't decompiled.
* **Both ways.** When the user adds or removes a photo on the watch, the watch sends the same `add_req` (the file's
  base name and its bytes) or `del_req`, queued while disconnected, and doesn't wait for the answer. Samsung keeps
  the photo and answers success 0, or failure 1 (no data) / 2 (not saved) (`P:jsoncontroller/HomeScreenJSONReceiver.java:56-117`);
  Watch Bridge does the same into `GalleryStore`. The Watch3 has no `sync` or `img_send` handler, so the phone can't
  ask for the list: it knows only what passed through it.
* **clockname:** `photo` for `com.samsung.watch-face-editor-digital-my-photo`, `digital` for
  `…-digital-photo`, `u1` for the U1 faces (`WatchfaceUtils.java:325-371,505-578`). Watch Bridge offers the
  galleries of the faces the watch lists. Choosing a photo as the background is a separate face-settings message
  (`mgr_watchface_modify_req`), not done here: the user picks it on the watch.
* **The photo:** as Samsung's crop screen, a square (Watch Bridge takes the centre), at most 512 × 512
  (width × height ≤ 1 MiB / 4), masked to a circle, PNG at quality 100, named `extended_wallpaper_<ms><2-digit
  index>.png` (`gearoplugin/watchface/view/customize/WatchFaceCropBaseActivity.java:173-215,316-324`). The watch
  advertises `support.moreimages.num` (20 on the Watch3, `W:13058`), which limits each gallery.

### 5.5 Implemented: watch pages opened on the phone, automatic date and time

Code: `HostManagerSession` (`mgr_show_on_device_req`, `phoneAutoTimeChanged`, `Host.showOnPhone`); app: `AndroidHost.showOnPhone`,
`ContextLauncher.openOwn` / `openOther`, the `AUTO_TIME` observer in `WatchService`; tests: `WatchSettingsTests.openOnPhoneAndAutoTime`.
Not tried on a watch yet.

* **Open on phone (W→P `mgr_show_on_device_req {data}`).** A watch screen asks the phone to open one of its pages. The Watch3's
  w-manager-service sends it for an app control from another watch app (`data/setting_menu`) and for its text-to-speech
  switch; the pages it knows: `texttemplate_setting` and `callrejection_setting` (quick replies and call-decline messages),
  `tts_setting`, `esim2activation_settings`, and from clocksetting's Reset screen `BACKUP_DATA_MENU_PAGE`. Samsung's plugin
  also has `updategm_setting` (`R:hm-SettingsJSONReceiver.handleHostShowOnReq`). The phone answers `mgr_show_on_device_res
  {data, result: "success"|…, reason: int}`; the watch passes success or failure back to the screen that asked
  (`handle_mgr_show_on_device_res`). Samsung answers success at once for a second request within 500 ms, and in power
  saving. Watch Bridge opens Quick replies, Backup, or Android's text-to-speech settings (directly with the watch
  association, else a notification to tap) and answers failure for the rest.
* **Automatic date and time (P→W `mgr_autotimesync_ind {autotimesync: int}`).** Samsung watches the phone's `auto_time`
  setting and sends it when it changes; the watch stores it as `db/setting/automatic_time_update`
  (`handle_mgr_automaticdateandtime_ind`). On connect the same value goes in `mgr_sync_init_setting_req`.
* **Logs (`mgr_wearable_dumpfile_req`), beta, works on the Watch3 (0.0.25).** Code: `HostManagerSession.requestWatchLogs`,
  `watchLogsAnswered`; app: `WatchLogs` (expects the zip's name in SaftHub, keeps it in cache/reports/),
  `WatchLogsActivity` (from Health check). Read from the Watch3's w-manager-service (`wms_event_handler.c`,
  `wms_sap_connection.cpp`): the watch refuses a second request while one runs (failure, reason 4), makes a zip of
  its logs in `/opt/usr/media/debug` (`_wms_event_handler_dump_finish_cb`; over 50 MB: failure, reason 2; no
  folder: reason 1), then answers `mgr_wearable_dumpfile_res {filename, result: "success"}` *before* sending the file
  (`filename` is the zip's path on the watch). It sends the file with SAP file transfer (libsap `sendFile`, the
  `/system/filetransfer` protocol of SAFT-WIRE.md) from its host-manager agent: first it asks for a
  Wi-Fi Direct link (`initWeconn`: `weconn_connect_service(…, 23, …)`, sending on the bearer-4 service connection),
  and if that fails or the phone has no peer there, over the Bluetooth link (`resendWFResourceUsingBT`). A 300 s
  timer cleans up after. So Watch Bridge would see a SAFT setup for that zip, whose `peerId` is its own host-manager
  agent. Samsung's Watch3 plugin never handles the answer. Unknown until tried: how long the Wi-Fi attempt takes to
  give up, and the zip's size. The zip holds the watch's logs, which can include personal data.

  **Tried 2026-12-15 (Watch3, 0.0.24):** the watch answered `success` with `log_dump_R850XXU1DWK2<yyyyMMddHHmmss>.zip`
  53 s after the request, then asked for Wi-Fi Direct (feature exchange 6/17/1). Watch Bridge accepted, the link came
  up, but the watch never looked for a host-manager agent on it: over Wi-Fi, `onPeerAgent` only connects to a peer
  with bearer 4, and our file link offers file services only. Watch Bridge closed the idle link after 30 s, and the
  watch never sent the file over Bluetooth either: it falls back only when the Wi-Fi request fails
  (`onWFDConnected` with an error → `weconn_disconnect_service` → `onDisconnect` → `resendWFResourceUsingBT`).
  Why the watch never looked: its host-manager agent is declared for Wi-Fi as well as Bluetooth
  (`usr/apps/com.samsung.w-manager-service/res/xml/wms-appcessory.xml`: TRANSPORT_BT, TRANSPORT_MOBILE, TRANSPORT_WIFI),
  and once its Wi-Fi request is on (`initWeconn` set), `onPeerAgent` makes a service connection to a host-manager peer
  with bearer 4, whose confirm (`onServiceConnectionConfirm`, bearer 4) starts `sendFile` of the zip. WMS doesn't
  search again itself when the link comes up: the peer has to appear in the link's own service discovery, and Watch
  Bridge's file link offered file services only.

  So while a log transfer is pending, the Wi-Fi link also offers `/system/hostmanager` (`WatchService.openFileLink`).
  A host-manager connection there carries the file only: Watch Bridge starts no host-manager session on it and drops
  any message (the real one stays on Bluetooth). The link is kept up to 2 minutes after the watch's answer even when
  idle. If it ends with no file, that try fails and the next one refuses Wi-Fi Direct, so the watch uses Bluetooth
  (`WatchLogs.useBluetooth`); a file that comes over Wi-Fi switches back. **Tried 2026-12-15 (Watch3, 0.0.25): the
  zip arrived** over Wi-Fi Direct on the first try: the watch answered 51 s after the request, the link was up 10 s later,
  the watch connected host manager on it at once, and the zip (6.4 MB) came in 5 s (1.3 MB/s). It holds the watch's
  dlog buffers (main, system, radio, kernel), a system-state dump (processes, memory, the last kernel log), and
  power, network, Bluetooth, GPS and CSC module logs.

### 5.6 Implemented: a Wi-Fi network for the watch

Code: `WifiNetwork` (QR text, checks, XML), `HostManagerSession.sendWifi`; app: `WifiActivity`, `QrScanActivity`, `QrReader`;
tests: `WifiNetworkTests`, `QrReaderTests`. Tried 2026-12-29 (Watch3): sent as
WPA3 to a router with WPA2 and WPA3, the watch connected by itself after its Wi-Fi was turned off and on.

`mgr_wifi_networks_info_ind {deviceid, WifiData}` (P→W, secure: it holds the password). `WifiData`, as Samsung's phone app
builds it (`WifiAPCollectorBase.WiFiDataAggregator.buildXMLOutput`):

```xml
<configured_networks><network ssid="name"><psk>password</psk><channel>2412</channel><hidden>true</hidden><key_sec>WPA_PSK</key_sec></network></configured_networks>
```

Samsung sent the phone's saved networks, on any phone up to Android 9 and later only on Samsung's (`isSupportWifiSync`).
Android gives other apps no saved passwords, so here the user types one network in or uses its Wi-Fi QR code.
On the Watch3 (firmware R850XXU1DWK2, `handle_mgr_wifi_networks_info_ind`, read, not tried):

* `ssid` at most 32 bytes (`wifi_manager_config_create`). `hidden` only counts as the text `true`.
* `key_sec`: `NONE`, `WPA_PSK`, `WPA_EAP`, `IEEE8021X`, else Android's `KeyMgmt` number as text. net-config's table
  takes 0 (open), 1 (WPA), 4, 6, 8 (WPA3's SAE), 9 and `WEP`, and marks 2 and 3 (company logins) as not supported.
  Watch Bridge sends `NONE`, `WPA_PSK` or `8`.
* The type is part of the saved network's id (`<name in hex>_managed_psk`, `…_sae`), and connman gives each network in
  range one type (`connmand`, 0x1E600): SAE if the router offers it at all, before PSK. So a router with WPA2 and WPA3
  together never matches an entry saved as `psk`: the watch logged "Success to save configuration", then asked for the
  password. Such a network has to go as `8`. Watch Bridge sends the one type the user
  chooses, and says so next to the choices and after sending.
* `channel` is a frequency. With the phone's vendor "samsung" (§3), a network outside 2412–2484 MHz is skipped; none, or
  0, passes. Watch Bridge sends none, as it doesn't know it.
* Each network is saved with `wifi_manager_config_save`; nothing in the handler removes the ones already there. There
  is no answer, so the phone can't tell whether it worked.
* The handler writes the password to the watch's log as a "secure" log line. The zip of the watch's logs (§5.5) taken on
  2026-12-29 had no such line, but does have the network's name.

## 6. DANGEROUS — our app must NEVER send these

| msgId | why | evidence |
|---|---|---|
| **`mgr_factory_reset_device_req`** (`MGR_HANDLE_FACTORY_RESET_REQ`) | factory reset of the watch | `JSONUtil.java:82`; sent for app request 5029 "RESET_GEAR": `JSONUtil.toJSON(JSONUtil.HMMessage.MGR_HANDLE_FACTORY_RESET_REQ, deviceID)` (`R:hm-HostManager` `HostManager.java:2242`; `P:constant/GlobalConst.java:334`) |
| **`mgr_reset_device_req`** (`MGR_RESET_DEVICE_REQ`) | "WEARABLE_RESET" from the app | `JSONUtil.java:176`; `R:hm-HostManager` `HostManager.java:2218` (case 5016 `JSON_MESSAGE_REQUEST_WEARABLE_RESET_FROM_APPSIDE`). The reply is `mgr_factory_reset_device_res` (`JSONUtil.java:83`) |
| **`mgr_reactivationlock_set_req`**, **`mgr_reactivationlock_unlock_req`** (both enum variants) | changes Reactivation Lock. It needs Samsung auth codes; a failed or partial change could lock us out | `JSONUtil.java:272-279`; `P:service/samsungaccount/SAResponseManager.java:170-178` |
| **`mgr_lock_device_req`** (all 4 variants: type, ownerInfo, hash/PIN), **`mgr_lockRandom_req`** | FMM remote lock | `JSONUtil.java:84-90`; `P:fmm/utils/FmmUtils.java:383-398` |
| **`samsung_account_logout`** (host_message_delivery tunnel) | removes the Samsung account from the watch | `P:service/samsungaccount/SamsungAccountController.java:449` |
| **`mgr_3g_connection_setting_req`** | carries SA tokens. The original "logout" sends it with **empty** strings, which wipes the watch's tokens | `SamsungAccountController.java:233-251` (called from `StatusExchangeDone.java:133-136`) |
| `mgr_samsung_account_login_req`, `mgr_generic_apps_token_deliver_req`, `mgr_gear_authcode_req` | account / token changes; no servers to back them | `JSONUtil.java:193,197,324` |
| **`mgr_setupwizard_eula_finished_req`**, `mgr_eula_screen_launched_req` | OOBE / setup-wizard steps | `ConnectionExchangeJSONReceiver.java:1103-1106`; `JSONUtil.java:177,201` |
| **`mgr_restore_start`**, all `bnr_*` / `MGR_GENERAL_BNR_*` (including `DELETE_DEVICE`, `RESTORE_START`) | backup restore / delete. On the Watch3 `mgr_restore_start` only sets `db/wms/restore_start`, which nothing else in the firmware reads (answered 2026-12-15 from the Watch3 firmware R850XXU1DWK2, w-manager-service and the whole rootfs); it stays forbidden as it gains nothing | `P:br/RestoreProgress.java:976`; BnRJSONReceiver map |
| `mgr_fmm_set_config_req` | changes Find-My-Mobile config (remote lock/wipe enablement) | `JSONUtil.java:111` |
| `mgr_esim2ModifyProfile_req`, `mgr_esim2ActivateProfile_req`, `mgr_esim2ProfileDownload_req` | eSIM profile changes or deletion | `JSONUtil.java:335,339,345` |
| `mgr_wearable_auto_pairing_req` | asks the watch to BT-pair with a headset ("Gear Circle") | `CircleJSONReceiver.java:127-131` |
| `mgr_silent_disconnect_req` | silent disconnect for a background update | `P:service/SAPHolder.java:197-199` |
| PM uninstall (`MGR_WAPPS_UNINSTALL_REQ`) | removes watch apps | PMJSONReceiver. One exception, released once per request by `removeFace`: a watch face the user installed (not preinstalled, not showing), after confirming (WATCHFACES.md) |

Also never copy these **phone-side** behaviours:

* The reset-needed prompt (`StatusExchangeDone.java:146-161`).
* Any reaction to `is_initialed_watch == true`: stop and alert instead.
* Never answer `mgr_wearable_ready_for_restore_*` by starting a restore.

---

## 7. Samsung-server dependencies (summary)

* SA tokens and login: `SamsungAccountController`, `requestTokenFromHM`.
* Push: SPP / GCM ids.
* Reactivation lock, FMM, eSIM (SGC server), NumberSync / CF (carrier).
* SCloud BnR, runestone, CMC.
* Galaxy Store, watch-face and app download: `ServerChecker`/`ClientChecker` in `HandleWatchInformation.java:203-207`.
* SmartThings.

None of these are needed for the connect sequence in §3, as far as the phone code shows.

---

## 8. UNKNOWNs (not guessed)

* **U1** (partly answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) The watch treats the host-status exchange as "connected" (`_wms_event_handler_signal_to_systemd`, §3), not ready_for_restore. No handshake timer was found in w-manager-service: a silent phone leaves the watch short of that point (INFERRED from the absence of any such alarm). Still open: what sapd does, and what the watch shows.
* **U2** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) Not needed to connect. `mgr_sync_init_setting_req` applies time, locale, `safety` and Smart Relay, and saves the phone `btMac` in `db/wms/host_bt_mac`.
* **U3** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service, `handle_mgr_sync_init_setting_req`) None is required: each field is read only if present. `safety` `"true"` turns SOS on (`db/wms/safety_enable`), anything else off. `date1224` `"12"` is 12 h, anything else 24 h. `tablet` is Smart Relay support. Time, date and locale fields are applied only over Bluetooth (SAP conn_type 1 or 5), not remote.
* **U4** Result string conventions for `mgr_*_list_res`, the `mgr_account_info_res` errorcode, (the `mgr_apps_order_res` XML schema is answered in §5.1 from the older plugins, where `sendAppsOrderFile` decompiled).
* **U5** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) No validation. `deviceid` is never read. `btMac` must be present, and it is the key of the watch's EULA-passed list: a phone whose `btMac` is not in that list gets `is_initialed_watch:true` and never reaches the connected point until EULA-finished. So Watch Bridge must send the same `btMac` every time; a watch set up from another phone (a Samsung phone with GW sends its real MAC) looks new to Watch Bridge (FINDINGS §72, the emulator move).
* **U6** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) Any value; no gating. A change from the stored value only starts a store update check for w-manager-service.
* **U7** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) It pushes nothing; it stores the flag and holds back watch-face preview updates until the full resource has been sent (that effect INFERRED).
* **U8** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) Opaque string, compared for equality. On a match (EULA finished) the watch sends `mgr_status_exchange_done` directly.
* **U9** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) Yes: they are stored in `db/wms/host_status/*` and read by watch apps, and apps whose metadata names a vendor or a required feature are disabled when it does not match (§3).
* **U10** (informational, not checked) `SetupManager.manageSetupInfo(int)` was not decompiled. It is assumed to be phone-local file parsing. It is called from `refreshSetupManagerAllData` and from the wearable-status handler.

Proposed verification: a capture on the real watch with logging only. Send each step in §3.14 and log every W→P msgId. Never send anything in §6. (Done since: Watch Bridge's connect sequence connects a real Galaxy Watch3, FINDINGS §71–72.)
