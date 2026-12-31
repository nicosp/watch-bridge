# Contacts service (`/system/b2contacts`) — protocol spec

Reverse-engineered from the Watch3 plugin package
`com.samsung.accessory.goproviders.sacontact` (jadx output). The implementation class
named in the decoded service XML (`res/XpG.xml`, `b2_contacts_provider`) is
`com.samsung.accessory.goproviders.sacontact.SAContactB2ContactProviderImpl`.
The phone is the **PROVIDER** on channel **109** (`CHANNEL_ID = 109`, Impl:79).
This one service carries **contacts, "my profile", call logs and (Samsung phones
only) emergency contacts**. Transport, SAP encryption, fragmentation and
compression below the socket are handled by lower layers (see ../../sap,
../SAP-REGISTRY.md).

Paths are relative to `plugin-src/sources/com/samsung/accessory/goproviders/sacontact/`
unless they say otherwise. Line numbers are jadx file lines.

* `Impl` = `SAContactB2ContactProviderImpl.java` (default jadx output).
* `Impl†` = the same class re-decompiled with `--show-bad-code`, at
  `scratchpad/rd-con1/sources/com/samsung/accessory/goproviders/sacontact/SAContactB2ContactProviderImpl.java`.
  The main receive dispatcher `onDataAvailableonChannel` (2757 instructions) only
  exists there (Impl†:457-1092). Also `startMoveContacts` (Impl†:2443-2882) and
  `startAddContacts` (Impl†:2883-3082).
* `MP†` = `backend/SAContactB2ModelProvider` re-decompiled
  (`scratchpad/rd-con-backend_SAContactB2ModelProvider/...`).
* `DR†` = `datamodel/SAContactB2DataRowModel` re-decompiled
  (`scratchpad/rd-con-datamodel_SAContactB2DataRowModel/...`).
* `CG†` = `backend/SAContactB2ChangeTypeDataGenerator` re-decompiled
  (`scratchpad/rd-con-backend_SAContactB2ChangeTypeDataGenerator/...`).

`scratchpad` = `$RE`
(temporary; re-create with the jadx command in the task notes if it is gone).

Confidence tags: **VERIFIED** = read directly from code. **INFERRED** = reasoned
from code, not seen on the wire. **UNKNOWN** = not determinable from phone code
(usually decided by the watch-side consumer).

**Big picture: this service is unlike calendar/alarm.** Bulk data (contacts,
profile, photos, call logs) does **not** go over the 109 socket. It goes as
**files over SAFT** (`SAFileTransfer`, see ../filetransfer/Saft.java, SAFT-WIRE.md), and the
files are **AES-encrypted with a key the phone sends at connect time** and usually
**zipped**. The 109 socket carries a mix of JSON control messages and **bare
strings** (no JSON) such as `Request_Initial_Sync_Contact`.

---

## 1. Framing

### 1.1 Socket payloads (VERIFIED)

* **Incoming:** `String str = new String(bArr, "UTF8"); ... onDataAvailableonChannel(str, (long) i, this.mConnectionId);`
  (Impl:867-869). The channel number is not checked.
* **Outgoing (normal):** `this.mConnectionsMap.get(...).send(109, str.getBytes(UTF8));`
  (`onSendMessage`, Impl:993). `str` is sent **as-is**. Sometimes it is a JSON object,
  sometimes a bare token such as `"Response_Initial_Sync_Contact"` (Impl†:592).
* **Outgoing (secure):** `secureSend(109, ...)` is used in three places only:
  1. the encryption key (`sendKey`, Impl:2222),
  2. `contacts-myprofilechanged-ind` (MP†:684-688 → `onSecureSendMessage`, Impl:1015),
  3. `contacts-getbuddy-rsp` (Impl:1659).
* **There is no header byte and no length prefix** at this layer.
* **Dispatch is substring matching on the raw string**, in a fixed order
  (`if (str.contains("favorites-fetch-req")) ... if (str.contains("contacts-fetch-req")) ...`,
  Impl†:475-1091). The first match wins. The order is given in §2. Our
  implementation should parse the message properly, but it must also accept the
  bare-string forms.
* **Message IDs**: JSON messages use the `"msgId"` key (`STRING_MSGID = "msgId"`,
  utils/SAContactB2Constants.java:152). Most also carry `"requestId"`, which the phone
  echoes back. Legacy and sync tokens (`Request_*`, `Response_*`, `Initial_Sync_Logs`,
  `Indicator_*`) are bare strings. `Request_get_log_records_for_ids` carries a
  `:`-separated argument (Impl†:647).

### 1.2 Per-message "encryption/compression" switch (VERIFIED code, INFERRED effect)

Every received message re-evaluates two global flags (Impl†:468-474):

```java
if (str.contains(SAContactSecurityManager.CRYPT) || str.contains("msgId")) {   // CRYPT = "crypt"
    SAContactSecurityManager.isComPressionRequired = true;
    SAContactSecurityManager.isEncryptionSupported = true;
} else { ...both = false; }
```

All files built after that message use these flags. So any JSON message (it contains
`msgId`), or any bare token containing `crypt`, switches on **encrypted + zipped**
files. A bare token such as `Request_Initial_Sync_Contact` switches them **off**,
unless the watch appends something like `crypt` to it (**UNKNOWN**: whether it does).
(Answered for the Watch3 from Watch Bridge reports of 2026-12-13/14: the real watch's messages on
this service are all JSON with a `msgId`, first `contacts-getfeature-req`, then `contacts-getphoto-req`;
no bare `Request_*` token was seen. So the encrypted + zipped mode applies, and the contacts and
call-history files sent that way were listed on the watch, FINDINGS §71.)
**Our implementation must copy this rule exactly**, because the watch decides how
to decode a file only from what it sent last (INFERRED).

### 1.3 Encryption key message (VERIFIED, Impl:2217-2228; sdk/SAContactSecurityManager.java)

This message is sent immediately after every successful service connection
(`sendKey()` at the end of `onServiceConnectionResponse`, Impl:698). It is sent
again when the watch asks with `Request_Encryption_Key` (Impl†:754-757).

