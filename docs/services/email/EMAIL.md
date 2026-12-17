# Email service (saemail): protocol spec

> **Not planned.** Mail apps' notifications already reach the watch through the
> notification service, with their actions. This service would only add the watch's
> Email app, fed from those same notifications (no other source on non-Samsung phones),
> and its own alert would duplicate theirs. A real inbox would need a mail client
> (IMAP or Gmail API) inside Watch Bridge. Kept as reference.

Profile `/system/emailnotification`, channel **100**, phone = **provider** (see
../SAP-REGISTRY.md: `| /system/emailnotification | email | provider | 100 | enable | low/low | 2 |`).
The phone side is `com.samsung.accessory.saproviders.saemail.backend.SAEmailProviderImpl`.

All of this was taken from jadx output. Nothing here has been checked on the wire yet.

Citation roots:
- `P/` = `scratchpad/re/plugin-src/sources/com/samsung/accessory/saproviders/saemail/` (normal jadx)
- `B/` = `scratchpad/re/email-bad/sources/.../saemail/backend/SAEmailProviderImpl.java`
  (`--show-bad-code` re-decompile; its line numbers differ from `P/`. jadx flagged these
  methods as "decompiled incorrectly", so the control flow there is approximate)
- `B2/` = `scratchpad/re/email-bad2/sources/.../saemail/backend/SAEmailDataEmail.java` (same kind of file)

(`scratchpad` = `$RE`)

---

## 0. TL;DR

- **Framing:** plain UTF-8 JSON on channel 100 with no header or prefix byte. It is sent with
  `secureSend`, and every message has a `"msgId"` string.
- **The phone pushes almost everything.** On a full-sync watch the phone asks
  `email-latest-timestamp-req`, the watch answers with its newest timestamp per account, and the
  phone pushes `email-received-ind` batches (at most 50 emails each), then `email-exist-state-ind`
  and `email-noti-ind`.
- **Reliability:** the phone resends a message until the watch returns `email-ack`
  (`{"msgId":"email-ack","seqId":N}`). The phone also acks most watch requests.
- **Data source:** the Samsung code reads only the **Samsung Email content provider**
  (`content://com.samsung.android.email.provider/...`) and Samsung Email's private broadcasts.
  A non-Samsung phone has neither. In practice the only data source is a
  `NotificationListenerService` on Gmail, Outlook and other mail apps, used to synthesise
  `email-account-info` and `email-received-ind`. Optionally the app could also run its own
  IMAP/Gmail-API client.
- Plain alerting for Gmail already works through the generic NotificationService
  (../notification/NOTIFICATION.md). This service only adds the watch's **Email app**
  (inbox list, body view, read/delete). It is **optional**.

---

## 1. Framing (VERIFIED in code)

Send path: every outgoing message is a JSON string written as raw bytes with `secureSend` on
channel 100:
```java
sANotiProviderConnection.secureSend(100, sendMessageStruct.mData.getBytes());   // P/backend/SAEmailProviderImpl.java:534
```
`mData` is `jsonSerializable.toJSON().toString()` (P/backend/SAEmailProviderImpl.java:2651, 3053).
There is no prefix or header byte, and `String.getBytes()` uses the platform default charset,
which is UTF-8 on Android.

Receive path: the bytes are turned straight into a string:
```java
public void onReceive(int i, byte[] bArr) { String str2 = new String(bArr); ...   // P/backend/SAEmailProviderImpl.java:2818-2820
```

**Type key.** `"msgId"` (P/datamodel/SAEmailJsonDataModel.java:9-10, `MSG_ID = "msgId"`,
`MSG_SEQID = "seqId"`). The phone does **not** parse `msgId` to dispatch. It matches substrings
of the whole JSON text, in a fixed order:
```java
if (str4.contains(SAEmailConst.EMAIL_LAUNCH_REQ)) { handleLaunchReq(str2); return; }   // P/backend/SAEmailProviderImpl.java:776
...  if (str4.contains("email-init-req")) { handleEmailInitReq(str2); return; }        // :808
```
The order is launch-req, policy-status-ind, update-ind, mail-state-ind, attachment-check-req,
attachment-download-req, inline-image-download-req, reply-req, init-req, moreover-req, send-req,
recipients-req, originalmsg-req, showondevice-ind, irm-req, multi-req, launch-composer-req,
latest-timestamp-res, fetch-mails-req, sync-off-res, sync-off-req (:776-884).

Acks are found the same way, before that dispatch:
`if (!messageStruct.mData.contains("email-ack")) {...} else {... checkForAckReceived(); }` (:502-516).

Messages are only processed when they arrive on channel 100:
`if (messageStruct.mChannelId == 100)` (:503).

**Our implementation (watch-to-phone direction):** parse `msgId` properly. Do not copy the
substring matching. In the Samsung code, an email body that contained the text "email-ack" would
be taken for an ack.

### Sequence numbers, acks and retry (VERIFIED)
- The phone keeps a global `mSeqId`, which starts at 1 (`mSeqId = 1;` :3553). `sendData()` puts the
  current value into the message and then calls `increaseSeqId()` (:3031-3045).
