# Messages service (`/app/minimessage`, channel 674) — phone side (PROVIDER)

Reverse-engineered from the Galaxy Watch3 plugin (`gearnplugin.apk`, jadx).
Implementation: `com.samsung.accessory.saproviders.samessage.sync.SAMessageProviderImpl`
(SAP agent) + `SASapServiceManager` (all protocol logic).

Path abbreviations used in citations:

- `SRC/` = `$RE/re/plugin-src/sources/com/samsung/accessory/saproviders/samessage/`
- `JX_SSM` = `$RE/jx_ssm/sources/com/samsung/accessory/saproviders/samessage/sync/SASapServiceManager.java`
  (re-decompiled with `--show-bad-code`; **its line numbers differ from `SRC/sync/SASapServiceManager.java`** — the dispatcher and the send handler only exist readable there).
- `JX_EV` = `.../scratchpad/jx_ev/sources/com/samsung/accessory/saproviders/samessage/event/SAEvent.java`, `JX_SMS` = `.../scratchpad/jx_sms/.../event/SASmsEvent.java` (same, `--show-bad-code`).
- `MANIFEST` = `.../scratchpad/jx_res/resources/AndroidManifest.xml` (decoded plugin manifest).

> **Headline finding.** On a non-Samsung phone the Samsung plugin itself runs this
> service in a *crippled* mode: almost every sync path is gated on
> `SAAccessoryConfig.isSecDevice()`, which is `false` whenever Samsung's
> `CscFeature` class can't be loaded (`SRC/SAAccessoryConfig.java:372-376`:
> `Log.d(TAG, "Cannot load CscFeature"); sSecDevice = false;`). With
> `isSecDevice()==false` the plugin never pushes incoming SMS, never sends the
> default-SMS-app status, ignores mark-read — but **still honours `send_message`**
> (reply from watch). On non-Samsung phones Samsung relies on the generic
> notification service for message alerts. Our replacement app can do better than
> Samsung's own non-SEC mode, because the watch-side protocol does not know or
> care what phone it is talking to (see §4).

---

## 1. Framing

- **Plain UTF-8 JSON text, no header/prefix byte, sent with `send()` (not `secureSend()`) on channel 674.**
  `SRC/sync/SAMessageProviderImpl.java:50` `private static final int TTP_CHANNEL_ID = 674;`
  `SRC/sync/SAMessageProviderImpl.java:351` `SAMessageProviderImpl.this.mConnectionSocket.send(SAMessageProviderImpl.TTP_CHANNEL_ID, str.getBytes("UTF8"));`
  The only `send(` / `secureSend` call in the package besides the file-transfer SDK (`grep` over `SRC/`).
- Receive: bytes → `String` with platform default charset (UTF-8 on Android), no parsing of a header.
  `SRC/sync/SASapServiceSocket.java:31-35` `public void onReceive(int i, byte[] bArr) { String str = new String(bArr); ... incomingDataReader.onDataAvailableonChannel(str, i + "", this);`
- **The type key is `"action"`, not `"msgId"`.** `SRC/datamodel/SAModel.java:62` `public static final String KEY_ACTION = "action";`.
  A few phone→watch messages *also* carry `"msgId"` (e.g. `"noti-received-ind"`, `"noti-checked-ind"`), but dispatch is always by `action`.
- **Dispatch is substring matching on the text after the LAST `"action":` occurrence** (not real JSON parsing):
  `JX_SSM:853-855` `String[] split = str.split("\"action\":"); String str2 = split[split.length - 1]; if (str2.contains(SAModel.ACTION_SEND_MESSAGE)) {`
  Consequence: for messages with nested objects that themselves carry `"action"` (e.g. `NotificationUpdateMessage{param:{...,"action":"NotificationUpdateParam"}}`) what matters is which `action` comes last *in the watch's serialization*. The phone checks for `NotificationUpdateParam`, i.e. the watch evidently serializes the outer `action` first and the nested one last. **Our parser should parse the JSON and accept both the top-level action and nested actions** (see the table in §2.1), and check them in the same priority order as `JX_SSM:855-967`.
- `onDataAvailableonChannel` queues every frame and processes it unless the user is still locked (direct boot): `JX_SSM:849-851` `if (!FileEncryptionUtils.isUserUnlocked(this.mContext)) { Log.d(TAG, "processsingIncommingWork, Device is locked"); return false; }` (frame is re-queued).
- One JSON object per SAP message. Size limit: `SAAccessoryConfig.setMaxAllowedDataSize(sAPeerAgent.getMaxAllowedDataSize())` (`SRC/sync/SAMessageProviderImpl.java:234`); MMS pushes are split to respect it (`SRC/event/SAEvent.java:276-279`).
- JSON key order: Android `org.json.JSONObject` preserves insertion order; examples below are in the phone's emit order. `JSONObject.put(k, null)` *removes* the key, so any field whose Java value is `null` is simply absent.

## 2. Messages

Direction: **W→P** = watch to phone, **P→W** = phone to watch.

### 2.1 Watch → phone (dispatcher `JX_SSM:846-974`, checked in this order)

| # | `action` substring matched | Handler | What phone does |
|---|---|---|---|
| 1 | `send_message` | `parseJsonDataAndSend` | send SMS (or RCS chat on Samsung) — §3.3 |
| 2 | `default_sms_application_request` | `sendDefaultSmsApplication()` | reply `default_sms_application_response` (SEC only) |
| 3 | `change_sms_application_request` | `SAWatchRelay.requestChangeDefaultSmsApp` | open "change default SMS app" UI on phone (SEC only, `JX_SSM:861`) |
| 4 | `show_on_device_request` | `showOnDevice` | open conversation on phone screen |
| 5 | `NotificationUpdateParam` | `handleUpdateNoti` | mark read (SEC only) |
| 6 | `send_retry_message` | `parseJsonDataAndRetrySend` | re-queue failed SMS by id |
| 7 | `NotificationUpdatedListMessageRequest` | `parseResyncDBFromGear` | ack + mark read list (SEC only) |
| 8 | `peer_attached` **or** `support_features` | `parseAttachedEventRequest` | handshake / initial sync — §3.1 |
| 9 | `notification_ack_status` | `handleAcknowledge` | stop retrying the acked P→W message |
| 10 | `notification_file_transfer_req` | `processFileTransfer` | send a file (MMS attachment) to watch via SAP file transfer |
| 11 | `noti_clear_update` | `notificationClearRequest` | cancel the phone's messaging notification |
| 12 | `RequestGroupChatRecipients` | `sendGroupChatInfo` | reply `ResponseGroupChatRecipients` |
| 13 | `StoreGearItemMessage` | `storeGearItemMessage` | write watch-originated SMS into phone DB (LTE-watch feature) |
| 14 | `notification_file_transfer_noti` | `sendFileTransferReady` | watch wants to push a file (MMS compose) |
| 15 | `enabled_channel` | `parseMssiChannelInformation` | BT/SCS(remote) channel state |
| 16 | `RequestGroupMessageEnable` | `sendGroupMessageEnable` | reply `ResponseGroupMessageEnable` |
| 17 | `DeletedMessageListInd` | `parseJsonDataAndDeleteMsg` | delete messages on phone |
| 18 | `ResetMsgRsp` | ack + `sendMesssageAfterReset(false)` | watch finished wiping; phone re-syncs |
| 19 | `ResetMsgInd` | reply `ResetMsgReq` | watch asks phone to start a reset |
| 20 | `FilePathReq` | `parseFilePathReq` | (method not decompiled — UNKNOWN details) |
| — | anything else | `Log.e(TAG, "received invalid action")` (`JX_SSM:969-971`) | ignored |