```
secureSend(109,  ASCII "key :"  ||  32 raw AES key bytes)
```

`STRING_KEY = "key :"` (5 bytes, note the space before the colon, SecurityManager:26).
`KeyGenerator.getInstance("AES"); keyGenerator.init(256);` (SecurityManager:41-42).
The key is persisted in the app-private `key.txt` (SecurityManager:25,67-101). It is
regenerated when a **different watch BT address** connects (`generateEncryptedKey()`,
Impl:657/675). The same watch reuses it (`readEncryptedKey()`, Impl:659/677). The
payload is binary, not UTF-8 text.

**On a Galaxy Watch3 (R850XXU1DWK2), tested 2026-12-11:**

* The watch's contacts app (`w-contacts2-consumer`) takes the key when the message contains
  `key :` anywhere (`std::string::find`), keeps the 32 bytes after it, and logs
  `crypt key received`. It sends no reply to the key, and this firmware never asks for it
  (the string `Request_Encryption_Key` is not in the binary).
* **A key sent within about a second of the watch starting its contacts app is lost.** The
  watch's security library fails to decrypt it (its WSM log dumps its command history). The
  app gets an empty message (`message: `, "invalid message's come!"), so it has no key, and
  every file after that fails with `decryptData() failed`. It happened both when the watch
  opened the connection and when the phone did, with and without a file transfer running.
  A 200 ms delay before the key didn't help. The same key sent again a few seconds later
  was read.
* **The acknowledgement is the watch's next requests.** Once it has the key, the watch
  sends `contacts-getfeature-req` and `Request_Resume_Sync_Contact` (or
  `Request_Initial_Sync_Contact`), within about 0.5 s. After the failed key it sends
  nothing.
* Samsung's phone sends files only on an open connection ("Connection does not exist"
  otherwise, Impl:749/1111). With none open it connects first (`findPeerAgents` →
  `requestServiceConnection`, Impl:581-596, 2316-2321), and pending files go out on resume
  (Impl:737-756).

Watch Bridge does the same (app/ContactsBridge.java):
* It sends contact files only after the watch's resume or initial-sync request.
* Files the watch never got are deleted when the user forgets that watch in the app.
* Until then it keeps them pending, and opens the connection itself if none is open (within
  30 s of a reconnect it first waits for the watch to open it, `SapService.watchOpensMs`).
* It sends the key again if no request follows within 2 s (up to 3 times).
* Before this, a contact change pushed its file over SAFT straight away. The file woke the
  watch's contacts app, the key on the new connection was lost, and the change never arrived.

### 1.4 File body encoding (VERIFIED)

File content = `encryptData(json.toString().getBytes("UTF8"), isEncryptionSupported)`
(Impl:1094):

* Encryption on: `Base64.encode(AES/CBC/PKCS5Padding(key, IV = 16 zero bytes).doFinal(utf8json), 0)`
  (SecurityManager:33,61-65,145-148). Base64 flag `0` = Android `DEFAULT`, which
  inserts a **line break every 76 chars and a trailing `\n`**.
* Encryption off: the raw UTF-8 JSON.
* Compression on: the file is a **ZIP** (`java.util.zip.ZipOutputStream`) with a single
  entry. The entry name is the zip's file name with `.zip` replaced by `.dat`
  (utils/SAContactB2ContactFile.java:201-235).
* Compression off: the bytes are written directly to a `.dat` file (ContactFile:160-171).
* `SAContactSecurityManager.decryptData` is an **empty method** (SecurityManager:35-36).
  Files the phone **receives** from the watch are read as plain JSON (§2.6).

### 1.5 File names (VERIFIED, ContactFile:77-127; phone send dir `<extFilesDir>/send`, ContactFile:38-58)

The watch most likely classifies files by name (INFERRED). Keep the names exactly:

| Content | Name (compressed / not) |
|---|---|
| contacts delta or full | `SAContactJSONFile<millis>.zip` / `.dat` |
| my-profile | `SAProfileJSONFile<millis>.zip` / `.dat` |
| emergency (Samsung only) | `SAEmergencyJSONFile<millis>.zip` / `.dat` |
| call logs delta | `SALogsJSONFile<millis>.zip` / `.dat` |
| call logs reply to `Request_get_log_records_for_ids` | `SALogsJSONFile<millis>_REQUEST.zip` / `.dat` |
| legacy fetch path | `SAContactFile.dat` (ContactFile:74) |

A file is classified as a **profile** file if its JSON has `profile.display_name`
that is not empty, or if it is a photo `update` whose `raw_contact_id` is a profile ID
(`ContactsContract.isProfileId`) (Impl:1072-1091).

### 1.6 File transport (VERIFIED API use; wire = SAFT)

* `new SAft().initialize(ctx); mSAFileTransfer = new SAFileTransfer(this, this);`
  (Impl:1209-1210). Sending: `mSAFileTransfer.send(mRemotePeerAgent, path)` to the same
  peer agent as the 109 connection (Impl:1318). On the wire this is the SAFT
  control/data protocol (`/system/filetransfer`, ../filetransfer/Saft.java, SAFT-WIRE.md)
  (INFERRED).
* **Strictly one file at a time, in FIFO order** (`utils/SAContactB2FileSendingInOrder.java`).
  The next file starts after `onTransferCompleted(transId, name, 0)` (Impl:1269-1272,
  FileSendingInOrder:200-210). On error the same file is retried **once**
  (`COUNT_FOR_RETRY = 1`, FileSendingInOrder:11,170). A sent file is deleted after
  success.
* **There is no application-level ack for files.** SAFT completion is the ack. The
  phone's "what the watch has" state (`lastUpdatedTime`, the raw-contact ID map) is
  committed when a file is **queued**, not when it is delivered
  (`this.fileSendingListner.onSetSharedPreference(str)` before sending,
  FileSendingInOrder:80 → `mSAModelProvider.setSharedPreference()`, Impl:1186-1192).
* Files are **not sent on Wi-Fi/LTE (SCS) links**, except call logs
  (`transportType == 16 || transportType == 1` → refuse, FileSendingInOrder:236). The
  contacts model is only "valid" on BT (`transportType == 2`, Impl:770-783).
