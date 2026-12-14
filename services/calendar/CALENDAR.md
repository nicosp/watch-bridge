# Calendar service (`/system/calendar`) — protocol spec

Reverse-engineered from the Watch3 plugin package
`com.samsung.accessory.saproviders.sacalendar` (jadx output; banner in the source:
`"onCreate of Provider Service. V.2021-03-22."`, SACalendarProviderImpl.java:174).
The phone is the **PROVIDER** on channel **101**. This spec covers only the
application payload. Transport, encryption, fragmentation and compression are
handled by lower layers (see ../../sap, ../SAP-REGISTRY.md).

Paths below are relative to
`plugin-src/sources/com/samsung/accessory/saproviders/sacalendar/` unless they say
otherwise. `Impl` = `SACalendarProviderImpl.java`. Line numbers are the jadx file
lines.

Confidence tags: **VERIFIED** means the claim is read directly from code.
**INFERRED** means it is reasoned from code but not proven on the wire.
**UNKNOWN** means it cannot be found in the phone-side code, usually because
it is decided by the watch.

---

## 1. Framing (VERIFIED)

* **Plain UTF-8 JSON, no prefix or header byte.** Outgoing:
  `sACalendarProviderConnection.send(101, str.getBytes());` (Impl:864), where `str`
  is `json.toString()` of an `org.json.JSONObject` (Impl:847-849). Incoming:
  `if (i == 101) { ... onDataAvailableOnChannel(this.mSocketId, new String(bArr)); }`
  (Impl:941-942). Android's default charset is UTF-8.
* **`send()` is used, not `secureSend()`.** No `secureSend` appears anywhere in the
  package (grep). The SA framework may still encrypt the channel below this layer.
* **The message type is the `"msgId"` string key**, for example
  `jSONObject.put("msgId", SACalendarMessages.ID.ACTION_IND);` (message/ActionInd.java:22).
  The IDs are listed in SACalendarMessages.java:7-36.
* **The receive dispatch is substring matching on the whole payload**, not a JSON
  parse of msgId: `if (str.contains(SACalendarMessages.ID.ACTION_REQ)) ... else if
  (str.contains(SACalendarMessages.ID.CHANGE_REQ)) ...` (Impl:786-836). The order of
  the checks matters (Impl:786-833): action-req, change-req, listwithoption-req,
  firstdayofweek-req, datechanged-req, sequence-req, home-timezone-req,
  gearchange-req, reconnect-gearchange-req, intent-req, action-ack, update-ack,
  actionupdate-ack, firstdayofweek-ack, home-timezone-ack. The IDs do not collide as
  substrings of one another. Our implementation should parse `msgId` properly.
* org.json details: on Android, `JSONObject` keeps keys in insertion order, and
  `toString()` escapes `/` as `\/` (this shows up in TZ IDs such as
  `Europe\/Athens`). Any JSON parser on the watch side accepts both forms.
* **Event bodies are vCalendar-like text blocks** carried as JSON string values
  (`"vcs"` / `"deleted_vcs"`) phone to watch. Watch-to-phone event edits use **plain
  JSON objects with UPPERCASE keys**, not vCal (message/GearChangeReq.java:33-89).

### Result object (`CommonRsp`, message/CommonRsp.java:19-25)
```json
{"msgId":"calendar-xxx-rsp","result":"success","reason":0}
```
`result` is `"success"` or `"failure"` (SACalendarMessages.java:40-41). Errors are
always `failure` with reason `0`: `sendMessage(new CommonRsp(str, "failure", 0), i);`
(Impl:631).

---

## 2. Message catalogue

Direction: **W→P** = watch to phone, **P→W** = phone to watch.

| msgId | Dir | Purpose | Phone reaction |
|---|---|---|---|
| `calendar-change-req` | W→P | (Re)start a sync session, reset all state | `calendar-change-rsp` |
| `calendar-change-rsp` | P→W | CommonRsp success | |
| `calendar-listwithoption-req` | W→P | Request all instances in [startTime,endTime] | `calendar-listwithoption-rsp` |
| `calendar-listwithoption-rsp` | P→W | Full event list (vcs) | |
| `calendar-update-ind` | P→W | Diff: added/changed (`vcs`) and removed (`deleted_vcs`) instances | watch sends `calendar-update-ack` |
| `calendar-update-ack` | W→P | Stops the update-ind retry and marks the sync as complete | |
| `calendar-datechanged-req` | W→P | Move the sync window (day rollover) | `calendar-datechanged-rsp` + `calendar-update-ind` |
| `calendar-datechanged-rsp` | P→W | CommonRsp | |
| `calendar-sequence-req` | W→P | Ask for the phone's data sequence number | `calendar-sequence-rsp` (+ maybe `calendar-firstdayofweek-rsp`) |
| `calendar-sequence-rsp` | P→W | `{"sequence":N}` | |
| `calendar-firstdayofweek-req` | W→P | Ask for the first day of the week | `calendar-firstdayofweek-rsp` |
| `calendar-firstdayofweek-rsp` | P→W | `{"data":"<1..7>"}` | |
| `calendar-firstdayofweek-ind` | P→W | Unsolicited first-day-of-week change | watch sends `calendar-firstdayofweek-ack` |
| `calendar-firstdayofweek-ack` | W→P | Stops retry | |
| `calendar-home-timezone-req` | W→P | Ask for the Samsung "home time zone" setting | `calendar-home-timezone-rsp` |
| `calendar-home-timezone-rsp` | P→W | TZ prefs | |
| `calendar-home-timezone-ind` | P→W | Unsolicited TZ pref change | watch sends `calendar-home-timezone-ack` |
| `calendar-home-timezone-ack` | W→P | Stops retry | |
| `calendar-gearchange-req` | W→P | Watch created, edited or deleted events | `calendar-gearchange-rsp`, then apply, then `calendar-update-ind` |
| `calendar-gearchange-rsp` | P→W | CommonRsp | |
| `calendar-reconnect-gearchange-req` | W→P | Same as gearchange-req, for offline changes replayed after reconnect | `calendar-reconnect-gearchange-rsp` |
| `calendar-reconnect-gearchange-rsp` | P→W | CommonRsp | |
| `calendar-action-ind` | P→W | Event reminder fired on the phone (alert) | watch sends `calendar-action-ack` |
| `calendar-action-ack` | W→P | Stops retry | |
| `calendar-action-req` | W→P | User dismissed or snoozed the alert on the watch | `calendar-action-rsp` |
| `calendar-action-rsp` | P→W | CommonRsp | |
| `calendar-actionupdate-ind` | P→W | Alert state changed on the phone (dismissed there) | watch sends `calendar-actionupdate-ack` |
| `calendar-actionupdate-ack` | W→P | Stops retry | |
| `calendar-intent-req` | W→P | "Open on phone" for an event | `calendar-intent-rsp`, then launch the phone calendar UI |
| `calendar-intent-rsp` | P→W | CommonRsp | |

