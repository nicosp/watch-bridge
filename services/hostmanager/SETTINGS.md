# Watch settings from the phone

How Samsung's phone shows and changes the watch's own settings, and what Watch Bridge does.
Code: `WatchSettings`, `HostManagerSession.requestSettings` / `changeSetting`,
`app/.../WatchSettingsActivity`; tests: `WatchSettingsTests` (with the files a Galaxy Watch3 sent,
`fixtures/settings/`).

Citations: `G:` = `private/re/gearrplugin-src/sources/com/samsung/android/`, where these classes
decompiled cleanly; the Watch3 plugin's copies match where they decompiled.

## Transport

Settings are mirrored through the host manager's message-delivery tunnel, to and from the watch's
settings service `com.samsung.clocksetting.service` (`G:hostmanager/constant/SettingConstant.java:293`).

* **Phone → watch:** `mgr_host_message_delivery_req {to: "com.samsung.clocksetting.service", data: "<inner JSON>"}`,
  plain, no deviceid (`G:hostmanager/setting/SettingManager.java:1243-1253`, `G:hostmanager/jsonmodel/JSONUtil.java:447-461`).
* **Watch → phone:** `mgr_app_message_delivery_req {from, data: "<inner JSON>"}`.
* **Inner JSON** (`SettingManager.createJsonObject`): `msgId: "gear_setting_mirroring_sync_req"`, then
  `category`, `action`, `tag`, `parenttag`, `attribute`, `value`, each only when set.