- `sendData` → `sendPendingData` stores the message in a retry queue and writes it once
  (:2644-2688). A retry alarm (`RETRY_ALGORITHM_PHONE_TO_GEAR`, 3 chances,
  P/backend/SAEmailRetryDataStructure.java:10-12) resends it after `waitTime = 40000` ms
  (`PMConstant.HTTP_PROTOCOL_TIMEOUT = 40000`). Each resend rewrites `seqId` to a **new**
  value (:2726-2731).
- When an `email-ack` arrives, the phone matches its `seqId` and removes the queued item
  (:2772-2807; the ack is parsed with `optInt("seqId", -1)`,
  P/datamodel/SAEmailJsonDM_DeviceToGear.java:563-567).
- The phone acks watch requests with `sendAckMessage`:
  `new EmailAckMessage(new JSONObject(str).getInt("seqId"))` → `{"msgId":"email-ack","seqId":<watch's seqId>}`
  (:3051-3059; constructor at P/datamodel/SAEmailJsonDM_DeviceToGear.java:548-551). The ack is
  written directly and is not queued.
- The phone **acks**: init-req, fetch-mails-req, policy-status-ind, mail-state-ind,
  attachment-check-req, attachment-download-req, inline-image-download-req, reply-req, send-req,
  recipients-req, originalmsg-req, irm-req and multi-req (:3189-3349, :859).
- The phone does **not ack**: launch-req, update-ind, moreover-req, latest-timestamp-res,
  sync-off-req, sync-off-res, showondevice-ind and launch-composer-req.
- `email-launch-rsp` and acks have **no** `seqId` and are never retried (:3174-3186).

**Our implementation:** send `email-ack` for every watch message that carries a `seqId`, which
is harmless. Expect the watch to ack our messages, and resend after about 40 s if it does not.
UNKNOWN: whether the watch acks only when the init reply said `ack-support:true`. The phone
echoes the watch's own flag back (see init below).

---

## 2. Messages

Types: `int` and `long` are JSON numbers, `bool` is a JSON boolean, `str` is a JSON string.
Direction: W→P is watch to phone, P→W is phone to watch.
Every P→W message built by `sendData` also has `"seqId": int`.

### 2.1 Session / setup

#### `email-init-req` (W→P)
The watch sends this when it connects (UNKNOWN whether every time). Parsed in
`parseInitMessage` (B/:1371-1440). Fields under `"param"`:

| field | type | meaning | cite |
|---|---|---|---|
| `ack-support` | bool | watch sends `email-ack` | B/:1386 `jSONObject.getBoolean("ack-support")` |
| `sync-off-support` | bool | watch supports per-account sync on/off | B/:1391 |
| `full-sync-support` | bool | **selects the protocol generation** (true = timestamp-driven "full sync"; false = legacy "S2" push) | B/:1396 |
| `device-name` | str | model, e.g. `SM-R765A`; used only for an AT&T block check (P/:3978-3980) | B/:1401 |
| `force-sync` | bool, optional (`has()`) | force sync even when the watch is not worn | B/:1409-1410 |
| `sync-off-account-id` | int[] | accounts the watch has turned off | B/:1411 |
| `support` | str | if it contains `"notiEnabled"`, the phone syncs even when phone notifications are off | B/:1418-1420 |
| `policySet` | object | watch's EAS policy capabilities (names in P/datamodel/SAEmailJsonDM_DeviceToGear.java:257-277) | B/:1423, P/:1318-1331 |

Plus top-level `seqId` (int), which the phone acks.

The JSON reads are `getX`, which throws if a key is missing. jadx could not rebuild the
try/catch structure (B/ warning at P/:1278-1279). Assume a missing key silently skips the rest of
the parsing, and **always expect all keys**.

Phone handling (`handleEmailInitReq`, P/:3256-3293): ack, clear the retry queue, parse, then
`sendInitResponse`, `sendInitAccount` (= `email-account-info`). If there is at least one
account: `initVIPListItem` (= `email-viplist-ind`), then
- full-sync: `requestLatestTimeStamp(-1, false, true)` (sent if `force-sync` or the watch is worn),
- legacy: `sendAlertedClearedDbItems`, plus `email-mail-state-ind` over BT, plus the Samsung
  "initial sync" broadcast.

#### `email-init-res` / (`email-init-req`) (P→W)
```java
sendData(new InitSyncMessage(isSupportFullSync() ? SAEmailConst.EMAIL_INIT_RES_FOR_SOLIS : "email-init-req", ...));  // P/:1917
```
`EMAIL_INIT_RES_FOR_SOLIS = "email-init-res"`. Note `EMAIL_INIT_RES = "email-init-req"`
(P/SAEmailConst.java:55-57). For a full-sync watch the reply's msgId is `email-init-res`; for a
legacy watch it is literally `email-init-req`.

```json
{"msgId":"email-init-res","seqId":1,
 "param":{"ack-support":true,"supportreply":true,
          "accountId":[ <AccountInfo>, ... ],
          "support":["...","notibadge"]}}
```
(P/datamodel/SAEmailJsonDM_GearAndDevice.java:800-806, 862-868)

- `ack-support` (bool): echoes the watch's flag (`sGearSupportList.isAckSupport`, P/:1913).
- `supportreply` (bool): `checkEmailVersion()`, which is true if the Samsung Email versionCode
  is above 4420000 (P/:1416-1425). Set it true only if we implement reply.