### 2.1 `calendar-change-req` (W→P)
Fields (message/ChangeReq.java:12-18):
| key | type | meaning |
|---|---|---|
| `supportSync` | string `"on"`/other, optional | `"on"`: the watch supports two-way sync (it may send gearchange-req), so the phone tracks modifications for conflict detection. |

Phone handling (Impl:485-501):
`mSendMessages.clear()`, `setSupportSync`, `mListWithOptionRspCount = 0`, cancel
retries 6/7/8, `initializeSyncDB()` (wipe the snapshot table), and
`initializeSyncPreferences()`:
```java
this.mGearInfo.setStartTime(Long.MAX_VALUE);
this.mGearInfo.setEndTime(0L);
this.mGearInfo.setSequence(0L);
```
(Impl:396-398). It then replies with `{"msgId":"calendar-change-rsp","result":"success","reason":0}`
(Impl:500). The reply is success even when the JSON fails to parse (the exception
is only logged, Impl:491-493).

### 2.2 `calendar-listwithoption-req` (W→P)
Fields (message/ListWithOptionReq.java:21-46):
| key | type | required | meaning |
|---|---|---|---|
| `startTime` | long epoch ms | yes (`getLong`) | window start |
| `endTime` | long epoch ms | yes | window end |
| `maxTextLength` | int | no (default 0) | parsed but **never used** (see 4.3) |
| `maxEventCnt` | int | no (default 0) | total cap on events |
| `maxAlldayEventCnt` | int | no (default 0) | cap on all-day events |
| `reminder` | `"on"`/`"off"` | no (default `"off"`) | include VALARM data (`setSupportReminder`, utils/GearInfo.java:55-58) |

Phone handling (Impl:443-483):
* If `maxEventCnt > 0 && maxEventCnt >= maxAlldayEventCnt` is false, the phone
  **sends no response** and only logs `"Event Count Error"` (Impl:454, 479). A
  JSON error sends `listwithoption-rsp` failure (Impl:450), but processing then
  continues with zeros and so also gets no success reply.
* The sync window is **widened** to the union:
  `if (getStartTime() > startTime) setStartTime(startTime); if (getEndTime() < endTime) setEndTime(endTime);`
  (Impl:459-465).
* The response holds the instances in **the requested [startTime,endTime]**
  (Impl:466). They are also inserted into the snapshot table, which update-ind
  later diffs against (db/DBUtils.java:152-169).
* `mListWithOptionRspCount++`. When it reaches **3** the phone logs
  `"All data sync is completed."` and calls `syncCompleted()` (Impl:467-473). Until
  then, phone-initiated messages are delayed: `Thread.sleep((3 - mListWithOptionRspCount) * 1000)`
  (Impl:375-385). The Watch3 does not send three: it sends **14** requests per full
  sync (FINDINGS §71). (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2:
  `w-calendar2-consumer`, `CalendarWorker::__getListWithOptionReqTime`, VERIFIED in watch code.)
  The windows are in the watch's local days, each from 00:00 to the end of its last day
  (`timelocal(day end) - 1` s): request 0 is today; requests 1 to 12 are 30-day blocks,
  days 1-30, 31-60, ... 331-360 after today; request 13 is days 361-365. So the watch
  covers today and the next 365 days, nothing in the past.

### 2.3 `calendar-listwithoption-rsp` (P→W)
message/ListWithOptionRsp.java:24-38:
```json
{"msgId":"calendar-listwithoption-rsp","specVersion":1,"reason":0,"result":"success",
 "count":2,
 "list":[{"vcs":"BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n...END:VEVENT\r\nEND:VCALENDAR\r\n\r\n"}, {...}]}
```
`count` = list size. No `sequence`. No paging: everything goes in one message,
limited only by the count caps (section 3.3). Fragmentation is done below this
layer.

### 2.4 `calendar-update-ind` (P→W)
message/UpdateInd.java:34-59:
```json
{"msgId":"calendar-update-ind","specVersion":1,"reason":0,"result":"success",
 "count":<#added>, "deleted_count":<#deleted>, "sequence":<long>,
 "list":[{"vcs":"..."}, ..., {"deleted_vcs":"..."}, ...]}
```
* `list` holds the added entries first (`vcs`), then the deleted ones
  (`deleted_vcs`), mixed in one array (UpdateInd.java:44-57).
* A **modification is sent as delete(old) + add(new)**. See section 3.4.
* `sequence` is incremented before each update-ind
  (`gearInfo.increaseSequence()`, db/DBUtils.java:138).
* It is sent with retry type 6 (Impl:287). The phone resends every **5 s, at most 3
  retries**, until `calendar-update-ack` arrives (Impl:613, SACalendarRetryHandler.java:35-48).
  The update-ind sent after datechanged-req uses plain `sendMessage` with no retry
  (Impl:424).

### 2.5 `calendar-update-ack` (W→P)
Fields: none read. Handling: `removeMessages(6); syncCompleted();` (Impl:821-824).
`syncCompleted()` clears the modification tracking (Impl:401-408).

### 2.6 `calendar-datechanged-req` (W→P)
Fields (message/DateChangedReq.java:14-17): `startTime` (long ms), `endTime` (long ms), both required.
Handling (Impl:410-433):
* If no window exists yet (`getEndTime() == 0`), the phone replies `datechanged-rsp`
  failure.
* Otherwise it replies `datechanged-rsp` success and **replaces** the window
  (`setStartTime`, `setEndTime`; no union here). It then computes the diff and sends
  `calendar-update-ind` if anything changed.

