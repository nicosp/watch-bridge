# SAP service: Alarm (`/system/alarm`)

Phone role: **PROVIDER**. Channel **100**, reliable. Service version 2.
Implementation: `com.samsung.accessory.saproviders.saalarm.SAAlarmProviderImpl`.

Citations are relative to the jadx output root
`.../scratchpad/re/plugin-src/sources/`, abbreviated:

- `Impl` = `com/samsung/accessory/saproviders/saalarm/SAAlarmProviderImpl.java`
- `Json` = `com/samsung/accessory/saproviders/saalarm/SAAlarmjSonDataModel.java`
- `Model` = `com/samsung/accessory/saproviders/saalarm/SAAlarmModel.java`
- `ClkProv` = `com/sec/android/app/clockpackage/alarm/AlarmProvider.java` (an old copy of Samsung Clock bundled in the plugin)
- `ClkItem` = `com/sec/android/app/clockpackage/alarm/AlarmItem.java`
- `ClkAlarm` = `com/sec/android/app/clockpackage/alarm/Alarm.java`

## 0. What this service is (and is not)

This service **mirrors the phone's ringing alarm to the watch**. When the phone's Clock app starts ringing, the phone pushes an "alert on" message. The watch can then snooze, dismiss or mute that phone alarm, and the phone pushes "alert off" when it stops ringing.

It is **not** an alarm-list sync service:

- No message lists, creates, edits or deletes alarms.
- No message carries the repeat days.
- The only edit to a stored alarm is `enable`/`disable` by id, through `alarm-action-req`.

The watch's own alarms are local to Tizen and do not go through this channel. Nothing in this code involves them.

(Found 2026-12-14 in the Watch3 firmware R850XXU1DWK2, `bin/consumer`: the watch's consumer can also build three watch-to-phone messages that Samsung's phone plugin does not handle: `phone-add-alarm-req` (one alarm in Samsung Clock column names: `notitype`, `_id` -1, `active` 1, `createtime`, `alerttime`, `alarmtime` HHMM, `repeattype`, `snzactive`, `snzduration`, `snzrepeat`, `snzcount`, `name` "", `alarmsound` 0 and fixed others), `phone-update-alarm-req`, and `phone-delete-alarm-req` with an `alarm-list` array. What makes the watch send them was not traced, and none was seen from the real watch. Watch Bridge logs them as an unknown alarm message.)

## 1. Payload framing

- The payload is a bare JSON object as text. It has no prefix, header byte or length.
  - Sending: `sAAlarmProviderConnection.send(100, str2.getBytes());` (Impl:650). `getBytes()` uses the platform default charset, which is UTF-8 on Android.
  - Receiving: `String str = new String(bArr);` (Impl:968).
- The provider uses plain **`send()`**, never `secureSend()` (Impl:650 is the only send site).
- The message type is in the key **`"msgId"`**, for example `jSONObject.put("msgId", SAAlarmModel.ALARM_ACTION_RESPONSE);` (Json:58).
- Inbound dispatch matches on a **substring of the raw text**, not on a parsed `msgId` (Impl:625-631):
  ```java
  if (str2.contains(SAAlarmModel.ALARM_ACTION_REQUEST)) { giveAlarmAction(str, str2); }
  else if (str2.contains(SAAlarmModel.ALARM_NOTIONOFF_REQ)) { alarmNotiOnOffReceive(str, str2); }
  else if (str2.contains(SAAlarmModel.WATCH_MUTE_ACTION_REQUEST)) { sendMuteAction(); }
  ```
  These checks run in this order. Any other text is silently ignored.

### msgId constants (Model:7-14)

| Constant | String | Direction |
|---|---|---|
| ALARM_ACTION_REQUEST | `alarm-action-req` | watch -> phone |
| ALARM_ACTION_RESPONSE | `alarm-action-rsp` | phone -> watch |
| ALARM_ALERT_IND | `alarm-alert-ind` | phone -> watch |
| ALARM_DATA_RESPONSE | `alarm-data-rsp` | defined in `AlarmModelJson.toJSON` (Json:169) but **never sent**. `AlarmModelJson` is only used as a data holder for `alarm-alert-ind`. |
| ALARM_NOTIONOFF_REQ | `alarm-notification-req` | watch -> phone |
| ALARM_NOTIONOFF_RSP | `alarm-notification-rsp` | phone -> watch |
| MUTE_ALARM_ACTION | `mute-alarm-req` | phone -> watch |
| WATCH_MUTE_ACTION_REQUEST | `watch-mute-alarm-req` | watch -> phone |