- `accountId` (array of AccountInfo, see 2.2).
- `support` (str[]): taken from the `support` meta-data of the Samsung Email APKs, split on `;`.
  `"notibadge"` is added when SDK ≥ 26 (P/:3401-3505). If there is nothing, the key is
  **omitted**, because the 3-arg constructor leaves `m_support` null
  (P/datamodel/SAEmailJsonDM_GearAndDevice.java:855-859) and `JSONObject.put(k, null)` removes
  the key. UNKNOWN: the other values Samsung Email advertises.
  Recommendation: send `["notibadge"]`.

#### `email-account-info` (P→W)
Sent after init and whenever the accounts change (P/:2586-2589, 3352-3366).
```json
{"msgId":"email-account-info","seqId":2,"accountId":[ <AccountInfo>, ... ]}
```
(P/datamodel/SAEmailJsonDM_DeviceToGear.java:81-92; the array key really is `"accountId"`)

#### `email-viplist-ind` (P→W)
```json
{"msgId":"email-viplist-ind","seqId":3,"vipList":[{"id":0}]}
```
VIP entry: `{id:int, accountAddress:str, displayName:str}`
(P/datamodel/SAEmailJsonDM_DeviceToGear.java:526-532).

When there are no VIPs the phone sends one entry `(0, null, null)` (P/:2611-2613). The null keys
are omitted, so the entry is `{"id":0}`. Recommendation: always send this empty form.

#### `email-policy-status-ind` (W→P)
`{msgId, seqId, param:{<policyName>:bool, ...}}`. The phone acks it and stores the values
(P/:3189-3200). The phone only uses `requireDeviceEncryption`: if the phone is encrypted by EAS
policy and the watch does not support encryption, bodies are blanked (P/:933-938).

#### `email-itpolicy-ind` (P→W, EAS only)
`{msgId, seqId, param:[{accountId:int, policySet:{...}, accountName:str}]}`
(P/datamodel/SAEmailJsonDM_GearAndDevice.java:1467-1478, 1538-1544).
Not needed for non-EAS accounts.

#### `eas-remote-wipe` (P→W, EAS only)
`{msgId:"eas-remote-wipe", seqId}` (P/datamodel/SAEmailJsonDM_DeviceToGear.java:24-29). Skip it.

#### `email-sync-off-req` / `email-sync-off-res` (both directions)
`{msgId, seqId, accountId:int}` (P/datamodel/SAEmailJsonDM_FullSync.java:459-465, 523-527).
- W→P req: the phone unchecks the account and answers with `email-sync-off-res` (P/:874-883).
- P→W req: sent when the user turns the account off on the phone (P/:1620). The watch answers
  with res, and the phone rebroadcasts it (P/:864-872).

#### `email-launch-req` (W→P) → `email-launch-rsp` (P→W)
- req: `{msgId, param:{application:str}}` (P/datamodel/SAEmailJsonDM_GearAndDevice.java:31-38, 67-69).
  If `application` is not empty, the phone opens **account setup**
  (`com.samsung.android.email.ui.CREATE_ACCOUNT...`, P/:3157-3173). This is what the watch sends
  when there are no accounts. UNKNOWN: whether it does this automatically.
- rsp: `{"msgId":"email-launch-rsp","result":"success"|"failure","reason":0}`, with no seqId
  (P/datamodel/SAEmailJsonDM_GearAndDevice.java:84-106, ResultCode strings at :128-129).

### 2.2 Shared objects

**AccountInfo** (P/datamodel/SAEmailJsonDM_DeviceToGear.java:217-229):

| field | type | source in Samsung code |
|---|---|---|
| `id` | int | Samsung Email account `_id` |
| `displayName` | str | account displayName |
| `accountName` | str | account email address (`accName(string)` with `emailAddress`, P/setting/SAEmailAccountInfoXml.java:299-313) |
| `policySet` | object, only for EAS accounts with a policy | P/:3384-3386 |
| `accountColor` | int | Samsung colour (default -1, Builder at DeviceToGear.java:138). UNKNOWN encoding, probably ARGB int |
| `isEASAccount` | bool | |

**EmailItem**, one entry of `list` (P/datamodel/SAEmailJsonDM_FullSync.java:85-133; values
filled in `sendOneAccountEmails`, B/:1007-1070, and `makeFinalDataSet`, P/:1045-1162):