* Watch→phone files: `onTransferRequested` always accepts them into
  `<extFilesDir>/receive/SALogsJSONFileUpload<millis>.dat` (Impl:1294-1307).

---

## 2. Message catalogue

Direction: W→P = watch→phone, P→W = phone→watch. The list is in **dispatch order**
(Impl†:475-1091). Requirement levels for us: **core**, **optional**, **legacy**,
**Samsung-only**.

| # | Token / msgId (substring matched) | Dir | Level | Phone action |
|---|---|---|---|---|
| 1 | `favorites-fetch-req` | W→P | legacy | load starred contacts → `favorites-fetch-rsp` (§2.8) |
| 2 | `contacts-fetch-req` | W→P | legacy | load all contacts → `contacts-fetch-rsp` |
| 3 | `lastcall-req`, `smart-search-req`, `smartname-search-req`, `smartnumber-search-req` | W→P | legacy | dialer search → `lastcall-fetch-rsp` / `smart*-search-rsp` (backend/SAContactB2ContactLoader.java:30-35) |
| 4 | `favorites-ack`, `contacts-ack` | W→P | legacy | paging ack for 1/2 |
| 5 | `Request_Initial_Sync_Contact` | W→P | **core** | full resync (§3.2) → bare `Response_Initial_Sync_Contact` + files |
| 6 | `Initial_Sync_Logs` | W→P | optional | full call-log resync → bare `Response_Initial_Sync_Logs` + files |
| 7 | `Request_Reset_Data` | W→P | core | `initNewGearConnectSetup(false)` (resets the models, no reply) |
| 8 | `Request_get_all_log_ids` | W→P | optional | bare `Response_get_all_log_ids:<id>,<id>,...,` |
| 9 | `Request_get_log_records_for_ids:<id>,<id>` | W→P | optional | `SALogsJSONFile…_REQUEST` file |
| 10 | `Request_Resume_Sync_Contact` | W→P | **core** | bare `Response_Resume_Sync_Contact` + pending + delta files, or bare `Response_Initial_Sync_Required_Contact` (§3.3) |
| 11 | `calllog-markasread-req` | both | Samsung-only | phone: if `isHostSamsung` → bare `calllog-markasread-rsp` + cancel the missed-call notification. Otherwise ignored (Impl†:722-737). The phone also **sends** the bare `calllog-markasread-req` (Impl:1203) |
| 12 | `Request_Sync_Emergency_Contact` | W→P | Samsung-only | if `isHostSamsung`: bare `Response_Sync_Emergency_Contact` + emergency file. Otherwise ignored (Impl†:739-752) |
| 13 | `Request_Encryption_Key` | W→P | core | resend key (§1.3) |
| 14 | `calllog-launchapplication-req` | W→P | optional | start `com.android.phone.action.RECENT_CALLS` on the phone. No reply (Impl†:759-766) |
| 15 | `contacts-createcontact-req` | W→P | optional | open the phone's "new contact" UI with the number → `contacts-createcontact-rsp` |
| 16 | `contacts-getphoto-req` | W→P | core | high-resolution photo (§2.5) |
| 17 | `contacts-getmyprofilephoto-req` | W→P | optional | same for the profile → `contacts-getmyprofilephoto-rsp` |
| 18 | `contacts-getfeature-req` | W→P | **core** | version/feature exchange (§2.2) |
| 19 | `contacts-getbuddy-req` | W→P | optional | the watch's favourites ("buddies") → `contacts-getbuddy-rsp` (secureSend) (§2.10) |
| 20 | `contacts-launchbuddy-req` | W→P | optional | open the favourites editor on the phone → `{"msgId":"contacts-launchbuddy-rsp"}` (§2.10) |
| 21 | `contacts-getmessagelogssetting-req` | W→P | optional | → `contacts-getmessagelogssetting-rsp` (§2.7) |
| 22 | `contacts-getgearcontacts-rsp`, or `contacts-addcontactsonoobe-req` (consumer ≥1.27) | W→P | optional | OOBE: import the watch's contacts into a phone account (§2.6) |
| 23 | `contacts-addcontacts-req` | W→P | optional | **contact created on the watch** → insert it into the phone (§2.6) |
| 24 | `contacts-selectlocation-req` | W→P | optional | open the account-picker activity → `contacts-selectlocation-rsp` `{result:"success"}` |
| 25 | `logs-activatesync-req` | W→P | optional | enable/disable call-log sync → `logs-activatesync-rsp` |

Phone-initiated (P→W):

| Message | Form | Source |
|---|---|---|
| key | binary, secureSend | Impl:2222 |
| `contacts-myprofilechanged-ind` | JSON = profile object + `msgId`, **secureSend** (no file) | MP†:684-688 |
| `contacts-myprofiledeleted-ind` | bare string | MP†:695 |
| `Indicator_Emergency_Contact_Changed` | bare string (Samsung only) | Impl:1034-1036 |
| `contacts-showmessagelogs-req` | `{"msgId":"contacts-showmessagelogs-req","value":"true"/"false","requestId":"1"}` (Samsung only: triggered by `show_message_logs`) | Impl:1724-1730, 2128 |
| `contacts-getgearcontacts-req` / `contacts-addcontactsonoobeready-ind` | `{"msgId":...}` (start the OOBE import) | Impl:1809-1816 |
| `contacts-deletegearcontacts-req` / `contacts-deletegearcontactsonoobe-ind` | `{"msgId":...}` (user cancelled the import: watch deletes its own) | Impl:1824-1831 |
| `calllog-markasread-req` | bare (Samsung only in practice) | Impl:1203 |

### 2.1 Result convention

Replies use `"result":"success"|"failure"` (strings, `SUCCESS`/`FAILURE` in
SAContactB2Constants:155,51). There is no reason code. Exception: the message-log
setting uses `"true"`/`"false"` (§2.7).

### 2.2 `contacts-getfeature-req` / `-rsp` (VERIFIED, Impl†:885-946)

