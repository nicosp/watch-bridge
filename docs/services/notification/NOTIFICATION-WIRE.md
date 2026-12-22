# Notification service: wire format as Samsung actually sends it

Reverse-engineered from the decompiled Watch3 companion plugin (jadx) for
`/system/NotificationService` (SAP channel 104, see `../SAP-REGISTRY.md`).
**This file replaces the "JSON body" section of `NOTIFICATION.md`.** That section was a
guess, and it was wrong in one important way (see §0).

Tags: **VERIFIED** means read directly in decompiled code, with a citation.
**INFERRED** means the conclusion follows from the code but a step was garbled by jadx
or happens on the watch. **UNKNOWN** means the code does not say.

Citation prefixes (all paths are under
`$RE/`):

| prefix | path |
|---|---|
| `NS/` | `re/plugin-src/sources/com/samsung/accessory/goproviders/sanotificationservice/` |
| `HM/` | `re/plugin-src/sources/com/samsung/android/hostmanager/` |
| `JXPP` | `jx-pp/sources/com/samsung/accessory/goproviders/sanotificationservice/sap/PacketParser.java` (re-run with `--show-bad-code`) |
| `JXFM` | `jx-fm/sources/com/samsung/accessory/goproviders/sanotificationservice/sap/ForwardManager.java` (re-run with `--show-bad-code`) |

---

## 0. The headline correction: new notifications are binary TLV (version 2), not JSON

**VERIFIED.** A new notification is built by `PacketConstructor.createPacket` → `createPacketAll`
→ `makePacketHeader`. That path always uses `B3_PROTOCOL`:

- `NS/sap/ForwardScheduler.java:147-150`:
  `case 3: case 4: case 5: sendPacketData(PacketConstructor.createPacket(...))`. Cases 3, 4 and 5
  are `SEND_NOTIFICATION`, `SEND_REMOVE_NOTIFICATION` and `SEND_APP_DATA` (switch map at `:209-217`).
- `NS/sap/util/PacketConstructor.java:407`:
  `byte version = (byte) (((byte) ((Constants.NsProtocolVersions.B3_PROTOCOL.getVersion() << 4) | 0)) | ((byte) notiHeaderComponent.getType().getId()));`
- `NS/define/constant/Constants.java:250`: `B3_PROTOCOL(2),`. So the high nibble is **2**.
  The old spec's version names were off by one. There, "2 = `_PROTOCOL`" is really
  `B3_PROTOCOL`, and 3 is `ADDITIONAL_PROTOCOL`.

JSON (version 4) is used only for msgId control messages: `ForwardScheduler.java:171-175`
(`case 12..16: sendPacketData(PacketConstructor.createJSONPacket(...))`), which covers
SEND_WATCH_APP_BLOCKED, UNBLOCKED, BLOCK_ACK, ALERT_SETTINGS and ALERT_SETTINGS_DETAIL. Its type nibble
is always 0: `PacketConstructor.java:389`
`byte version = (byte) ((Constants.NsProtocolVersions.JSON_PROTOCOL.getVersion() << 4) | 0);`.

**There is no version negotiation (VERIFIED by absence).** The phone never reads a
version or capability from the watch to choose between v2 and v4. The only branch on the
watch's OS version is `NS/sap/util/NotiConstructor.java:262-266`: on Gear OS below 3.0, the
Accessibility alarm gets app id 216. **Consequence:** Watch Bridge sends new notifications as the v2
TLV in §2 (`NotificationCodec.newNotification()`), as Samsung does; v4 JSON is used only for control
messages.

Send call (VERIFIED): `ForwardScheduler.java:344` `this.mSapSocket.send(104, bArr);`. This
is a plain `send` (not `secureSend`) on channel 104, and one SAP message is sent per packet.

---

## 1. Framing primitives (VERIFIED)

- Integers are big-endian. `NS/util/ConvertUtil.java:21-27` (`integerToByte`, `longToByte`).
- Strings are UTF-8. An empty or null string becomes **no bytes**: `ConvertUtil.java:33-41`
  (`if (str.length() > 0) return str.getBytes("UTF-8"); return null;`). A null data
  attribute is still emitted with length 0 (`PacketConstructor.java:74-79, 116-129`).
- **Attribute TLV** = `[attrId:1][len:3 BE][data:len]`. `PacketConstructor.java:116-127`
  copies `integerToByte(len)[1..3]`. The constant is `Constants.java:112-114` (`ATTRIBUTE_HEADER_SIZE = 4`,
  `ATTRIBUTE_LENGTH_SIZE = 3`). The phone parser reads it the same way: `JXPP:668-679`.

### 1.1 v2 header, phone→watch (8 bytes)
`PacketConstructor.java:405-433`:

| byte | content |
|---|---|
| 0 | `0x20 \| type` (type = `NotificationType` id) |
| 1 | `(source << 3) \| (seq >> 16)` (`:410-411`) |
| 2 | `seq >> 8` |
| 3 | `seq & 0xFF` |
| 4-5 | appId, 16-bit BE (`:429`) |
| 6 | categoryId (always 0 for notifications, `NotiConstructor.java:224`) |
| 7 | attribute count. Rewritten after the attributes are built: `bArr2[7] = (byte) (((byte) (bArr2[7] & 240)) \| i5)` (`:366`) |