### 2.7 `calendar-sequence-req` / `-rsp`
Request: no fields read. Response (message/SequenceRsp.java:16-20):
`{"msgId":"calendar-sequence-rsp","sequence":<long>}`. The sequence is `-1` until the
first change-req and `0` right after it (utils/GearInfo.java:16,101; Impl:398).
After the rsp, if the first day of week that was last reported to the watch
(SharedPref `preferences_week_start_day_in_gear`) differs from the current one, the
phone also sends `calendar-firstdayofweek-rsp` (Impl:435-441).
(answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: `w-calendar2-consumer`,
`CalendarWorker::__onReceiveSequenceRsp` and `__onReceiveUpdateInd`, VERIFIED in watch code.)
The watch keeps its own sequence number in a preference. On `sequence-rsp`, if the value
differs from its stored one, it logs "Current sequenceNumber[..] is invalid", sets its
stored number to 0 and starts its sync again (INFERRED: a full resync, which the phone sees as
`change-req` plus the list requests). On
`calendar-update-ind` it accepts the message only if `sequence` == stored + 1, then stores
it; any other value is "invalid" and triggers the same reset and resync. During a
running sync it drops update-ind ("During sync, discard update-ind"). So the phone must
count update-inds by exactly 1, and a resent (retried) update-ind that the watch already
applied causes a full resync rather than a duplicate.

### 2.8 First day of week
`-req` has no fields. `-rsp` and `-ind` carry (message/StartDayOfWeekSendMessage.java:16-20):
```json
{"msgId":"calendar-firstdayofweek-rsp","data":"2"}
```
`data` is a **string** holding a `java.util.Calendar` day constant
(1=SUNDAY, 2=MONDAY … 7=SATURDAY). The value comes from the Samsung calendar pref
`preferences_week_start_day`, falling back to `Calendar.getInstance().getFirstDayOfWeek()`
(Impl:195-204). `-ind` is sent on LOCALE_CHANGED or a pref change with retry type
7 (Impl:293-302, 332-340). The watch acks with `calendar-firstdayofweek-ack`
(Impl:828-830). Watch Bridge answers `-req` (`-rsp`) but doesn't send the unsolicited `-ind`
on a locale change yet.

### 2.9 Home time zone
`-req` has no fields. `-rsp` and `-ind` carry (message/TimezoneSendMessage.java:23-32):
```json
{"msgId":"calendar-home-timezone-rsp","preferences_home_tz_enabled":false}
{"msgId":"calendar-home-timezone-ind","preferences_home_tz_enabled":true,
 "preferences_home_tz":"Europe/Athens","preferences_today_tz":"..."}
```
`preferences_home_tz` and `preferences_today_tz` (strings) are present only when
enabled is true. The values are read from Samsung Calendar's preference provider
`content://com.sec.android.calendar.preference/...` (utils/CalendarPrefsUtils.java:8-11).
`-ind` uses retry type 8 (Impl:342-345). The meaning of `preferences_today_tz` is
**UNKNOWN**; it is probably the zone that was current when the home tz was set.
(Checked 2026-12-14 in the Watch3 firmware R850XXU1DWK2: `w-calendar2-consumer` only stores
`preferences_home_tz_enabled`, `preferences_home_tz` and `preferences_today_tz` in its
preferences; what reads them was not traced. Informational: Watch Bridge sends enabled false.)
**Non-Samsung phone: always send `{"preferences_home_tz_enabled":false}`.**

### 2.10 `calendar-gearchange-req` / `calendar-reconnect-gearchange-req` (W→P)
message/GearChangeReq.java:23-89. Top level:
| key | type | meaning |
|---|---|---|
| `count` | int | if > 0, `list` is read |
| `list` | array of objects | events |

Each list object (all keys optional, checked with `isNull`):
| key | type | → | meaning |
|---|---|---|---|
| `ISDELETED` | string; anything except `"0"` means deleted | mDeletedFromGear | delete request |
| `UID` | long | mId | phone `Events._ID`; **absent or negative means a new event** |
| `WATCHUID` | string | mWatchId | the watch's own id, mapped to the new phone id |
| `REPEAT` | int (≠0 = recurring) | mIsRepeatEvent | |
| `ORIGINALSTART` | long epoch ms | mOriginalStart | instance begin, used for single-instance edit or delete |
| `ORGANIZER` | string | Events.ORGANIZER | |
| `TIMEZONE` | string, default `"UTC"` | Events.EVENT_TIMEZONE | |
| `ALLDAY` | int (1 = all day) | Events.ALL_DAY | |
| `DTSTART` | string, `android.text.format.Time` syntax | Events.DTSTART via `CommonUtils.getTimeMillis` | |
| `DTEND` | string | Events.DTEND | |
| `SUMMARY` | string | Events.TITLE | |
| `LOCATION` | string | Events.EVENT_LOCATION | |
| `DESCRIPTION` | string | Events.DESCRIPTION | |
| `ALARM_LIST` | array of `{"TRIGGER":int minutes, "ACTION":int method}` | Reminders rows | also sets HAS_ALARM |

The content values are only built when the entry is not a delete
(GearChangeReq.java:53-55).

Phone handling (Impl:527-566, db/EventContentProviderRepository.java:31-64,
db/CalendarProviderOperationHelper.java):
1. The phone replies `{"msgId":"calendar-gearchange-rsp","result":"success","reason":0}`
   **before** it applies anything (Impl:531). A JSON error gets a failure reply.
   Without READ_CALENDAR permission the request is silently ignored (Impl:552-555).
2. For each entry:
   * **Conflict check:** if UID > 0 and the phone-side copy changed since the last
     sync (Modification table), the watch change is **dropped**. Its UID is
     collected, removed from the snapshot, and therefore re-sent in the next
     update-ind (EventContentProviderRepository.java:42-44, 87-98; Impl:560-564).
   * **Insert** (UID < 0): `calendar_id` is the default calendar
     (DefaultAccountHelper: Samsung pref `preference_defaultCalendar` or account
     `LOCAL`, display name `My calendar`, access level ≥ 500, fallback `_id=1`),
     plus `hasAttendeeData=1, eventStatus=0`. Reminders are inserted with a
     back-reference (CalendarProviderOperationHelper.java:69-86). The new `_id` is
     then mapped to `WATCHUID` in table UidMatching (EventContentProviderRepository.java:100-118).
   * **Update, non-recurring:** `update Events/_id` with the values and ORGANIZER.
     If the reminders differ, delete the old rows and insert the new ones
     (CalendarProviderOperationHelper.java:30-39, 55-67).
   * **Update, recurring (REPEAT ≠ 0):** inserts an **exception event** copied from
     the original, with `original_id=UID`, `original_sync_id`,
     `originalInstanceTime=ORIGINALSTART`, `originalAllDay`, `eventStatus=0`, and the
     watch values overlaid (lines 41-52). Only that single instance is edited.
   * **Delete, non-recurring:** `delete Events/_id` (line 88-90).
   * **Delete, recurring:** inserts a cancelled exception
     (`eventStatus=2`, `originalInstanceTime=ORIGINALSTART`, dtstart=dtend=ORIGINALSTART)
     (lines 92-106). Only that single instance is deleted.
   * The batch goes to authority `"com.android.calendar"`
     (EventContentProviderRepository.java:205; WXPackageName.Coop.Calendar), and
     the default calendar's `visible` is set to 1 first (lines 212-248).