W→P:
```json
{"msgId":"contacts-getfeature-req","requestId":<any>,"version":"<consumer ver>","feature":"[{\"callMaxCount\":N},{\"msgMaxCount\":M}]"}
```
* `requestId` is **required**: `jSONObject4.getString("requestId")`, Impl†:890. A
  missing key throws, and then no reply is sent.
* `version` is optional (`optString`). It is stored as the consumer version. Version
  **≥ 1.27** selects the `…onoobe…` OOBE messages (`isIndicateNeededForOOBESync`,
  utils/SAContactVersionFeatureManager.java:150).
* `feature` is optional. It is a **string** that holds a JSON array, parsed with
  `new JSONArray(optString2)` (Impl†:898). Objects in it may carry `callMaxCount` and
  `msgMaxCount` (defaults 500).

P→W:
```json
{"msgId":"contacts-getfeature-rsp","requestId":"<echo, as string>","version":"1.35","feature":[{"supportLog":false}],"result":"success"}
```
`PROVIDER_VERSION = "1.35"` (VersionFeatureManager:11). `supportLog` =
`LogsSyncManager.getIsMsgLogsSupport()`, a boolean (true only when the Samsung
Contacts app has message logs). **We send `false`.** The decompiler garbles the
send guard (`if (r2 == 0)`, Impl†:936). The intent is to send whenever the object
was built (INFERRED).

### 2.3 Contact files: JSON schema (VERIFIED)

Top level of a contacts file (a delta or the full list):
```json
{
  "insert": { "number_of_raw_contacts": N, "raw_contact_list": [ CONTACT, ... ] },
  "update": { "number_of_raw_contacts": N, "raw_contact_list": [ CONTACT, ... ] },
  "delete": { "number_of_raw_contacts": N, "raw_contact_list": [ {"raw_contact":{"id":RID}}, ... ] },
  "meta_data": { "total_number_of_contacts": T, "file_index": "k:n" }
}
```
* Any subset of `insert`/`update`/`delete` may be present. They are merged into one
  object until all pending types are built (MP†:1168-1182). Build order: insert, update,
  delete (MP†:827-860). The keys come from `SAContactB2ChangeTypeBuilderModel.toJSON`
  (datamodel/…ChangeTypeBuilderModel.java:21-22).
* An **initial sync with zero contacts** still sends
  `{"insert":{"number_of_raw_contacts":0,"raw_contact_list":[]},"meta_data":{...}}`
  (MP†:323).
* `meta_data` (datamodel/…MetaDataBuilderModel.java:22-23):
  `file_index` is the string `"<fileIndex>:<totalFiles>"`. For the normal (last or
  only) file the phone sends `index == total == (#earlier chunk files)+1`, so a
  single file is `"1:1"` (Impl:933-934). Lists larger than **1001** raw contacts per
  type are cut into chunks of 1001 (`NUMBER_OF_CONTACTS_TO_SEND_IN_ONE_FILE = 1001`,
  MP†:47,863-925). Intermediate chunks carry
  `meta_data = MetaData(mInsertListIndexHandled, 1, 0)` → `"0:1"` (MP†:1192). That
  looks like a bug. The watch most likely only needs "last file = k==n"
  (**UNKNOWN**). `total_number_of_contacts` = cumulative count.
* `delete` element: `getContactObjectFromRowsArrays(new RawContactRowModel(id).toDeleteJSON(), null)`
  → `{"raw_contact":{"id":<int>}}` with no `data_list` (CG†:224-233, …RawContactRowModel.java:47).

`CONTACT` = `{"raw_contact": RAW, "data_list": [DATA, ...]}`
(datamodel/…ContactBuilderModel.java:23,27). **One entry per *raw* contact**, not per
aggregate.

`RAW` (datamodel/…RawContactRowModel.java:52-73; built at CG†:269/318):

| key | type | meaning |
|---|---|---|
| `id` | int | `RawContacts._ID`, the identity key for update/delete |
| `contact_id` | int | aggregate `Contacts._ID` |
| `display_name_raw_contact_id` | int | `Contacts.NAME_RAW_CONTACT_ID` (falls back to a string if it is not numeric) |
| `image_raw_contact_id` | int | the raw contact that owns the aggregate photo (only when not null) |
| `is_favorite` | bool | `starred > 0` |
| `display_name` | string | the contact display name |
| `is_emergency` | bool | **always `false`** here (the constructor gets a literal `false`, CG†:269) |
| `has_photo` | bool | `photo_id > 0` |

`DATA` = `{"raw_contact_id":RID, "type":"<kind>", ["is_default":bool,] "data":{...}}`
(DR†:95-190). Only these mimetypes are queried: name, phone, email, organization,
`vnd.sec.cursor.item/samsung_easysignup`, `vnd.android.cursor.item/profile_relation`
(CG†:174-179). **Events are dropped** (`contact_event` is skipped, CG†:236), and so
are photos (they are sent separately, §2.4).

| `type` | `data` fields | source column |
|---|---|---|
| `name` | `first`, `last`, `prefix`, `middle`, `suffix`, `phonetic_first`, `phonetic_middle`, `phonetic_last` (strings, may be absent if null) | data2,3,4,5,6,7,8,9 of StructuredName |
| `number` | `number` (data1), `normalized_number` (data4), `type` int (data2), `label` (data3, only if type==0) | Phone. `is_default` = `is_primary>0 && is_super_primary>0` (DR constructor) |
| `email` | `email` (data1), `type` int (data2), `label` (only if type==0) | Email, plus `is_default` |
| `organization` | `company` (data1), `job_title` (data4) | Organization |
| `esu` | `service_id` int (data2) | Samsung easy-signup, **skip** |
| `profile_relation` | `relation_id` int (data2), `relation_name` (data3, optional) | Samsung, **skip** |
| `medical_information` | `medical_conditions`, `allergies`, `current_medications`, `blood_type`, `other` | Samsung emergency info (profile only) |
| `event` (profile only; type 3 = birthday) | `date` (data1), `lunar` (first char of data15) | Event |
| `photo` (profile only) | `photo`: Base64 of PNG **scaled to 96×96 if larger** | Photo data15 (DR†:147-160) |

