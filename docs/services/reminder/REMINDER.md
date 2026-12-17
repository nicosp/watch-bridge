# Reminder service (`/system/reminder`) — protocol spec

Reverse-engineered from the Watch3 plugin package
`com.samsung.accessory.saproviders.sareminder` (jadx output). The implementation class
named in the decoded service XML (`res/XpG.xml`, `reminder_provider`) is
`com.samsung.accessory.saproviders.sareminder.SAReminderProviderImpl`. The phone is
the **PROVIDER** on channel **103** (`REMINDER_DATA_CHANNEL_ID = 103`,
SAReminderConstants.java:47; `send(103, ...)`, Impl:269). Transport, SAP encryption,
fragmentation and compression below the socket are handled by lower layers (see
../../sap, ../SAP-REGISTRY.md).

**The schema is now known:** [REMINDER-APP.md](REMINDER-APP.md) specifies the Reminder app's side
(every message, the item format and the sync algorithm), from Samsung Reminder 12.8.05.24. The
companion plugin opens the reminder connection itself when the phone has something to send
(`findPeer`, Impl:189-202), so a phone that never does is never asked.

**Watch Bridge:** reminders are kept in [Tasks.org](https://tasks.org) (15.12 or later, through its
API `content://org.tasks.api/v0`, documented in the app's `CONTENT_PROVIDER.md`), in a task list of
their own, "Watch reminders" (`ReminderSync` and `ReminderTask` here, `ReminderBridge` in the app).
The list is found by name, so it can be moved to a synced account; otherwise it is made in the
local account (Tasks.org must have been opened once). The switch is off by default. Turning it on
asks to install Tasks.org if it is missing, then for its task permissions. With it on, the phone
opens the reminder connection when the watch connects, and pushes Tasks.org changes. With it off,
the watch hears "not supported", as from Samsung's plugin without Samsung Reminder.

Mapping: title (Tasks.org needs one: an empty watch title is written as "Reminder" and goes back
empty), due date and all-day, repeat as `recurrence` (RRULE), done as `completed_at`, and the check
list as Markdown task-list lines in the notes (`- [ ] text`, `- [x] text`). Completing a repeating
task in Tasks.org moves it to its next date; the watch does that itself and sends the new date, so
Watch Bridge writes the completion of one-off reminders only.

Earlier versions kept reminders in OpenTasks, which is no longer developed (DAVx⁵ recommends
Tasks.org or jtx Board instead). On the first sync after the update, the reminders Watch Bridge
remembers are written once into Tasks.org; the OpenTasks list is left as it was.

* **Tested on the emulator against Tasks.org 15.14.2** (2026-12-11): the copy from OpenTasks of a
  reminder made on the watch (title and due time kept, nothing sent back to the watch).
* **Tested earlier against OpenTasks 1.4.2** (watch messages injected with `DebugInject`):
  new reminders from the watch with a time, a weekly repeat and a check list (OpenTasks shows the
  `[ ]`/`[x]` notes as a check list); edits; deletions; a full list request; a task completed,
  created and deleted in OpenTasks becoming the right `reminder-mobile-update-ind`. None of these
  echo back to the watch.
* **Not working with a Galaxy Watch3 while the vendor is not "samsung" (R850XXU1DWK2).** The watch refuses the connection: after
  16 s, status 1. The request starts the watch's reminder service (`com.samsung.w-reminder-consumer`,
  version 2.0.43, launched at each connection too), which logs only
  `RmdConsumerApp.cpp: onAppControl > stop RmdSyncSupported` and then
  `RmdSapAgent.cpp: connect > __localAgentId is invalid : 0`. It decides "sync not supported"
  before any reminder message, and has never sent the phone one. Ruled out: our service record
  (same as Samsung's: `reminder_provider`, version 2, channel 103); opening Reminder on the watch
  first; a phone package the watch requires (its DeviceStatus names none for Reminder).
* **Why: the watch syncs reminders only with a Samsung phone.** In the R850XXU1DWK2 firmware,
  `RmdConsumerApp::onCreate` (w-reminder-consumer) calls `RmdSyncHelper::isConnectedWithOurCompany()`
  (libcommon.so), which reads the watch setting `db/wms/host_status/vendor` and compares it with
  `"samsung"` (exact, lower case). When it doesn't match, the app logs "stop RmdSyncSupported",
  turns sync off and deletes synced reminders. The watch takes that setting from the vendor in the
  phone's device status. About 45 other watch components read the same setting (calls, messages,
  contacts, notifications, health, the store, firmware updates, location), so reporting "samsung"
  changes much more than reminders.
