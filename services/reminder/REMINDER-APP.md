# Samsung Reminder ⇄ Tizen watch sync protocol (phone side)

Source: Samsung Reminder 12.8.05.24 (versionCode 1280524000), decompiled with jadx.
This document adds to [REMINDER.md](REMINDER.md), which covers the companion plugin
(`sareminder`, SAP channel 103). That document's conclusion was "the schema lives in the
Reminder app". This file is that schema.

Written from the decompiled code on 2026-12-11. On a real Galaxy Watch3 (with the host vendor
"samsung", REMINDER.md) the watch started the sync itself (`sync-supported-req`,
`space-category-req`, `list-req`, `list-ack`), and a reminder created on the watch arrived as
`reminder-gear-update-ind`; the rest is not checked against a real watch.
Key order inside an item is as the code builds it but is unchecked against the watch, which reads
JSON by key.

Tags: **VERIFIED** = read from code (cited). **INFERRED** = reasoned from code, or the jadx
output is damaged at that point. **UNKNOWN** = not determinable from the phone APKs.
Everything not tagged is VERIFIED.

Path abbreviations:

| Abbrev. | Path |
|---|---|
| `R/` | `$RE/re/reminder/src/sources/` (jadx 1.5.7, `-r --show-bad-code`; set `RE=private`) |
| `M/` | `R/com/samsung/android/app/reminder/gear/tizen/data/model/` |
| `GRB` | `M/GearReminderBundle.java` |
| `GBB` | `M/GearBaseBundle.java` |
| `RP` | `R/com/samsung/android/app/reminder/data/provider/ReminderProvider.java` |
| `CP` | `R/com/samsung/android/app/reminder/data/commandprovider/CommandProvider.java` |
| `GR` | `R/com/samsung/android/app/reminder/gear/receiver/GearReceiver.java` |
| `Impl`, `Helper` | `$RE/re/plugin-src/sources/com/samsung/accessory/saproviders/sareminder/SAReminderProviderImpl.java`, `SAReminderHelper.java` |
| other short names | `pe/c.java`, `qe/b.java` etc. are under `R/` |

Two values come from the APK resources. They were read with `aapt dump` (native, not
JVM) from the APK:
`integer/gear_spec_version = 3` (manifest meta-data
`com.samsung.android.app.reminder.gearSpecVersion`), and
`integer/gear_support_interface_version = 1`.

---

## 0. Architecture recap

```
watch ──SAP ch.103 JSON──> plugin (SAReminderProviderImpl) ──provider call / broadcast──> Reminder app
watch <──SAP ch.103 JSON── plugin <── ContentProvider call("gear-method-command","gear-message",{msgId,sequence_number,json_file_uri}) ── Reminder app
```

* Inbound (watch→phone). The plugin hands the raw watch JSON to the Reminder app in
  one of two ways:
  * as a broadcast `com.samsung.android.app.reminder.GEAR_DATA_RECEIVED` with extra
    `received_data` (String, or gzip byte[] when the bytes start `1f 8b`) (GR:77-89;
    Impl:218-240);
  * or (newer path) as a provider call `gear-method-command`/`gear-message` with
    `json_file_uri`, `peer_id`, `connection_start_time` and `connected_device_id`. That
    path is rebuilt into a `GEAR_DATA_RECEIVED` intent (RP:318-330, jadx "code lost"
    comments) and then handled by `pe.c.a()`.
* Outbound (phone→watch). `re/c.java:33-76` writes the JSON string as UTF-8 to a file
  `cacheDir/gearData/gear-<ms>.json` and exposes it as a URI (we/b.java:44-70). It then
  calls `contentResolver.call(<plugin authority>, "gear-method-command",
  "gear-message", {msgId, sequence_number, json_file_uri})`. The plugin `send()`s the
  file content to the watch unchanged, apart from two rewrites: the phone-number and
  `/files/`→`/original/` path rewrites (REMINDER.md §2.1).
* **For Watch Bridge, all of this collapses.** Watch Bridge is the plugin *and* the
  Reminder app. Only the JSON on channel 103 matters.

**Framing on the air:** one UTF-8 JSON object per SAP message, no header, no gzip
(REMINDER.md §1). The type is in `msgId`.

**Key order.** Android's `org.json.JSONObject` keeps insertion order (it is backed by a
LinkedHashMap). So the field orders listed below are the exact order of the bytes
Samsung's app produces. INFERRED: the watch parses JSON by key, so the order should
not matter. Matching it costs nothing, though.

**`specVersion`.** Every object the Reminder app sends gets `"specVersion":3` appended
as the **last** key (`qe/j.java:52-74`, `put("specVersion", 3)` at :63). The plugin's
own `reminder-sync-supported-rsp` also carries `specVersion`, which it reads from the
Reminder manifest (=3) (Impl:419-422, 464-475).

The watch's own `specVersion` (in its requests) is stored by the phone
(`gear-update-gear-info` → `tc.d.l()`, RP:694-696; plugin side Helper:24-43). It
changes what the phone sends (`tc.d.e()` = stored watch spec, tc/d.java:34-43):

* spec ≥ 2: per-item group/space fields (GRB:494-496), shared-group reminders
  (`group_type < 2`) (qe/b.java:593 vs :608/:787), and the v2 place/car event types
  (GRB:595-603).
* spec ≥ 3: `rrule` in `alarm_items` (GRB:353-355), `event_type` 4/7 sent as-is
  (GRB:570-593), and the rrule fields in notifications (M/GearNotificationBundle.java:102-112;
  CP:343-349).

A Watch3 sends spec 3: answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 (`com.samsung.w-reminder/bin/w-reminder-consumer`, the builder of `reminder-sync-supported-req` adds `specVersion` as the constant 3, VERIFIED in the decompiled code). The watch stores the phone's `specVersion` from `reminder-sync-supported-rsp` and from each `reminder-mobile-update-ind` (preference `mobileSpecVersion`).

---

## 1. Turning sync on

### 1.1 Messages involved