org.json drops keys with `null` values (`put(k, null)` removes the key), so a missing
column means a missing key.

**Selection of raw contacts (VERIFIED):** an aggregate contact is synced only if
`has_phone_number = 1` or it has an email:
`"(has_phone_number = 1 OR _id IN (SELECT contact_id FROM raw_contacts WHERE _id IN (SELECT raw_contact_id FROM data WHERE mimetype_id = 1)))"`
(db/SAContactDBManager.java:268). There is no account or visible-group filter
(VERIFIED: none in the query). `mimetype_id = 1` assumes email is mimetype 1 in
Samsung's contacts DB (Samsung dependency).

### 2.4 Photo files (VERIFIED, backend/SAContactB2PhotoGenerator.java:67-158; DataRowModel:60-80)

After each contacts file is queued, a photo pass runs for the raw contacts in the
insert/update set (`startPhotoModelPrepare`, Impl:1108; MP† `removeChangeTypeEntries`).
Batches of ≤200 raw contacts produce **separate `SAContactJSONFile` files**:
```json
{"update":{"number_of_raw_contacts":K,"raw_contact_list":[
   {"data_list":[{"type":"photo","raw_contact_id":RID,"data_id":"<id>","version":"<data_version>","data":{"photo":"<base64>"}}]}, ...]},
 "meta_data":{"total_number_of_contacts":1,"file_index":"1:1"}}
```
(no `raw_contact` key, Impl:961-969). `photo` = Base64(DEFAULT) of the **thumbnail
blob `Photo.PHOTO` (data15) as stored**, with no re-scaling here. On AOSP this is a
JPEG of ≤96 px (INFERRED). `data_id`/`version` are present because `isSupportCacheDB()`
is true for this plugin (DataRowModel:73-76).

### 2.5 `contacts-getphoto-req` / `-rsp` (VERIFIED, Impl†:802-841; datamodel/SAContactB2HighPhotoModel.java)

W→P: `{"msgId":"contacts-getphoto-req","contactId":<long>,"requestId":<int>,"photoSize":<int, optional, default 96>}`.
`contactId` is used as a **raw contact ID**: the photo is read from
`RawContacts/<id>/display_photo` (sdk/ContactPhotoSyncManager.java:188). Existence is
checked with `raw_contact_id=? AND data14 IS NOT NULL` (ContactPhotoSyncManager:127).

P→W, socket: `{"msgId":"contacts-getphoto-rsp","contactId":<long>,"requestId":<int>,"result":"success"|"failure"}`
(HighPhotoModel toJSON). On success, a file follows:
```json
{"update":{"number_of_raw_contacts":1,"raw_contact_list":[{"data_list":[
   {"type":"photo","raw_contact_id":<id>,"data":{"photo":"<base64 JPEG>","size":<photoSize>}}]}]}}
```
The photo is decoded, scaled to `photoSize × photoSize` (square, aspect not kept),
and saved as **JPEG quality 100** (ContactPhotoSyncManager:170-172). There is no
`meta_data`. The profile variant (`contacts-getmyprofilephoto-req/rsp`) uses
`Profile/display_photo` (ContactPhotoSyncManager:186).

### 2.6 Watch-originated contact writes (VERIFIED)

**The watch cannot edit or delete existing phone contacts.** There is no handler for
that (VERIFIED: no update/delete path in the dispatcher). The watch can only do the
following.

**(a) `contacts-addcontacts-req`** (W→P, Impl†:1031-1046 → `startAddContacts`, Impl†:2883-3082):
```json
{"msgId":"contacts-addcontacts-req","requestId":"<r>",
 "rawContacts":{"raw_contact_list":[{"data_list":[
    {"data":{"first":"A","middle":"B","last":"C"}},
    {"data":{"type":2,"number":"+30..."}} ]}]}}
```
The phone handles it 2 s later. For each list element it does one
`RawContacts` insert with `account_name`/`account_type` = the user's default account
(pref `contacts_default_account_preference` = `"name/type"`, Impl†:2899-2906). Then,
for each `data` object: a **name** row if it has `first|middle|last`
(data2/data5/data3), or a **phone** row if it has `number` (data1, data2=`type` if
present). Everything goes through one `applyBatch("com.android.contacts", ...)`.
Reply: `{"msgId":"contacts-addcontacts-rsp","result":"success"|"failure","requestId":"<r>"}`
(responseAddContacts, Impl:1991-1996).

**(b) OOBE import** (`startMoveContacts`, Impl†:2443-2882). The user picks an account
in the phone's settings activity. The phone then sends `contacts-getgearcontacts-req`
(consumer <1.27) or `contacts-addcontactsonoobeready-ind` (≥1.27). The watch answers
with `contacts-getgearcontacts-rsp` / `contacts-addcontactsonoobe-req`, which has the
same `rawContacts` shape. The phone inserts the contacts into the chosen account and
replies `contacts-addcontactsonoobe-rsp` `{msgId,result,requestId}`. If the user
cancelled, the phone sends `contacts-deletegearcontacts-req` / `…onoobe-ind`.

**(c) `contacts-createcontact-req`** `{"msgId":..., "number":"...", "requestId":"..."}`.
This only opens `ACTION_INSERT` on `Contacts.CONTENT_URI` with `phone`/`phone_type=2`
on the phone screen. Reply: `{"msgId":"contacts-createcontact-rsp","requestId":..,"result":..}`
(Impl†:770-800).

**(d) Call-log edits from the watch**, as an uploaded SAFT file (§2.9).

### 2.7 Message-log setting (VERIFIED, Impl†:987-1014)

`contacts-getmessagelogssetting-req {requestId}` →
`{"msgId":"contacts-getmessagelogssetting-rsp","requestId":..,"result":"true"|"false"}`.
The result is `"true"` unless the Samsung Contacts app is present and
`Settings.System.show_message_logs != 1` (sdk/LogsSyncManager.java:325-333). So on a
non-Samsung phone it is `"true"`.

### 2.8 Legacy fetch path (VERIFIED code; probably unused by Watch3, INFERRED)