`source` (`Constants.java:150-157`) for an Android notification (`sourceType 5`) is
**0 if `contentIntent != null`, else 1** (`NotiConstructor.java:234-240`). Header-only
packets (READ/ACK/MESSAGE) keep the default `mSource = -1` (`NS/define/structure/NotiHeaderComponent.java:26`).
So byte 1 is `0xF8 | (seq>>16)` (INFERRED arithmetic: `(byte)(-1<<3)` = `0xF8`).

### 1.2 v2 header, watch→phone (what the phone parses)
`JXPP:509-536`. The first byte (version/type) is read first (`JXPP:91-96`), then 3 bytes:
`source = (b0 & 0x38) >>> 3`, `urgent = (b0 & 0x40) >>> 6`, and
`seq = ((b0 & 3) << 16) + (b1 << 8) + b2`. Only 2 high seq bits are parsed.
For types 4, 7, 8, 9, 14, 10, 5 and 0 a 4-byte header follows (`JXPP:553`):
`headerParser` gives `appId = b[0..1]`, `categoryId = b[2]` and `attrCount = b[3] & 0x3F` (`JXPP:681-689`, `Utf8.REPLACEMENT_BYTE`=63).
Then `attrCount` TLVs follow (`JXPP:566-583`). READ(2) and REMOVED(1) have **no** further bytes
(`JXPP:614-616`), and neither do ADDITIONAL_INFO(3) and SYNC_REQ(15).

The parser is **stream-oriented**. `BufferStream.readByte(n)` blocks across SAP
messages (`NS/sap/BufferStream.java:30-40` and the `readByte` dump). INFERRED: packets
are length-implicit. One malformed packet desynchronizes the stream until the buffer is cleared.

### 1.3 Sequence numbers (the id the watch uses to refer back)
`NS/database/DBMemory.java:21,91-97`: `mKeyId` starts at `B3_SEQUENCE_NUMBER_RANGE` (229377).
`int i2 = mKeyId + 1; ... if (i2 > 262145) mKeyId = (i2 % 262145) + 229378;`. So seq numbers
run from **229378 (0x38002) to 262145 (0x40001)** and wrap. Every forward allocates a **new** seq.
A re-post with the same key first deletes the old row (`DBMemory.java:81`
`deleteNotificationByWindowId(notificationUnit.getWindowId())`) and does **not** send a
REMOVED for the old seq (`NS/sap/ForwardManager.java:160-186`). INFERRED: the watch
dedupes updates by the WINDOW_ID attribute. Seq values 0x40000 and 0x40001 would not survive the
watch→phone 2-bit decode (§1.2). That is a Samsung edge-case bug, so avoid those two values.
Samsung's counter lives in memory, so it restarts at 229378 with the process; Watch Bridge keeps the
last value across restarts, because a reused seq replaced another card still on a real Watch3
(FINDINGS §71). A notification re-sent under a new seq after a restart showed once on that watch.

---

## 2. NEW notification (types 0 / 5), the exact attribute set

### 2.1 Type and popup
`NotiConstructor.java:228-232`: `NEW_WITH_POPUP` (0) if `IsPopUp()`, else `NEW_NO_POPUP` (5).
`IsPopUp = alertType > 0` (`NS/util/NotificationUnitBuilder.java:113-120`). When notifications are
re-synced after a connect, `z=true` forces popup false and alertType 0 (`:117-119`).

### 2.2 Which attributes, in which order (VERIFIED)
The base list is `Constants.java:9`: `DEFAULT_COMPONENTS = {TIME, THUMBNAIL, APPLICATION_NAME, PACKAGE_NAME, TITLE, BODY}`,
set in `NotiConstructor.java:30`. Flag-driven attributes are appended **in
`ComponentAddingFlagIndex` enum order** (`NotiConstructor.java:212-217`, enum `Constants.java:438-468`).
THUMBNAIL and APPLICATION_NAME are **removed** once the phone has stored AppData for
(appId, deviceId) (`NotiConstructor.java:49-61, 206`). So they go out only with the first
notification of an app per watch, after an ADDITIONAL_INFO request (§5), or after app data is cleared.