| msgId | Direction | Built by | Fields (order) |
|---|---|---|---|
| `reminder-sync-supported-req` | W→P | watch | `msgId`, `specVersion` (int; 3 on a Watch3, firmware R850XXU1DWK2; Helper:35) |
| `reminder-sync-supported-rsp` | P→W | **plugin**, never the Reminder app | `msgId`, `support` (bool), `reason` (int), `specVersion` (int, only if > 0) (Impl:413-422) |
| `reminder-mobile-sync-supported-ind` | P→W | Reminder app | `msgId`, `support` (always `true`), `specVersion` (=3) (M/MobileSupportGearBundle.java:19-24 + qe/j:63) |
| `reminder-mobile-sync-supported-ack` | W→P | watch | `msgId` only is read (RP:392-394, 448-455) |

There is no field named `connectionInfo` on the wire. `te.b` ("ConnectionInfo",
te/b.java:12-123) is the phone's internal wrapper of the received intent: action,
msgId, `connection_start_time`, requested `sync_time`, `from_band`.
`MobileSupportGearBundle(connectionInfo)` only copies its msgId (MobileSupportGearBundle:14-17).

### 1.2 Who answers `reminder-sync-supported-req`

The **plugin** answers it and never relays it (Impl:404-433). This is true whether sync
is supported or not:

```java
jSONObject.put("msgId", SAReminderHelper.transferMessageId(messageId));   // -rsp
jSONObject.put("support", SAReminderProviderImpl.this.mSyncSupported);
```

The plugin works out `support` (Impl:618-677) like this:

1. Reminder installed with versionCode > 120100000;
2. `call(content://com.samsung.android.app.reminder, "getIsGearSyncSupported")` returns
   `is_gear_sync_supported == true` (Helper:112-124). The Reminder app answers from
   pref `gear_preferences/isGearSyncSupported` (RP:610-616);
3. `firstLaunch` (Helper:99-110).

The pref is set to `true` **only** by `CommandProvider.call("enable_gear_sync")`
(CP:102-118). That call is made when the user opens the Reminder UI (MainListActivity:2652,
ShareActivity:103, ui/detail/add/l0.java:690). So "supported" means *the Samsung Reminder
app has been opened at least once*.

The same call also pushes `reminder-mobile-sync-supported-ind` once. Condition: the pref
`isSentMobileSupportGear` is false (CP:108-113). It does this by firing the internal
intent `DEVICE_SUPPORT_GEAR_IND` → te/b.java:89-92 maps it to that msgId →
qe/b.java:554-558 → `MobileSupportGearBundle`.

The flag `isSentMobileSupportGear` is also set when the first
`reminder-synctime-req`/`reminder-list-req` arrives from a watch (pe/c.java:232-234).
After the ind is sent, `qe.g.b("reminder-mobile-sync-supported-ind", …)` only sets
that flag (qe/g.java:174, 864).

**INFERRED meaning:** the watch first asks `sync-supported-req`. If it gets
`support:false, reason:1` ("Reminder never launched"), it stops. Once the user opens
Reminder on the phone, the phone volunteers `reminder-mobile-sync-supported-ind
{support:true}` so the watch can start the sync without waiting for a reconnect. The
watch acks with `reminder-mobile-sync-supported-ack`. The Reminder app only uses this
ack to stop its retry (RP:392-394 → 448-455, broadcast `RECEIVE_ACK_SUCCESS`).

### 1.3 What the plugin does with the answer

* For `sync-supported-req`, the reply is final. The plugin first sends the watch's
  `specVersion` to the Reminder app (`gear-update-gear-info`, Impl:411; Helper:24-43),
  then replies. It does **not** relay the req.
* For `synctime-req`/`list-req`/`gear-update-ind` while unsupported, the plugin replies
  with the same `{support:false, reason}` body under the `-rsp`/`-ack` msgId, and
  drops the message (Impl:412-433).
* While supported, those three are relayed to the Reminder app (Impl:438-439). The
  plugin adds `connection_start_time = System.currentTimeMillis()` for `list-req` and
  `gear-update-ind` (Impl:237, 361-364). The plugin also flags compression
  availability (`SetIsCompressionAvailable`, Impl:110/125; Helper:143-155; RP:626-635).

### 1.4 Why the watch has sent nothing so far (UNKNOWN, with hypotheses)

The phone APKs do not show what makes the watch open channel 103 or send its first
`sync-supported-req`.

(Answered 2026-12-11 from the Watch3 firmware R850XXU1DWK2 and the real watch, REMINDER.md:
the watch's reminder service syncs only when the host vendor it stored is exactly "samsung".
With that, it starts each sync itself, from the second connection on. The hypotheses below
are kept as written.)

* INFERRED, likely: the watch's Reminder consumer only connects or asks after something
  tells it the phone has a Reminder app. That could be the phone-pushed
  `reminder-mobile-sync-supported-ind`, or the watch-side Reminder app being opened.
* Samsung's plugin can **initiate** the SAP service connection itself. When it has a
  queued phone→watch message and no socket, it runs `findPeerAgents()` →
  service-connection request (Impl:184-202 = `findPeer()`, 499-535).
* Experiment to try: on channel-103 availability, Watch Bridge (as provider) requests
  the service connection and sends
  `{"msgId":"reminder-mobile-sync-supported-ind","support":true,"specVersion":3}`.
  Then log what the watch sends back.

---

## 2. Message catalogue (both directions)

"Answer" = the message that answers it. Direction W→P = watch to phone.

### 2.1 Summary table

| msgId | Dir | Answer | Phone code |
|---|---|---|---|
| `reminder-sync-supported-req` | W→P | `reminder-sync-supported-rsp` (plugin) | Impl:404-433 |
| `reminder-mobile-sync-supported-ind` | P→W | `reminder-mobile-sync-supported-ack` | qe/b:554-558 |
| `reminder-synctime-req` | W→P | `reminder-synctime-rsp` | qe/b:160-164; M/SyncTimeBundle.java:33-41 |
| `reminder-list-req` | W→P | `reminder-list-rsp`, then the watch sends `reminder-list-ack` | qe/b:366-553 |
| `reminder-list-ack` | W→P | none. The phone applies the deferred DB changes | pe/c:277-285; GR:103-105 |
| `reminder-gear-update-ind` | W→P | `reminder-gear-update-ack` | qe/b:278-345 |
| `reminder-mobile-update-ind` | P→W | `reminder-mobile-update-ack` | qe/b:182-209; pe/c:286-297 |
| `reminder-notification-ind` | P→W | `reminder-notification-ack` | qe/b:346-365; CP:337-359 |
| `reminder-mobile-notiaction-ind` | P→W | `reminder-mobile-notiaction-ack` | RP:836-856; qe/b case -1661303378 (body lost) |
| `reminder-gear-notiaction-ind` | W→P | `reminder-gear-notiaction-ack` | qe/b:210-277; M/GearNotificationBundle.java:82-87 |
| `reminder-sort-option-updated-ind` | P→W | `reminder-sort-option-updated-ack` | qe/b:562-566; M/SortOptionBundle.java:26-51 |
| `reminder-space-category-req` | W→P | `reminder-space-category-rsp` | GR:111-115; pe/a.java:51-53; qe/b case -1949454863 (lost, INFERRED) |
| `reminder-space-category-mobile-update-ind` | P→W | `reminder-space-category-mobile-update-ack` | qe/b:170-178; M/SpaceCategoryBundle.java:46-68 |
| `reminder-image-req` | W→P | `reminder-image-rsp` | qe/b:145-156; M/ImagesBundle.java |
| `reminder-detailaction-ind`, `-cardaction-ind`, `-webaction-ind` | W→P | open on phone. The `-ack` only goes to a local broadcast | ve/b.java:31-111, 119-130 |