`contacts-fetch-req` / `favorites-fetch-req` return
`{"msgId":"contacts-fetch-rsp","numLogs":N,"numCount":"","result":"success","reason":r,"fetchStatus":0|1,"index":"id|id|...","timestamp_from":t,"timestamp_to":t,"list":[{"name","image","id","numList":[{"phoneNo","type"}]}]}`
(datamodel/SAContactB2ContactFetchModel.java:83-98,167-205). This goes over the
socket when `reason` is 2 or 3, and otherwise as the file `SAContactFile.dat`
(Impl:389-421). The watch pages with `contacts-ack {start,end,amount,timestamp}`.
Only contacts with a phone number are included. This is the Gear 1/2 dialer
protocol. **Implement it only if a capture shows the Watch3 using it.**

### 2.9 Call logs (VERIFIED; optional)

* Files `SALogsJSONFile…`: `{"insert"|"update"|"delete": {"table":"logs","rows":[ROW,...]}, "meta_data":{...}}`
  (datamodel/SAContactB2LogsTableBuilderModel.java:21-22; LogsModelLoader:352).
  `ROW` = `{_id, date, type, number, name, duration, logtype, is_emergency, presentation, new}`.
  On Samsung phones it also has `contactid, raw_contact_id, lookup_uri, cnap_name, fname, lname, bname, sim_id, sec_line_status, correlation_tag`
  (datamodel/SAContactB2LogRowModel.java:106-121). A delete row = `{"_id":..}`.
  The `_REQUEST` reply uses the top-level key `"REQUEST"` (LogsModelLoader:687-693).
  The count is limited by the watch's `callMaxCount` (default 500).
* `Request_get_all_log_ids` → bare `Response_get_all_log_ids:` + `id,` for each row
  (trailing comma) (LogsModelLoader:556-571).
* Watch uploads (`SALogsJSONFileUpload*.dat`, **plain JSON, not decrypted or
  unzipped**, Impl:1342-1382): `{"delete":{"rows":[{"_id":"x"},...],"table":"logs"}}`,
  `{"insert":{"rows":[{date,type,number,duration,presentation[,logtype,sim_id]}],"table":"logs"},"meta_data":{"file_index":..,"total_number_of_contacts":..}}`,
  and `update` (the same plus `_id`). Values are read with `nextString()`, so they are
  **JSON strings** (Impl:1437). On non-Samsung phones the insert goes into
  `CallLog.Calls.CONTENT_URI` (Impl:1466). Type 9 is ignored. The update path uses `_id`
  **only when isHostSamsung** (Impl:1530), so on non-Samsung phones **call-log updates
  from the watch are dropped** (the `!TextUtils.isEmpty(str)` guard fails, Impl:1535).
* `logs-activatesync-req {requestId, value:bool}` → pref `sync_log_enabled` →
  `logs-activatesync-rsp {msgId, requestId, result}` (Impl†:1064-1091).

---

### 2.10 Buddy list: the watch's favourites (VERIFIED, Impl†:948-985, Impl:2271-2296; sabuddy/)

The watch asks for a short list of favourite contacts ("buddies"):

```
W→P {"msgId":"contacts-getbuddy-req","requestId":<n>,"withRawContact":"true"}   (withRawContact optional)
P→W {"msgId":"contacts-getbuddy-rsp","requestId":<n as a number>,
     "buddyList":[{"contact_id":<id>},...],
     "rawContacts":{"number_of_raw_contacts":<k>,"raw_contact_list":[<raw contact, §2.3>,...]}}   secureSend
```

* `requestId` is read with `getString` and sent back with `Integer.parseInt`: a number
  (BuddyListModel). `rawContacts` is there only when `withRawContact` is the string
  `"true"` (`optString`); it is the contacts file's raw-contact list (§2.3) for every raw
  contact of the listed contacts (ChangeTypeDataGenerator.getJsonInRawContactList).
* Which contacts (sabuddy/BuddyUpdateReceiver): on first use, Samsung's Edge "people"
  then **starred contacts with a phone number**, at most **11**, sorted `pinned ASC`; saved
  in its own preferences. The user edits and reorders them in `BuddyListActivity`, and
  each edit is **pushed** as the same `contacts-getbuddy-rsp` with `requestId` 0 and no
  raw contacts.
* `contacts-launchbuddy-req` opens `BuddyListActivity` on the phone (waking it and
  dismissing the keyguard) and answers `{"msgId":"contacts-launchbuddy-rsp"}`, plain.

Watch Bridge (ContactsBridge.buddies): the phone's starred contacts with a phone number,
at most 11, pinned ones first in their pinned order, then by name. Samsung's `pinned ASC`
puts unpinned contacts (0) before pinned ones (1, 2, ...), which looks unintended. The
contacts app is the editor (`launchbuddy` opens it), and a change to the list (a contact
starred, unstarred, pinned or deleted) is pushed with `requestId` 0 once the watch has
asked for the list on that connection. On the Galaxy Watch3 (0.0.19, 2026-12-14) the list
shows in the watch's Contacts app, and a contact starred on the phone appears in it. Not tried
yet: `launchbuddy` ("edit" on the watch), unstarring, and `withRawContact`.

## 3. Conversation flow

### 3.1 Connection (VERIFIED, Impl:301-309, 613-700)

1. The watch (consumer) requests the connection. The phone accepts it only after the
   user has unlocked the phone. It also needs **READ_CONTACTS and READ_CALL_LOG**
   (`REQUIRED_PERMISSIONS`, utils/SAContactB2PermissionsNoti.java:22). Without them the
   agent releases itself in `onCreate` (Impl:198-201).
2. `onServiceConnectionResponse(result 0)`: the phone reads the stored watch address
   (`device_name` pref). If the BT address is **different**, it resets everything:
   version pref, models, pending files, key regenerated (Impl:650-657). If the transport
   is not BT/Wi-Fi/mobile, the device name is not updated.
3. The phone sends **the key** (`secureSend`, §1.3).
4. Idle self-stop: 5 min without activity (`waitTime = 300000`, Impl:170, 220-243).

### 3.2 Initial sync (VERIFIED steps; order INFERRED)