3. It then calls `processProviderChanged()` and sends `calendar-update-ind` with the
   result (Impl:565). New events come back carrying `UID` and `WATCHUID`, so the
   watch can re-key them.

`reconnect-gearchange-req` is handled identically. Only the reply msgId differs:
`calendar-reconnect-gearchange-rsp` (Impl:539-549).

### 2.11 Alerts: `calendar-action-ind` (P→W)
message/ActionInd.java:20-26:
```json
{"msgId":"calendar-action-ind","id":<event _id long>,"notifyId":<int>,"vcs":"BEGIN:VCALENDAR..."}
```
* Trigger: the **Samsung Calendar** broadcast
  `com.android.calendar.SEND_ALERTINFO_ACTION` with extras `eventid` (long),
  `notificationid` (int), `isEventAlert` (bool, default true)
  (SACalendarConstants.java:13-23; Impl:304-316). Broadcasts for the same eventid
  within 1 s are dropped (Impl:272-280). It is only sent when `isEventAlert` is true.
* The vcs is built from `Events` (`_id=<id> AND visible = 1`) with reminders
  **off** (`getGearEventModel(query, null, null, eas, false)`), so it has no VALARM.
  For the instance time it uses the **latest-alarmTime** row of `CalendarAlerts`
  where `event_id=? AND state=1` (FIRED) (db/DBUtils.java:49-84,
  db/AlertModelMapper.java:14-47). If no such row exists, DTSTART/DTEND are the
  event's own dtstart/dtend and ORIGINALSTART is omitted.
* It is only sent if the HostManager says calendar notifications are enabled
  (`getDevicesToSend("calendar") != null`, utils/SAHostManager.java:166-178;
  Impl:603-605). Retry type 5. The watch acks with `calendar-action-ack` (Impl:818-820).
* `notifyId` is Samsung Calendar's notification id. It is echoed back in action-req.
  **Non-Samsung phone:** use any stable int, for example `(int) eventId` or the
  CalendarAlerts `_id`.

### 2.12 `calendar-action-req` (W→P)
message/AlertActionReq.java:18-24, **all keys required**:
| key | type | meaning |
|---|---|---|
| `action` | string | contains `"dis"` → dismiss, otherwise snooze (Impl:508) |
| `id` | long | event id |
| `notifyId` | int | from action-ind |
| `isEvent` | boolean | event alert (vs task) |

Handled **only on Samsung devices** (`if (CommonUtils.supportSamsungFeature())`,
Impl:788-790). The phone replies `calendar-action-rsp` success and broadcasts
`com.samsung.accessory.saproviders.sacalendar.DISMISS_SNOOZE` to package
`com.samsung.android.calendar` with extras eventid, isEventAlert, notificationid,
bDismiss, eventstart, eventend (utils/CommonUtils.java:102-122). The real Watch3
sends `"snooze"` (0.0.6); the dismiss literal is not seen yet. Only the substring `"dis"` is tested.
**Non-Samsung phone:** reply success. To dismiss, set the
`CalendarContract.CalendarAlerts` row to `STATE_DISMISSED` and cancel our own
notification. To snooze, send the same `calendar-action-ind` again later (Watch Bridge: 5
minutes).

### 2.13 `calendar-actionupdate-ind` (P→W)
Sent when Samsung Calendar broadcasts `com.android.calendar.NEED_UPDATE_ACTION`,
meaning the alert was handled on the phone (Impl:318-327):
```json
{"msgId":"calendar-actionupdate-ind","result":"success","reason":100}
```
It carries **no event id**. **INFERRED:** it tells the watch to clear its calendar
alert(s). It is suppressed for 1 s after sending (skip flag, retry type 3) and
retried as type 4. The watch acks with `calendar-actionupdate-ack` (Impl:825-827).

### 2.14 `calendar-intent-req` (W→P)
message/IntentReq.java:16-21, all required: `eventid` (long), `start` (long ms),
`end` (long ms). The phone replies `calendar-intent-rsp` success, then wakes the
screen and fires `ACTION_VIEW` on `Events/<eventid>` with extras `beginTime` and
`endTime` (Impl:568-578, utils/CommonUtils.java:212-224).

---

## 3. Conversation flow

### 3.1 Connection
In SAP the consumer (watch) normally connects: `onServiceConnectionRequested →
acceptServiceConnectionRequest` (Impl:653-658). However, **the phone also connects
on its own** when it has something queued and no socket: `findPeerAgents()`
(Impl:634-646), then `requestServiceConnection(peer)` on the first BT peer
(`getTransportType() == 2`) (Impl:661-679), with 3 retries 3 s apart. Queued
messages (one per retry type) are flushed when the connection succeeds
(`sendMsgRetry`, Impl:700-720, 742).

### 3.2 Initial sync (INFERRED order; each step VERIFIED in isolation)
```
W→P calendar-sequence-req                 (watch checks whether it is in sync)
P→W calendar-sequence-rsp {sequence}
    [P→W calendar-firstdayofweek-rsp]     (if changed since last reported)
W→P calendar-change-req {supportSync:"on"}
P→W calendar-change-rsp success           (phone: window=∅, sequence=0, snapshot wiped)
W→P calendar-listwithoption-req {startTime,endTime,maxEventCnt,maxAlldayEventCnt,reminder}  x3
P→W calendar-listwithoption-rsp {count,list[vcs]}                                          x3
W→P calendar-firstdayofweek-req / calendar-home-timezone-req  (any time)
```
Phone-initiated messages are ignored while `sequence < 0`, that is before any
change-req: `if (this.mGearInfo.getSequence() < 0) { ... return; }` (Impl:240-243, 264-267).