| field | type | Samsung source / fixed value | from a notification? |
|---|---|---|---|
| `itemId` | int | message `_id` (B/:1025). The key for every later request (`originalMsgId`) | synthesise a stable int (e.g. a hash of sbn key + when), keep a map |
| `accountId` | int | `accountKey` | synthetic account id per (package, account) |
| `dateTime` | long ms | `timeStamp` (B/:1028) | `Notification.when` / `sbn.postTime` |
| `mainText` | str | **subject** (B/:1026; `"` → `\"`, P/backend/SAEmailDataEmail.java:788-790) | Gmail: `EXTRA_TEXT` (subject), assumed |
| `emailAddress` | str | raw **`fromList`** column (B/:1027). Format UNKNOWN; AOSP Email packs addresses as `addr\u0002name` joined by `\u0001`; lists are split on `\u0001` here (P/:1116) | `EXTRA_TITLE` (sender display name); no real address |
| `textMessage` | str | body preview + tag (see below) | `EXTRA_BIG_TEXT` minus subject + `<tag:thisisover-1>` |
| `toList`, `ccList` | str[] | split on `\u0001` (P/:1113-1131) | `[]` |
| `isMultipleRecipients` | bool | to+cc count > 1 (P/:1141-1144) | false |
| `attachedNum` | int | non-inline attachment count | 0 |
| `attachInfo` | `[{id:int, contentType:str, name:str, size:int}]` | P/datamodel/SAEmailJsonDM_FullSync.java:342-349 | `[]` |
| `ImageData` | `[{cid, contentType, name, size:int, data:base64}]` | inline images referenced by `cid:` (P/backend/SAEmailDataEmail.java:723-761, base64 NO_WRAP) | `[]` |
| `hasImage` | bool | HTML contains `<A` tags/images (P/:1072) | false |
| `isRead` | bool | `flagRead==1` | false |
| `isFavorite` | int | `flagFavorite` (or `flagStatus` for IT-policy/EAS: 0 none, 1 complete, 2 flagged) | 0 |
| `irm` | int | `IRMLicenseFlag`; -1 means no IRM (state bit 32 is set when != -1, B2-equivalent P/backend/SAEmailDataEmail.java:482-487) | -1 |
| `isSMS` | bool | `(messageType & 256)==256` | false |
| `phoneNumber` | `[{number:"",type:""}]` | always this one dummy entry (P/backend/SAEmailDataEmail.java:712-720, called with -1) | same |
| `photo` | str | `""` (P/:1134) | `""` |
| `deviceLaunch` | str | `"com.android.email"` (P/:1135) | same |
| `accessoryLaunch` | str | `""` | same |
| `typeDistinguish` | bool | `false` (P/:1139) | false |
| `contactName` | str | `""` (P/:1147) | `""` (or sender name? UNKNOWN whether the watch shows it) |
| `isEASAccount`, `isITPolicyAccount` | bool | account info | false |
| `accountName` | str | account email address | `EXTRA_SUB_TEXT` (Gmail puts the account address there, assumed) |
| `displayName` | str | account display name | app label |
| `alertType` | int | `(ringtoneUri!=null ? 2 : 0) \| ((flags & 2)!=0 ? 1 : 0)`, so 0 = silent, 1 = vibrate, 2 = sound, 3 = both (B2/:695-699; Android O+ reads it from notification CHANNEL_INFO instead) | 3 or 1 |
| `application`, `notificationId`, `url` | | **never set**, so `put(k,null)` omits them (P/datamodel/SAEmailJsonDM_FullSync.java:87-89,100) | omit |

**Body tags in `textMessage`** (P/:1059-1111; `isMaxMsgLength` is `length >= 498`,
P/backend/SAEmailDataEmail.java:708-710):
- If the body (HTML converted to text) is 498 characters or longer, the first 500 characters are
  sent plus `<tag:thisisover500>`, meaning "more available, fetch with moreover-req".
- If the body is shorter, it is sent with `<tag:thisisover-1>` appended, meaning "complete".
- If the body is empty and the account `emailSize != 0`, the field is just `<tag:thisisover0>`
  (body not downloaded). Otherwise it is `<tag:thisisover-1>`.
- If the body is hidden by an encryption policy, the field is `""`.

**EmailState** (P/datamodel/SAEmailJsonDM_FullSync.java:618-623): `{itemId:int, state:int}`.
`state` is a bitmask computed in `handleEmailState`
(P/backend/SAEmailDataEmail.java:434-487, bad code; constants at P/SAEmailConst.java):
`UNREAD=1` or `READ=2`, then `NORMAL=4` / `FLAG(STAR)=8` / `COMPLETE=16` (EAS flagStatus 0/2/1;
non-EAS flagFavorite 0/1 maps to 4/8), and `IRM=32` when the IRM flag is not -1.

### 2.3 Email sync (full-sync watches)

#### `email-latest-timestamp-req` (P→W)
```json
{"msgId":"email-latest-timestamp-req","seqId":5,"accountId":-1,"isScreenOff":false,"isInitialSync":true}
```
(P/datamodel/SAEmailJsonDM_FullSync.java:459-465, 497-510)

`accountId` -1 means all accounts. The phone sends this:
- after init (`(-1,false,true)`, P/:3281),
- on each new-mail broadcast (`(accountId,false,false)`, P/:1719),
- on screen-off (`(-1,true,false)`, P/:1541),
- when the watch is put on with mail pending (P/:1491),
- when an account is turned on (P/:3527).

#### `email-latest-timestamp-res` (W→P, not acked)
```json
{"msgId":"email-latest-timestamp-res","accounts":[{"id":1,"timestamp":1700000000000}],"isScreenOff":false,"isInitialSync":true}
```
Read with `getJSONArray("accounts")`, `getInt("id")`, `getLong("timestamp")`,
`getBoolean("isScreenOff")` and `getBoolean("isInitialSync")` (P/:844-857, 969-984).
`timestamp` = newest email the watch holds for that account, or 0 if it has none (assumed from
`== 0` → initial sync, P/:1189).

Phone logic (`sendMailsAndStatesToGear`, P/:1180-1212): if this is an initial sync, or any
timestamp is 0, or `isScreenOff` is false (`z3 = !z`), it calls `send3Messages`:
1. `email-received-ind` for every **inbox** message with `timestamp > max(watchTs, now-31d)`,
   newest first (`"timestamp DESC"`), in **batches of 50**
   (`if (arrayList.size() == 50) {... sendEmailData ...}`, B/:1041; selection
   `"accountKey=? AND timestamp>? AND <inbox & loaded>"`, P/SAEmailConfig.java:53;
   P/backend/SAEmailUtils.java:124-138).