* **Works with vendor "samsung" (2026-12-11, Galaxy Watch3 R850XXU1DWK2).** Watch Bridge now reports
  "samsung" by default (the ECG/BP app also needs it: docs/services/ecg/ECG.md). Developer options →
  Compatibility options → "Phone maker told to the watch" can still pick this phone's maker or "Google".
  The watch reads the vendor when the device status arrives, after its reminder service has
  already checked it, so sync starts from the second connection on. Then the watch starts each sync
  itself: `sync-supported-req`, `space-category-req`, `list-req` (since 0: at each connection it
  removes its synced reminders and takes the phone's list again), `list-ack`. Watch Bridge sends
  `mobile-sync-supported-ind` only before the first sync, as Samsung's phone does: a watch that
  already syncs deletes all its reminders when it gets it. Seen on the watch with "samsung": the
  notification service treats the phone as a Samsung phone, and the music-control service restarts
  when the vendor changes; no new errors in the watch's log during a connection. What the phone
  starts works the same with "samsung" (2026-12-11, watch log compared): notifications, an SMS, a
  calendar event, a contact change, an incoming and missed call (the watch sends the same
  Samsung-only call requests as with any vendor), the call log and a picture sent to the gallery.
  A reminder created on the watch arrives on its own: the watch opens the service and sends
  `reminder-gear-update-ind`, and the reminder appeared in OpenTasks' "Watch reminders" list (now Tasks.org) with
  its due time (2026-12-11, after a factory reset set up with "samsung").

Paths are relative to `plugin-src/sources/com/samsung/accessory/saproviders/sareminder/`.
`Impl` = `SAReminderProviderImpl.java`. `Impl†` = the same class re-decompiled with
`--show-bad-code` at
`scratchpad/rd-rem1/sources/com/samsung/accessory/saproviders/sareminder/SAReminderProviderImpl.java`
(needed for `onDataAvailableOnChannel`, Impl†:210-296). `Helper‡` = `SAReminderHelper`
decompiled in fallback mode at `scratchpad/rd-rem3/...` (needed for
`extractTypeFromMessageId`, which normal jadx shows as an empty `switch`).
`scratchpad` = `$RE`.

Tags: **VERIFIED** = read from code. **INFERRED** = reasoned. **UNKNOWN** = not in
phone-plugin code.

## 0. Summary

**The plugin is a dumb relay.** It does not build or parse reminder data. It
forwards every watch message to the Samsung **Reminder** app
(`REMINDER_PACKAGE = "com.samsung.android.app.reminder"`, Constants:50). It does this
through that app's ContentProvider `content://com.samsung.android.app.reminder`
(`call(..., "gear-method-command", "gear-message", bundle)`, Impl†:286) or, for older
Reminder versions, through an explicit broadcast to
`com.samsung.android.app.reminder.gear.receiver.GearReceiver` (Impl:218-240). Every
phone→watch payload is **produced by the Reminder app** and handed to the plugin as
a JSON file URI or a byte array (SAReminderProvider.java:52-74).

**So the reminder JSON schema is not in this APK.** The only thing the plugin decides
itself is the **"sync supported?" handshake**. On a phone without Samsung Reminder,
that handshake always answers **`support:false, reason:2`**, and that is all Samsung's
own plugin does there (§3).

---

## 1. Framing (VERIFIED)

* **Plain UTF-8 JSON, no header byte.** Outgoing: `sAReminderProviderConnection.send(103, str.getBytes());`
  (Impl:269). That is **`send()`, never `secureSend()`** (grep: no `secureSend` in the
  package). Incoming: `if (i != 103) return; String str = new String(bArr);` (Impl:390-393).
* The type is the `"msgId"` string: `SAReminderHelper.getMessageId(str)` =
  `new JSONObject(str).getString("msgId")` (Helper:20-22, utils/SAJsonUtils.java:39-46).
  A message without `msgId` is dropped (Impl:398-402). Dispatch compares the parsed
  `msgId` with `equalsIgnoreCase`, not substrings.
* Compression exists **only on the plugin→Reminder-app leg**, not on the air. GZip is
  used if `list` has more than 100 entries (Helper:95-97, Impl:224-235). The plugin
  never compresses what it sends to the watch (VERIFIED: `send()` takes the raw string).

## 2. Message catalogue (msgId strings: contract/SAIntentContract.java:26-56)

The direction is VERIFIED from where each ID is used. "Retry type" refers to the
plugin's retry machinery (§4).

**Watch → phone:**

| msgId | Plugin handling | Evidence |
|---|---|---|
| `reminder-sync-supported-req` | the plugin answers itself (§3) | Impl:404-433 |
| `reminder-synctime-req` | if unsupported, the plugin answers `reminder-synctime-rsp {support:false}`. Otherwise it is relayed to the Reminder app | Impl:404-433 |
| `reminder-list-req` | as above, → `reminder-list-rsp`. The relay adds `connection_start_time` | Impl:404-433, 361-364 |
| `reminder-gear-update-ind` (a reminder edited on the watch; retry type 7) | as above, → `reminder-gear-update-ack` | Impl:404-433; Helper:45-63 |
| `reminder-space-category-req` | relayed. The Reminder app replies `reminder-space-category-rsp` | Helper:77-93 |
| `reminder-webaction-ind`, `reminder-cardaction-ind`, `reminder-detailaction-ind` | turns the phone screen on, then relays ("open on phone") | Impl:435-437 |
| `reminder-gear-notiaction-ind` | relayed (action on a reminder alert on the watch) | SAIntentContract:30 |
| acks: `reminder-mobile-update-ack` (3), `reminder-notification-ack` (4), `reminder-mobile-notiaction-ack` (5), `reminder-sort-option-updated-ack` (6), `reminder-space-category-mobile-update-ack` (8) | stop the phone-side retry of that type, then relay | Helper:45-63 (`extractTypeFromGearMessage`); Impl†:215-216 |
| `reminder-mobile-sync-supported-ack` | constant only, no code path | SAIntentContract:38 (INFERRED W→P) |

**Phone → watch** (the Reminder app builds them, the plugin `send()`s them):

| msgId | Retry type | Evidence |
|---|---|---|
| `reminder-sync-supported-rsp` | – (built by the plugin) | Impl:413-424 |
| `reminder-list-rsp`, `reminder-synctime-rsp`, `reminder-gear-update-ack`, `reminder-space-category-rsp` | – | Helper:77-93 (`transferMessageId`) |
| `reminder-image-rsp`, `reminder-gear-notiaction-ack` | – | Impl:335 (`isSendSuccessRequired` list) |
| `reminder-mobile-update-ind` (phone reminder DB changed) | 3 | Helper‡ `extractTypeFromMessageId` |
| `reminder-notification-ind` (reminder alert fired on the phone) | 4 | Helper‡ |
| `reminder-mobile-notiaction-ind` (alert acted on, on the phone) | 5 | Helper‡ |
| `reminder-sort-option-updated-ind` | 6 | Helper‡ |
| `reminder-space-category-mobile-update-ind` | 8 | Helper‡ |
| `reminder-mobile-sync-supported-ind` | – | constant only (INFERRED P→W) |

Helper‡ mapping (fallback decompile, VERIFIED): `mobile-notiaction-ind→5`,
`space-category-mobile-update-ind→8`, `mobile-update-ind→3`, `notification-ind→4`,
`sort-option-updated-ind→6`, anything else → 0.

### 2.1 Fields the plugin itself reads or writes (VERIFIED)

* `reminder-sync-supported-rsp` (and the "unsupported" form of
  `-list-rsp`/`-synctime-rsp`/`-gear-update-ack`), Impl:413-422:
  ```json
  {"msgId":"reminder-sync-supported-rsp","support":false,"reason":2}
  ```
  `support` is a bool. `reason` is an int: **0** ok, **1** Reminder never launched,
  **2** exception (Reminder not installed, or the provider call failed), **3** the
  Reminder version is too old for the installed Gear plugin, **4** unsupported
  Reminder version (≤120100000) (Impl:618-678). `specVersion` is an int that is
  added **only if > 0**. It comes from the Reminder app's manifest meta-data
  `com.samsung.android.app.reminder.gearSpecVersion` (Impl:419-422, 464-475).
* Watch requests may carry `specVersion` (int). The plugin forwards it to the Reminder
  app (`optInt("specVersion", -1)`, Helper:35). Required: no. A Watch3 always sends
  `specVersion` 3 in `reminder-sync-supported-req` (answered 2026-12-14 from the
  firmware R850XXU1DWK2, `w-reminder-consumer`, VERIFIED in the decompiled code).
* Inside phone→watch payloads the plugin rewrites:
  * `list[i].app_card_info_2` = the phone number taken from `list[i].app_card_content_intent`
    with regex `(tel:|intent:).[0-9|\-|\+]*#`, when `app_card_type == 4` (a "call"
    card) (utils/SAJsonUtils.java:107-142).
  * `web_image_list[i].web_image` and `app_image_list[i].app_image` are phone file
    paths, with `/files/`→`/original/` going to the watch and the reverse coming back
    (Reminder versionCode ≥ 10.0) (SAJsonUtils:72-104; Impl:169; Impl†:222-227).
  * The top level has `list` (an array of reminders) (Helper:95-97).
* Everything else in the reminder items (titles, times, repeat, completion,
  categories/"spaces", images) is **UNKNOWN from this APK**. It lives in the Reminder
  app (`com.samsung.android.app.reminder`, `...gear.*`).

## 3. Flow and the non-Samsung gate (VERIFIED)

1. The watch connects. `onServiceConnectionRequested` → accept (Impl:490-496). For
   `Gear S2`/Gear O/`Gear A` names it clears a Reminder "gm_ignore" flag
   (Helper:169-183).
2. The watch sends `reminder-sync-supported-req` (or directly
   list/synctime/gear-update). The plugin computes `mSyncSupported =
   getSyncSupportedStatus()` (Impl:111, 404-410):
   ```java
   PackageInfo packageInfo = packageManager.getPackageInfo("com.samsung.android.app.reminder", 0);
   if (packageInfo.versionCode > 120100000 && SAReminderHelper.getReminderIsSyncSupported(...)) { ... }
   ...
   } catch (Exception e4) { this.mSyncFailReason = 2; ... return false; }
   ```
   (Impl:618-677). **On a phone without Samsung Reminder,
   `NameNotFoundException` → `reason = 2`, `support = false`.** For
   `reminder-sync-supported-req`, and for the other three when unsupported, the plugin
   replies immediately and does **not** relay (Impl:412-433).
3. When supported: the watch's request is relayed to the Reminder app. Its reply comes
   back through `SAReminderProvider.call("gear-method-command","gear-message",
   {msgId, sequence_number, json_file_uri})` → `onStartCommand` → `send()` (Impl:141-182).
   Phone-side changes or alerts are pushed the same way (`*-mobile-*-ind`,
   `notification-ind`).

**Samsung-device gates:** there is no `isSecDevice()`/`MANUFACTURER` check in
`sareminder` (VERIFIED: grep). The gate is simply *"is the Samsung Reminder app
installed, new enough, launched at least once, and does it report
`is_gear_sync_supported`"* (Impl:618-677; Helper:99-123). The Reminder app's provider
and broadcast are protected by `com.samsung.android.app.reminder.permission.RECEIVE_GEAR_DATA`
(AndroidManifest.xml:1809,1845). Samsung Reminder is a Galaxy Store app. It is
UNKNOWN whether it installs or runs on non-Samsung Android 17.

## 4. Acks, retries, dedupe (VERIFIED)

* After each successful `send()`, the plugin posts `Message(what=type, obj=json, arg1=retry)`
  1000 ms later (Impl:306-313). `SAReminderHandler` resends types 3,4,5,6,8 while
  `arg1 < 3` (SAReminderHandler.java:31-45). That gives **1 send + up to 3 resends at
  1 s intervals**, cancelled when the matching watch ack arrives
  (`mRetryHandler.removeMessages(extractTypeFromGearMessage(str))`, Impl†:215-216).
  Type 0 is never retried.
* Inbound dedupe: if the type is ≥ 3, the message is identical to the previous one, and
  the sequence is the same, it is dropped (Impl†:217-221).
* `sequence_number` is a phone-app-internal counter. It travels in the Bundle, not in
  the JSON the plugin sends. After the send it is reported back to the Reminder app
  as `SEND_SUCCESS` for rsp/ack types (Impl:333-359). Whether the JSON itself
  carries a sequence is UNKNOWN.
* Queued while not connected; the plugin does `findPeerAgents()` and retries 3× at 3 s
  (Impl:184-202, 499-535). Idle stop after 60 s (Impl:112, 689-693).
* `mNeedToSendNotification`: alert messages are dropped if Gear Manager notifications
  are off (Impl:159, 301-305).

## 5. Phone data and a non-Samsung mapping

* Samsung: all data stays inside the Reminder app (its private DB). The plugin never
  reads phone data for this service.
* **Android has no public reminders/tasks provider.** `CalendarContract` has no
  tasks table, and a reminder is not an event. Options for Watch Bridge:
  1. **Recommended (minimum): do what Samsung's plugin does without Reminder.**
     Answer `reminder-sync-supported-req` with
     `{"msgId":"reminder-sync-supported-rsp","support":false,"reason":2}`. Answer
     `reminder-list-req`/`-synctime-req`/`-gear-update-ind` with the same object, using
     msgId `reminder-list-rsp`/`-synctime-rsp`/`-gear-update-ack`. Ignore the rest.
     The watch then (INFERRED) shows its "not supported / install Reminder" state, or
     keeps reminders watch-local.
  2. Own store: implementing `support:true` needs the full item schema, which is only
     in the Samsung Reminder APK (`com.samsung.android.app.reminder`, classes
     `...gear.receiver.GearReceiver` and the Gear provider). Reverse-engineer that APK
     first. The backing store could then be our own DB, or **OpenTasks**
     (`org.dmfs.tasks` TaskContract, a third-party provider, used by DAVx5/jtx/tasks.org).
     It should not be `CalendarContract`.
  3. Mapping reminders into calendar events is not recommended (no completion state,
     and it pollutes the calendar).

  (Watch Bridge now does option 2: the schema is in [REMINDER-APP.md](REMINDER-APP.md), and
  the store is Tasks.org, which replaced OpenTasks; see the top of this file. With its
  reminders switch off it gives the option 1 answer.)

## 6. Minimum useful set

Implement exactly option 1 above (≈10 lines). Also log every other `msgId` seen on
ch 103, to capture the watch-side schema in case we ever want option 2. (Written before
option 2 was built; for the full sync see REMINDER-APP.md §5.)

## 7. UNKNOWN

* The whole reminder item schema (`list[]` items, `reminder-gear-update-ind` body,
  images, categories, sort options, sync time), and whether a sequence or version
  field is in the JSON. All of it is in the Samsung Reminder app. (Now read from that app:
  [REMINDER-APP.md](REMINDER-APP.md).)
* The watch UI behaviour for `support:false` with each `reason`. (Partly answered
  2026-12-14 from the Watch3 firmware R850XXU1DWK2, `w-reminder-consumer`
  `RmdWorker::__onReceiveSyncSupportedRsp`, VERIFIED in the decompiled code: any
  `support:false` turns sync off, and if sync was on it first deletes every synced
  reminder ("RmdDataClear"); the `reason` is only logged (`printUnsyncReason`). Before
  that, the watch turns sync off by itself unless the host vendor is "samsung" (see the top of this file).
* Whether the watch ever sends `reminder-mobile-sync-supported-ack`, or the phone sends
  `-ind` (there are constants but no code path in the plugin).
* How images reach the watch (`reminder-image-rsp` content), probably inline Base64
  built by the Reminder app.

---

## Appendix: `/system/context` (ch 100) — what it is

Implemented by `com.samsung.accessory.goproviders.sacontext.SAContextProviderImpl`
(XpG.xml). It uses plain JSON with `msgId`, `send(100, …)` (SAContextProviderImpl.java:258).
Requests (SAContextModel.java:41-49): `context-launchapplication-req` ("open on
phone": launch a phone app or a detail view; the targets are calendar, contacts,
email, sms/mms, phone, etc., SAContextModel.java:136-180), `context-websearch-req`,
and `context-registermotion-req`/`context-unregistermotion-req`, which make the phone
push `context-motionevent-ind` (a phone-motion listener). Replies are
`{"msgId":"…-rsp","result":"success"|"failure","reason":"none"|"error-…"}`
(SAContextModel.java:121-131). Note the underscore typos in
`context_registermotion-rsp` and `context_unregistermotion-rsp`.
**Low priority:** this is only "open on phone" convenience. It is not needed for any
sync, and an unimplemented service just makes those watch actions fail.