| # | attr id | name | type / encoding | when present | value from Android (citation) |
|---|---|---|---|---|---|
| 1 | 3 | TIME | 8-byte BE long, ms | always | `notification.when` (`NotificationUnitBuilder.java:76`; `PacketConstructor.java:458-460`) |
| 2 | 6 | THUMBNAIL | raw PNG bytes | first per app (see above) | app icon (`PackageUtil.getThumbnailFromPackageName` → `getApplicationIcon`, `NS/util/PackageUtil.java:46-60`) scaled to **144×144 PNG** (`PacketConstructor.java:467-478`; `ImageUtil.java:78-91`) |
| 3 | 7 | APPLICATION_NAME | UTF-8 | first per app | `getApplicationLabel` (`NotiConstructor.java:55`; `PackageUtil.java:62-73`) |
| 4 | 0 | PACKAGE_NAME | UTF-8 | always | `sbn.getPackageName()` |
| 5 | 2 | TITLE ("line1") | UTF-8, OPTIONAL dataType 1 | always (may be empty) | RemoteViews `title` id parsed by reflection, else `tickerText` (`ForwardScheduler.java:359-370`; `NS/sap/util/ParseAlgorithm.java:22-111`) |
| 6 | 5 | BODY ("line2") | UTF-8, OPTIONAL | always (may be empty) | RemoteViews `text`, `text2`, `big_text` and inbox lines joined by `\n` (`ParseAlgorithm.java:22,77-82`) |
| 7 | 10 | LAUNCH_APP_IN_HOST | UTF-8 | only if launchApplication is non-empty (never for sourceType 5, INFERRED) | – |
| 8 | 11 | ID | 4-byte int | always | `sbn.getId()` (`NotiConstructor.java:253` flag NOTIFICATION_ID; `PacketConstructor.java:503-505`) |
| 9 | 32 | WINDOW_ID | UTF-8 | always | **`sbn.getKey()`** (`NS/define/structure/NotificationUnit.java:442-444`) |
| 10 | 26 | CONTENT_TITLE | UTF-8 | if non-empty | `EXTRA_TITLE` (`NotificationUnitBuilder.java:176-182`) |
| 11 | 27 | CONTENT_TEXT | UTF-8 | if non-empty | `EXTRA_TEXT` (`:183-193`) |
| 12 | 18 | SMALL_ICON | image pack (§3) | if a small icon was resolved | `EXTRA_SMALL_ICON` resource (with badge), else `getSmallIcon()`; full-size PNG (`:298-331`) |
| 13 | 19 | LARGE_ICON | image pack | if present | `EXTRA_LARGE_ICON` / `getLargeIcon()` / last MessagingStyle sender icon (API 28+), scaled to width ≤ 360 (`:335-365`) |
| 14 | 23 | BIG_PICTURE | **raw PNG, no pack** (`PacketConstructor.java:557-562`) | if present | `EXTRA_PICTURE` scaled to ≤ 360 wide (`NotificationUnitBuilder.java:367-374`) |
| 15 | 25 | ADD_LINE | UTF-8 | if non-empty | `EXTRA_TEXT_LINES` joined by `\n` and capped at 2047 chars. Dropped if it equals the content text (`:194-227`) |
| 16 | 21 | SUMMARY_TEXT | UTF-8 | if non-empty | `EXTRA_SUMMARY_TEXT` |
| 17 | 22 | BIG_TEXT | UTF-8 | if non-empty | `EXTRA_BIG_TEXT` |
| 18 | 24 | BIG_CONTENT_TITLE | UTF-8 | if non-empty | `EXTRA_TITLE_BIG` |
| 19 | 28 | BIG_LARGE_ICON | image pack | if present | `EXTRA_LARGE_ICON_BIG` scaled to ≤ 360 wide |
| 20 | 29 | INFO_TEXT | UTF-8 | if non-empty | `EXTRA_INFO_TEXT` |
| 21 | 30 | SUB_TEXT | UTF-8 | if non-empty | `EXTRA_SUB_TEXT` |
| 22 | 31 | ALERT_TYPE | 4-byte int | always for Android notifications (`NotiConstructor.java:150-152`) | bit0 = vibrate, bit1 = sound, 4 = muted (`NS/util/NotiUtil.java:99-112`; `Constants.java:13`) |
| 23 | 16 | ACTIONS | UTF-8 JSON (§4.1) | if there is ≥ 1 action | `Notification.actions` (max 3) |
| 24 | 41 | WEAR_EXTENDER | UTF-8 JSON (§4.2) | effectively always (the JSON always has `hint_hide_icon`) | `NotificationCompat.WearableExtender` |
| 25 | 33 | GROUP_KEY | UTF-8 | if non-empty | `NotificationCompat.getGroup()` (`NotificationUnitBuilder.java:108`) |
| 26 | 36 | ALL_FLAG | 4-byte int | always | `notification.flags`, plus `\|= 512` when it is a group summary (`:109-112`) |
| 27 | 40 | IMAGE_LIST | binary (§3.2) | if there are images to send | wear-extender, action and messaging images |
| 28 | 38 | EXTRA_EXTENDER | UTF-8 JSON | effectively always | `{"priority":int,"visibility":int,"style":"BigTextStyle",["mIndex"],["chatId"],["content_action"],"version":1}` (`NS/wearable/util/WearableJsonBuilderUtil.java:74-105`). `style` is the part of `EXTRA_TEMPLATE` after `$` |
| 29 | 43 | COLOR | 4-byte int | if `notification.color != 0` | `notification.color` |
| 30 | 44 | MESSAGING_STYLE | UTF-8 JSON (§2.4) | if MessagingStyle is present. **Skipped** on API ≥ 28 when a BIG_PICTURE exists (`NotiConstructor.java:175-181`) | |
| 31 | 45 | CATEGORY | UTF-8 | if `notification.category != null` | category. `"call"` becomes `"call_warning"` unless it is a VoIP incoming call (`NotificationUnitBuilder.java:80-88`) |