2. `email-exist-state-ind` per account, with the states of messages in
   `[now-31d, watchTs]` (P/:1164-1178, 1214-1227; P/backend/SAEmailUtils.java:40-45). This
   re-syncs read/flag/delete states of emails the watch already has. A message missing from the
   list presumably means it was deleted. UNKNOWN: whether that is how the watch interprets it.
3. `email-noti-ind`, if any email was sent in step 1.

When the screen is on, only states are sent, and only if state sync is pending.

**There is no paging or count from the watch.** The phone decides the window (31 days) and the
batch size (50). The watch's only control is its timestamps.

#### `email-received-ind` (P→W) and `email-fetch-mails-res` (P→W)
Both have the same shape, `EmailReceivedIndAndFetchedMailsResMessage`
(P/datamodel/SAEmailJsonDM_FullSync.java:391-403):
```json
{"msgId":"email-received-ind","seqId":6,"list":[ <EmailItem>, ... ],"notiEnabled":true}
```
`notiEnabled` = `isEmailNotiEnabled()`, which is true when HostManager reports devices for the
"email" notification setting (P/:3016-3021, P/:2879-2943). Send `true`.

#### `email-exist-state-ind` (P→W)
```json
{"msgId":"email-exist-state-ind","seqId":7,"accountId":1,"timestamp":<watchTs>,"items":[{"itemId":42,"state":6}]}
```
(P/datamodel/SAEmailJsonDM_FullSync.java:548-561; `timestamp` is the watch's own latest
timestamp, P/:1223)

#### `email-noti-ind` (P→W)
```json
{"msgId":"email-noti-ind","seqId":8,"notifiedMessageIds":[42,43],"doAlert":true}
```
(P/datamodel/SAEmailJsonDM_FullSync.java:646-658)

- `notifiedMessageIds`: the itemIds that currently have a **phone notification showing**
  (P/:1244-1248). It is resent whenever a phone notification is cleared (`CHECK_NOTIFICATION_ITEM`
  → `sendAllNotisToGear`, P/:457-466). This is the "which emails are new/alerting" list. An id
  that disappears means its notification was dismissed.
- `doAlert`: false if the phone screen is on and "show while using phone" is off (P/:1249-1254).
- The watch probably alerts (vibrates) for new ids when `doAlert` is true. UNKNOWN; this needs a
  wire test.

#### `email-fetch-mails-req` (W→P, acked)
`{msgId, seqId, accountId:int, param:{itemId:int[]}}` (P/:948-967). The phone answers with
`email-fetch-mails-res` (same items format) followed by `email-noti-ind` (P/:858-862).

#### `email-moreover-req` (W→P, not acked), the rest of a body
Request `param`: `original-msg-id` (long), `account-id` (**str**), `last-index` (int),
`start-index` (int), `imageCids` (str[], images the watch already has) (B/:1949-1957).

The reply's msgId is **also `email-moreover-req`** (`m_msgId = EMAIL_MOREOVER_REQ`,
P/datamodel/SAEmailJsonDM_GearAndDevice.java:889):
```json
{"msgId":"email-moreover-req","seqId":9,"param":{"account-id":"1","more-message":"...<tag:thisisover-1>","original-msg-id":42,"ImageData":[...]}}
```
(`ImageData` is only present if it is non-empty, GearAndDevice.java:958-973.)

`more-message` = body characters `[start-index, min(last-index,len))` +
`"<tag:thisisover" + (last-index, or -1 if the body ended) + ">"` (B/:2079-2101). On a read
error it is `<tag:thisisover-2>`.

Our phone must not route its own outgoing `email-moreover-req` back into the request handler.
(This only matters if we loop messages back.)

### 2.4 Watch actions → phone