Msg-id mapping req→rsp is `GearBaseBundle.transferMessageId` (GBB:57-73). It maps
space-category-req→rsp, image-req→rsp, synctime-req→rsp, gear-update-ind→ack and
list-req→rsp. Every other id maps to itself.

Phone-side retry (the plugin): types 3 `mobile-update`, 4 `notification`,
5 `mobile-notiaction`, 6 `sort-option-updated` and 8 `space-category-mobile-update` are
resent up to 3× at 1 s intervals until the matching `-ack` arrives (REMINDER.md §4).

### 2.2 Watch → phone bodies (what the phone reads)

* **`reminder-sync-supported-req`**: `msgId`, `specVersion` (int).
* **`reminder-synctime-req`**: `msgId`, `specVersion`. The phone reads nothing else.
  INFERRED: a `sync_time` may be present. te/b:67 reads it, but only list-req uses it.
* **`reminder-list-req`**:
  * `msgId`, `specVersion`;
  * `sync_time` (long, ms): the watch's last sync time. **0 means "full resync"**:
    the phone marks every reminder dirty (qe/b:377-380; ue/g.java:121-123 → room/dao/hg.java:16
    `UPDATE reminder SET is_dirty_for_gear = 1 WHERE is_deleted_for_gear IS NOT 2`);
  * `isPagedRequest` (bool, optional; `ui/detail/add/utils/l.java:28-39`): the watch is
    asking for the next page after a cut `list-rsp` (§4.2);
  * `list` (array of reminder items, §3), optional: the watch's changed items
    (INFERRED).

  The phone reads `sync_time` with `getLong("sync_time")` (l.java:75-86; GRB:621-623).
* **`reminder-list-ack`**: `msgId`. Nothing else is read (pe/c:277-285).
* **`reminder-gear-update-ind`**: `msgId`, `specVersion`, `list` (items, §3). It is
  parsed with the same `GearReminderBundle.fromJSON` (GRB:609-627). A `sync_time`
  present here would be parsed but is unused.
* **`reminder-gear-notiaction-ind`**: `msgId`, and either `uuid` (string) or
  `uuid_list` (array of `{"uuid":string}`), plus `action` (string: `dismiss`,
  `snooze`, `show`, `cancel_snooze`) (M/GearNotificationBundle.java:36-54; actions qe/g.java:55-124).
  INFERRED: watch-originated snoozes reach the phone with snooze time 0, because
  `te.i(uuid, action)` has `j4=0` (te/i.java:24-26; qe/b:230).