Text conversion (VERIFIED, `NS/util/CommonUtil.java:220-238`): if the CharSequence's class
is exactly `SpannableString`, the value is `"<*#samsung.v1.span#>" + Html.toHtml(...)`. Otherwise it
is `toString()`. Either way it is capped at **2048**: `substring(0, 2047) + "..."`.
Wear-extender pages use a 10240 cap (`Constants.java:159-163`).

**Size limit on TITLE and BODY (VERIFIED, partly INFERRED):** only dataType-1 attributes (TITLE
and BODY, `Constants.java:368,370`) are budgeted. When they would reach `maxByte`, they are
truncated at a UTF-8 character boundary (`PacketConstructor.java:329-351, 654-664`). `maxByte` comes from
HostManager's `NotificationApp.maxByte`, which defaults to **500** (`HM/aidl/NotificationApp.java:53`).
An app can override it with manifest meta-data (`HM/notification/apps/NotificationAppListRepository.java:488-491`).
jadx garbled the loop counters (`:322-363`). INFERRED: the count byte equals the number of
TLVs actually emitted. No other attribute is size-limited, and a TLV length is 24-bit.

INFERRED (important for Android 17): the system builder leaves `contentView` and
`bigContentView` null since API 24, so TITLE and BODY are usually `tickerText` or empty. The
watch must be rendering from CONTENT_TITLE and CONTENT_TEXT. **UNKNOWN** which one the watch
prefers when both are set.

### 2.3 Example (bytes generated with the formulas above)
Package `org.example.chat`, appId computed by Samsung's formula (§6) = 11930 = 0x2E9A,
seq 229378, popup, contentIntent set (source 0), when = 1700000000000, id 42, title "Alice", text "Hi there".
Sound and vibrate are on. THUMBNAIL is shown empty here; send a 144×144 PNG.
```
20 03 80 02 2e 9a 00 0c                      header: v2/NEW_WITH_POPUP, seq 0x038002, appId 0x2e9a, cat 0, 12 attrs
03 00 00 08 00 00 01 8b cf e5 68 00          TIME
06 00 00 00                                  THUMBNAIL (len 0 here; normally PNG)
07 00 00 0c "Example Chat"                   APPLICATION_NAME
00 00 00 10 "org.example.chat"               PACKAGE_NAME
02 00 00 00                                  TITLE (empty on modern Android)
05 00 00 00                                  BODY  (empty)
0b 00 00 04 00 00 00 2a                      ID = 42
20 00 00 20 "0|org.example.chat|42|null|10123"   WINDOW_ID = sbn.getKey()
1a 00 00 05 "Alice"                          CONTENT_TITLE
1b 00 00 08 "Hi there"                       CONTENT_TEXT
1f 00 00 04 00 00 00 03                      ALERT_TYPE = vibrate|sound
24 00 00 04 00 00 00 10                      ALL_FLAG (FLAG_AUTO_CANCEL)
```
Samsung would also append WEAR_EXTENDER `{"hint_hide_icon":false}` and EXTRA_EXTENDER
`{"priority":0,"visibility":0,"version":1}`, and usually SMALL_ICON and CATEGORY too.

### 2.4 MESSAGING_STYLE JSON (VERIFIED, `NS/util/MessagingStyleUtil.java:150-204, 236-259`)
```json
{"user_display_name":"Me","conversation_title":"Group",
 "messages":[{"mSender":"Alice","mTimestamp":1700000000000,"mText":"Hi",
              "mDataMimeType":"image/jpeg","mDataUri":"content://notification/17"}],
 "historicMessages":[ ... same shape ... ]}
```
A message whose `getPerson()==null` (a message from the user) serialises as `{}` (`:240`).
`mDataMimeType` and `mDataUri` appear only if an image was cached. The image bytes go out in IMAGE_LIST.

### 2.5 Things that are NOT on the wire
`key` (except as WINDOW_ID), `user`, `hint_hide_icon` (except inside the WEAR_EXTENDER JSON),
the local bundle JSON (`NOTIFICATION_*` keys built in `NotificationUnitBuilder.java:139-153`),
people, progress and `tag`. The bundle JSON is stored in the phone DB only
(`DBMemory.java:105`, `bundleBlob`). VERIFIED: progress and people are never read.

---

## 3. Icons and images: inline binary, cached by URI

### 3.1 Image pack (attrs 18, 19, 28; VERIFIED `PacketConstructor.java:666-706`)
```
[uriLen:2 BE*][uri UTF-8][attrType:1][imgLen:4 BE][PNG bytes]
```
\* Samsung bug: the high byte is `(byte)(65280 & length)`, so it is **always 0** (`:680`). URIs must stay under 256 bytes.