| msgId (W→P) | payload | Samsung phone action | our action (notification-based) |
|---|---|---|---|
| `email-mail-state-ind` (acked) | `{seqId, param:{readItems|unreadItems|flagItems|unflagItems|completeItems|deleteItems:{itemId:[..]}, irmRemovedItems?}}` (P/datamodel/SAEmailJsonDM_Support_S2.java:164-237) | broadcast `...READ/UNREAD/FAVORITE/DELETE_EMAIL_ITEM_FROM_OHTER_DEVICE` with `MESSAGE_ITEM_ID` long[] and `FAVORITE_STATUS` 0/2/1 (P/:2478-2584) | read/delete: `cancelNotification(key)`, or fire a matching notification action ("Mark as read"/"Delete"/"Archive") if the app has one |
| `email-showondevice-ind` | `{param:{originalMsgId:long}}` | open the message in Samsung Email `MessageListXL` with `MESSAGE_ID` (P/:1924-1958) | send the notification's `contentIntent` |
| `email-update-ind` | `{param:{application:str, itemId:int[], notificationId:int}}` (P/datamodel/SAEmailJsonDM_GearToDevice.java:15-98) | if `application=="email"`: reset the new-message count, broadcast `UPDATE_NOTIFICATION_ITEM` (watch read or cleared it, so clear the phone notification) (B/:2379-2440) | `cancelNotification` |
| `email-reply-req` (acked) | **UNKNOWN schema.** The whole JSON is forwarded opaquely as intent extra `"data"` to Samsung Email (`...REPLY_BACKGROUND`), with `"signature"` added (P/:3238-3254). Only `msgId` and `seqId` are visible (P/:2850-2861) | Samsung Email sends the reply; `REPLY_BACKGROUND_SENT` → `email-reply-res` | `RemoteInput` reply action on the notification, if one exists (field names UNKNOWN; capture from the watch) |
| `email-send-req` (acked) | **UNKNOWN schema**, forwarded the same way (P/:3313-3329) | compose + send → `email-send-res` | not feasible without an SMTP/Gmail API client |
| `email-launch-composer-req` | `{param:{toList:str[]}}` | open the composer with `EXTRA_EMAIL` (P/:1333-1366) | `ACTION_SENDTO mailto:` |
| `email-recipients-req` (acked) | `{param:{originalMsgId}}` | → `email-recipients-res` | answer with empty arrays |
| `email-originalmsg-req` (acked) | `{param:{originalMsgId}}` | → `email-originalmsg-res` | `isDeleted = !notificationStillPosted` (best effort) |
| `email-irm-req` / `email-multi-req` (acked) | `{param:{originalMsgId}}` | → `email-irm-res` / `email-multi-res` | irm -1 |
| `email-attachment-check-req` / `-download-req` / `email-inline-image-download-req` (acked) | see 2.5 | | answer `result:false` |
| `email-policy-status-ind`, `email-sync-off-req/res`, `email-launch-req`, `email-fetch-mails-req`, `email-moreover-req` | above | | |

**Bug to know about in `getStateName`** (P/:2506-2526). The phone picks the first key that
`contains()` matches in the whole `param` text, testing `"readItems"` first.
`"unreadItems"` contains the text `"readItems"`, so an unread-only message resolves to
`readItems`, and the following `getJSONObject("readItems")` throws. If the watch sends all seven
keys (as the `StateSyncMessageParam` serializer does), only `readItems` is ever applied. Only
**one** state category is handled per message.

Our implementation: iterate over all the keys. UNKNOWN: which keys the watch actually sends.

Response payloads (all `{msgId, seqId, param:{...}}`):
- `email-reply-res`: `{account_address:str, original_msg_id:long}`
  (P/datamodel/SAEmailJsonDM_GearAndDevice.java:765-770; filled from the `account-id` and
  `originalMsgId`/`original-msg-id` intent extras, P/:2056-2074)
- `email-send-res`: `{action:str, result:bool, accountAddress:str, originalMsgId:long}` (:1083-1090)
- `email-recipients-res`: `{originalMsgId:long, toList:str[], ccList:str[]}` (:1180-1186; B/:2213-2275)
- `email-originalmsg-res`: `{originalMsgId:long, isDeleted:bool}` (:1266-1271; isDeleted = row not found, P/:1995-2009)
- `email-irm-res`: `{originalMsgId:long, irm:int}` (:1348-1353)
- `email-multi-res`: `{originalMsgId:long, isDeleted:bool, irm:int}` (:1433-1439)

### 2.5 Attachments and inline images

- `email-attachment-check-req` `{param:{attachmentId:long, originalMsgId:long}}` →
  `email-attachment-check-res` `{param:{attachmentId, originalMsgId, result:bool}}`.
  `result` = the attachment's `contentUri` is non-null, meaning it is downloaded on the phone
  (P/:2289-2401, GearAndDevice.java:288-294).
- `email-attachment-download-req` `{param:{attachmentId, originalMsgId}}` (B/:2650-2780):
  - It reads `AttachmentsEnabled`/`MaxAttachmentSize` from the EAS policy table.
    jadx bad code shows `if (z) sendAttachmentRes(..., false)` where `z = AttachmentsEnabled`.
    This is almost certainly inverted by the decompiler (UNKNOWN as written).
  - If the file is local, the phone copies it to `filesDir/SAEmailProviders/FileTransfer/<msgId>/`,
    resizing images to 720 px or less, and sends it with **SAFT**
    (`SAFileTransfer.send(peer, path)`, P/SAEmailFTService.java:232-243, 245-260). Over 1 MiB it
    tries Wi-Fi Direct first (P/SAEmailFTService.java:174-181).
  - It then sends `email-attachment-download-res`
    `{param:{attachmentId, originalMsgId, devicePath:<phone-side path of the file>, result:true, AttachmentsEnabled:bool, MaxAttachmentSize:int}}`
    (P/SAEmailFTService.java:185-193; GearAndDevice.java:460-486).
  - If the file is not local, the phone asks Samsung Email to download it
    (`DOWNLOAD_ATTACHMENT_FROM_OTHER_DEVICE`) and continues on `NOTIFY_DOWNLOAD_ATTACHMENT_SUCCESS`.
    On failure (3 s timer) it sends `result:false, devicePath:""` (P/:1578-1606).
  - UNKNOWN: how the watch pairs `devicePath` with the SAFT transfer (probably by file name).
- `email-inline-image-download-req` `{param:{originalMsgId:long, imageCids:str[]}}` (GearAndDevice.java:557-576) →
  `email-inline-image-download-res` `{param:{originalMsgId, result:true, ImageData:[{cid,contentType,name,size,data(base64)}]}}`.
  When there are no images it sends a single all-empty entry (P/:2442-2476).

For a notification-based phone, answer every attachment request with `result:false` and set
`attachedNum:0` so the watch never asks.