| Action | Direction | Meaning |
|---|---|---|
| `fullsync`, no value | P→W | Send your settings. `category: "all"` asks for every category (`SettingManager.requestFullSync`). |
| `fullsync` with `value` | W→P | One category's whole XML file. (Samsung's phone can also send a whole file; Watch Bridge never does.) |
| `changed` | both | One setting: `tag`, `parenttag` (the element's parent: the file's root for a top-level setting), `attribute` for an attribute (an indexed choice's `index`), `value`. No answer. |

The categories and their file roots: `sound` (`soundSetting`), `display` (`displaySetting`),
`advancedfeatures` (`advancedFeatures`), `accessibility`, `quickSetting` (`editQuickSettings`),
`appSetting`, `watchface`, `watchInfo` (`SettingConstant.java:161-171`).

A Galaxy Watch3 (2026-12-12) answered a `category: all` request with all eight within a second.
Its settings service logged each change from the phone, for example
`set name (touchSound) with value(true)`, and applied it at once.

## The files (Galaxy Watch3)

Values are text; booleans are `true`/`false`. A choice with `<item>`s keeps the chosen position in
its `index` attribute. Excerpts (the full files are in `fixtures/settings/`):

```xml
<displaySetting>
  <brightness outdoorMode="false">6</brightness>          <!-- 1..10: Samsung's slider is 0..9000, value/1000 + 1 -->
  <autoLowBrightness>true</autoLowBrightness>
  <screenTimeout index="1"><item>10</item><item>15</item>…<item>300</item></screenTimeout>   <!-- seconds -->
</displaySetting>
<soundSetting>
  <soundmode>sound</soundmode>                              <!-- sound | vibrate | mute -->
  <vibrationIntensity index="0"><item>Strong</item><item>Light</item></vibrationIntensity>
  <touchSound>false</touchSound> …
</soundSetting>
<advancedFeatures>
  <wakeUpGesture>true</wakeUpGesture> <bezelWakeUp>true</bezelWakeUp> <touchWakeUp>false</touchWakeUp>
  <dndTurnOnNow lastModifiedTime="0"><enabled>false</enabled><endTime/><endTimeDisplay/></dndTurnOnNow>
  <dndScheduled lastModifiedTime="0"><enabled>false</enabled><day>0,1,2,3,4,5,6</day>
    <startTime>22:00</startTime><endTime>06:00</endTime></dndScheduled>   <!-- day: 0 = Sunday .. 6, ascending -->
  <theaterMode index="2" endtime="">false</theaterMode>     <!-- on/off; index = how many hours it stays on, 1..4 -->
  <goodNightMode>false</goodNightMode> …
</advancedFeatures>
<watchface>
  <watchAlwaysOn>true</watchAlwaysOn> <notiIndicator>true</notiIndicator> …
</watchface>
```

## What Watch Bridge changes

Only the settings in `WatchSettings.SETTINGS`, each checked against its kind and range before it
is sent: Do Not Disturb now (on, off, or on until a time) and scheduled (with its start and end time and its days), theater
mode and how long it stays on, goodnight mode, sound mode, vibration intensity, vibrate with sound, touch sounds, brightness, auto low
brightness, screen timeout, always-on watch, notification indicator, and the three wake-up
gestures. The screen asks for every category when it opens and shows changes the watch sends.

Never sent:

* a whole file (`fullsync` with a value: Samsung's `sendSettingFullDataToGear` overwrites the
  watch's file), `restricted`, or anything for the keyboard (`reset_keyboard_settings`,
  `clear_personalized_data`);
* accessibility settings (voice assistant, dark screen, zoom, negative colours): a wrong value can
  leave the watch hard to use;
* water lock (Samsung's phone only ever turns it on; it locks the touch screen until the user holds
  the home key on the watch).

### Three values worked out from the watch's own code

* **"Turn on now" until a time:** `endTime` under `dndTurnOnNow`, as `HH:mm`. Samsung's phone code
  reads this value but never sends it. The watch's `setValueDndTurnOnNow` reads characters 0-1 as
  hours and 3-4 as minutes. It sets a one-off end alarm (`DND_ONCE_SCHEDULE_END_ALARM_TIME`), which
  moves to the next day if the time has passed ("end Time is in next day"), and turns Do Not
  Disturb on. It then writes `enabled` true and `endTimeDisplay` ("Until 6:07 PM") itself.
  Turning DND on or off by hand clears the end time.
  Tried with a Galaxy Watch3: "until 18:07", sent at 18:04, turned DND on. At 18:07 the watch
  turned it off itself (`__END_DND_ONCE__`) and sent the phone the changes, so the screen followed.

* **Theater mode's `index` is hours.** The watch's settings service (`bin/setting-service`)
  converts it with `stoi`, refuses anything outside 1-4 ("theater mode index value invalid"), and
  stores index - 1 in `db/setting/theater_mode_duration`. Turning theater mode on
  (`setting-theater-mode-enable-popup`) sets its end alarm at now + (that value + 1) hours. The
  watch's own duration list has four entries. Tried with a Galaxy Watch3: 1, 3 and 4 hours were
  accepted, and 0 was refused.
* **`day` lists the days of the week**, comma-separated and ascending, with 0 = Sunday. This is
  Samsung's `convertPhoneDayToGearDay`, which subtracts one from Android's `Calendar.DAY_OF_WEEK`
  (`G:hostmanager/setting/SyncDNDManager.java:150-172`). Watch Bridge sends at least one day.
  Tried with a Galaxy Watch3: weekdays (`1,2,3,4,5`) and every day were applied.

## Do Not Disturb with the phone

Samsung syncs Do Not Disturb only on Samsung phones (`G:hostmanager/setting/SyncDNDManager.java:248-250`):
a phone change sets the watch's `dndTurnOnNow`, a watch change calls `setInterruptionFilter`, and
with both changed the newer `lastModifiedTime` wins. Watch Bridge does the same on any phone with
its own switch ("Same as the phone" under Do not disturb, off by default; `DndSync`):

* the phone's filter changes (`NotificationListenerService.onInterruptionFilterChanged`): the
  watch's "Turn on now" follows, when it differs;
* the watch changes it (`changed` on `dndTurnOnNow/enabled`): the phone follows through the
  notification listener's `requestInterruptionFilter` (priority only when on, all when off);
* the watch sends its file (on connecting, which asks for it when the switch is on, or when the
  Watch settings screen opens): the phone's state wins.

Each side is changed only when it differs, so nothing echoes. Tried with a Galaxy Watch3
(2026-12-12): the phone's Do Not Disturb on and off, the watch followed within a second each time
(`setValueDndTurnOnNow`) and sent nothing back. A change made on the watch is covered by the tests
but not yet tried on the watch.

## Not done yet

* Nothing in the allow-list. Other settings could be added the same way.