* **`reminder-image-req`**: `msgId`, and any of:
  * `image_list: [{"name":string}]` (name as in the item's `image_list`, URL-encoded);
  * `app_image_list: [{"app_image":string}]`;
  * `web_image_list: [{"web_image":string}]`.

  These are phone file paths/names the phone itself sent (ImagesBundle.java:72-181).
* **`*-ack` from the watch**: only `msgId` is read (RP:375-455).
* **`reminder-detailaction-ind`**: `detail_intent` (uuid string) or `detail_intent_id`
  (int). **`reminder-cardaction-ind`**: `app_card_content_intent`.
  **`reminder-webaction-ind`**: `url` (ve/b.java:31-111).

### 2.3 Phone → watch bodies (exact key order)

All end with `"specVersion":3` (qe/j:63).

1. **`reminder-sync-supported-rsp`** (plugin): `msgId, support, reason[, specVersion]`
   (Impl:413-422).
   ```json
   {"msgId":"reminder-sync-supported-rsp","support":true,"reason":0,"specVersion":3}
   ```
   `reason`: 0 ok, 1 Reminder never launched, 2 exception/not installed, 3 Reminder
   too old for plugin, 4 Reminder ≤ 120100000 (REMINDER.md §2.1).
2. **`reminder-mobile-sync-supported-ind`**: `msgId, support, specVersion`
   (MobileSupportGearBundle:19-24).
   ```json
   {"msgId":"reminder-mobile-sync-supported-ind","support":true,"specVersion":3}
   ```
3. **`reminder-synctime-rsp`**: `msgId, sync_time, specVersion`. `sync_time` = phone
   pref `lastSyncTime` (SyncTimeBundle:33-41; tc/d.java:24-28).
   ```json
   {"msgId":"reminder-synctime-rsp","sync_time":1765400000000,"specVersion":3}
   ```
4. **`reminder-list-rsp`**:
   * `msgId`;
   * `sort`, `prev_sort` (only if sort ∈ {4,5}), `sorting_sequence` (only if sort == 5,
     constant `"1,6,3,4,2,7,5,0"`);
   * `sync_time`, `hasUnsyncedItem`, `list` (omitted if empty), `specVersion`.

   (GRB:717-764.) The bundle's msgId is still `reminder-list-req` when it is built, so
   the sort block is added and `transferMessageId` turns the id into `-rsp`
   (GRB:719-721; qe/b:544).
   * `sort` (int): sortingType mapped 2→0, 3→1, else unchanged, forced to 4 if not in
     {0,1,4,14,8,9,5,15,30} (GRB:726-735; oc/b.java:15). INFERRED meaning: Samsung
     list-sort codes. Partly answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2:
     `w-reminder-consumer` stores `sort`, `prev_sort` (only if present) and, for sort 5
     only, `sorting_sequence` (`RmdUtil::setListSort` / `setPrevListSort` /
     `setColorSort`); `libcommon.so` `RmdDBManager::getCompletedReminders` orders by
     sort code: 0 and 1 `modTime`, 2 and 3 `displayTime`, 5 `colorOrder` (the colour
     sequence), 8 `sortingTitle` (by name), 4 the default order with no `DESC` (INFERRED
     from the UI's `_sortByAlarmTime`: by alarm time). VERIFIED in the decompiled code
     for the completed list; the other codes (9, 14, 15, 30) were not traced. Watch
     Bridge's `sort` 4, `prev_sort` 0 is the default view.
   * `sync_time` (long ms) = `connection_start_time`, the phone clock when the req
     arrived (Impl:237). If the list was cut, it is the max `modified_time` of the
     items that were sent (pe/c:436-459).
   * `hasUnsyncedItem` (bool): true only when the list was cut for size
     (pe/c:457; GRB:759-761).
   ```json
   {"msgId":"reminder-list-rsp","sort":4,"prev_sort":0,"sync_time":1765400123456,
    "hasUnsyncedItem":false,"list":[ITEM,...],"specVersion":3}
   ```
5. **`reminder-gear-update-ack`**: `msgId, sync_time, list, specVersion`. `list` holds
   the items the watch sent (minus duplicates), with their final `uuid`s (GRB:744-764;
   qe/b:338-341).
6. **`reminder-mobile-update-ind`**: `msgId, sync_time, list, specVersion`. `sync_time`
   = phone `System.currentTimeMillis()` when composed (pe/a.java:70-73; qe/b:190-191).
   **A `sync_time` of 0 or a missing one makes the watch delete all its reminders**
   (Watch3 firmware R850XXU1DWK2, `w-reminder-consumer` `RmdWorker::__onReceiveUpdateInd`:
   "RmdDataClear", `removeAllReminders`; VERIFIED in the decompiled code). Likewise a
   `reminder-sync-supported-rsp` with `support:false` clears the synced reminders
   (`__onReceiveSyncSupportedRsp`).
7. **`reminder-notification-ind`** (an alert fired on the phone). Keys in order:
   * `msgId`, `uuid`;
   * `action` + (`item_status` only if action=="dismiss"), **or** `event_status`
     (only if ≠ −1);
   * spec ≥ 3 only: `rrule` (if non-empty), `next_to_alarm` (long ms),
     `is_rrule_changed` (bool);
   * `specVersion`.

   (M/GearNotificationBundle.java:82-114.) From NOTIFICATION_START there is no action.
   `event_status` = 2 when the alarm does not repeat, otherwise absent (CP:337-349;
   qe/b:359-364).
   ```json
   {"msgId":"reminder-notification-ind","uuid":"6f0c…","event_status":2,
    "next_to_alarm":0,"is_rrule_changed":false,"specVersion":3}
   ```
8. **`reminder-mobile-notiaction-ind`** (an alert dismissed or snoozed on the phone).
   INFERRED from the intent it is built from (RP:836-856), because the compose branch
   in qe/b is lost. It uses the same `GearNotificationBundle` shape:
   `msgId, uuid, action ("dismiss"|"snooze"), item_status (dismiss only; 1 if the
   reminder was completed, else 0)`, spec ≥ 3 rrule fields, `specVersion`.
9. **`reminder-gear-notiaction-ack`**:
   `{"msgId":"reminder-gear-notiaction-ack","specVersion":3}`. The empty bundle has a
   null msgId (GearNotificationBundle:84-87; qe/b:221-231).
10. **`reminder-sort-option-updated-ind`**: `msgId, sort, prev_sort?, sorting_sequence?,
    specVersion` (SortOptionBundle:26-51).
11. **`reminder-space-category-rsp`** / **`reminder-space-category-mobile-update-ind`**:
    `msgId, space_category_list?, specVersion` (SpaceCategoryBundle:46-68). Each entry,
    in order:
    * `space_id` (str), `group_id` (str), `space_type` (int), `space_name` (str),
      `space_color` (int);
    * `space_visible` (int), `space_contents_update_time` (long),
      `space_is_owned_by_me` (int), `space_members_count` (int), `space_status` (int).

    (SpaceCategoryBundle:30-43; types model/type/SpaceCategory.java:138-213.) Entries
    with `space_type==0` are skipped unless `space_id=="LOCAL_SPACE"` (:54).
12. **`reminder-image-rsp`**: `msgId`, then `image_list:[{"name","encoded_bitmap"}]`,
    `app_image_list:[{"app_image","encoded_bitmap"}]` and
    `web_image_list:[{"web_image","encoded_bitmap"}]`. Each list is omitted if empty
    (ImagesBundle:188-255).
    * `encoded_bitmap` = Base64 (NO_WRAP) of a JPEG at quality 40 (te/g.java:56-68).
      Sizes: 200 px for attachments, 180 for app cards, 60 for web cards
      (ImagesBundle:90,121,160).
    * Or `"-1"` if the image is missing or too large (:100-102).
    * The total is cut at `maxDataSize` (:50-62).

### 2.4 Compression and size limits

* **The Reminder app never gzips what it sends.** `re/c.java:54` prints the plain
  string.
  * gzip (`we/a.java:17-33`) is used only to *measure* an `image-rsp` when pref
    `isGearSyncSupportedCompression` is true (pe/c:477-582).
  * That pref is the plugin's `is_compression_available` (RP:626-635; Impl:110,125).
  * Its effect is limited to the Reminder-app side. The plugin gzips *inbound* data to
    the Reminder app when `list` has more than 100 entries (Impl:224-235;
    Helper:95-97). Nothing on the air is gzipped (REMINDER.md §1).
* **Size cap** for one phone→watch message: 256000 bytes. It is 1843200 bytes when the
  plugin's meta-data `gearSupportInterfaceVersion` is > 0 (pe/c:348-361; qe/i.java:11-24).
  * `j.c()` computes how many items to drop: `len - cap*len/bytes`, at least 1
    (qe/j.java:85-112).
  * The **newest** items are removed first: sorted by a key, reversed, then `limit(n)`
    (pe/c:380-432). INFERRED: the key `df.h(1)` is `modified_time`.
  * For Watch Bridge: keep each message under 256000 bytes unless the watch is known
    to accept more (UNKNOWN).

---

## 3. Reminder item schema (`list[i]`)

### 3.1 Phone → watch (GRB.toJSON, :693-770)

Order of keys, per item (Android JSONObject keeps insertion order):

| # | Key | Type | Notes / source |
|---|---|---|---|
| 1 | `uuid` | string | phone UUID (GRB:705) |
| 2 | `event_type` | int | after "migration" for old watch specs (GRB:557-606, see 3.3) |
| 3 | `item_status` | int | 0 unread, 1 read, 2 completed (GRB:482; model/type/Reminder.java:49-51) |
| 4 | `created_time` | long ms | (GRB:484; key `BundleKey.CREATED_TIME="created_time"`, sdk/.../share/BundleKey.java:10) |
| 5 | `modified_time` | long ms | (GRB:485; BundleKey.java:41) |
| 6 | `event_status` | int | alarm status, 0 if no alarm (GRB:487) |
| 7 | `time_dismissed` | long ms | alarm dismissedTime (GRB:488; ue/g.java:87-96) |
| 8 | `notification_time` | long ms | when the alert last fired (GRB:489) |
| 9 | `snooze_time` | long ms | 0 = not snoozed (GRB:490) |
| 10 | `item_color` | string | ARGB hex, see 3.4 (GRB:491) |
| 11 | `item_color_index` | int | 0–7 (GRB:492) |
| 12 | `text` | string | only if a Contents of type TEXT(1) exists; last one wins (GRB:448-453) |
| 13 | `title` | string | TITLE(4) content if present, else the first TEXT content; "" if none. Present whenever the contents list is non-null (GRB:441-464) |
| 14 | `check_list` | array of `{"text_item":string,"check_item":bool}` | only if there are CHECK(2) contents (GRB:454-467) |
| 15–19 | `group_id` (str/null), `space_id` (str, `"LOCAL_SPACE"` for local reminders: ue/g.java:112-114), `group_item_creator_name` (str), `group_item_modifier_name` (str), `group_item_synced` (bool) | | only if watch spec ≥ 2 (GRB:470-479, 494-496) |
| 20 | `alert_type` | int | **top level of the item**, for time/place/car alarms (GRB:299,327,357) |
| 21 | `alarm_items` / `location_items` / `occasion_car_items` | object | 3.2 |
| 22 | `dates_items` | object | `{"dates_start_time":long,"dates_end_time":long,"is_all_day":bool}` if the reminder has Dates (GRB:361-371) |
| 23 | `attached` | int | 1 if there are attached files, else 0 (GRB:374-375) |
| 24 | `is_deleted` | bool | tombstone (GRB:376) |
| 25… | web card: `url`, `web_title`, `web_description`, `web_thumbnail_path`; app card: `app_card_type` (int), `app_card_content_intent`, `app_card_info_1`, `app_card_info_2`, `app_card_info_3` | | each only if present (GRB:383-438) |
| | `image_list` | array of `{"name":URL-encoded file name}` | only if attached==1 (GRB:378-380, 510-528) |
| last | `watch_uid` | string | echoed if the watch gave one (GRB:711-714) |

App-card types (model/type/CardData.java:14-23): 1 video, 2 album, 3 message, 4 call,
5 notes, 6 radio, 7 web, 8 todo, 9 image. For 3/4/5/6, `app_card_info_3` is a fixed
thumbnail key such as `"appcard_thumbnail_phone"` (GRB:417-431).

**`alarm_items`** (time, event_type 1/4/7), keys in order (GRB:331-359):

* `gear_alarm_id` (int): the watch's alarm id, echoed back (`te.e.f39379d`; 0 for
  phone-made reminders);
* `time_to_alarm` (long ms, the alarm's remindTime);
* `repeat_weekdays` (int bitmask): only when the legacy repeat type is weekly (2) and
  more than one weekday is set (GRB:499-508);
* `repeat_type` (int): the legacy repeat type derived from the RRULE when possible
  (GRB:338-352);
* `rrule` (string): only if watch spec ≥ 3. It is an RFC 2445 RRULE whose UNTIL is
  converted from the phone's local zone to UTC (te/e.java:83-103).

**`location_items`** (place, event_type 2/5), keys in order (GRB:303-329):

* `transition` (int: 1 enter, 2 exit, 0 unknown; AlarmPlace.java:16-18),
  `prev_transition_type` (int);
* `latitude`, `longitude` (double), `address`, `locality` (str);
* `geofence_id` (int), `poi` (str), `type` (int, unified profile type);
* `during_option_start_time`, `during_option_end_time` (long);
* `repeat_type` (int; 10 = every time, Alarm.java:31).

**`occasion_car_items`** (car, event_type 3/6), keys in order (GRB:279-301):

* `occasion_type` (int; must be 1), `occasion_event_type`, `occasion_event_repeat_type`;
* `occasion_name`, `occasion_info1..3`;
* `during_option_start_time`, `during_option_end_time`;
* `repeat_type`.

### 3.2 Watch → phone (GRB.composeReminders, :186-259)

The phone reads these keys. `get*` means the key is required: if it is missing,
`JSONException` aborts the whole message.

* `uuid` (string, **required**, may be `""`). Empty → **new item**. The phone generates
  a random UUID and marks the item new. If `temp_repeat_id` (int) is present it is
  stored (GRB:194, 208-219).
* `is_deleted` (bool, required). If true, only `uuid` and `modified_time` are read
  and the item is a deletion (GRB:195-204). A delete with an empty uuid is ignored.
* Non-deleted items, required: `item_status` (int), `created_time` (long),
  `modified_time` (long), `event_status` (int), `item_color` (string, §3.4),
  `attached` (int) (GRB:220-236).
* Optional: `time_dismissed`, `notification_time`, `snooze_time` (long, default 0)
  (GRB:223-225).
* Contents (GRB:114-158):
  * `title` (string, cut to 512 chars). It becomes the TEXT(1) content.
  * `check_list` `[{"check_item":bool,"text_item":string}]`, both required per entry.
  * Web card: `url`, `web_title`, `web_description`, `web_thumbnail_path`.
  * App card: `app_card_type` (>0), `app_card_info_1..3`, `app_card_content_intent`.
* Alarm, by `event_type` (int, **required**) (GRB:61-112):
  * 1/4: `alarm_items{gear_alarm_id (req), repeat_type (req), alert_type (opt, −1),
    time_to_alarm (req), repeat_weekdays (opt), rrule (opt; used when repeat_type==5)}`.
    For repeat_type 1–4 the phone builds its own RRULE from time+weekdays (GRB:70-71).
  * 2/5: `location_items{repeat_type, transition, latitude, longitude, geofence_id`
    (required)`, alert_type, prev_transition_type, address, locality, poi,
    during_option_*`(optional)`}` (GRB:89-99).
  * 3/6: `occasion_car_items{repeat_type, occasion_type, occasion_event_type,
    occasion_event_repeat_type`(required)`, …}` (GRB:100-110).
  * **Asymmetry (VERIFIED):** the phone *writes* `alert_type` at item level but
    *reads* it inside `alarm_items`. INFERRED: the watch writes it inside. If it is
    missing, the phone uses 16 when inserting (qe/g.java:213-215).
  * `event_type` 7 is not handled when parsing watch input (GRB:62-111), so it is
    dropped. INFERRED: the watch never sends 7.
* `dates_items{dates_start_time (req), is_all_day (opt, default true)}`. **Bug
  (VERIFIED):** `dates_end_time` is ignored and the end time is set to the start time
  (GRB:164).
* `group_id`, `space_id`, `group_item_creator_name`, `group_item_modifier_name`
  (strings, optional) (GRB:168-184).
* `image_list [{"name":URL-encoded}]` read only if `attached==1` (GRB:236-240, 530-551).
* `watch_uid` (string, optional). It is kept and echoed back in the ack/rsp
  (GRB:242-254, 711-714).

### 3.3 Enumerations

* **event_type** (Alarm.java:43-54):
  * 0 none, 1 time, 2 place, 3 occasion-car;
  * 4 time with RRULE, 5 place v2 (with a during-window), 6 car v2;
  * 7 time RRULE v2. Phone-internal: 8–11 (place/occasion "or time/all-day").

  Migration when sending (GRB:557-606, partly damaged by jadx, INFERRED in detail):
  * spec < 3: 4 → 1 if the RRULE maps to a legacy repeat, else 0; 7 → 1.
  * spec < 2 or no during-window: 5 → 2, 6 → 3.
  * No alarm → 0.
* **repeat_type** (Alarm.java:31-39):
  * 0 once, 1 every day, 2 every week, 3 every month, 4 every year;
  * 5 RRULE, 6 every minute, 7 every hour, 10 location every time.
* **repeat_weekdays** bits (AlarmTime.java:24-43): SUN 0x1000000, MON 0x100000,
  TUE 0x10000, WED 0x1000, THU 0x100, FRI 0x10, SAT 0x1.
* **alert_type** (Alarm.java:69-72): −1 none, 0 weak, 16 moderate (default), 17 strong.
  Note: 17 also triggers the Buds gesture path (CP:323).
* **item_status** (Reminder.java:49-51): 0 unread, 1 read, 2 completed. A new
  watch item with status 2 gets event_status 3 (qe/g.java:220-222).
* **event_status** (Alarm.java:170-174): 0 not activated, 1 activated (the alarm is
  armed: `activateAlarmInfo()`, qe/g:223-225), 2 expired, 3 not set.
* **is_all_day**: JSON bool.
* **sort**: see §2.3 item 4.

### 3.4 `item_color` (GBB:31-53 and 75-100)

| index | `item_color` | name (Reminder.java:31-38) |
|---|---|---|
| 0 (and <0, unknown) | `FFFAFAFA` | none |
| 1 | `FFE35D49` | red |
| 2 | `FF3CA1FF` | blue |
| 3 | `FFFFC107` | yellow |
| 4 | `FF96CE1F` | green |
| 5 | `FF8C56E6` | purple |
| 6 | `FFFC9636` | orange |
| 7 | `FF4BB6C4` | turquoise |

The phone sends both `item_color` and `item_color_index`. It reads only `item_color`;
an unknown string maps to 0.

### 3.5 Times and zones

* `created_time`, `modified_time`, `time_to_alarm`, `time_dismissed`,
  `notification_time`, `snooze_time`, `next_to_alarm` and `sync_time` are Java
  `long` ms since the Unix epoch. INFERRED: they come from `System.currentTimeMillis()`
  and AlarmManager times, so they are absolute instants with no zone.
* `rrule`: RFC 2445 text. The UNTIL part is converted to UTC before sending
  (te/e.java:94-99). INFERRED: DTSTART is not in the string; the base time is
  `time_to_alarm`.
* `dates_items` times: INFERRED UTC-based (Dates compares them with
  "currentTimeByUTC", model/type/Dates.java:82). For all-day items, INFERRED UTC
  midnight. UNKNOWN: confirm with a capture.

### 3.6 Identity: `uuid`, `temp_repeat_id`, `watch_uid`, `gear_alarm_id`

* `uuid`: the phone's primary key, a random `UUID.toString()`. The phone always owns
  UUID creation (GRB:209-212).
* `temp_repeat_id` (int, watch→phone only): the watch's temporary id for a new item.
  It is used **only to drop retransmissions** of a `gear-update-ind`.
  * The phone keeps a map temp_id→uuid in pref file `gear_preferences_temp_id`. If the
    same temp id arrives again, it reuses the uuid and treats the item as an update,
    not a new item (qe/b:293-324).
  * The map is cleared when a `reminder-list-ack` arrives (tc/d.java:49-55; GR:103-105).
  * **`temp_repeat_id` is not echoed back** (GRB toJSON has no such key).
* `watch_uid` (string): the watch's own id for the item, echoed back. INFERRED: this is
  how the watch maps its new item to the uuid in `gear-update-ack` / `list-rsp`. With
  no `watch_uid`, the watch would have to match on `created_time` (INFERRED).
* New items without a `temp_repeat_id`: the phone looks up a reminder with the same
  created+modified time and drops the duplicate (qe/b:325-334; the condition is
  damaged in jadx, INFERRED). On insert it checks the same thing again
  (qe/g.java:198-228, `[addReminder] same reminder received`).
* `gear_alarm_id`: the watch's alarm id, round-tripped in `alarm_items`.

### 3.7 Deletions

* Watch→phone: `{"uuid":…,"is_deleted":true,"modified_time":…}` (GRB:195-204). The
  phone deletes it from its DB after acking (qe/g.java:194-195, 745-748).
* Phone→watch: the item is sent with `"is_deleted":true` and its other fields. The
  phone keeps a tombstone using `is_deleted_for_gear` (0 live, ≠0 deleted-for-gear,
  2 = tombstone already delivered: INFERRED from the queries qe/b:608/787 and
  room/dao/hg.java:16).

### 3.8 Images, check lists, groups/spaces

* **check_list**: see 3.1 #14 and 3.2.
* **Images**: items carry only names (`image_list[].name`, URL-encoded). The watch
  fetches the pixels with `reminder-image-req` → `reminder-image-rsp` (§2.3 #12). The
  plugin rewrites `/files/`↔`/original/` in `app_image`/`web_image` paths
  (REMINDER.md §2.1).
* **Groups/spaces** (Samsung shared "groups"):
  * per item: `group_id`, `space_id`, `group_item_*` (spec ≥ 2);
  * space list: `reminder-space-category-rsp`.

  Local reminders have `space_id="LOCAL_SPACE"`. Shared groups need a Samsung account
  (§5).

---

## 4. Sync algorithm (phone side)

### 4.1 State the phone keeps (pref file `gear_preferences`, tc/d.java)

* `lastSyncTime` (long): returned in `synctime-rsp`. It is set after a successful send
  of a watch-initiated message, to `connection_start_time` or to the cut time
  (pe/c:1404-1422, tc/d:68-71).
* `partialSyncTime` (long): set after a cut list. The next query uses
  `min(requestedSyncTime, partialSyncTime)` (qe/b:588-592; pe/c:459,462).
* `lastConnectedGearId`: on first contact with no id, `lastSyncTime` is set to 1
  (pe/c:206-208).
* `isListAckReceived`, `force_sync_version`.
  * If `force_sync_version < 1` when a space-category-req arrives, the phone marks
    everything dirty (pe/c:299-302). The value is set to 1 on list-ack (pe/c:282).
* Per reminder (DB columns): `is_gear_synced`, `is_dirty_for_gear`,
  `is_deleted_for_gear`, `last_modified_time`.

### 4.2 `reminder-list-req` → `reminder-list-rsp` (qe/b:366-553)

1. Parse the watch items (§3.2) and `sync_time`. If `sync_time==0`, mark all reminders
   dirty (qe/b:377-380).
2. **Phone delta** = SQL (qe/b:608, spec < 2; qe/b:787 allows `group_type < 2`):
   ```sql
   SELECT * FROM reminder WHERE (last_modified_time > ? AND ((is_gear_synced = 1 AND is_deleted_for_gear != 2)
     OR (is_gear_synced = 0 AND is_deleted_for_gear != 0)) AND group_type = 0)
     OR (is_dirty_for_gear = 1 AND group_type = 0) ORDER BY last_modified_time ASC LIMIT 1000
   ```
   So the rsp is **a delta since the requested time, plus everything dirty**. It is not
   the full list, unless `sync_time` is 0. Max 1000 rows per page.
3. Merge each watch item `w` (qe/b:393-511), using phone copy `p` looked up by uuid:
   * **New on the watch** (empty uuid): put it in the rsp with the new uuid. It is
     queued to be inserted into the phone DB.
   * **Not on the phone**: put it in the rsp. It is queued to be applied unless it is a
     deletion.
   * **Both exist**:
     * `p.modified_time > w.modified_time`: **the phone wins**; `p` goes into the rsp.
     * `<`: **the watch wins**; `w` goes into the rsp and to the DB.
     * Equal: `w` is echoed, and snooze/dismiss state is reconciled (qe/b:449-490).
   * Notification reconciliation (`show`/`dismiss`/`snooze`/`cancel_snooze`) compares
     `notification_time` with `time_dismissed`/`modified_time` and `snooze_time`
     (qe/b:69-96, 462-490).
4. Add every phone-delta item that is not already in the result (qe/b:512-543).
5. Send `reminder-list-rsp`. **The DB changes are not applied yet.** They are kept in
   `pe.c.f36213a` (pe/c:1390-1391). They are applied when `reminder-list-ack` arrives
   (pe/c:277-285), or when the next `list-req` has `isPagedRequest:true`
   (pe/c:270-275). Applying means:
   * insert new items;
   * update changed ones;
   * delete tombstones;
   * mark sent items `is_gear_synced=1, is_dirty_for_gear=0` (qe/g.java:181-815);
   * apply notification actions (qe/g.java:817-846);
   * then a Samsung Cloud sync is triggered (qe/g.java:751-752).
6. **Paging** (INFERRED flow):
   * if the JSON exceeds the size cap, the newest items are dropped;
   * `hasUnsyncedItem:true`, and `sync_time` = max modified time of what was sent
     (pe/c:436-459);
   * the watch is expected to send another `list-req` with `isPagedRequest:true` and
     that `sync_time`.

### 4.3 `reminder-gear-update-ind` → `reminder-gear-update-ack` (qe/b:278-345)

* The watch pushes its edits. The phone assigns uuids to new items (deduping with
  temp ids) and replies with **all the items it accepted, using final uuids** and
  `sync_time = connection_start_time`.
* Then, *after* the ack is sent, it applies them to the DB **without comparing
  modified times**. The watch version overwrites the phone, including `time_created`
  and `last_modified_time` (qe/g.java:360-391; pe/c:1396-1401).
* If the phone's `lastSyncTime==0` (data cleared), `connection_start_time` is forced
  to 0 (te/b.java:68-71).

### 4.4 `reminder-mobile-update-ind` (qe/b:182-209; pe/a.java:34-77)

* **Trigger:** any local reminder DB change calls `pe.a.a(0, ctx)`, debounced 150 ms.
* Content = the same SQL delta since `lastSyncTime` (`c(tc.d.c(ctx), …)`). It is not
  sent if empty.
* Every item is flagged; `is_deleted` = the deleted-for-gear tombstone.
* The watch answers `reminder-mobile-update-ack` (msgId only). The phone then marks
  those items synced/delivered (pe/c:286-297 → qe/g.b).
* INFERRED: the watch applies each item by uuid, with a delete when `is_deleted`.

### 4.5 What the acks carry: `se.a` (se/a.java)

* `se.a` = `DeviceUpdateData(receivedMessageId, gearReminderList,
  notificationActionInfoList)` (se/a.java:10-54). It is **phone-internal only**. It
  holds the DB changes to apply once the watch's ack arrives (list-rsp, mobile-update)
  or right after the send (gear-update-ack, gear-notiaction-ack).
* On the wire, the watch's acks carry only `msgId` as far as the phone reads.
* The phone's `gear-update-ack`/`list-rsp` carry the item list described above.

### 4.6 Notifications

* **Phone alert fires** → `reminder-notification-ind` (§2.3 #7; CP:313-359). Watch →
  `reminder-notification-ack`.
* **User acts on the phone** → `reminder-mobile-notiaction-ind` with `action`
  dismiss|snooze (RP:836-856). Watch → `reminder-mobile-notiaction-ack`.
* **User acts on the watch** → `reminder-gear-notiaction-ind` `{uuid|uuid_list,
  action}`. The phone replies `reminder-gear-notiaction-ack` and applies the action
  (qe/g.java:55-124):
  * `snooze` → snooze alarm;
  * `dismiss` → dismiss alarm;
  * `show` → re-show the notification;
  * `cancel_snooze`.
* Snooze/dismiss state also travels in the item fields `snooze_time`,
  `time_dismissed` and `notification_time` during list sync (§4.2 step 3).
* Phone-side Wear OS snooze is fixed at +15 min (GR:218-247). That is the Wear OS path,
  not Tizen.

---

## 5. Minimum phone side for Watch Bridge

Goal: reminders created on the watch reach the phone, and phone reminders show on the
watch.

**Must implement** (channel 103, plain JSON, `specVersion:3` last):

1. `reminder-sync-supported-req` → `{"msgId":"reminder-sync-supported-rsp","support":true,"reason":0,"specVersion":3}`.
2. Optionally, on connect, push `{"msgId":"reminder-mobile-sync-supported-ind","support":true,"specVersion":3}`,
   and accept the `-ack`. Only before the first sync: a watch that already syncs deletes all
   its reminders when it gets it (REMINDER.md). It is not the trigger (§1.4).
3. `reminder-synctime-req` → `{"msgId":"reminder-synctime-rsp","sync_time":<lastSyncTime>,"specVersion":3}`.
4. `reminder-list-req` → `reminder-list-rsp`:
   * `{msgId, sort:4, prev_sort:0, sync_time:<now>, hasUnsyncedItem:false, list:[…], specVersion:3}`;
   * the list holds items changed since the requested `sync_time` (all items if 0),
     plus the watch's new items echoed with assigned `uuid` and the `watch_uid`
     echoed back;
   * resolve conflicts by `modified_time`;
   * store `lastSyncTime=<now>`;
   * commit on `reminder-list-ack`.
5. `reminder-gear-update-ind` → `reminder-gear-update-ack`
   `{msgId, sync_time:<now>, list:[accepted items with uuids, watch_uid echoed], specVersion:3}`.
   Then store or delete them. Dedupe on `temp_repeat_id`.
6. `reminder-mobile-update-ind` when the phone store changes (items since lastSyncTime,
   tombstones with `is_deleted:true`). Retry until `reminder-mobile-update-ack`
   (1 s × 3, as the plugin does).

**Minimum item fields** to send (types §3.1):

* `uuid, event_type, item_status, created_time, modified_time, event_status`;
* `time_dismissed, notification_time, snooze_time`;
* `item_color, item_color_index, title`;
* `attached:0, is_deleted`;
* for timed reminders: `alert_type` + `alarm_items{gear_alarm_id, time_to_alarm,
  repeat_type[, repeat_weekdays][, rrule]}`;
* `group_id/space_id…` only if the watch spec is ≥ 2.

Send `space_id:"LOCAL_SPACE"` for local items (INFERRED to be expected by spec ≥ 2
watches).

**Can be skipped at first** (answer with an empty or minimal object, or ignore):

* `reminder-image-req`: reply `{"msgId":"reminder-image-rsp","specVersion":3}`.
* `reminder-space-category-req`: reply `{"msgId":"reminder-space-category-rsp","specVersion":3}`.
  INFERRED: a reply with no list. It may also need a `LOCAL_SPACE` entry
  `{space_id:"LOCAL_SPACE", group_id:?, space_type:0, …}` (UNKNOWN which fields the
  watch requires).
* sort-option ind;
* the notification ind/notiaction messages: the watch can raise its own alarms from
  `alarm_items` (INFERRED). Ack `reminder-gear-notiaction-ind` with
  `{"msgId":"reminder-gear-notiaction-ack","specVersion":3}`.
* detail/card/web action inds.

**Dependencies on Samsung services, accounts or apps:**

* *Samsung Reminder app*: replaced entirely. Its role (the store plus the composer) is
  what this document specifies.
* *Samsung account / Samsung Cloud*: used only for the cloud sync triggered after an
  update (qe/g.java:751-752) and for **shared groups/spaces** (`group_type=1`, the
  `group_item_*` fields, the space list). Not needed for local reminders. Send only
  `LOCAL_SPACE` items.
* *No Samsung server* is contacted in the watch protocol itself. Images are encoded
  locally (te/g.java).
* Buds/hearable, Band (`from_band`, BandNotificationBundle) and Wear OS
  (`WEAR_DATA_RECEIVED`) are other device paths. They are not used by a Tizen watch.

---

## 6. UNKNOWN / open points

* ~~What makes the Watch3 start talking on channel 103 (§1.4).~~ Answered: the host vendor
  "samsung" (REMINDER.md). Watch-side behaviour for each `reason` value: any
  `support:false` turns sync off, and the `reason` is only logged (REMINDER.md §7).
* Whether the watch sends `sync_time` in `synctime-req`, and exactly which items its
  `list-req.list` contains (all of them, or the changed ones).
* Whether the watch relies on `watch_uid` or `created_time` to match new items to
  uuids.
* Exact `sort` code meanings (partly answered, §2 item 4: 0/1 modified time, 2/3 display time, 4 default, 5 colour order, 8 name); the `space_type`/`space_status` values.
* The compose branches lost in jadx: `reminder-mobile-notiaction-ind` and
  `reminder-space-category-req` (qe/b:101-108 comments). The bodies are INFERRED from
  the intents and the sibling branches.
* The `extractMigratedEventType` details for spec < 3 (jadx-duplicated blocks,
  GRB:553-606).
* The maximum message size the watch accepts (Samsung uses 256000 or 1843200 bytes).
* Next step: capture a full real exchange from the watch's own log over sdb (see the memory
  note "watch-log-over-sdb"); the watch sends `sync-supported-req` once the host vendor
  is "samsung".