### 3.3 Event selection (VERIFIED; getCalendarEventWithTime, from the bytecode in
`plugin/classes2.dis` around line 991379, because jadx failed on db/DBUtils.java:92-98)
1. Read the prefs `preferences_hide_declined` and `preferences_hide_contacts_events`
   (Samsung only, default false), plus `gearInfo.isSupportReminder()`.
2. **Timed instances** (db/InstanceDBUtils.java:43-67):
   `Instances.CONTENT_URI/<start>/<end>`, projection `event_id, begin, end`,
   selection
   `((begin >= s AND begin < e) OR (end > s AND end <= e) OR (begin <= s AND end >= e)) AND allDay = 0 AND deleted = 0 AND visible = 1`
   (+ ` AND selfAttendeeStatus != 2` if hide-declined), order `begin DESC`.
3. **All-day instances** (db/InstanceDBUtils.java:70-102): the window is shifted by
   the local UTC offset (`calendar.get(ZONE_OFFSET) + calendar.get(DST_OFFSET)`)
   because all-day instances are stored at UTC midnight. The selection is an
   overlap test `AND deleted = 0 AND allDay = 1 AND visible = 1`
   (+ `AND contact_id IS NULL`, + hide-declined), order `event_id DESC`.
4. The Events rows (the full projection, section 5) and the Reminders rows
   (`event_id, minutes, method`) for the min..max event_id range are loaded into
   a cache (db/EventCache.java:30-47).
5. **Count caps** (utils/EventCountCalculator.java): `maxEventCnt` (default 1500)
   is the total cap and `maxAlldayEventCnt` (default 750) caps all-day events
   (utils/GearInfo.java:103-104). All-day events are emitted first, up to their cap,
   then timed events until the total is reached. Timed events are taken in
   `begin DESC` order, so when the cap bites the **earliest** ones are lost.
6. Each instance becomes one vcs. **One vcs per instance**: a recurring event yields
   N entries that share `UID`, with different DTSTART/ORIGINALSTART.

### 3.4 Incremental updates (VERIFIED, db/DBUtils.java:108-150)
Triggers: `PROVIDER_CHANGED`, `TIMEZONE_CHANGED`, a JobScheduler content-URI
trigger on `CalendarContract.Events.CONTENT_URI` with a 1 s delay
(SACalendarSyncJob.java:31), and Samsung `CHANGE_SHARE` pref changes (Impl:239-246, 347-353).
Algorithm:
```
current  = getCalendarEventWithTime(window.start, window.end)
snapshot = SACalendarData table (what the watch is believed to have)
common   = current ∩ snapshot                       (GearEventModel.equals)
added    = current − common   → "vcs"
deleted  = snapshot − common  → "deleted_vcs"
if added or deleted non-empty: snapshot := current; sequence++; send update-ind
```
`equals` compares id, calendarId, start, end, instanceStart, instanceEnd, allDay,
color, title, location, description, timezone, rrule, rdate, ownerAccount,
isOrganizer, organizer, selfAttendeeStatus, guestsCanModify, calendarAccessLevel,
hasAlarm, the reminder string, and Samsung lat/long
(model/EventBaseModel.java:69-88, model/GearEventModel.java:12-23).
So an **edited instance appears once in `deleted_vcs` (old) and once in `vcs` (new)**
with the same UID. The watch's matching rule (answered 2026-12-14 from the Watch3
firmware R850XXU1DWK2: `libconsumer-common.so` `CalendarJsonParser::getDeletedEvents` and
`libcommon.so` `CalendarDBManager::deleteEvent`, VERIFIED in watch code): each `deleted_vcs`
is parsed like a `vcs`, and the watch runs
`DELETE FROM <event table> WHERE start = <DTSTART> AND end = <DTEND> AND uid = <UID>`,
with DTSTART/DTEND converted to epoch seconds exactly as on insert (section 4.2,
including the all-day shift), then deletes the reminders by (uid, ORIGINALSTART). It does
not match on ORIGINALSTART or on the text. So a `deleted_vcs` must carry the same UID,
DTSTART, DTEND and ALLDAY as the copy that was added, rendered in the same time zone;
sending the old copy verbatim does this.

### 3.5 Day rollover
The watch sends `calendar-datechanged-req {startTime,endTime}`. The phone replaces
the window and sends rsp, then an update-ind diff: instances that left the window
go in `deleted_vcs`, new ones in `vcs`.

### 3.6 Acks and retries (VERIFIED)
| retry type (`what`) | message | ack that cancels |
|---|---|---|
| 4 | actionupdate-ind | `calendar-actionupdate-ack` |
| 5 | action-ind | `calendar-action-ack` |
| 6 | update-ind | `calendar-update-ack` |
| 7 | firstdayofweek-ind | `calendar-firstdayofweek-ack` |
| 8 | home-timezone-ind | `calendar-home-timezone-ack` |

Resends happen every 5 s, at most 3 resends (Impl:608-613; SACalendarRetryHandler.java:35-48).
Responses (`*-rsp`) are never retried. No ack message has any fields that are read.

---

## 4. Field encodings (vcs body; vcalendar/VCalComposer.java:19-101)