Field definitions (W→P), all from the model `fromJSON`:

**`send_message`** — `SRC/datamodel/SAMessageTransactionDataModel.java:13-101`

| key | type | req | meaning |
|---|---|---|---|
| `action` | string | yes | `"send_message"` |
| `recipients` | string | **yes** (`getString`, :67) | recipient address(es), **`;`-separated** (`TextUtils.split(..., Config.KEYVALUE_SPLIT)`, `JX_SSM:1393`; `KEYVALUE_SPLIT = ";"` in `com/sec/spp/push/Config.java:16`). Empty ⇒ request silently dropped (`JX_SSM:1378-1379`). |
| `body` | string | **yes** (:68) | message text |
| `msgid` | int | opt (default 0, :69) | watch-side message id; echoed back as `id` in `respond_message_status` |
| `sendId` | long | opt (default 0, :70) | dedup/ack id; echoed in the `notification_ack_status` ack |
| `simId` | int | opt | 0/1 SIM slot; only honoured on multi-SIM (:72-80) |
| `threadId` | long | opt (default −1, :87) | reply-to thread (used for group/RCS reply) |
| `sessionId` | string | opt (:88) | RCS group chat session |
| `correlationTag`, `objectId`, `creator` | string | opt (:89-100) | Samsung CMC/MDEC (multi-device) relay; ignore |

Note: the phone's own `toJSON()` for this model (`:50-62`) emits only `action, recipients, body, msgid, sendId[, simId]` — the watch is the real producer; whether the watch sends `threadId` for a plain 1:1 reply is **UNKNOWN** (it's optional in the parser).

**`send_retry_message`** — `{ "action":"send_retry_message", "id": <int> }` (`SAMessageTransactionDataModel.java:152-180`, `getInt("id")`). `id` = row id in the plugin's private send queue (`RetrySendSms` sets `status=6` on `_id=id` and kicks the sender, `SRC/sync/SASapServiceManager.java:1215-1224`). **For us: `id` is whatever we emitted as … UNKNOWN** — the phone never sends its queue `_id` in any message found (`respond_message_status.id` is the *watch's* `msgid`). Treat as "retry the failed message whose watch msgid == id" (assumption, flagged).

**`peer_attached`** — `SRC/datamodel/SAGearMessageSettingModel.java:74-104`

| key | type | req | meaning |
|---|---|---|---|
| `status` | int | yes | 1 = attached (`getAttachStatus()==1` ⇒ `handleAttachEvent`, `SRC/sync/SASapServiceManager.java:1044-1047`) |
| `feature` | object | opt | `{ "features": [string,...] }` (key `BaseContentProvider.AUTO_SWITCH_FEATURES = "features"`, `com/samsung/android/uhm/framework/appregistry/BaseContentProvider.java:11`) |

Known watch feature strings (`SRC/sync/SASapServiceManager.java:953-979`, substring match):
`MessageSyncWONotification`, `DisableSingleChatSend`, `GroupMessage`, `supportDeleteSync`, `supportResetMsg`, `supportReadAndDeleteAck`, `supportRcsImage`, `supportRcsBotMessage`.
A bare `support_features` message is parsed by the same handler (the `feature` key is looked for with `str.contains("feature")`, `SAGearMessageSettingModel.java:98`); whether the watch ever sends it standalone is UNKNOWN (informational).

**`NotificationUpdateMessage` / `NotificationUpdateParam`** (mark read) — `SRC/datamodel/SAMessageNotiSyncModel.java:884-966`
`{ "msgId":?, "param": { "application":"sms", "itemId":[<int>...], "notificationId":<int opt>, "action":"NotificationUpdateParam" }, "action":"NotificationUpdateMessage" }`
- `application`: one of `SAEventType.NAME` = `"mms","sms","wap","cmas","cb","ddm","class0","chat","ft","botChat","botFt"` (`SRC/event/SAEventType.java:83`).
- `itemId`: phone DB `_id`s (parsed as `(Integer)` — **ints, not longs**, `:953`). Chat ids are offset by `1073741823` (`SRC/event/SAEvent.java:32` `INTEGER_CHAT_OFFSET`; `SRC/utils/SATelephonyDbUtils.java:50-51`).

**`NotificationUpdatedListMessageRequest`** — `SAMessageNotiSyncModel.java:764-812`
`{ "msgId":?, "count":<int>, "updatedList":[ {"application":"sms","itemId":[int...],"notificationId":int?} ... ], "sendId":<long opt>, "action":"NotificationUpdatedListMessageRequest" }`.
Phone acks with `notification_ack_status{sendId, type:"NotificationUpdatedListMessageRequest"}` if `supportReadAndDeleteAck` (`SRC/sync/SASapServiceManager.java:1060-1062`), then marks read.

**`DeletedMessageListInd`** (watch deleted messages) — `SAMessageNotiSyncModel.java:1587-1640`
`{ "deletedList":[ {"application":"sms","itemId":[int...]} ], "count":<int>, "sendId":<long opt>, "action":"DeletedMessageListInd" }`. Ack as above (`SRC/sync/SASapServiceManager.java:2238-2240`), then `SATelephonyDbUtils.deleteMessage` (`SRC/utils/SATelephonyDbUtils.java:393-404`, `ContentProviderOperation.newDelete` on Telephony URIs).