The watch sends `contacts-getfeature-req` (INFERRED to come first) and then
`Request_Initial_Sync_Contact`. On that token (Impl†:576-602), the phone:
* cancels any running contacts SAFT transfer and clears the queue,
* deletes pending `SAContactJSONFile`/`SAProviderLogsFile`/`SAContactsProviderLogs`
  files,
* **forgets all sync state** (`resetContactsModel`: removes `lastUpdatedTime`, the
  profile time and the raw-contact maps, Impl:532-552),
* starts the full build (`initContactModelProvider` → `handleFirstTimeModelPrepare`,
  MP†:297),
* **immediately** sends the bare `Response_Initial_Sync_Contact` (Impl†:592), before
  any file exists.

The files then follow over SAFT, in this order (MP†:297-392):
1. **Profile file** (`SAProfileJSONFile…`, only if the phone has a profile):
   `{"profile":{"display_name":..,"diaplay_name_id":..,"display_photo_id":..},"data_list":[DATA...],"meta_data":{...}}`
   (datamodel/SAContactB2ProfileTypeBuilderModel.java:29-37). Note the misspelled key
   **`diaplay_name_id`**. The profile `data_list` may contain name, number, email,
   organization, event, photo and medical rows.
2. **Contacts file(s)** with `insert` = every selected raw contact (in chunks of 1001
   if there are more).
3. **Photo files** (§2.4) for every raw contact that has a thumbnail.

There is **no explicit "sync done" message**. The last file has `file_index` `n:n`
(INFERRED as the end marker).

`Initial_Sync_Logs` does the same for call logs (Impl†:604-622): bare
`Response_Initial_Sync_Logs`, then `SALogsJSONFile…` with `insert`.

### 3.3 Reconnect / resume (VERIFIED, Impl†:664-720)

The watch sends `Request_Resume_Sync_Contact`.
* Same watch address as last time: the phone sends the bare
  `Response_Resume_Sync_Contact`, **re-sends all pending files** in
  `<extFilesDir>/send` (sorted, Impl:737-756), resyncs its cache DB (2 s), computes the
  **delta since the stored state**, sends the delta files, and resumes the emergency
  sync on Samsung phones.
* Different watch: the phone sends the bare `Response_Initial_Sync_Required_Contact`.
  The watch is then expected to send `Request_Initial_Sync_Contact` (INFERRED).

### 3.4 Incremental updates (VERIFIED)

How changes are detected:
* A ContentObserver (registered by host-manager code: `HMApplication.initObserver()`,
  Impl:203-205, INFERRED) broadcasts `com.samsung.accessory.saproviders.sacontact.DATA_CHANGED`
  with extra `URI`. `SAContactB2DataChangeReceiver` routes it into `onStartCommand`
  (SAContactB2DataChangeReceiver.java:16-76; Impl:2082-2195). The URIs handled are
  `RawContacts.CONTENT_URI`, `CallLog.Calls.CONTENT_URI`, the Samsung emergency URI,
  `Settings.System show_message_logs`, the plugin's own cache-DB URI and the Samsung
  profile URI.
* **Two-stage diff, all on the phone:**
  1. `SAContactDBSyncManager.startSync(lastTS)` (sync/SAContactDBSyncManager.java)
     queries `Contacts` with
     `<selection above> AND contact_last_updated_timestamp > ?`, ordered by
     `contact_last_updated_timestamp DESC` (SAContactDBManager:262-298). Raw contacts
     whose ID is already in the saved map count as **update**, new IDs as **insert**.
     **Deletes** are IDs in the saved map that are missing from the full current
     list (`handleDeleteOperation` re-queries with ts 0). The result is copied into
     the plugin's own provider `content://com.samsung.GearN.sacontacts`
     (db/SAContactDBContract.java:6-77).
  2. That provider's change notification → `fetchDataFromSAContactsDB` (MP†:792-811)
     → insert/update/delete raw-contact ID lists → contacts file + photo files, as in
     §2.3/§2.4.
  * `ContactsContract.DeletedContacts` is **not** used. Deletes are found by
    set-difference against the stored raw-contact-ID map (VERIFIED: no
    DeletedContacts reference).
* There is a 2 s debounce at every stage. With no watch connection, changes are only
  accumulated: the stored timestamp/map are not advanced, so the next resume picks
  the changes up.
* **Profile:** a changed `Profile.contact_last_updated_timestamp` →
  `contacts-myprofilechanged-ind` (**socket, secureSend**, the full profile JSON plus
  `msgId`, no file). A removed profile → bare `contacts-myprofiledeleted-ind`
  (MP†:668-696). Note that the Samsung-account profile provider
  (`com.osp.app.signin` ProfileProviderVersion ≥1.1) changes which source is used
  (MP†:143-183). That provider is absent on our phone.

### 3.5 Acks and retries (VERIFIED)

* Contacts: **no app-level ack or retry.** Files rely on SAFT completion plus one
  retry (§1.6). Socket messages are sent once.
* Pending files survive in `send/` and are re-sent on `Request_Resume_Sync_Contact`.
* Sequence/version handshake: there is none beyond `contacts-getfeature` (provider
  `1.35`) and the watch-address check.

---

## 4. Phone data: where Samsung reads/writes and the public-API equivalent