## 2. Messages

### 2.1 `alarm-notification-req` (watch -> phone): handshake / settings

Parsed by `AlarmNotificationOnOffReq.fromJSON` (Json:333-339):

```java
this.mMsgId = jSONObject.getString("msgId");
this.mNotiOnoff = jSONObject.getString(NOTI_STATE);   // "notiState"
if (jSONObject.has("version")) { this.mConsumerVersion = jSONObject.getInt("version"); }
```

| Field | Type | Req. | Meaning |
|---|---|---|---|
| msgId | string | yes | `"alarm-notification-req"` |
| notiState | string | yes | Watch-side "alarm notification" on/off setting. The phone stores it in prefs `State_Noti_On_Off`/`OnOffState` (Impl:687-690) and never reads it back in this class. The exact value strings are UNKNOWN (probably `"on"`/`"off"`). The watch's consumer (`bin/consumer`) builds the message as `{"msgId":"alarm-notification-req","notiState":"<string>","version": 100}`, so `version` is always 100 on the Watch3; the caller that picks the string was not traced (informational: Watch Bridge does not use it). |
| version | int | optional | Consumer (watch) version. Stored as `consumer_version` (Impl:685,691). It defaults to 0 when the field is absent. |

The phone handles it in `alarmNotiOnOffReceive` (Impl:676-765):

1. It replies with `alarm-notification-rsp`, but only `if (this.DeviceList != null)` (Impl:696, 708). `DeviceList` is HostManager's `getDevicesToSend("alarm")`, which is the companion app's per-app "send alarm notifications to watch" setting.
2. It then replays the **last stored alert state** (Impl:721-764):
   - If the state is `"on"` and `timeInMillis - currentTime < 65000` (Impl:736), it resends the stored `alarm-alert-ind` (value `on`) verbatim (Impl:739).
   - If the state is `"on"` but the alert is older than 65 s, it sends `alarm-alert-ind` with `value:"off"` and **id 0** (no-arg constructor, Impl:744-747), then stores `Off`.
   - If the state is `"off"`, it sends `alarm-alert-ind` `value:"off"` with id 0 (Impl:756-761).
   - If nothing is stored (the default is `"null"`), it sends nothing.
   - The state strings are `"On"`/`"Off"` (`SAEmailNotiLogs.ACCOUNT_CHANGE_EXTRA_ON/OFF`, saved at Impl:462/468) and are compared case-insensitively.

### 2.2 `alarm-notification-rsp` (phone -> watch)

`AlarmNotificationOnOffRes.toJSON` (Json:364-369):

```json
{"msgId":"alarm-notification-rsp","result":"success","version":100}
```

| Field | Type | Meaning |
|---|---|---|
| result | string | `"success"` when the prefs commit succeeds (Impl:693), otherwise `"failure"` (Impl:705) |
| version | int | Provider version, always `100` (`PROVIDER_VERSION = 100`, Impl:59). The constructor is called with literal `100` at Impl:693/705. |

### 2.3 `alarm-alert-ind` with value `on` (phone -> watch): the phone alarm is ringing

`AlarmAlertNotification.toJSON` (Json:274-290). The field order as built:

```json
{"msgId":"alarm-alert-ind","value":"on","id":12,"alarmName":"Wake up","alarmTime":730,
 "active":1,"snz":1,"alertTime":1763795400000,"snzDuration":1,"snzRepeat":2,"snzCount":0,
 "currentTime":1763795401234,"alarmSoundType":2,"unlimitedSnooze":-1}
```

(The values above are illustrative.)