**`show_on_device_request`** — `SAMessageNotiSyncModel.java:1013-1046`: `{ "action", "msgid":<long, required>, "msgtype":<string, required: "sms"|"mms"|...>, "number":<string opt> }`. Phone wakes screen, dismisses keyguard and opens the conversation (`SRC/sync/SASapServiceManager.java:1407-1488`).

**`noti_clear_update`** — `SAMessageNotiSyncModel.java:1088-1131`: `{ "action", "status":<bool opt>, "type":<string opt: "sms"|"cmas"|"ddm"> }`. Phone cancels its messaging app's notification id (`SRC/sync/SASapServiceManager.java:857-880`).

**`notification_ack_status`** (watch acks a P→W message) — parsed as `NotiReceiveAck` (`SAMessageNotiSyncModel.java:1196-1245`): `{ "action":"notification_ack_status", "sendId":<long>, "type":<string = acked message's action> }`. Matching is by `(sendId, type)` against the retry queue (`JX_SSM` `handleAcknowledge`, decompiled body at `SRC/sync/SASapServiceManager.java:581-698`: `r5.getNotiAckSendId()` / `r5.getModelAction()` vs `RetryDetails.getSendId()/getModelAction()`). Special case: `ResetMsgRsp` acks `ResetMsgReq` (`:625-628`).

**`RequestGroupChatRecipients`** — `{ "action", "threadId":<long> }` (`SAMessageNotiSyncModel.java:1447-1448`).

**`StoreGearItemMessage`** — `SRC/datamodel/SAMessageStoreItemModel.java:13-150`: `{ "action", "type":"sms"|"mms", "sendId", "list":[ {"msgId","phoneNumber":[{number,type}],"text","subject","dateTime","read","m_type","contactName"} ] }` — the watch (LTE model) asking the phone to insert messages it sent/received itself. Not needed for a BT-only Watch3.

**`enabled_channel`** — `SAGearMessageSettingModel.java:163-247`: `{ "action", "channel_list":[ {"BT":bool} | {"SCS":bool} ], "mdecSupported":string opt }` (exact BT/SCS key strings are `GlobalConstants.CONNECT_TYPE_BT_STRING/SCS_STRING`). (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `msg-consumer-service`, `SapTxEnableChannelMsgBuilder::build`, VERIFIED in watch code: the watch builds `{"action":"enabled_channel","channel_list":[{"action":"channel","BT":<bool>},{"action":"channel","SCS":<bool>}],"mdecSupported":<string>}`, so the keys are literally `"BT"` and `"SCS"`. It sends it when its channel state changes, and again when a message arrives "via invalid channel". The phone only stores it; Watch Bridge can ignore it.)

**`notification_file_transfer_noti`** — `SRC/datamodel/SAFileTransferModel.java:10-54`: `{ "action", "ftType":<string e.g. "send_mms">, "msgId":[long...] }` → phone replies `notification_file_transfer_ready` with same fields and then accepts an SAP file transfer; a received `.json` with ftType `send_mms` is sent as MMS (`SRC/sync/SAMessageProviderImpl.java:83-95`).

**`notification_file_transfer_req`** — `SAMessageNotiSyncModel.java:1284-1316`: `{ "action", "msgId":<long>, "path":<string>, "name":<string opt> }` → phone pushes that file to the watch via SAP File Transfer (`SRC/sync/SASapServiceManager.java:1955-1986`, `SAFTService`).

### 2.2 Phone → watch

All are emitted via `SASapServiceManager.sendData(model)` → `model.toJSON().toString()` → `send(674, utf8)` (`SRC/sync/SASapServiceManager.java:253-340`, `:762`).

**`AlertNotificationItemMessage`** — new / existing messages (the core push). `SRC/datamodel/SAMessageNotiSyncModel.java:27-112`
```json
{"msgId":"noti-received-ind","count":1,"acquainted":false,"sync_reason":0,
 "sendId":123456789012,"action":"AlertNotificationItemMessage",
 "notification_status":3,"noti_enable":2,
 "list":[ <AlertNotificationItemList> ]}
```
| key | type | meaning / source |
|---|---|---|
| `msgId` | string | constant `"noti-received-ind"` (:69) |
| `count` | int | `list` length (:70) |
| `acquainted` | bool | `false` for live new-message sync (`dbSync(ctx,false,…)`), `true` for re-sync of already-known items (`dbReSync(ctx,true,…)`) (`SRC/SATelephonyChangedService.java:136-145`). Presumed meaning: "user already knows; don't alert". (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `msg-consumer-service`, `SapRxAlertNotiItemMessageMsg::_processForOthers`, VERIFIED in watch code: the watch stores the message with `alertType` 3 when `acquainted` is true, or while it waits for a DB sync, otherwise 1; INFERRED: 3 = stored without alerting.) |
| `sync_reason` | int | `0` DATACHANGED, `1` SCREEN_OFF, `2` ATTACH, `5` MSSI_CHANNEL_CHANGED, `6` GEAR_WEAR_ON, `10` STOP_SERVICE (`SRC/SASyncMsg.java:42-47`) |
| `sendId` | long | `System.nanoTime()` (:76); watch acks with `notification_ack_status{sendId,type:"AlertNotificationItemMessage"}` |
| `notification_status` | int | `-1` notifications off, else bitmask `2`=sound, `1`=vibrate (`SRC/event/SAEvent.java:179-186`); non-Samsung default app ⇒ sound+vibrate (`:174-178`) ⇒ `3` |
| `notification_status_sim2` | int | multi-SIM only (:98-100) |
| `noti_enable` | int | default `2`; else `SASyncStateManager.getEnableMessageNotification()` (:60,82-84) — phone-side value set UNKNOWN. (Watch side, 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `msg-consumer-service`, `SapRxAlertNotiItemMessageMsg::process`, VERIFIED in watch code: default -1 when absent. For `sms`/`mms`/`chat` it is only logged. When it is > 0 the watch detaches its notification observer (`WnotiObserver`) while it processes the message and re-attaches it after. For `ddm`/`mms_noti` (`_processForUnSavedType`) the watch adds the notification only when it is -1 or 0. Watch Bridge sends 2, as Samsung does, and texts show.) |
| `group_message_enable` | bool | only if watch announced `GroupMessage` (:102-104) |
| `list` | array | items below; SMS: all new SMS in one message, max 300 (`SRC/event/SAEvent.java:415-417`); MMS: ≤10 per message and ≤ max SAP data size, ≤10 messages per sync (`:276-301`, `:364-366`), 1 s sleep between (`:313`) |