### 4.1 Layout
Lines are separated by `\r\n`. Properties appear in **this exact order**, and
optional ones are omitted when null, empty, -1 or 0 as noted:
```
BEGIN:VCALENDAR
BEGIN:VEVENT
UID:<Events._id>                      (if id != -1)
WATCHUID:<watch id>                   (only for events created on the watch)
DESCRIPTION:<text, truncated, folded> (if non-empty)
DTEND:<datetime>                      (instance end, else event dtend)
DTSTART:<datetime>                    (instance begin, else event dtstart)
LOCATION:<text, truncated>            (if non-empty)
SUMMARY:<text, truncated>             (if non-empty)
COLOR:<signed decimal ARGB int>       (if != 0)
ALLDAY:0|1                            (always)
TIMEZONE:<Events.eventTimezone>       (if non-empty)
STATUS:CONFIRMED|CANCELLED|TENTATIVE  (if selfAttendeeStatus != 0)
ORIGINALSTART:<instance begin, epoch ms, raw number>   (if instance known)
BEGIN:VALARM                          (if hasAlarm && reminders non-empty)
ACTION:<Reminders.method int>         \ repeated per reminder,
TRIGGER:-PT<Reminders.minutes>M       / all inside ONE VALARM block
END:VALARM
GEO:<latitude>,<longitude>            (Samsung-only ints, both != 0)
REPEAT:0|1                            (always; 1 if rrule or rdate non-empty)
EDITABLE:0|1                          (always)
DELETABLE:0|1                         (always)
ORGANIZER:<Events.organizer>          (always; prints "null" if null)
END:VEVENT
END:VCALENDAR
<empty line>
```
The trailer is exactly `"END:VCALENDAR\r\n\r\n"` (VCalComposer.java:20). There is no
`VERSION`/`PRODID`, no property parameters, and no escaping of `,` `;` `\`.

### 4.2 Date-times (VERIFIED, with a quirk)
`CommonUtils.getDateTimeString(long)` (utils/CommonUtils.java:76-79):
```java
String[] split = new SimpleDateFormat("yyyyMMdd,HHmmss", Locale.ENGLISH).format(new Date(j)).split(",");
return split[0] + "T" + split[1] + "Z";
```
No `setTimeZone` is called, so the output is the **phone's default (local) time
zone wall-clock time followed by a literal `Z`**. It is not real UTC. Example:
14:00 local in Athens (UTC+2) becomes `20261122T140000Z`. To be wire-compatible we
must **reproduce this exactly**: format in `TimeZone.getDefault()` and append `Z`.
* All-day instances: `Instances.begin` is UTC midnight. Formatted as local time,
  it reads `T020000Z` in UTC+2, and in UTC−5 it lands on the previous day at
  `T190000Z`. Reproduce the same bytes. How the watch reads them (answered
  2026-12-14 from the Watch3 firmware R850XXU1DWK2: `libconsumer-common.so`
  `CalendarJsonParser::_getTime` and `_setStartEndTimeForAllday`, VERIFIED in watch code):
  it reads `DTSTART`/`DTEND` with `sscanf("%4d%2d%2dT%2d%2d%2d")`, so the `Z` is
  **ignored**, and converts the fields with `timelocal` in the **watch's own time zone**
  (when the calendar's lock time zone differs, it switches to the device zone for the
  conversion). For `ALLDAY:1`, read after DTSTART/DTEND, it then moves the start 12 h
  later and the end 12 h earlier (11 h/13 h for UTC+12, 10 h/14 h for UTC+13), which lands
  both inside the right date for any offset from UTC-12 to UTC+13. So the phone's
  local-with-`Z` times are right as long as the phone and the watch are in the same time
  zone, which they are when the watch takes its time from the phone. ALLDAY must come
  after DTSTART/DTEND in the vcs, as in 4.1.
* `ORIGINALSTART` is the raw epoch ms number (the instance begin). It is the
  only unambiguous time on the wire. The watch stores it and uses it for the
  instance's reminders.
* Watch→phone `DTSTART/DTEND` go through `android.text.format.Time.parse()` +
  `toMillis(false)` (utils/CommonUtils.java:81-85). A trailing `Z` there **is**
  treated as UTC, and a date-only `YYYYMMDD` is parsed as all-day. Whether the
  watch sends true UTC or the same local-with-Z form was unknown. **The real Watch3
  (0.0.6) sends local time without `Z`** (`yyyyMMddTHHmmss`), and for an all-day
  event the local time of UTC midnight with `ALLDAY:1`; parsed as local time, both
  landed at the right time in Google Calendar (FINDINGS §72).

### 4.3 Text
* Truncation `setTextMaxLength(str, maxTextSize)`: if `length >= max`, cut to `max`
  UTF-16 units, or `max-1` if that would split a surrogate pair
  (utils/CommonUtils.java:87-96). `maxTextSize` comes from SharedPref `MaxText`,
  **default 101**, and nothing in the package ever writes it (utils/GearInfo.java:102;
  grep). So in practice every text is ≤ 101 chars, and the request's
  `maxTextLength` is ignored. It applies to DESCRIPTION, LOCATION and SUMMARY.
* DESCRIPTION folding: `str.replaceAll("\r\n", "\n").replaceAll("\n", "\r\n ")`
  (VCalComposer.java:159-166). Embedded newlines become CRLF+space.
  LOCATION and SUMMARY are **not** folded.
* DESCRIPTION is suppressed (null) for Exchange calendars whose account has a
  screen-lock policy (db/EASAccountHelper.java), and on Samsung when
  `facebook_schedule_id == "0"` (db/EventModelMapper.java:99-104). A third-party
  phone can simply send it.

### 4.4 IDs
* `UID` = `CalendarContract.Events._ID`. For recurring events this is the master
  event id, shared by all instances (EventModelMapper.java:203, from the Events
  cursor, located through `Instances.event_id`).
* `WATCHUID` = the watch-provided id of an event created on the watch, kept in the
  phone table `UidMatching(eventId, watchId)` (db/SQLiteHelper.java:58). Mappings
  for events no longer in the window are pruned on each update (db/DBUtils.java:127-132).

### 4.5 Colour
`COLOR` = `Events.eventColor` if that column is non-null, else `calendar_color`
(Events cursor index 25) (EventModelMapper.java:94-98). It is printed as a Java
signed int (for example `-16738680` = 0xFF009688). It is omitted when 0.

### 4.6 Status, recurrence, permissions
* `STATUS` from `selfAttendeeStatus` (VCalComposer.java:127-137): 1 (ACCEPTED) →
  `CONFIRMED`, 2 (DECLINED) → `CANCELLED`, 3/4 (INVITED/TENTATIVE) → `TENTATIVE`,
  0 (NONE) → omitted.
* Recurrence: **no RRULE is sent**. Only `REPEAT:1` (rrule or rdate non-empty)
  plus expanded instances (VCalComposer.java:106-114).
* `EDITABLE` = `canModifyEvent && !contactEvent && !EAS`, where canModifyEvent =
  `calendar_access_level >= 500 && (isOrganizer || guestsCanModify)`, and
  isOrganizer = `ownerAccount.equalsIgnoreCase(organizer)`.
  `DELETABLE` = `calendar_access_level >= 500 && !contactEvent && !EAS`. EAS means
  `account_type` is `com.samsung.android.exchange` or `com.android.exchange`
  (model/EventBaseModel.java:42-53; VCalComposer.java:103-125).
  Note that `mapToBaseModel` calls `mOwnerAccount.equalsIgnoreCase` without a null
  check (EventModelMapper.java:222), so an event with a null ownerAccount would
  throw and be skipped.
* Attendees: **not sent**. Only ORGANIZER and the self STATUS are.

### 4.7 Reminders
Values come straight from `CalendarContract.Reminders`: `ACTION` = `method` int
(0 DEFAULT, 1 ALERT, 2 EMAIL, 3 SMS, 4 ALARM), `TRIGGER:-PT<minutes>M`, sorted by
ReminderModel.compareTo (minutes descending). They are only included if the
listwithoption-req had `reminder:"on"` (EventModelMapper.java:105-120). This is a
non-standard single VALARM block with repeated pairs. Watch to phone, the format
is `ALARM_LIST:[{"TRIGGER":minutes,"ACTION":method}]`.

### 4.8 Location / GEO
`LOCATION` = `Events.eventLocation`. `GEO` uses Samsung-only integer columns
`latitude`/`longitude`. Their scaling is **UNKNOWN**, probably microdegrees. On a
non-Samsung phone they are always 0, so GEO is omitted.

---

## 5. CalendarContract mapping (for a non-Samsung phone)

Events projection used (EventModelMapper.java:70, standard part):
`_id, title, description, eventLocation, allDay, hasAlarm, calendar_id, dtstart, dtend,
duration, eventTimezone, rrule, _sync_id, availability, accessLevel, ownerAccount,
hasAttendeeData, organizer, guestsCanModify, account_type, eventColor, eventColor_index,
calendar_access_level, rdate, deleted, calendar_color, selfAttendeeStatus, original_sync_id`.
Samsung extras to skip: `facebook_schedule_id, latitude, longitude, contact_id,
availabilityStatus, setLunar`.

| wire field | source (public API) |
|---|---|
| UID | `Instances.EVENT_ID` (= `Events._ID`) |
| DTSTART | `Instances.BEGIN` → local-time-with-Z string |
| DTEND | `Instances.END` → local-time-with-Z string |
| ORIGINALSTART | `Instances.BEGIN` (raw ms) |
| SUMMARY | `Events.TITLE` |
| DESCRIPTION | `Events.DESCRIPTION` |
| LOCATION | `Events.EVENT_LOCATION` |
| COLOR | `Events.EVENT_COLOR` ?: `Events.CALENDAR_COLOR` (Instances also exposes both as `eventColor`/`calendar_color`) |
| ALLDAY | `Events.ALL_DAY` |
| TIMEZONE | `Events.EVENT_TIMEZONE` |
| STATUS | `Events.SELF_ATTENDEE_STATUS` |
| REPEAT | `Events.RRULE` / `Events.RDATE` non-empty |
| EDITABLE/DELETABLE | `Events.CALENDAR_ACCESS_LEVEL`, `OWNER_ACCOUNT`, `ORGANIZER`, `GUESTS_CAN_MODIFY`, `ACCOUNT_TYPE` |
| ORGANIZER | `Events.ORGANIZER` |
| VALARM ACTION/TRIGGER | `Reminders.METHOD` / `Reminders.MINUTES` (where `Reminders.EVENT_ID` = id) |
| action-ind instance time | `CalendarAlerts.BEGIN/END` where `EVENT_ID=id AND STATE=1`, max `ALARM_TIME` |
| filters | `Instances` with `VISIBLE=1`, `DELETED=0`; optional `SELF_ATTENDEE_STATUS != 2` |

The simpler single-query option is to project everything needed from `Instances`
itself: it joins Events and Calendars, so `title, eventLocation, description,
allDay, eventTimezone, eventColor, calendar_color, rrule, rdate, organizer,
ownerAccount, guestsCanModify, calendar_access_level, account_type,
selfAttendeeStatus, hasAlarm, visible, deleted` are all available. Then fetch
`Reminders` separately.

Write path (gearchange): `Events` insert/update/delete, exception rows
(`ORIGINAL_ID`, `ORIGINAL_SYNC_ID`, `ORIGINAL_INSTANCE_TIME`, `ORIGINAL_ALL_DAY`,
`STATUS`), and `Reminders` delete/insert. This requires WRITE_CALENDAR. The default
calendar for inserts on a non-Samsung phone should be the primary calendar
(`Calendars.IS_PRIMARY=1`, with `CALENDAR_ACCESS_LEVEL >= CAL_ACCESS_CONTRIBUTOR(500)`).

---

## 6. Minimum viable phone implementation

1. **Respond to every request.** Anything left unanswered probably stalls the
   watch UI.
   * `change-req` → `{"msgId":"calendar-change-rsp","result":"success","reason":0}`.
     Reset: window := empty, sequence := 0, snapshot := empty. Remember `supportSync`.
   * `sequence-req` → `{"msgId":"calendar-sequence-rsp","sequence":<persisted seq>}`.
   * `listwithoption-req` → `listwithoption-rsp` with all `Instances` in
     [startTime,endTime] (timed + all-day, visible, not deleted), as vcs built
     exactly per section 4. Widen the persisted window to the union and add the
     instances to the snapshot. Honour the `maxEventCnt`/`maxAlldayEventCnt` caps
     (all-day first). Include VALARM only if `reminder=="on"`.
   * `firstdayofweek-req` → `{"msgId":"calendar-firstdayofweek-rsp","data":"<Calendar.getInstance().getFirstDayOfWeek()>"}`.
   * `home-timezone-req` → `{"msgId":"calendar-home-timezone-rsp","preferences_home_tz_enabled":false}`.
   * `datechanged-req` → rsp success (failure if no window yet). Replace the window,
     then send an update-ind diff.
   * `intent-req` → rsp success, then `ACTION_VIEW` on `Events/<eventid>`.
   * `action-req` → `calendar-action-rsp` success. Optionally dismiss the alert.
   * `gearchange-req` / `reconnect-gearchange-req` → their rsp with success. For
     the minimum, either apply the changes (section 2.10) or reply success and send
     an update-ind so the watch reverts. **INFERRED** risk: the watch may keep
     local-only edits. The safer first step is to implement inserts, non-recurring
     updates and deletes.
2. **Push changes.** Use a `ContentObserver` on `CalendarContract.CONTENT_URI`
   (or the same JobScheduler trigger on `Events.CONTENT_URI`) plus
   `ACTION_TIMEZONE_CHANGED`, recompute the window, diff against the persisted
   snapshot, and send `calendar-update-ind` with `sequence+1`. Retry every 5 s, 3
   times, until `calendar-update-ack`. Only push once `sequence >= 0`, that is
   after the first change-req. Registering the observer fails without calendar
   permission; retry it on each later message, because the permission may be
   granted while the app runs (FINDINGS §71). Verified on a real Watch3: a change on
   the phone was pushed and acknowledged within about 2 s.
3. **Alerts (optional but valuable).** Samsung's trigger is Samsung-Calendar-only.
   Instead, listen for `CalendarContract.ACTION_EVENT_REMINDER` (requires being
   the alert handler) or poll `CalendarAlerts` where `state=1`. Then send
   `calendar-action-ind {id, notifyId, vcs(no VALARM)}` and retry until
   `calendar-action-ack`.
4. Send `calendar-firstdayofweek-ind` on `ACTION_LOCALE_CHANGED`. This is optional.

The snapshot can be an in-memory/persisted list of (the exact vcs string,
UID, ORIGINALSTART). The diff then reduces to set difference on the vcs strings,
which is equivalent to Samsung's `equals` for all fields that reach the wire.
(Samsung also compares some non-wire fields such as rrule text and ownerAccount;
including them is harmless but unnecessary.)

---

## 7. UNKNOWN / not determinable from phone code

1. ~~The sync window sizes.~~ Answered (2.2): 14 requests, today plus the next
   365 days in 30-day blocks (Watch3 firmware, VERIFIED).
2. ~~Watch interpretation of `...Z` times.~~ Answered (4.2): the `Z` is ignored and the
   time is read in the watch's own zone; all-day events are shifted 12 h inwards
   (Watch3 firmware, VERIFIED).
3. ~~The watch's time format in gearchange `DTSTART/DTEND`.~~ Answered (4.2): local time
   without `Z` (FINDINGS §72).
4. ~~The watch's key for matching `deleted_vcs`.~~ Answered (3.4): UID + parsed DTSTART +
   parsed DTEND (Watch3 firmware, VERIFIED).
5. ~~The watch's reaction to `sequence-rsp`.~~ Answered (2.7): a mismatch resets its
   number to 0 and starts a full resync; update-ind must be stored + 1 (Watch3 firmware,
   VERIFIED). The real watch sent `sequence-req` on connecting (FINDINGS §71).
6. The exact `action` strings in `calendar-action-req` (only `contains("dis")`
   is tested) and the semantics of `calendar-actionupdate-ind` (reason 100, no id).
7. `preferences_today_tz` semantics (the watch only stores it, 2.9), and the `GEO`
   integer scaling (informational: always 0 on a non-Samsung phone).
8. Whether `specVersion` other than 1 exists, or whether the watch checks it.
9. Whether the watch tolerates a missing response to a malformed
   `listwithoption-req` (Samsung sends none, Impl:479).
10. The meaning of `isEvent=false` in action-req (tasks? There is no task path in
    this package).

---

## 8. Watch Bridge implementation of edits and alerts (non-Samsung phone)

* **Watch edits (§2.10)**: CalendarCodec.parseGearChange → reply success first (failure only on a
  JSON error), then CalendarBridge.applyEdits, then an immediate diff/update-ind. Public API:
  insert into Events + Reminders (back-reference), update Events/_id (reminders replaced only if
  they differ), single-instance edit/delete via `Events.CONTENT_EXCEPTION_URI/<id>` with
  ORIGINAL_INSTANCE_TIME (delete = STATUS_CANCELED), delete Events/_id. Default calendar: first with
  access level ≥ 500, IS_PRIMARY first, made visible. Conflict check: the event's vcs entries in the
  last-sent snapshot vs now (Sync.phoneChanged) — differs → the watch edit is dropped and re-sent by
  the next diff. Watch ids for new events are kept in prefs `cal_uid` and emitted as `WATCHUID:` after
  `UID:`. No WRITE_CALENDAR → ignored after the success reply, as Samsung.
  **Verified on the emulator** (via DebugInject): new event + 15 min reminder created; an edit applied.
  **On the real Watch3** (0.0.6): an event added, edited and deleted on the watch did the same in
  Google Calendar on the phone, at the right times (§4.2).
* **Alerts (§2.11)**: instead of Samsung Calendar's SEND_ALERTINFO_ACTION we receive the platform
  `android.intent.action.EVENT_REMINDER` (manifest receiver, data content://com.android.calendar),
  read the CalendarAlerts rows for that alarmTime, and send calendar-action-ind with
  notifyId = CalendarAlerts._id. **Verified on the emulator**: the broadcast reaches a non-calendar app.
  **On the real Watch3** (0.0.6): the alert reached the watch and was acked; its snooze came back as
  `action` "snooze" (so the literal is "snooze"). Unlike alarms (ALARM.md, `snzCount`), the
  alert has no snooze field, and the Watch3 offered Snooze for it (VERIFIED, 0.0.6).
  Repeats: on a Xiaomi phone (Android 17) the platform broadcast the same reminder twice, 5 s
  apart, and both went to the watch (2026-12-14). Watch Bridge now sends each reminder once within 10 minutes (same
  CalendarAlerts row, instance begin and alarm time), instead of Samsung's 1 s per event. A second
  reminder for the same event is another row, and an edited event's new reminder has another
  begin or alarm time, so both still go through.
* **action-req (§2.12)**: dismiss → CalendarAlerts row STATE_DISMISSED (verified); snooze → Watch Bridge's
  own alarm (`SnoozeReceiver`, inexact, 1-minute window) sends the same calendar-action-ind again after
  5 minutes (AOSP Calendar's default snooze), unless the CalendarAlerts row was dismissed meanwhile. The
  watch gives no snooze length. The phone calendar app's own notification is not snoozed. This
  re-send is not yet tried on the real watch.
* **actionupdate-ind (§2.13)**: on a calendar change, any alert we sent that is now dismissed on the
  phone → one calendar-actionupdate-ind (not yet exercised on the emulator).
* WATCHUID inclusion rule (always when mapped) is INFERRED; Samsung's exact rule is in the UidMatching
  code path, not verified.
  How the watch reads it (2026-12-14, Watch3 firmware R850XXU1DWK2, `libconsumer-common.so`
  `CalendarJsonParser::_setEventInfo`, VERIFIED in watch code): the real watch's WATCHUID is
  `<the watch's Bluetooth address>+<its local event id>`. On a `vcs` it splits at `+` and links the
  event to its local id only when the address part is its own address. Watch Bridge echoes the
  watch's string unchanged, so this holds. (A value without `+` reaches `std::stoi` on an empty
  string, which throws unless something catches it (not checked); never send a WATCHUID the watch
  did not give.)