- `uri` = `"content://notification/" + rowId` (`Constants.java:10`) from the phone's image cache.
  It is the **cache key on the watch** (INFERRED).
- First send of an image (by hash, per app) carries the bytes. Later sends use the `*_ONLY_URI`
  variant: same attr id 18, 19 or 28 (`PacketConstructor.java:91-104`) with `imgLen = 0`
  and no bytes (`:685-692`). The choice is made in `NotiConstructor.java:105-128` via
  `NotificationUnit.setIconUriByCacheDb` (`NotificationUnit.java:925-939`). An ADDITIONAL_INFO
  request forces full bytes (`isReceivedRequest()`).
- Format: always **PNG** (`ImageUtil.java:58-91`). Large, big-large and big picture are scaled to
  width ≤ 360, keeping aspect (`ImageUtil.java:113-126`; `Constants.java:197-201`). The small icon is
  sent at native size (only rescaled when the bitmap is > 1 MB). The app thumbnail is 144×144 (`Constants.java:192-194`).
- Base64 is used only for legacy `sourceType 2` (B1 alerts, 78×78) (`PacketConstructor.java:473-474`;
  `ImageUtil.java:93-111`). It is never used for Android notifications.

### 3.2 IMAGE_LIST (attr 40; VERIFIED `ImageUtil.java:212-252` + `DBProvider.getCachedImageByUri` bad-code `NS/database/DBProvider.java:609-723`)
```
[count:1] { [uriLen:2 BE][uri][0x00][imgLen:4 BE][PNG] } * count
```
The `[0x00][imgLen:4]` prefix comes from `getCachedImageByUri` (`new byte[len+5]`, `[0]=0`,
`integerToByte(len)` at offset 1). It carries action icons, wear-extender page and background
images, and MessagingStyle images: everything referenced by URI inside the JSON attributes
(`NS/wearable/WearableJsonBuilder.java:72-92`; `NotiConstructor.java:134-146`).

### 3.3 App data / APP_DATA_INFO (type 6)
There is no separate app-list sync on this channel (VERIFIED by absence). The app name and icon
ride inside the first notification (§2.2). `APP_DATA_INFO` is sent from `ForwardUtil.clearAppData`
(`NS/sap/util/ForwardUtil.java:78-101`) when HostManager broadcasts "app name update"
(`NS/eventhandler/HMSAPEventHandler.java:48-49,127-129`). Its layout is v2 header type 6 with
appId and 1 attribute, APPLICATION_NAME (`NotiConstructor.java:278-285`). The NotificationUnit
there only has a package name set, so INFERRED: the name TLV is **empty**, which tells the
watch to drop its cached name and icon for that appId.

---

## 4. Actions and replies

### 4.1 ACTIONS attr 16 JSON (VERIFIED `NotificationUnit.java:303-315`; `NS/define/structure/NotificationAction.java:91-102`; `WearableJsonBuilderUtil.java:50-72`)
```json
{"action_count":2,
 "action_item1":{"TITLE":"Reply","ID":0,"ICON_URI":"content://notification/31",
                 "remote_inputs":[{"label":"Reply","key":"key_text_reply","allow_free_input":1,
                                   "choices":["OK","Later"]}]},
 "action_item2":{"TITLE":"Mark as read","ID":1,"ICON_URI":""}}
```
- A notification without actions has no ACTIONS attribute, as from Samsung's app. The watch's
  notification panel (`wnotiboard-popup`) then logs `WNOTI_ERROR_OPERATION_FAILED, action_type: 0`
  (from `wnoti_fetch_notification_activity` in `libwnoti-client2.so`, which finds no action list)
  and "No wearable_activity available" each time it fills in a phone notification's details. It
  goes on without actions; the error is harmless (checked 2026-12-16, Watch3 firmware).
- IDs run 0..2 in order. At most 3 actions are sent, and duplicate titles are skipped (`NotificationUnitBuilder.java:496-525`).
  `ICON_URI` is always present (`isSupportActionImage()` returns true, `NotiUtil.java:38-40`). Icon bytes go in IMAGE_LIST.
- `choices` (the canned replies) come **from the app's `RemoteInput.getChoices()`**.

### 4.2 WEAR_EXTENDER attr 41 JSON (VERIFIED `WearableJsonBuilder.java:38-70, 94-174`)
`{"hint_hide_icon":bool, "actions":[{"icon_uri":..,"title":..,"action_id":N,"remote_inputs":[..]}], "content_icon_uri":.., "background_uri":.., "page":[{...}]}`.
Wearable action ids come from a global counter that **starts at 3** (`NS/wearable/WearableManager.java:27,103-104`).
`background_uri` falls back to `notification.icon` decoded as a bitmap (`ImageUtil.java:318-329`).