### 2.6 Legacy ("S2", `full-sync-support:false`) only

- `email-received-ind`, pushed directly per new-mail broadcast (P/:1720-1724, 900-912).
- `email-checked-ind` P→W `{msgId, seqId, param:{application, itemId:[0], notificationId:int, deleteitem:bool, islaunched:bool}}`
  (P/datamodel/SAEmailJsonDM_Support_S2.java:24-30, 83-95; P/:3681-3702).
- `email-mail-state-ind` P→W with all seven `{itemId:[...]}` lists (B/:4061+, Support_S2.java:194-204).

The Watch3 is a Tizen "Solis-generation" device and will very likely send `full-sync-support:true`,
but this is UNKNOWN until we see an init-req on the wire. Implement full-sync first.

---

## 3. Flows

### 3.1 Connect / initial sync (full-sync)
```
W→P email-init-req {seqId:s, param:{ack-support, sync-off-support, full-sync-support:true, device-name, sync-off-account-id, support, policySet}}
P→W email-ack {seqId:s}
P→W email-init-res {param:{ack-support, supportreply, accountId:[AccountInfo], support}}
P→W email-account-info {accountId:[AccountInfo]}
P→W email-viplist-ind {vipList:[{id:0}]}
P→W email-latest-timestamp-req {accountId:-1, isScreenOff:false, isInitialSync:true}
W→P email-latest-timestamp-res {accounts:[{id, timestamp}], isScreenOff, isInitialSync}
P→W email-received-ind {list:[≤50 EmailItem], notiEnabled:true}   (repeat per 50)
P→W email-exist-state-ind {accountId, timestamp, items:[{itemId,state}]}   (per account)
P→W email-noti-ind {notifiedMessageIds:[...], doAlert}
W→P email-ack {seqId:...}   (for each P→W message, if ack-support)
```
P/:3256-3293, 844-857, 1180-1212.

Who connects: the phone is the SAP provider, so normally the watch connects. Samsung also calls
`findPeerAgents()`/`requestServiceConnection` from the phone side when it has something to send
(P/:618-686).

Prerequisite in Samsung code: at least one account. With zero accounts the init still answers,
but no sync follows (P/:3277). `DEVICEINFO_CONNECTED` connects only if accounts exist (P/:1474-1478).

### 3.2 New email
In Samsung code: Samsung Email broadcasts `com.samsung.accessory.intent.action.ALERT_NOTIFICATION_ITEM`
with `NOTIFICATION_PACKAGE_NAME`, `NOTIFICATION_ID` (= `0x40000000 + accountId`) and
`NOTIFICATION_ITEM_ID` (int[] of message ids) (P/:1513-1524, 1688-1725). The phone then sends
`email-latest-timestamp-req(accountId)`, and the 3.1 tail follows.

Delivery is deferred while the phone screen is on, unless the HostManager setting allows it
(P/:1656-1685); it is then flushed on `SCREEN_OFF`.

Our version: on `onNotificationPosted` from a mail app, store the item and send
`email-latest-timestamp-req{accountId}` (protocol-faithful). Or simply push `email-received-ind`
plus `email-noti-ind` directly. UNKNOWN: whether the watch accepts an unsolicited
received-ind in full-sync mode. Legacy watches clearly get it unsolicited, so it is probably fine.

### 3.3 Phone notification dismissed
Samsung: `CHECK_NOTIFICATION_ITEM` → `email-noti-ind` without that id (P/:1526-1528, 452-466).
Ours: `onNotificationRemoved` → resend `email-noti-ind`, and optionally
`email-exist-state-ind` with READ.

### 3.4 Watch actions
See the table in 2.4. Open on phone = `email-showondevice-ind`. Read/delete/flag =
`email-mail-state-ind`. Dismissed on watch = `email-update-ind`. Reply = `email-reply-req`
(schema UNKNOWN). More body = `email-moreover-req`.

---

## 4. Phone data sources and the third-party replacement

Every source the Samsung code reads is Samsung-only:
- Content provider `content://com.samsung.android.email.provider/{account,message,body,attachment,mailbox,policies,viplist}`,
  or legacy `content://com.android.email.provider` (P/SAEmailConfig.java:36-39, 133-164). Access
  needs `com.samsung.android.email.permission.ACCESS_PROVIDER` (P/SAEmailConfig.java:27); the
  receivers are registered with that permission (P/:285).
- Samsung Email private broadcasts: `ALERT_NOTIFICATION_ITEM`, `CHECK_NOTIFICATION_ITEM`,
  `*_BACKGROUND_SENT`, `NOTIFY_DOWNLOAD_ATTACHMENT_*`, `ACCESSORY_REMOTE_WIPE`,
  `ACCOUNT_SYNC_ON_OFF_CHANGED` (P/:271-286).
- `content://com.samsung.android.email.notification.provider` (notification channel info, B2)
  and `content://com.samsung.android.email.notifier/account/{insert,delete}` observers (P/:331-341).
- HostManager AIDL for "email notifications enabled" / "show while using phone" / "only when
  wearing" (P/:2879-3014).
- The whole provider refuses to start on non-Samsung phones:
  `if (!SAEmailNotiLogs.DEBUG) { Log.i(TAG, "This is not SAMSUNG device. Disable email provider."); return; }`
  (P/:255-258; `DEBUG = SAEmailConfig.isSamsungDevice`, P/backend/SAEmailNotiLogs.java:23;
  check by `MANUFACTURER`, P/SAEmailConfig.java:177-182).