**`AlertNotificationItemList`** (each `list` element) — `SAMessageNotiSyncModel.java:316-426`, populated by `JX_EV:466-604` from `SANewMsgItem`

| key | type | SMS value (what we'd fill) |
|---|---|---|
| `application` | string | `"sms"` (or `"mms"`) |
| `itemId` | long | Telephony `sms._id` (watch echoes it in read/delete/show requests) |
| `dateTime` | long | `sms.date` (ms) |
| `contactName` | string | contact display name for `address` (`SAContact.getContactName`, `JX_SMS:188`); omitted if null |
| `mainText` | string | MMS subject; null/absent for SMS |
| `textMessage` | string | `sms.body` |
| `attachedNum` | int | 0 for SMS |
| `ddmType`,`ddmStatus` | int | `-1`,`-1` for normal messages (`SRC/SASyncMsg.java:467`: `sendAddedItem(context, arrayList, z, i, -1, -1)`) — note `JX_EV:552` sets `ddmStatus=0` when `ddmType!=0`… exact value UNKNOWN (one of −1/0) |
| `retrieving_noti` | bool | `!autoRetrieve && mmsType==130` (MMS notification not yet downloaded, `JX_EV:551`); `false` for SMS |
| `protocol` | int | `sms.protocol` |
| `service_category`,`expires` | int,long | CB/CMAS only; 0 |
| `callbackNumber` | string | `callback_number` (Samsung column); absent on AOSP |
| `folderType` | int | `sms.type` (1 inbox, 2 sent) (`SAMsgDbHelper` `mBoxType = cursor.getInt(2)`) |
| `read` | bool | `sms.read == 1` (:299) |
| `mms_type`,`tr_id`,`message_id`,`contentLocation` | | MMS only |
| `simId`,`simImsi` | int,string | multi-SIM + protocol≥2 only |
| `threadId` | long | `sms.thread_id` |
| `ThreadMute` | bool | Samsung per-thread mute (`SATelephonyDbUtils.isMuteThread`); `false` |
| `dnStatus` | int | 0 |
| `isGroupChat` | bool | false for SMS (`JX_EV:589`) |
| `sessionId` | string | only if `isGroupChat` |
| `sticker` | string | `""` for SMS (`JX_EV:591`) |
| `group_id` | long | −1 |
| `hidden` | bool | false (hidden MMS are never sent, `SRC/event/SAEvent.java:264-265`) |
| `action` | string | `"AlertNotificationItemList"` (:398) |
| `slideList` | array | MMS slides `{slide_number,layout,text,type,name,audio_name,size,data}` (:576-626) — `data` presumably base64 thumbnail (UNKNOWN) |
| `rcsFileList` | array | RCS only |
| `phoneNumber` | array | `[{"number":"+15551234","type":"number","action":"PhoneNumberList"}]`; type `"sender"` marks the sender in group MMS (`JX_EV:563-588`, `SAMessageNotiSyncModel.java:701-706`). Unknown sender ⇒ `{"number":""}` (`JX_EV:584-585`) |
| `attachmentList` | array | MMS: `{name,filePath,copiedPath,slideIndex,contenttype}` (:559-572) |
| `contentType` | string | MMS content type; absent for SMS |

The SMS sync also pushes **sent** SMS (type=2) so the watch shows the phone's own outgoing messages (`SRC/event/SASmsEvent.java:37` `mSentSelection = "(type = 2 AND …`).

**`NotificationCheckedMessage`** — messages became read on the phone. `SAMessageNotiSyncModel.java:825-882`
`{"msgId":"noti-checked-ind","param":{"application":"sms","itemId":[long...],"action":"NotificationCheckedParam"},"acquainted":bool,"sync_reason":int,"sendId":long(only if supportReadAndDeleteAck),"action":"NotificationCheckedMessage"}`. Built in `SRC/event/SAEvent.java:469-483`.

**`noti_delete_update`** — messages deleted on the phone. `SAMessageNotiSyncModel.java:1136-1176`
`{"action":"noti_delete_update","application":"sms","acquainted":bool,"sync_reason":int,"itemId":[long...]}` (`SRC/event/SAEvent.java:494-505`).
(Alternative newer form when `supportDeleteSync`: `DeletedMessageListInd` P→W, `SRC/SASyncMsg.java:318`.)

**`respond_message_status`** — result of a watch `send_message`. `SAMessageTransactionDataModel.java:187-302`
`{"action":"respond_message_status","id":<watch msgid>,"sendId":<nanoTime>,"status":<int>,"body":<text>,"itemId":<phone sms _id or -1>,"application":"sms","dateTime":<ms>[,"simId"][,"message_id","tr_id" for MMS]}`
(`application:"chat"` variant carries `threadId, sessionId, chatAvailable` instead of `dateTime`, :285-291.)
`status` values (from `SRC/transaction/SASmsReceiverService.java` `handleSmsSent`):
- `2` sent OK (`resultCode == -1/RESULT_OK`, :269-288)
- `5` failed (generic, :356-375; also `SAMessageSendResponse.java:65-67`)
- `7` radio off (`resultCode==2`, :344-345)
- `8` no service, queued for retry on service-state change (`resultCode==4`, :346-348)
- `9` FDN check failed (`resultCode==6`, :299-306)
`id` = the watch's `msgid` (`mAccMsgId`, stored from `SendMessageRequestModel.getMsgId()` in `SRC/transaction/SASmsMessageSender.java:52-58`).

**`notification_ack_status`** (phone acks a watch request) — `SmsSendAck` `SAMessageNotiSyncModel.java:1247-1282`: `{"action":"notification_ack_status","sendId":<watch sendId>[,"type":"send_message"]}` (`type` only if `supportReadAndDeleteAck`). Sent **immediately before** the SMS is handed to the radio (`JX_SSM:1478`: `SASapServiceManager.this.sendAck(sendMessageRequestModel.getSendId());`). Same model (`NotiReceiveAck`) is used to ack `NotificationUpdatedListMessageRequest` / `DeletedMessageListInd`; `NotiStoreMessageItemAck` acks `StoreGearItemMessage`.

**Handshake / settings replies** (`SRC/datamodel/SAGearMessageSettingModel.java`):
- `{"features":["supportMMS","supportGroupMessage","supportDeleteSync","supportReadAndDeleteAck","supportRcsImage","supportRcsBotMessage"],"action":"support_features"}` — phone's capability list, built at `SRC/sync/SASapServiceManager.java:1005-1024` (`supportMMS` unless `getDisableMms()`).
  What the watch does with it (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `msg-consumer-service`, `SapRxSupportFeaturesMsg::process`, VERIFIED in watch code): for each listed name it sets a boolean preference to true: `supportMMS` → `consumer_preference_bool_support_sending_mms` (and turns on MMS sending and its message setting), `supportGroupMessage` → `..._support_companion_group_message`, `supportDeleteSync` → `..._support_delete_sync`, `supportReadAndDeleteAck` → `..._support_read_and_delete_ack`, `supportRcsImage` → `..._support_rcs_image`, `supportRcsBotMessage` → `..._support_rcs_bot_message`; `hideBadgeOnNotiCleared` is recognised and ignored. It never sets one back to false, so an empty list changes nothing (INFERRED: a watch last used with a Samsung phone keeps the old flags until its data is reset). Without `supportMMS` the watch refuses to build an MMS ("Not support MMS feature", `MsgFwMmsContentConverter::convertBodyAndAttachment`), and without `supportRcsBotMessage` it drops RCS bot messages.
- `{"action":"InitialSyncTimeInd","time":<ms>}` — lower date bound of messages the phone will sync (:276-300; sent from `needResetAfterUpdateTime`, `SRC/sync/SASapServiceManager.java:893-918`).
- `{"action":"default_sms_application_response","status":<bool: Samsung/Google-Messages/VZW is default SMS app>,"androidMessageDefault":<bool>}` (:14-45; `SRC/utils/SAMessageDefaultChecker.java:119-131`, **only if `isSecDevice()`**).
- `{"action":"change_sms_application_response","status":bool}`, `{"action":"ResponseGroupMessageEnable","status":bool}`.
- `{"action":"ResponseGroupChatRecipients","threadId":long,"phoneNumber":[...],"count":int,"chatAvailable":bool}` (`SAMessageNotiSyncModel.java:1412-1444`).

**Reset / misc** (`SAMessageNotiSyncModel.java`):
- `{"status":true,"sendId":long,"action":"ResetMsgReq"}` (:1671-1696) — tells watch to wipe its message DB; watch answers `ResetMsgRsp`.
- `{"action":"notify_db_sync_done","status":true}` (:1061-1080).
- `{"action":"noti_clear_update","status":true[,"type":"sms"]}` — phone's messaging notification was cleared (`SRC/receiver/SAOtherIntentReceiver.java:66-77`).
- `{"sendId","action":"send_multisim_info","simSlotCount","insertedSimNum","multisimInfoList":[{simId,simImsi}]}` (:1364-1400), multi-SIM only.
- `{"notiList":[{"type":"sms"|"ddm"|"cmas"}],"action":"CurrentNotiList"}` (:1498-1524; built `SRC/sync/SAMessageProviderImpl.java:145-162` from the messaging app's live notification ids 123/888/777/1052).
- `{"itemId":[int...],"action":"StopCmasAlertInd"}` (:1708-1732), `notification_file_transfer_ready`, `respond_store_message_status`.

### 2.3 Reliability (retry + ack)

When the watch's `Messaging/ProtocolVer` ≥ 2 (`SRC/SAAccessoryConfig.java:876-878` `isScsRetrySupported()`), these P→W messages are persisted and **re-sent every 40 s, 3 attempts** until acked with `notification_ack_status{sendId,type}`: `AlertNotificationItemMessage`, `respond_message_status`, `send_multisim_info`, `respond_store_message_status`, `ResetMsgReq`, plus `NotificationCheckedMessage`/`DeletedMessageListInd` if `supportReadAndDeleteAck` (`SRC/sync/SASapServiceManager.java:265-311`; constants `ACKNOLEDGEMENT_WAIT_TIME = 40000` :94, `RETRY_SENDING_CHANCES = 3` :140; resend at :403-413).
`ProtocolVer` comes from the hostmanager's per-watch feature table (`SRC/sync/SASapNotificationCheckManager.java:263-283`, `getDevicesToSend("messages")`); if hostmanager is unbound, `isSupport` returns true (default arg echoed back, :267-270, :447-450).
Inbound dedup: when connected over SCS (remote/cloud), a `send_message` whose `sendId` is already in the queue is dropped (`JX_SSM:1381`, `checkDuplicateSendId` `SRC/sync/SASapServiceManager.java:1765-1798`).

## 3. Conversation flow

### 3.1 Connect / initial sync
1. Watch (consumer) opens the SAP service connection; phone accepts (`onServiceConnectionResponse`, `SRC/sync/SAMessageProviderImpl.java:221-291`).
2. Watch → `peer_attached {status:1, feature:{features:[…]}}`.
3. Phone (`parseAttachedEventRequest`, `SRC/sync/SASapServiceManager.java:920-1049`):
   - → `support_features` (its capability list).
   - → `InitialSyncTimeInd{time}`: first-attach time for this watch BT address, or now if the watch is "initialised" (`:893-918`, `:1028-1029`).
   - If the watch is new/changed and `supportResetMsg`: → `default_sms_application_response`, `notify_db_sync_done`, `ResetMsgReq` (`handleNewAttachEvent`, `:1510-1519`); watch replies `ResetMsgRsp`, phone then re-syncs (`sendMesssageAfterReset(false)`, `:2301-2346`).
   - Else on `status==1`: `handleAttachEvent` (`:1490-1508`) → `default_sms_application_response`, then triggers `ACTION_ATTACHED` → `SATelephonyChangedService` → `dbReSync(ctx,false,2,true)` (`SRC/SATelephonyChangedService.java:72-74`, `:139-140`).
4. **The watch never pulls conversations/threads.** There is no "list threads"/"get messages" request in the dispatcher (§2.1). The phone pushes. On reset it pushes the **latest ≤300 messages across all types newer than the initial-sync time** (`SRC/sync/SASapServiceManager.java:2315-2334`: `int size = 300 > arrayList.size() ? arrayList.size() : 300;`), and SMS pushes are capped at 300 per message (`SRC/event/SAEvent.java:42` `SMS_MAX_SYNC_LIMIT = 300`). No paging protocol; MMS is chunked (§2.2). Exact selection of which items `dbReSync` sends (unread only vs all) is in the non-decompiled `SASyncMsg.dbReSync` — **UNKNOWN in detail**; per `SRC/SASyncMsg.java:458-467` it sends added items with `acquainted` per caller.

### 3.2 New incoming SMS → watch
1. `SMS_RECEIVED` broadcast (`MANIFEST:1662-1671`, receiver with `BROADCAST_SMS` permission) → `SASmsMessagesReceiver` → `ACTION_DATA_CHANGED` (`SRC/receiver/SASmsMessagesReceiver.java:15-21`).
2. `SATelephonyChangedService` waits **3 s** (`sendMessageDelayed(message, 3000L)`, `SRC/SATelephonyChangedService.java:87`) for the default SMS app to write the message, then `dbSync` diffs `content://sms` for `_id > last-synced id` (pref `recv_sms_id`, `SRC/sync/SASapServiceManager.java:133`, `:1697-1702`).
3. → `AlertNotificationItemMessage{acquainted:false, sync_reason:0, list:[…]}`; watch acks `notification_ack_status`.
   Gate: `beginStartingService` returns early unless `isSecDevice()` **and** a Samsung/Google-Messages default SMS app (`SRC/sync/SATelephonyChangedServiceHandler.java:22-32`).

### 3.3 Watch sends a reply / new message
1. Watch → `{"action":"send_message","recipients":"+1555…;+1666…","body":"…","msgid":N,"sendId":S[,"threadId"]}`.
2. Phone (`parseJsonDataAndSend`, `JX_SSM:1370-1493`): requires READ_SMS (`:1382-1385`), resolves thread via `content://mms-sms/threadID?createthread=false&recipient=…` (`SRC/sync/SASapServiceManager.java:1283-1323`) — read-only, does not create a thread.
3. → `notification_ack_status{sendId:S}` immediately (`JX_SSM:1478`).
4. Queues one row per recipient in the plugin-private provider `content://messageProvider.GearN/sms` (`SRC/transaction/SASmsMessageSender.java:82-90`, authority `MANIFEST:1905`), then `SmsManager.getDefault()` (or per-subscription) `divideMessage` + `sendMultipartTextMessage` with a sent `PendingIntent` (no delivery report intents: `arrayList.add(null)`) (`SRC/transaction/SASmsSingleRecipientSender.java:61-89`).
5. Sent callback → `respond_message_status{id:N,status:2|5|7|8|9,…}` (§2.2).
   On SEC devices the plugin also writes the SMS row itself; on non-SEC it relies on the platform (`forceInsertSentMsg` only for SDK<19, `SASmsReceiverService.java:283-285`). Since Android 4.4 the platform auto-writes SMS sent by a **non-default** app to `content://sms/sent`.
6. Multiple recipients without group support: if `isSecDevice() && getEnableFreeMessage()` and not a group reply, multi-recipient sends are refused (`JX_SSM:1393-1396`); on non-SEC each recipient gets an individual SMS.
7. Delivery reports: **not requested** (delivery `PendingIntent`s are `null`, `SASmsSingleRecipientSender.java:84`), so no delivered status exists in the protocol.

### 3.4 Mark read
- Watch → `NotificationUpdateMessage`/`NotificationUpdatedListMessageRequest` with `application`+`itemId[]`. Phone: ignored if `!isSecDevice()` (`SRC/sync/SASapServiceManager.java:1086-1089`, `:1167-1170`); else broadcasts `com.samsung.accessory.intent.action.UPDATE_NOTIFICATION_ITEM_GEAR` to Samsung Messages (`:1132-1145`) / calls Google Messages `MessagingServiceClient.markMessagesAsRead` (`:1147-1163`), which ends in `UPDATE content://sms/inbox SET read=1` (`SRC/utils/SATelephonyDbUtils.java:54-59`).
- Phone → watch when read on the phone: `NotificationCheckedMessage` (§2.2).

### 3.5 Delete
- Watch → `DeletedMessageListInd` → phone deletes from Telephony (`SATelephonyDbUtils.deleteMessage`) or via Google Messages API (`SRC/sync/SASapServiceManager.java:2229-2292`). Requires being default SMS app (or Samsung privilege).
- Phone → watch when deleted on phone: `noti_delete_update` / `DeletedMessageListInd`.

### 3.6 Other
- `show_on_device_request` → open conversation on phone (`ACTION_VIEW sms:<address>` or `Threads.CONTENT_URI/<id>`, `SRC/sync/SASapServiceManager.java:1383-1404`, `:1464-1471`).
- MMS: phone pushes metadata + slide list; attachments go over SAP File Transfer (`notification_file_transfer_req`/`SAFTService`). Watch-composed MMS arrives as a file transfer of a `.json` description (`SRC/sync/SAMessageProviderImpl.java:88-93`).

## 4. Phone data access & what a non-Samsung third-party app can do

Samsung plugin data sources/sinks:

| Operation | Samsung implementation | Needs default-SMS-app? |
|---|---|---|
| Detect new SMS | `SMS_RECEIVED` broadcast + 3 s delay, then query `content://sms` (`Telephony.Sms.*`), `content://mms`, `content://mms-sms/wap-push-messages`, Samsung RCS `content://im/chat/`, `content://im/ft/` (`SRC/event/SAEventType.java:88-89`) | no (READ_SMS + RECEIVE_SMS) |
| Columns read for SMS | `thread_id,date,body,address,protocol` (+ Samsung `callback_number,group_id,hidden,sim_slot,sim_imsi,app_id,using_mode,bin_info,correlation_tag…`) (`SRC/event/SAEventType.java:93`, `SRC/event/SASmsEvent.java:29,37`) | no — use the AOSP subset |
| Send SMS | `SmsManager.sendMultipartTextMessage` | no (SEND_SMS) |
| Store sent SMS | platform auto-insert (non-default sender) | — |
| Mark read | `UPDATE content://sms/inbox read=1` / Samsung broadcast / Google Messages `MessagingServiceClient` (`com.google.android.apps.messaging.externalapi.sdk`, needs `EXTERNAL_MESSAGING_API` permission, `SRC/utils/SAMessagePermissionCheck.java:31-37`) | **yes** (or privileged API) |
| Delete | `applyBatch` delete on Telephony | **yes** |
| Open on phone | `startActivity(ACTION_VIEW sms:…)` | no (needs background-activity-start allowance on Android 10+; use a full-screen-intent notification) |
| Notification state | `ACTION_SEND_SBN_OBJECT` from Samsung's notification service (`SRC/sync/SAMessageProviderImpl.java:171-189`) | no (use `NotificationListenerService`) |
| Store watch-originated SMS | insert into `content://sms` (`SAStoreMessageToPhone`) | **yes** |

**What works on a non-Samsung Android 17 phone without being the default SMS app** (READ_SMS, RECEIVE_SMS, SEND_SMS, READ_CONTACTS, optional notification-listener access):
- Handshake (`peer_attached` → `support_features`, `InitialSyncTimeInd`, `default_sms_application_response`). We can report `status:true` so the watch enables full UI — whether the watch disables reply when `status:false` is **UNKNOWN**.
- Push incoming SMS (`AlertNotificationItemMessage`) with real `itemId`/`threadId` from `content://sms` (wait for the default app to insert, like Samsung's 3 s delay, or use the PDU from `SMS_RECEIVED` and fill `itemId` later — itemId must match the DB row for later read/delete/show requests).
- Push the phone's own sent SMS (type=2 rows) so threads look complete.
- Reply / new message from the watch (`send_message` → SmsManager → `respond_message_status`). Note: the sent message is stored by the platform; RCS/chat is impossible.
- Read-state *from* phone (`NotificationCheckedMessage`) by watching `read` column changes (ContentObserver on `content://sms`).
- Deletions *from* phone (`noti_delete_update`) by diffing ids.
- `show_on_device_request` (open default SMS app on that thread).
- `noti_clear_update` (W→P) via `NotificationListenerService.cancelNotification` on the default SMS app's notification.

**Does not work without being default SMS app:** marking read in the provider (`NotificationUpdate*`), deleting (`DeletedMessageListInd`), storing watch-originated messages. Workarounds: for "mark read", dismiss the SMS app's notification or fire its "Mark as read" `Notification.Action` via NotificationListenerService (Google Messages exposes one; app-specific, UNVERIFIED). Delete: no workaround — ack and ignore (or advertise without `supportDeleteSync`).
**MMS**: content is readable (`content://mms`, `content://mms/part`) with READ_SMS, but MMS *download* (when `retrieving_noti`) and *sending* (`SmsManager.sendMultimediaMessage`) are only practical for the default app/with carrier config; skip MMS in v1 (do not advertise `supportMMS`).
Being default SMS app (Android 17 `RoleManager.ROLE_SMS`) would unlock everything but means replacing the user's SMS app — out of scope.

## 5. Minimum useful set

**What Watch Bridge implements** (`services/messages/MessagesCodec.java`, tests `MessagesTests`;
`WatchRouter.messages()`, `app/.../SmsBridge`): Samsung's behaviour on a non-Samsung phone
(`isSecDevice()==false`): `peer_attached` → `support_features` and `InitialSyncTimeInd`; sending
SMS from the watch (`send_message` → ack → `respond_message_status`), retry, and "show on
phone". It does not send `default_sms_application_response`. Incoming SMS reach the watch as phone
notifications.

**Message history on the watch** (`app/.../SmsHistory`, off by default; needs READ_SMS, which the
Google Play build leaves out of its manifest: Play allows it outside the default SMS app only with
an approved Permissions Declaration Form, under the exception "Connected device companion apps
that enable sending/receiving of SMS or calls", not filed yet; Samsung's watch plugins on Play
declare READ_SMS, RECEIVE_SMS and SEND_SMS): after the handshake (`messagesReady`), the phone
sends `AlertNotificationItemMessage` with the texts, received and sent, of the last 30 days (the
latest 300), or only those newer than the last id the watch acked; while connected, new texts 3 s
after the SMS store changes. Up to 50 texts and 32 KB per message (`MessagesCodec.split`). All go
with `acquainted:true`: the watch's msg-consumer-service (R850XXU1DWK2, the function logging
"isThreadMute:%d, _acquainted:%d, …, alertType:%d, isDBSyncDoneWaiting:%d") sets
`alertType = (acquainted || isDBSyncDoneWaiting) ? 3 : 1`, so they're stored without alerting;
the alert for a new text still comes from its notification. The watch skips a text it already
has ("Duplicate message!! itemId"). With READ_SMS granted, `respond_message_status` carries the
sent text's row id again, so the watch can match its own reply to the pushed sent text.
`InitialSyncTimeInd` is then no later than the start of the 30 days; turned on while the watch
is connected, the phone sends `InitialSyncTimeInd` again before the texts. On the real watch
(0.0.4) texts sent after a handshake with the later time were acked and dropped (FINDINGS §72);
the watch takes `InitialSyncTimeInd` outside the handshake too (0.0.6). Texts acked under the
old start are sent once more on the first attach after updating (`history_resent_with_start`).

Read and deleted (with message history on): the phone keeps the ids it sent and whether each was
read (`SmsHistory`, newest 600). After a change in the SMS store, and on connecting, a text the
watch has that is now read on the phone goes as `NotificationCheckedMessage` (with a `sendId` only
if the watch announced `supportReadAndDeleteAck`), one that is gone as `noti_delete_update`.
From the watch, `NotificationUpdateMessage` / `NotificationUpdatedListMessageRequest` (read) and
`DeletedMessageListInd` are acked when they carry a `sendId` and the watch announced
`supportReadAndDeleteAck`, as Samsung does. Only the default SMS app may write read status or
delete texts, so a text read on the watch is marked read by pressing "Mark as read" on the SMS
app's notification for that conversation (`SmsReadMarker`: matched by contact name or the last
8 digits of the number; the button by its semantic action, else its English title), and a text
deleted on the watch stays on the phone. `supportDeleteSync` is still not announced.

Limits (checked 2026-12-13):
* Samsung's phone sends nothing older than its `sms_date`: the time of the first attach after
  install, recorded with the latest SMS id (`initPrefMsgId`); a watch that was just set up gets
  "now" (`needResetAfterUpdateTime`, isInit). So Samsung never sent texts from before pairing.
  After a reset it sends at most the latest 300 since then (`sendMesssageAfterReset`:
  `int size = 300 > arrayList.size() ? arrayList.size() : 300`), and at most 300 per message
  (`SAEvent.SMS_MAX_SYNC_LIMIT`).
* The watch drops a text older than the `InitialSyncTimeInd` time ("This message is older than
  the first sync time. displayTime[…], firstSyncTime[…]").
* It also has an "x-days" guard: preference `msg_nms_x_days_range` in days, 7 days when unset
  ("This message is older than x-days range! guardTime"). It sits behind two mode checks and is
  next to `_deleteNmsOldMsg`/`_deleteCmcOldMsg`, so it most likely applies only to Samsung's
  cloud message modes (NMS/CMC), not to texts over Bluetooth. (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `msg-consumer-service`, `_isNmsSkipMsg` and `_isCmcSkipMsg`, VERIFIED in watch code: each returns "don't skip" unless the NMS or CMC mode is on, so the x-days guard does not apply to texts over Bluetooth. The first-sync-time check, `_isDemoSkipMsg`, always applies.)
* The watch's message store (Tizen msg-service, `libmsg_utils.so`) has per-folder count limits
  (`MsgStoCheckMsgCntFull`, "MESSAGE_COUNT_FULL") and per-conversation limits
  (`db/private/msg-service/general/sms_limit`, `mms_limit`). Their values are set on the watch at
  run time, not in the firmware image.

The plan below is the fuller Samsung-phone behaviour, kept for reference.

Implement (phone side):
1. Accept connection on 674; parse incoming JSON, dispatch by action (both top-level and nested, priority as §2.1).
2. `peer_attached` → reply `support_features` with `features:[]` (no MMS/group/delete) — or `["supportReadAndDeleteAck"]` only if we implement acks — then `InitialSyncTimeInd{time:<first-pair time>}`, then `default_sms_application_response{status:true, androidMessageDefault:false}`; then push current unread SMS (`AlertNotificationItemMessage`, `sync_reason:2`, `acquainted:true`, which stores without alerting (§2.2; Samsung's resync path uses `true`).
3. On new SMS: `AlertNotificationItemMessage{sync_reason:0, acquainted:false, notification_status:3, noti_enable:2, list:[{application:"sms", itemId, dateTime, contactName, textMessage, attachedNum:0, ddmType:-1, ddmStatus:-1, retrieving_noti:false, protocol:0, service_category:0, expires:0, folderType:1, read:false, mms_type:0, threadId, ThreadMute:false, dnStatus:0, isGroupChat:false, sticker:"", group_id:-1, hidden:false, action:"AlertNotificationItemList", slideList:[], phoneNumber:[{number, type:"number", action:"PhoneNumberList"}], attachmentList:[]}]}`. Retry until `notification_ack_status`.
   (Note the watch-side `fromJSON` mirror at `SAMessageNotiSyncModel.java:430-488` uses `getInt/getLong/getBoolean` — i.e. **required** — for `itemId,dateTime,attachedNum,ddmType,ddmStatus,retrieving_noti,protocol,service_category,expires,folderType,read,hidden,ThreadMute,dnStatus,group_id,phoneNumber,attachmentList`; if the Tizen side is equally strict, all must be present.)
4. `send_message` → `notification_ack_status{sendId}` → SmsManager → `respond_message_status{id:msgid, status:2|5, body, itemId, application:"sms", dateTime}`.
5. `notification_ack_status` from the watch → stop retries.
6. Read on phone → `NotificationCheckedMessage`; `NotificationUpdate*` from watch → dismiss phone notification (best effort).
7. `show_on_device_request` → open SMS app.
Everything else (MMS, RCS chat, CMAS/CB, DDM, group chat, multi-SIM, store, reset, MSSI) can be acked/ignored.

## 6. Samsung dependencies and UNKNOWNs

Samsung/server dependencies (flag):
- `isSecDevice()` — Samsung `CscFeature` framework class (`SRC/SAAccessoryConfig.java:372-376`); Samsung's own non-SEC behaviour is NOT a protocol requirement.
- Samsung Messages broadcasts (`com.samsung.accessory.intent.action.UPDATE_NOTIFICATION_ITEM_GEAR`, `com.samsung.sms.action.*`), Samsung RCS providers `content://im/*`, `content://mms-sms/im-info-by-thread/`, "Free message"/RCS via `SAEasySignUpManager`/`EasySignUpManager` (Samsung account / Samsung "Easy Sign-up" server, `SRC/SAAccessoryConfig.java:886-898`) — **server-backed, ignore**.
- Google Messages external API (`MessagingServiceClient`, privileged permission) — not available to us.
- Hostmanager AIDL (`IUHostManagerInterface`) for watch feature table — our app owns this role.
- No Samsung cloud dependency for plain SMS over BT. SCS (Samsung remote connection) paths are irrelevant.

UNKNOWNs (explicit):
1. Exact JSON the **watch** emits (key order, whether outer or nested `action` is last, whether `threadId` is included in `send_message`) — only the phone's parser is known. Needs a capture.
2. Watch behaviour for `default_sms_application_response.status=false` (still UNKNOWN; the watch parses `status` and `androidMessageDefault`, effect not traced; Watch Bridge does not send this message, §5). ~~When `support_features` lacks `supportMMS`~~: answered (§2.2): the watch then does not send MMS; the flags are only ever set, never cleared.
3. ~~Meaning of `acquainted` on the watch~~: answered (§2.2): `true` stores the message with alertType 3 (no alert, INFERRED) instead of 1. A message the watch already has (same item id, type and folder) is skipped as "Duplicate message!!" (`_processForOthers`); `sync_reason` is not used in that path.
4. `noti_enable` value semantics: watch side answered (§2.2); the phone-side value set is still not traced.
5. `send_retry_message.id` — which id space the watch uses.
6. `dbSync`/`dbReSync` exact selection logic (not decompiled) — e.g. whether unread-only on attach.
7. `FilePathReq`/`FilePathRsp` contents (`parseFilePathReq` not decompiled).
8. ~~`GlobalConstants.CONNECT_TYPE_BT_STRING`/`SCS_STRING` literal values~~: answered (§2.1): `"BT"` and `"SCS"`, from the watch's builder.
9. `ddmStatus` for ordinary SMS: −1 vs 0 (`JX_EV:552` vs `SRC/SASyncMsg.java:467`).
10. Whether the Tizen watch requires `Messaging/ProtocolVer` to be advertised via the hostmanager capability exchange before it uses this service.