### 4.3 ACTION_REQUEST, watch→phone (type 10; VERIFIED)
`[0x2A][seq:3][appId:2][categoryId:1 = 0][attrCount][TLV...]` (`JXPP:553-606`). The category must
be 0 or the request is ignored (`NS/sap/ReceiveScheduler.java:72-73`). The TLV is attr **17**
ACTION_REQUEST (panel action) or **42** WEAR_ACTION_REQUEST, and its data is a UTF-8 JSON string
(`JXPP:647-650`):
```json
{"action_id":0, "results":[{"key":"key_text_reply","value":"On my way"}]}
```
- `action_id`: `ForwardManager.java:674` (`optInt(ActionConstants.ACTION_ID, -1)`; `NS/wearable/define/ActionConstants.java:7`).
- `results[].key` and `results[].value`: `ForwardManager.java:692-696`.
- The notification is identified by the **header seq**. The phone maps seq → WINDOW_ID → stored actions
  (`ForwardManager.java:634-637`; `NS/sap/ActionHandler.java:28-72`).

How Samsung fires it (VERIFIED `ForwardManager.java:686-719`): it builds a Bundle with
`putCharSequence(key, value)` and calls
`RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)` and then
`pendingIntent.send(context, 0, intent)`. If `value` is the string `"null"`, it launches the app's
launch intent instead (`:699-702`). An action without RemoteInput gets `wakeUpScreen` and then
`pendingIntent.send()` (`:721-752`). Wear actions take the same route via
`NS/wearable/WearableActionExecutor.java:29-72`.

### 4.4 ACTION_ACK, phone→watch (type 13; VERIFIED `ForwardManager.java:682`; `NotiConstructor.java:287-306`)
`[0x2D][0xF8|seq>>16][seq>>8][seq][00 00][00][01]` + TLV attr **35** ACK (or **37** NACK),
len 4, data = int action_id (`PacketConstructor.java:489-502`).

### 4.5 Quick-reply templates
**UNKNOWN / not here.** The plugin has no canned-reply store or message (the only `reply` hit is
`MGR_SETTING_SMARTREPLY_REQ` in `HM/jsonmodel/JSONUtil.java:115`, a HostManager setting on another channel).
The phone only forwards the app's `RemoteInput` choices. INFERRED: the watch's own quick responses are
watch-side and arrive as plain `results[].value` text.

---

## 5. Lifecycle, both directions