**A non-Samsung third-party app cannot use any of this.** Samsung Email and its provider are
absent, and the permission is Samsung's. There is no generic Android email content provider.
Realistic options:

1. **Mirror notifications (recommended).** Use a `NotificationListenerService` filtered to mail
   packages (`com.google.android.gm`, `com.microsoft.office.outlook`, `ch.protonmail.android`,
   `com.fsck.k9` / Thunderbird, ...). Synthesise one "account" per (package, `EXTRA_SUB_TEXT`
   account) and one EmailItem per notification. Fields to fill are in the EmailItem table (§2.2).
   Typical Gmail mapping (assumed, not verified here): `EXTRA_TITLE` = sender name,
   `EXTRA_TEXT` = subject, `EXTRA_BIG_TEXT` = subject + snippet, `EXTRA_SUB_TEXT` = account
   address. Gmail groups several mails into an InboxStyle summary (`EXTRA_TEXT_LINES`); split it
   or ignore the summary. This gives subject, sender, time and preview only: no full body, no
   recipients, no attachments, no history before the app was installed.
   Actions map to `cancelNotification`, `contentIntent` and notification `Action`s
   (Gmail: Archive/Delete/Reply, assumed).
2. **Own mail client (IMAP or Gmail API with OAuth).** Gives real bodies, ids, read state and
   recipients, which fits this protocol well. It is a large amount of work and needs user
   credentials. Out of scope unless asked.
3. **Skip the service.** Gmail alerts already reach the watch through the generic
   NotificationService. UNKNOWN: whether the watch's Email app or the notification panel
   dedupes when both exist. Test before enabling both for the same package.

---

## 5. Minimum useful implementation

To make the watch's Email app show recent mail from notification mirroring:

1. **Recv `email-init-req`** → send `email-ack`, `email-init-res` (msgId exactly `email-init-res`
   if `full-sync-support`, else `email-init-req`), `email-account-info`, and `email-viplist-ind`
   with `[{id:0}]`.
2. **Send `email-latest-timestamp-req`**, receive `email-latest-timestamp-res`, then send
   `email-received-ind` (items newer than the watch's timestamp, ≤50 per message),
   `email-exist-state-ind`, and `email-noti-ind`.
3. **On a new notification:** send `email-latest-timestamp-req{accountId}` (or a direct
   `email-received-ind`) and `email-noti-ind`.
4. **Handle `email-ack`.** Keep a retry queue, or initially just fire-and-forget.
5. **Ack and handle** `email-mail-state-ind` (read/delete → cancel the notification),
   `email-update-ind`, and `email-showondevice-ind` (→ `contentIntent`).
6. **Stub replies** so the watch UI doesn't hang:
   - `email-moreover-req` → reply with the stored text + `<tag:thisisover-1>`
   - `email-originalmsg-req` → `isDeleted`
   - `email-recipients-req` → `[]`
   - `email-multi-req` / `email-irm-req` → `irm:-1`
   - attachment requests → `result:false`
   - `email-launch-req` → `email-launch-rsp` `"failure"`
7. Send `supportreply:false` until reply is mapped. `email-send-req` and composer are unsupported.

Everything else (EAS IT policy, remote wipe, VIP, sync on/off, legacy S2 messages, SAFT
attachments) can be skipped.

---

## 6. Samsung server/account dependencies and UNKNOWNs

**Samsung dependencies.** There is no Samsung *server* in this service: it is all local IPC.
The dependencies are all Samsung *on-device* components: Samsung Email app/provider, the
HostManager settings AIDL and the Samsung Accessory SDK. EAS policy and remote-wipe come from
Exchange servers through Samsung Email. None of them blocks a replacement, because we simply
don't need them.

**UNKNOWN (needs a wire capture or the watch-side Tizen app):**
(2026-12-14: Watch Bridge does not implement this service, so these were not looked into in the
Watch3 firmware; they matter only if it is implemented.)
1. The actual init-req the Watch3 sends: `full-sync-support` value, `support` string, `policySet` contents.
2. Whether the watch acks only when `ack-support` was echoed true; how long it waits for init-res.
3. The format the watch expects in `emailAddress` (raw `fromList`, probably `addr\u0002name`), and
   whether a display-name-only value renders.
4. The `email-reply-req` / `email-send-req` payload schema. Samsung Email parses it, not this plugin.
5. Which `email-mail-state-ind` keys the watch sends. The phone's `getStateName` has the
   `unreadItems` / `readItems` substring bug.
6. Whether the watch accepts unsolicited `email-received-ind` in full-sync mode; how it uses
   `notifiedMessageIds` and `doAlert` (alert vs badge); whether a missing id in
   `email-exist-state-ind` means "deleted".
7. `accountColor` encoding; other `support` tokens besides `notibadge`.
8. How the watch matches `devicePath` in attachment-download-res to the SAFT transfer.
9. The direction of the `AttachmentsEnabled` check in `sendAttachmentDownloadReq` (jadx bad code, B/:2686).
10. Whether the watch dedupes this service's alerts against generic NotificationService alerts
    for the same mail app.
11. `parseInitMessage` exception granularity (bad code): which init keys are truly optional.