| Samsung plugin | Public API for Watch Bridge (`READ_CONTACTS`, `WRITE_CONTACTS`, `READ_CALL_LOG`, `WRITE_CALL_LOG`) |
|---|---|
| `Contacts.CONTENT_URI` with `contact_last_updated_timestamp` (API 18+), `has_phone_number` | same, public. Avoid raw SQL subqueries in `selection` (`… IN (SELECT … mimetype_id = 1)`): instead query `Data` for `Email.CONTENT_ITEM_TYPE` contact IDs and union them in code |
| `Data.CONTENT_URI` rows (name/phone/email/org) by `raw_contact_id IN (...)` (≤200 per query, CG†) | same; use `Data.MIMETYPE`, not `mimetype_id` |
| own cache provider `com.samsung.GearN.sacontacts` | our own Room/SQLite table `{raw_contact_id → last_seen_ts/hash}` |
| photo thumbnail `Photo.PHOTO` (data15) | same; or `Contacts.openContactPhotoInputStream(cr, uri, false)` |
| HD photo `RawContacts/<id>/display_photo` | same (`RawContacts.DisplayPhoto.CONTENT_DIRECTORY`, `openAssetFileDescriptor(..,"r")`) |
| profile `ContactsContract.Profile` | public URI. Since API 23 the separate `READ_PROFILE` permission is gone, and the profile is governed by the contacts permissions (INFERRED, verify on device). Many non-Samsung phones have no profile row: skip the profile file then |
| default account for watch-created contacts (Samsung default-storage URI, utils/SAContactB2Utils.java:55) | the platform default-account API where available (recent API levels; verify) or a user-chosen account in our settings; `null/null` = local device account |
| inserts via `applyBatch("com.android.contacts")` | same, public (`WRITE_CONTACTS`) |
| call log `CallLog.Calls` (non-Samsung path) | same; `READ_CALL_LOG`/`WRITE_CALL_LOG` are hard-restricted permissions (only usable by the default dialer, or after the user allows them through the restricted-settings flow; Play policy limits them) |

Change detection for us: `ContentObserver` on `ContactsContract.AUTHORITY_URI`
(notifyForDescendants), debounced 2 s. Registering it fails without contacts permission;
retry it at the next connection, as the permission may come later (the call log observer
likewise; FINDINGS §71). Diff
`contact_last_updated_timestamp > lastTs` (insert/update) and the set difference of
all `RawContacts._ID` (deleted=0) against our stored map (delete). You may also use
`DeletedContacts` (API 18+) for deletes.

---

## 5. Minimum useful phone implementation

1. Accept the `/system/b2contacts` connection. Immediately `secureSend(109, "key :"+AES256key)`.
   Persist the key per watch address.
2. `contacts-getfeature-req` → `contacts-getfeature-rsp` (`version:"1.35"`,
   `feature:[{"supportLog":false}]`, `result:"success"`, echo `requestId`).
3. `Request_Encryption_Key` → resend the key. `Request_Reset_Data` → drop the sync state.
4. `Request_Initial_Sync_Contact` → bare `Response_Initial_Sync_Contact`, then one
   `SAContactJSONFile<ms>.zip` (encryption/compression per §1.2) with
   `insert` = all raw contacts that have a phone number or email (RAW + name/number/email/organization
   rows), `meta_data {"total_number_of_contacts":N,"file_index":"1:1"}`. Then photo
   file(s). Send through our SAFT engine, one file at a time.
5. `Request_Resume_Sync_Contact` → bare `Response_Resume_Sync_Contact`, then a delta
   file (insert/update/delete) since the last state. If the watch address changed,
   send bare `Response_Initial_Sync_Required_Contact` instead.
6. Live deltas while connected (debounced ContentObserver).
7. `contacts-getphoto-req` → rsp + photo file (JPEG, `photoSize`²).
8. Nice to have: `contacts-addcontacts-req` (contacts created on the watch),
   `contacts-createcontact-req`, `contacts-getmessagelogssetting-req` → `"true"`,
   and the call-log messages (`Initial_Sync_Logs`, `Request_get_all_log_ids`,
   `Request_get_log_records_for_ids:`, `logs-activatesync-req`).
9. Other messages are ignored, as Samsung does (`WatchRouter.contacts()`); only
   `contacts-getmyprofilephoto-req` gets `"result":"failure"` (no profile photo).

Ignore the Samsung-only messages exactly as Samsung's plugin does on a non-Samsung
phone (`isHostSamsung == false`): emergency contacts, `calllog-markasread-req`,
`show_message_logs`.

---

## 6. Samsung dependencies and gates

* `isHostSamsung = SAContactB2Utils.isSamsungDevice()` = `Build.MANUFACTURER.equalsIgnoreCase("SAMSUNG")`,
  excluding two Google Edition models (utils/SAContactB2Utils.java:104-117; Impl:206).
  **On a non-Samsung phone, Samsung's own plugin still syncs contacts, photos and
  call logs.** It disables only: emergency contacts (Impl:253-256, 1672, 2120,
  Impl†:741), `calllog-markasread` (Impl†:724), the message-log-option observer
  (Impl:2128), Samsung `content://logs/call` (CallLog.Calls is used instead,
  Impl:1463-1466), call-log extra columns (LogRowModel:118), and watch-side call-log
  updates (Impl:1530). There is no `isSecDevice`/floating-feature gate on contacts
  sync itself (VERIFIED: grep).
* `isSupportCacheDB()` / `isSupportMDCFeature()` are true for this plugin (they are
  false only for the Gear O plugin on Tizen <4.0, SAContactB2Utils:423-442).
* Samsung-only data that can appear in the JSON: `esu` (easy signup), `profile_relation`,
  `medical_information`, lunar birthdays, the Samsung-account profile provider,
  `vnd.sec.contact.phone` accounts. We should omit them.
* `mimetype_id = 1` for email assumes Samsung's (and the usual AOSP) DB layout.
* The buddy list (§2.10) is edited in the plugin's own `sabuddy` screen. Watch Bridge uses
  the phone's favourites (starred contacts) instead, so the contacts app is the editor.

## 7. UNKNOWN

* ~~What the Watch3 consumer actually sends first~~: answered (§1.2): JSON
  `contacts-getfeature-req`; no bare `Request_*` token seen, so files are encrypted + zipped.
* Whether the watch identifies files by name prefix, by extension, or by sniffing the
  ZIP magic. Whether it needs `meta_data.file_index` to finish a sync.
* How the watch behaves when `delete` arrives for an ID it never had (presumably it
  ignores it).
* Whether the watch ever sends `contacts-fetch-req` (the legacy Gear dialer path) on
  Tizen 5.5.
* The decompiler garbles the `contacts-getfeature-rsp` send guard (Impl†:936). The
  intended "send if built" behaviour is INFERRED.
* Whether ContactsProvider on Android 17 accepts the plugin's raw-SQL selections. We
  avoid the question by not using them.
* SAFT details for this agent (which SAFT service instance or peer ID the watch
  uses). See ../filetransfer.
