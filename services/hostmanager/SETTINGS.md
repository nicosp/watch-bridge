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
    <startTime>22:00</startTime><endTime>06:00</endTime></dndScheduled>
  <theaterMode index="2" endtime="">false</theaterMode>
  <goodNightMode>false</goodNightMode> …
</advancedFeatures>
<watchface>
  <watchAlwaysOn>true</watchAlwaysOn> <notiIndicator>true</notiIndicator> …
</watchface>
```

## What Watch Bridge changes

Only the settings in `WatchSettings.SETTINGS`, each checked against its kind and range before it
is sent: Do Not Disturb now and scheduled (with its start and end time), theater and goodnight
modes, sound mode, vibration intensity, vibrate with sound, touch sounds, brightness, auto low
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

* Theater mode's duration (`index` of `theaterMode`), DND's days, and an end time for "Turn on now".