| Field | Type | Source column (Impl:781 / ClkProv:22-71) | Meaning |
|---|---|---|---|
| value | string | `"on"` (Impl:405) | Alert state |
| id | int | col 0 `_id` | Samsung Clock alarm row id. The phone gets it from the broadcast extra `alertAlarmID` (Impl:295). |
| alarmName | string | col 20 `name` | Label. It can be absent (see the note below). |
| alarmTime | int | col 4 `alarmtime` | Wall-clock time **HHMM** = hour*100 + minute. Evidence: `calendar.set(11, this.alarmTime / 100); calendar.set(12, this.alarmTime % 100);` (ClkItem:126-127). |
| active | int | col 1 `active` | 0 = inactive, 1 = active. Clock also uses 2 = snooze and 3 = subdue (ClkAlarm:9,16,17,18). |
| snz | int | col 7 `snzactive` | Snooze enabled, 1 or 0 |
| alertTime | long | col 3 `alerttime` | Epoch ms of this alert. Clock schedules it with `alarmManager.set(0, nextAlarm.alarmAlertTime, ...)`, which is RTC_WAKEUP (ClkProv:139). |
| snzDuration | int | col 8 `snzduration` | **Index** into `ALARM_DURATION_TABLE = {3, 5, 10, 15, 30}` minutes (ClkAlarm:25, used at ClkItem:220,853) |
| snzRepeat | int | col 9 `snzrepeat` | **Index** into `ALARM_SNOOZE_COUNT_TABLE = {1, 2, 3, 5, 10}` (ClkAlarm:24, used at ClkItem:255) |
| snzCount | int | col 10 `snzcount` | In the bundled Clock copy, the number of snoozes done so far. **The Watch3 reads it as the snoozes left**: see "The watch's side" below |
| currentTime | long | `Calendar.getInstance().getTimeInMillis()` (Impl:779) | Phone clock when the message was built. The phone also uses it for the 65 s staleness check. |
| alarmSoundType | int | col 15 `alarmsound` | Raw Samsung Clock sound type. The value meaning is UNKNOWN. (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: the consumer passes it to the alert app as `soundType`; the alert app only stores it with the alarm data and logs it. The sound it plays is fixed: `Digital_Beep.ogg` from the watch's own ringtones, as sound, vibration or both from the watch's sound settings and at the watch's volume, only a short system feedback during a call, and no sound in theater mode or DND (from its log messages). VERIFIED in watch code: `AlarmMobileAlertApp` `_initAlarmValue` and the sound start function. So any value works.) |
| unlimitedSnooze | int | Clock broadcast extra `alarm_backupversion` | `-1` if `snz == 0`, otherwise `mUnlimitedSnoozeValue` (Json:261-266). That value defaults to -1 (Impl:534) and is set from `RESPONSE_ALARM_BACKUPVERSION` (Impl:362-363). The semantics are UNKNOWN. (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2: the consumer passes it to the alert app as `snzLimit`, and the alert app never reads `snzLimit`, VERIFIED (its only extras are `id`, `alarmTime`, `alarmName`, `snz`, `snzCount`, `snzRepeat`, `soundType`). It has no effect on the Watch3; FINDINGS §71 saw the same.) |

Note: if the Clock row is not found, `getAlarmData` returns null. The constructor then hits a NullPointerException after it has set `mValue` and `mAlarmId`, and swallows it (Json:247-270). The message then goes out with `value:"on"`, the `id`, all ints 0, `unlimitedSnooze` 0, and **no `alarmName` key**, because `JSONObject.put(k, null)` removes the key. So the watch apparently tolerates a minimal message. The decompiled row-search loop at Impl:775-778 is mangled by jadx. It is meant to scan rows until `_id == id`.

### 2.4 `alarm-alert-ind` with value `off` (phone -> watch): the alarm stopped ringing

`AlarmAlertStopNotification.toJSON` (Json:201-206):

```json
{"msgId":"alarm-alert-ind","value":"off","id":12}
```

The `id` comes from the `alertAlarmID` extra of `ALARM_STOPPED_IN_ALERT` (Impl:313). When the off message is replayed during the handshake, the id is `0`.

### 2.5 `alarm-action-req` (watch -> phone): an action on an alarm

`AlarmActionReqMsgArgs.fromJSON` (Json:29-31):

```json
{"msgId":"alarm-action-req","id":12,"action":"dismiss-alarm"}
```

| action (case-insensitive) | Phone behaviour (Impl:818-864) |
|---|---|
| `enable` | Clock CP `update(uri, {active:1}, "_id = <id> AND active = ?", ["0"])` (Impl:819-820) |
| `disable` | Same with `{active:0}` and `active = 1` (Impl:827-828) |
| `snooze-alarm` | Broadcast `com.samsung.sec.android.clockpackage.alarm.ALARM_STOP` with extra `bDismiss=false` (Impl:836-839) |
| `dismiss-alarm` | Same broadcast with `bDismiss=true` (Impl:844-847) |
| `dismiss-smart` | Broadcast `...alarm.SMARTALARM_STOP` with `bDismiss=true` (Impl:852-855) |
| `snooze-smart` | Broadcast `...alarm.SMARTALARM_STOP` with `bDismiss=false` (Impl:859-862) |

The extra key `bDismiss` is `SACalendarConstants.CalendarExtra.IS_DISMISS` (`sacalendar/SACalendarConstants.java:20`).

### 2.6 `alarm-action-rsp` (phone -> watch): the ack, always sent

`AlarmActionRespMsgArgs.toJSON` (Json:57-60):

```json
{"msgId":"alarm-action-rsp","id":12}
```

- The response carries **only the id**. The 5-arg constructor takes action, success, result string and code, but discards all of them: `this.mAlarmId = i;` (Json:51-53). Success and failure ("not updated") are therefore indistinguishable on the wire.
- The ack is sent unconditionally (Impl:874).
- For an unknown action the default constructor is used, so the ack is `{"msgId":"alarm-action-rsp","id":0}`.

### 2.7 `watch-mute-alarm-req` (watch -> phone): mute the ringing phone alarm

Only the substring is checked. The phone then sends the broadcast `com.samsung.sec.android.clockpackage.alarm.ALARM_MUTE` (Impl:48, 1050-1053). It sends no reply. The other fields of this message are UNKNOWN; the phone does not read them.

### 2.8 `mute-alarm-req` (phone -> watch): the phone was palm-covered or flipped

`{"msgId":"mute-alarm-req"}` (Json:385-388).

The phone sends it when either of these happens while an alert is active:

- Samsung motion recognition reports motion 10 (Impl:125-128, 158-161).
- The broadcast `com.samsung.android.motion.PALM_DOWN` arrives while `START_Flag` is set (Impl:1022-1024).

Presumably the watch then mutes its own alert. (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, VERIFIED in watch code: the consumer sets its preference `.alarmConsumerSapReq` to `mute`; the alert app's change callback then stops and frees its sound player, which silences the sound and vibration, and marks the alert as muted. The alert stays on screen with its buttons. The consumer acts on only two incoming messages, `alarm-alert-ind` and `mute-alarm-req`; `alarm-notification-rsp` and `alarm-action-rsp` are not read.)

## 3. Conversation flow

1. **Connection.**
   - The phone provider actively connects. On `ALARM_STARTED_IN_ALERT` it calls `findPeers()` -> `findPeerAgents()` -> `requestServiceConnection(peer)` (Impl:294, 666-674, 909-910).
   - Incoming connections from the watch are accepted by the `SAAgentV2` default `acceptServiceConnectionRequest(peerAgent)` (`com/samsung/android/sdk/accessory/SAAgentV2.java:259-264`).
   - On success, if an alert is pending, the phone immediately sends it: `sendNotification(this.startAlarmData_gear2)`. Then, if a stop is pending (`STOP_Cnt >= 1`), it sends the stop (Impl:938-952).
2. **Handshake.** The watch sends `alarm-notification-req`. The phone replies `alarm-notification-rsp` and then the replayed last state (on, off or nothing), as in 2.1.
3. **Ring.**
   - Samsung Clock broadcasts `com.samsung.sec.android.clockpackage.alarm.ALARM_STARTED_IN_ALERT` with int extra `alertAlarmID` (Impl:49, 295).
   - The phone waits 1 s (Impl:398) and reads the row from the Clock CP.
   - It saves the JSON as the last state "On" and, if HostManager allows alarm notifications (`isNotificationEnabled("alarm")`, Impl:420-422), sends `alarm-alert-ind` `on` (Impl:426).
   - HostManager forwards these Clock broadcasts to the plugin (`com/samsung/android/hostmanager/service/HostManager.java:2371-2377`).
4. **User acts on the watch.**
   - The watch sends `alarm-action-req` with `snooze-alarm` or `dismiss-alarm` (or the `-smart` variants). The phone tells Clock and acks `alarm-action-rsp`.
   - Or the watch sends `watch-mute-alarm-req`, and the phone mutes Clock.
5. **Stop.**
   - Clock broadcasts `ALARM_STOPPED_IN_ALERT` with `alertAlarmID` (Impl:50, 310-313). This happens after snooze or dismiss from either side, or after a timeout.
   - The phone sends `alarm-alert-ind` `off` once per start: the guard is `START_Flag && STOP_Cnt == 0` (Impl:330). It sends only when `DeviceList != null` (Impl:327), and stores "Off".
6. **Enable/disable.** The watch can send `alarm-action-req` `enable`/`disable` at any time. The phone **never pushes** list or alarm changes; there is no phone-initiated message except `alarm-alert-ind` and `mute-alarm-req`.
7. **Lifecycle.** The agent stops itself after roughly 62 x 1 s (or 62 x 6 s) of inactivity (Impl:225-254) and closes the socket. Our app does not need to copy this.

The phone sends no error message. Errors are only logged.

## 4. Field encodings, summarised

- **Time of day:** `alarmTime` is an int in HHMM form (730 = 07:30, 2215 = 22:15) (ClkItem:126-127).
- **Absolute times:** `alertTime` and `currentTime` are epoch milliseconds, as longs.
- **Repeat days:** not on the wire. In Samsung Clock the `repeattype` column is col 5 (ClkProv:34). It uses `& 15` for the once/daily/weekly kind and `& 14` for checks (ClkItem:179, 508). The full day-bit layout is irrelevant to this protocol.
- **Snooze:**
  - `snz` is 0/1 for enabled.
  - `snzDuration` is an index into minutes {3,5,10,15,30}.
  - `snzRepeat` is an index into counts {1,2,3,5,10}.
  - `snzCount` is the number of snoozes done (the bundled Clock); the Watch3 reads it as the snoozes left.
  - These tables come from the old bundled Clock copy. Newer Samsung Clock versions may use other tables (UNKNOWN).
- **Label:** `alarmName` is a string and may be absent.
- **Sound:** `alarmSoundType` is a raw int whose meaning is UNKNOWN. Vibration has no separate field.
- **Alarm id:** Samsung Clock `_id` (an int). In replayed "off" messages it is 0.

## 5. Phone-side data access

### Samsung implementation

- **Content provider:** `content://com.samsung.sec.android.clockpackage/alarm` (Impl:542; ClkProv:73). It is queried with null projection, selection and order (Impl:770), and read by **column index**:
  - 0 `_id`
  - 1 `active`
  - 3 `alerttime`
  - 4 `alarmtime`
  - 7 `snzactive`
  - 8 `snzduration`
  - 9 `snzrepeat`
  - 10 `snzcount`
  - 15 `alarmsound`
  - 20 `name`

  The full column map is at ClkProv:22-42 and 52-71. Enable/disable updates the `active` column (Impl:819-828).
- **Broadcasts received from Samsung Clock:**
  - `com.samsung.sec.android.clockpackage.alarm.ALARM_STARTED_IN_ALERT` and `...ALARM_STOPPED_IN_ALERT`, each with extra `alertAlarmID`.
  - `android.intent.action.RESPONSE_ALARM_BACKUPVERSION`, with extra `alarm_backupversion`.
- **Broadcasts sent to Samsung Clock:**
  - `...alarm.ALARM_STOP` and `...alarm.SMARTALARM_STOP`, each with `bDismiss`.
  - `...alarm.ALARM_MUTE`.
  - `com.sec.android.clockpackage.REQUEST_ALARM_BACKUPVERSION`, sent to package `com.sec.android.app.clockpackage` (Impl:218-220).

### Non-Samsung phone (Watch Bridge)

No ring broadcast or alarm content provider is public.

**Detecting ring start and stop.**

- Use a `NotificationListenerService`. While an alarm rings, the clock app (for example Google Clock `com.google.android.deskclock`, or AOSP DeskClock) posts a notification with `category == Notification.CATEGORY_ALARM`. Its posting is the start; its removal is the stop.
  - Also require the notification to be pinned: `FLAG_ONGOING_EVENT`, `FLAG_NO_CLEAR` or `FLAG_FOREGROUND_SERVICE`. Since Android 14 a foreground-service notification may lack `FLAG_ONGOING_EVENT`: Google Clock on Android 17 posts its ringing alarm with `NO_CLEAR|FOREGROUND_SERVICE` only (FINDINGS §71), and requiring `ONGOING` alone missed every alarm.
  - The Xiaomi Clock (`com.android.deskclock` on a Xiaomi phone on Android 17, 2026-12-14) sets **no category**. Its ringing alarm is a pinned notification (`ONGOING|NO_CLEAR|FOREGROUND_SERVICE`) with a full-screen intent and the buttons "Stop" and "Snooze", on channel `channel_id_deskclock_alarm`. About a minute before, it posts an "upcoming alarm" notification (not pinned, no full-screen intent, button "Turn off"); after a snooze, a pinned notification on `channel_id_deskclock_snooze` with no buttons and no full-screen intent. Checked with Watch Bridge 0.0.8 and the real Watch3: the alarm showed on the watch, and dismissing it there stopped it on the phone. So, for the package `com.android.deskclock` only, a pinned notification with no category, on channel `channel_id_deskclock_alarm`, with a full-screen intent counts as ringing too. AOSP DeskClock has the same package name but sets `CATEGORY_ALARM`, so the first rule covers it. 
  - The ColorOS Clock (`com.coloros.alarmclock`, Oppo and Realme; read from its 16.19.4 APK, 2026-12-14) sets **no category and no full-screen intent**: its alarm service starts the alarm screen itself. The ringing alarm is the notification that service posts with `startForeground` on channel `com.oplus.alarmclock.channel`, title the alarm's time, text the label, buttons "Snooze" (only if snoozing is allowed) and "Stop". Every other notification of the app uses the same channel: the snoozed notification (ongoing, button "Cancel snooze"), a "live update" copy of the ringing alarm (ongoing, same buttons), and the work-day reminder. Those are posted with `notify()`, so only the ringing one has `FLAG_FOREGROUND_SERVICE`. So, for `com.coloros.alarmclock` only, a notification with no category on that channel with `FLAG_FOREGROUND_SERVICE` counts as ringing.
  - AOSP DeskClock (`com.android.deskclock`; read from its source, `AlarmNotifications.kt`, 2026-12-14): the ringing alarm is posted with `startForeground` on channel `alarmNotification`, `CATEGORY_ALARM`, ongoing, with a full-screen intent and the buttons Snooze and Dismiss. Its upcoming, snoozed and missed notifications use `CATEGORY_EVENT`.
  - Samsung Clock (`com.sec.android.app.clockpackage`; read from its 12.6.50.51 APK, 2026-12-14): the ringing alarm is posted with `startForeground` on channel `notification_channel_firing_alarm_and_timer_in_dex`, `CATEGORY_ALARM`, ongoing, no full-screen intent. It has the buttons "Dismiss" and "Snooze" **only while the phone shows on an external display (DeX)**, so normally the watch's dismiss and snooze find no button to press. Its snoozed alarm is **also** pinned with `CATEGORY_ALARM` (channel `notification_channel_snoozed_alarm`, button "Dismiss"), and so is a notification during emergency callback mode (channel `notification_channel_other`), so for Samsung the channel decides. A ringing timer shares the channel but sets no category.
  - The rules Watch Bridge applies (`AlarmMirror.isAlarm`), each on a pinned notification:

    | Package | Ringing alarm |
    |---|---|
    | `com.google.android.deskclock` (Google Clock) | `CATEGORY_ALARM` |
    | `com.android.deskclock` (AOSP DeskClock; Xiaomi Clock) | `CATEGORY_ALARM`; or no category, channel `channel_id_deskclock_alarm` and a full-screen intent |
    | `com.sec.android.app.clockpackage` (Samsung Clock) | `CATEGORY_ALARM` on channel `notification_channel_firing_alarm_and_timer_in_dex` |
    | `com.coloros.alarmclock` (ColorOS Clock: Oppo, Realme) | no category, channel `com.oplus.alarmclock.channel`, `FLAG_FOREGROUND_SERVICE` |
    | any other app | `CATEGORY_ALARM` |
  - Check the active notifications when the listener connects, so an alarm that was already ringing is mirrored too.
- From that notification you can synthesise:
  - `id`: a stable hash of the notification key.
  - `alarmName`: the notification title or text.
  - `alarmTime`: HHMM of the post time.
  - `alertTime` and `currentTime`: now.
  - `snz`: 1 if a Snooze action exists.
  - `active`: 1.
  - `snzDuration` 1 (5 min) and `snzRepeat` 2 (3 times), Samsung Clock's defaults; `snzCount` the snoozes left (3, or 0 without a Snooze button), `unlimitedSnooze` -1, and `alarmSoundType` 0.
  - On a real Watch3 the watch offered no Snooze while Watch Bridge sent `snzCount` 0 (FINDINGS §71, §72); `unlimitedSnooze` 3 instead of -1 changed nothing. The watch's alert app explains it (below): it needs `snzCount` > 0. With `snzCount` 3 (0.0.9) the watch offered Snooze, and pressing it snoozed the Xiaomi Clock alarm on the phone.
**The watch's side** (Watch3 firmware R850XXU1DWK2, `com.samsung.alarm-mobile-alert-solis`, read with IDA, 2026-12-14):

- The watch's alarm consumer (`bin/consumer`) passes `snz`, `snzCount`, `snzRepeat` and `snzDuration` from `alarm-alert-ind` on to the alert app unchanged, with `snzLimit`.
- The alert app (`AlarmMobileAlertApp::_initAlarmValue`) shows the Snooze button only when `snz` is not 0 **and `snzCount` > 0**; with `snzCount` 1 it sets a second flag (presumably the last snooze). It maps `snzRepeat` through the same table {1, 2, 3, 5, 10}. So for the watch `snzCount` is the number of snoozes left, and Watch Bridge sends the snooze count of `snzRepeat` (3), or 0 when the clock has no Snooze button.
- A watch log of the alarm shows `snz = 1` and, with `snzCount` 0, "snoozeIcon is nullptr" when the alarm is dismissed.

- `AlarmManager.getNextAlarmClock()` gives only the next trigger time and a show intent. It is useful for checking that a CATEGORY_ALARM notification is really the alarm, but there is no ring event.

**Snooze and dismiss.** Fire the notification's own action `PendingIntent`s ("Snooze"/"Dismiss"). This is the most reliable route. Alternatively, use `AlarmClock.ACTION_SNOOZE_ALARM` and `ACTION_DISMISS_ALARM` (API 23+, permission `com.android.alarm.permission.SET_ALARM`). These are activity intents, so background-activity-start limits apply; a CompanionDeviceManager association helps. Support varies by clock app.

**Mute.** There is no API. A possible hack is to temporarily set `STREAM_ALARM` volume to 0 via `AudioManager` and restore it on stop. This is a best-effort approximation.

**Enable/disable by id.** **Not possible.** There is no public API to list or toggle alarms by id: `ACTION_SET_ALARM` only creates alarms. Reply with `alarm-action-rsp` (id echoed) anyway, since the ack carries no status.

**Phone palm-mute (`mute-alarm-req`).** You can omit it, or send it from your own trigger.

| Watch feature | Non-Samsung phone |
|---|---|
| Watch shows "phone alarm ringing" | **Works**, via NotificationListener plus a synthesised `alarm-alert-ind` |
| Watch stops showing it when the phone alarm stops | **Works**, through notification removal |
| Snooze or dismiss the phone alarm from the watch | **Works** through notification actions (or AlarmClock intents, depending on the clock app) |
| Mute the phone alarm from the watch | Approximate only (alarm-stream volume hack) |
| Enable/disable a phone alarm from the watch | **Does not work** (ack only) |
| Smart alarm snooze/dismiss | Treat it the same as normal snooze/dismiss |

## 6. Minimum viable phone implementation

1. Register the provider for `/system/alarm` on channel 100 and accept the watch's connection. Also connect proactively when a ring starts, if your SAP stack supports initiating. (Watch Bridge: `AlarmMirror` sends through `ServiceChannel`, which opens the service connection when needed; the simulated watch checks a push without the watch opening it first (`PHONE_OPENED_ALARM`, `ALARM_PUSH_OK`). With no connection to the watch at all, the push is dropped rather than queued: the watch gets the current state from `alarm-notification-req` at its next handshake.)
2. On `alarm-notification-req`:
   - Send `{"msgId":"alarm-notification-rsp","result":"success","version":100}`.
   - Then send the current state: the full `alarm-alert-ind` `on` if an alarm rang within the last 65 s and is still ringing, otherwise `{"msgId":"alarm-alert-ind","value":"off","id":0}`.
3. On phone ring start, send `alarm-alert-ind` `on` with all 14 keys listed in 2.3. On ring stop, send `{"msgId":"alarm-alert-ind","value":"off","id":<same id>}`. Queue the message if the socket is not yet connected.
4. On `alarm-action-req`:
   - Handle `snooze-alarm`/`snooze-smart` (snooze) and `dismiss-alarm`/`dismiss-smart` (dismiss). Treat `enable`/`disable` as no-ops on non-Samsung phones.
   - Always reply `{"msgId":"alarm-action-rsp","id":<id>}`.
5. Optionally handle `watch-mute-alarm-req`. It needs no reply.

Dispatch by `msgId` after parsing. This is safer than Samsung's substring matching, and the effect is equivalent.

## 7. UNKNOWN

- The `notiState` value strings sent by the watch (informational). ~~What the watch does with `alarm-notification-rsp`~~: nothing, the Watch3 consumer ignores it (2.8).
- Whether the watch requires all `alarm-alert-ind` fields. The Samsung null-row path sends ints 0 and no `alarmName`, which suggests it is lenient, but this is unverified. (2026-12-14, Watch3 firmware: the consumer copies whichever keys are present; the alert app uses only `id`, `alarmTime`, `alarmName`, `snz`, `snzCount`, `snzRepeat` and `soundType`, and without `snz` it logs "type is not passed from provider" and shows no Snooze.)
- The meaning of `alarmSoundType` values and of `unlimitedSnooze` (`alarm_backupversion`) for Samsung Clock. Only the hint `mUnlimitedSnoozeValue <= 2` appears (Impl:244). For the Watch3 both are answered: neither changes anything (2.3).
- ~~Whether the watch uses `snzDuration`/`snzRepeat` as table indices or as minutes.~~ Answered (Watch3 firmware): `snzRepeat` is an index into {1, 2, 3, 5, 10}; `snzDuration` is never read by the alert app (the phone does the snooze). Modern Samsung Clock tables may differ from the bundled copy.
- The extra fields, if any, of `watch-mute-alarm-req`. ~~How the watch reacts to `mute-alarm-req`~~: answered (2.8): it silences its alert and keeps it on screen.
- The behaviour on the watch side after `alarm-action-rsp`: whether it waits for `alarm-alert-ind` `off` to close its UI. (2026-12-14, Watch3 firmware: the rsp is ignored; `alarm-alert-ind` `off` sets `.alarmConsumerSapReq` to `off`, which makes the alert app exit if it is still open, or exit at launch if the off came first. Whether the app also closes itself right after Snooze/Dismiss was not traced.)
- When or whether the watch ever sends `enable`/`disable`. The watch UI path is not visible from the phone code.
- Whether the watch (consumer) itself initiates the connection on its own, or only after the phone connects. Both are supported by the phone code.
- Whether onServiceConnectionResponse fires on the accept path in this SDK. I assumed it does (SAAgentV2.java:895 logs CONNECTION_SUCCESS in the shared handler) but did not trace it fully.