### 5.1 Phone dismisses → watch (VERIFIED)
`onNotificationRemoved` → `syncRemoveNotificationToWatch` → `ForwardManager.sendRemoveNotification`
(`NS/NotificationListener.java:213-240`; `ForwardManager.java:454-477, 396-406`).
This sends **type READ (2), not REMOVED**: `NotiConstructor.makeSyncNotificationComponent` → `new NotiHeaderComponent(Constants.NotificationType.READ)` (`NotiConstructor.java:271-276`).
The layout puts windowId right after the 4-byte pre-header (`PacketConstructor.java:412-426`):
```
[0x22][0xF8|seq>>16][seq>>8][seq][windowIdLen:4 BE][windowId UTF-8 = sbn.getKey()]
```
With no windowId (a forced sync for a seq the phone doesn't know, `ForwardManager.java:547-556`),
the packet is the 8-byte header `[0x22][..seq..][00 00][00][00]`.

### 5.2 Watch → phone (VERIFIED parse, `JXPP:585-625`)
| type | bytes after the type byte | phone action |
|---|---|---|
| 1 REMOVED / 2 READ | seq:3 only | `receiveRemoveNotification(seq,true)`: deletes from the DB and (INFERRED, jadx-garbled `JXFM:454-500`) cancels the phone notification unless it was re-posted with a newer `when`. This also fires the READ broadcast for sourceType < 5 |
| 3 ADDITIONAL_INFO | seq:3 | clears AppData for the appId and **re-sends that notification in full** (name, thumbnail, all images) (`NS/sap/ReceiveManager.java:35-89`) |
| 4 SHOW_ON_DEVICE | seq:3 + hdr:4 + TLVs (opt. attr 10 LAUNCH_APP_IN_HOST) | launches that package, else `ReceiveManager.showOnDevice(appId, seq)` (not decompiled; INFERRED: fires the stored contentIntent) (`ReceiveScheduler.java:86-111`) |
| 7 LAUNCH_APP_BY_APP_ID | seq:3 + hdr:4 + TLVs | `showOnDevice(appId, -1)`. INFERRED: opens the app |
| 8 READ_ALL / 9 CLEAR_ALL | seq:3 + hdr:4 + TLVs | `RECEIVE_CLEAR_ALL` → `clearAll()`: removes every forwarded notification and clears the phone panel (`ForwardManager.java:587-629`) |
| 10 ACTION_REQUEST | §4.3 | |
| 14 BLOCK_APP | seq:3 + hdr:4 (appId) | marks the app off in HostManager, clears its notifications from the phone panel, replies type 14 with ACK/NACK (int 0) (`ForwardManager.java:258-282, 754-759`) |
| 15 SYNC_REQ | seq:3 | forwards notifications pending under mute (`JXPP:620-623`) |
| 0/5 NEW | | watch-originated notification shown on the phone (`ReceiveScheduler.java:34-52`) |
| v3 (0x30) | seq:3 | subtype 0 NO_NOTIFICATION_INTRODUCE opens the phone "notification introduce" UI (`JXPP:627-629`) |

### 5.3 msgId JSON control messages (v4, first byte `0x40`; VERIFIED)
Built by `HM/jsonmodel/JSONUtil.java:432-445`: `{"msgId":..., <param names from HMMessage>}`.
The param list is `JSONUtil.java:309-317`.

| msgId | dir | fields | trigger |
|---|---|---|---|
| `mgr_notification_gear_app_block_req` | P→W | `package_name` | user disabled a **watch-native** app in Galaxy Wearable (`HMSAPEventHandler.java:75-81`) |
| `mgr_notification_gear_app_unblock_req` | P→W | `package_name` | re-enabled (`:83-89`) |
| `mgr_notification_gear_app_block_res` | P→W | `package_name`, `result` (=1) | watch blocked it locally (`:91-97`) |
| `mgr_notification_watch_app_custom_req` | P→W | `package_name`, `type` (AlertStyle name), `sound`, `vibration` (ints) | per-app alert style (`:131-145`) |
| `mgr_notification_watch_app_custom_detail_req` | P→W | `package_name`, `type` ("sound"/"vibration"), `value` int, `play` "true"/"false" | (`:147-168`) |
| `mgr_notification_gear_app_block_req` | W→P | `package_name` | `HMinterface.blockWatchApp` (`PacketParser.java` jadx `NS/sap/PacketParser.java:145-148`) |
| `mgr_notification_gear_app_unblock_req` | W→P | `package_name` | `changeAppBlockState(("Tizen"+pkg).hashCode(), true)` (`:149-152`; `CommonUtil.java:62-64`) |
| `..._block_res` / `..._unblock_res` | W→P | `package_name`, `result` | ignored |
| `msg_notification_from_watch_ind` | W→P | `package_name`, `pending_reason`, `received_time` (seconds) | history only (`:160-163`) |

`power` and `keyguard` are **not wire fields**. They are Android `getSystemService("power")` and
`getSystemService("keyguard")` calls (`CommonUtil.java:84,167,178,186`). `reason` is an intent extra (`NotiUtil.java:186,198`).

---

## 6. Channel open / INIT (VERIFIED unless marked)

1. **The watch connects** (the phone is the provider, `SAP-REGISTRY.md` header). The phone accepts
   (`NS/sap/service/NotiSAPService.java:185-189`) and creates the parser (`:229-256`).
   **The phone sends nothing on connect.**
2. **The watch sends INIT (version 15).** The parser branch is `JXPP:94-114` and the layout is `JXPP:170-219, 221-255, 264-345, 348-495`:
```
byte0     0xF0 | features   features bit1(2)=mute-pending, bit2(4)=bubble images (JXPP:186-189)
3 bytes   [b0: urgent bit6, source bits3-5, lastSeq bits0-1][lastSeq mid][lastSeq lo]
4 bytes   unreadCount;  then unreadCount × 3-byte seq            (watch-panel seqs still shown)
4 bytes   clearTypeCount; then per type: [type:1]
              1 = clear all (no payload)
              2 = cleared packages: [n:4] { [len:4][pkg UTF-8] }*n
              3 = cleared notis:    [n:4] { [seq:4] }*n
2 bytes   last quick-panel seq (phone adds 229376)
4 bytes   blockAppCount; then blockAppCount × 2-byte appId     (apps blocked on watch while offline)
```
   On success `CommonUtil.gIsInitDone = true`. No version or capability field is read, apart from the 2 feature bits.
3. If the phone's in-memory DB was created since the process started (`DBMemory.java:69`), the phone
   answers with **MESSAGE (type 12)** (`JXPP:109-113`; `ForwardScheduler.java:141-142`;
   `NotiConstructor.java:308-313`). INFERRED quirk: `ON_CREATE_TIME` and `PACKAGE_NAME` both have id 0
   (`Constants.java:367,402`), and `Attribute.get(0)` returns PACKAGE_NAME first. So
   `getDataByteForMessageNoti` returns null (`PacketConstructor.java:645-652`) and the create time is
   never actually sent. The real packet is
   `2C F8 00 00 00 00 00 01 00 00 00 00`. It is resent on every INIT, because the reset at `:650` is never reached.
   The Gear S plugin (Gear S2, S3, Sport) differs: attribute 0 carries the 8-byte big-endian time its
   notification state was created, and the packet is sent once after that state is created, never again.
   Watch Bridge does both (`NotificationCodec.messageAfterInit()` / `messageAfterInit(long)`,
   `isGearSModel`; `NotificationForwarder`).
4. **Sync** (`ForwardScheduler.java:403-446`), after `gIsInitDone` and HostManager's list are ready:
   (a) block the INIT's blocked appIds on the phone;
   (b) apply the INIT clear lists and remove those from the phone panel;
   (c) for each INIT unread seq the phone doesn't know, send READ (§5.1, no windowId);
   (d) re-forward the phone's active notifications that are newer than the last forward, with no popup
   (`NotificationListener.java:325-395`), and send READ for any that disappeared while disconnected.
   Samsung keeps which card shows which notification in memory only. Watch Bridge saves it (`SentCards`,
   no text), so that cards from before a restart of the app still work. A real Watch3 sends last seq 0 in
   every INIT (2026-12-22), so it says nothing about which cards it has; only a value above 0 is used
   (later cards never arrived: sent again). A watch being set up starts with none.

---

## 7. Per-app filtering (VERIFIED)
The phone keeps the list (HostManager's `NotificationAppListManager`). It is not synced from the watch,
apart from BLOCK_APP and the INIT block list. A notification is forwarded only if
(`NotificationListener.java:244-271`):
- it is not ongoing (except VoIP incoming calls), not MediaStyle, not in `IGNORE_PACKAGES`, and not
  certain reminder or android-auto cases (`PackageUtil.java:108-134`);
- the app exists in the list with `appType == 2 && mark` (selected), or it is the default SMS app under direct boot.

Defaults for new apps follow the `getTurnOnForNewApps()` setting (`HM/notification/NotificationManager.java:247-249`; default value UNKNOWN).

**appId** (the 16-bit id in every header): predefined for some packages (`HM/notification/define/NSConstants.java:68-98`,
e.g. `messages`=101, Gmail=202). Otherwise it is
`(pkg.hashCode() % 32517) + 32767 + 250` with Java signed `%`, bumped by 1 on collision
(`HM/notification/apps/util/NotificationAppListUtil.java:285-297`; caller
`NotificationAppListRepository.java:376-388`).

---

## 8. Minimum correct set (INFERRED from the above; nothing in the watch code says it is sufficient)
1. **Show:** v2 `0x20` (or `0x25` for silent), seq from 229378 upward, appId per §7, category 0, then TLVs
   TIME, THUMBNAIL (144×144 PNG), APPLICATION_NAME, PACKAGE_NAME, TITLE, BODY, ID, WINDOW_ID (=sbn key),
   CONTENT_TITLE, CONTENT_TEXT, ALERT_TYPE, ALL_FLAG. To match Samsung byte-for-byte, also send
   WEAR_EXTENDER `{"hint_hide_icon":false}`, EXTRA_EXTENDER, and CATEGORY/COLOR when set.
   Fill TITLE/BODY with title/text too (Samsung sends them empty on modern Android, but the watch might
   prefer them). Always include THUMBNAIL and APPLICATION_NAME, or at least answer ADDITIONAL_INFO(3) by resending in full.
2. **Small icon (optional):** attr 18 image pack with a unique `content://notification/<n>` URI and full PNG bytes.
3. **Phone dismiss:** READ `0x22` + seq + windowIdLen:4 + key.
4. **Watch dismiss:** on `0x21`/`0x22` + 3-byte seq, cancel the mapped key.
   On `0x28`/`0x29` with a 4-byte header and TLVs, cancel everything sent.
5. **Reply:** ACTIONS attr 16 with `remote_inputs`. On `0x2A` read attr 17 JSON `action_id` and `results[{key,value}]`, fill
   RemoteInput, send the PendingIntent, and reply with `0x2D` + seq + ACK(35, int action_id).
6. **INIT:** consume the version-15 packet (lengths above, so the stream stays aligned) and do not send
   anything before it. Optionally answer with the 12-byte MESSAGE packet in §6.3.

## 9. UNKNOWNs (not guessed)
- Which attributes the **watch** requires, and whether it prefers TITLE/BODY or CONTENT_TITLE/CONTENT_TEXT.
  (2026-12-14: still not read in the watch firmware. Informational: Watch Bridge sends both and the
  real Watch3 shows its notifications correctly, FINDINGS §71.)
- Whether the watch dedupes re-posts by WINDOW_ID (INFERRED) or needs a READ for the old seq first.
  (Supported by the real Watch3: a notification re-sent after a restart under a new seq showed once,
  FINDINGS §71. Not read in the watch firmware.)
- Watch behaviour if THUMBNAIL/APPLICATION_NAME are always sent (INFERRED harmless: Samsung does it for
  ADDITIONAL_INFO resends and legacy sources).
- Exact count-byte semantics when TITLE/BODY are dropped by the `maxByte` budget (jadx-garbled loop, `PacketConstructor.java:322-363`).
- `ReceiveManager.showOnDevice` (not decompiled) and the exact clear-from-panel condition in
  `receiveRemoveNotification` (`JXFM:478-490` is garbled).
- Whether the watch-side INIT can carry more than the fields parsed here (the phone ignores trailing bytes).
- SAP message size limit per packet, and whether big images must be split (the phone sends one `send()` per packet).
- Quick-reply template storage (§4.5) and the default "turn on for new apps" value.
- The meaning of header `source`=7 (`0xF8`) on header-only packets for the watch.
- Any behaviour of the watch firmware itself. Everything here is the phone side.
