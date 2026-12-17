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

Also these, each a tag Samsung's Watch3 settings screens send (`Pg:` =
`plugin-src/.../gearoplugin/`) and that the Watch3's `setting-service` has a setter for:

| Setting | category / parenttag / tag (attribute) | Kind | Samsung's screen |
|---|---|---|---|
| Easy mute, answer with a gesture, touch sensitivity, goodnight every night | advancedfeatures / advancedFeatures / `smartGestureEasyMute`, `smartGesturePhone`, `touchSensitivity`, `turnOnDaily` | true/false | `Pg:activity/mirroring/advancedfeatures/HMGestures.java:172,183`, `HMAdvancedFeaturesFragment.java:507`, `HMGoodnightMode.java:124` |
| Double press, press and hold the Home key | advancedfeatures / advancedFeatures / `doublePress`, `pressAndHold` (`index`) | index into the watch's `<item>`s; one marked `enabled="0"` is refused | `common/HMSettingRadioButtonListAdapter.java:330`, `HMAdvancedFeaturesFragment.java:1060` |
| Volumes | sound / volume / `ringtone`, `media`, `notification`, `system`, `bixby` | 0–15 (the Watch3 sent 7–11; the top is inferred) | `soundsetting/HMVolumeFragment.java:477-509` |
| Call and notification vibration pattern | sound / soundSetting / `ringtoneVibration`, `notificationVibration` (`index`) | index | `HMSettingRadioButtonListAdapter.java:270-290` |
| Long vibration, hourly chime, ticking, screen lock, charging, keypad sounds, vibration feedback | sound / soundSetting / `longVibration`, `hourlyChime`, `tickingSound`, `screenLockSound`, `chargingSound`, `dialingKeypadTone`, `vibrationFeedback` | true/false | `HMSoundSettingV2Fragment.java:195`, `HMSystemSounds.java:176-206` (hourly chime goes under sound, though watchface lists it too) |
| Charging information | display / displaySetting / `showChargingInfo` | true/false | `HMDisplaySettingFragment.java:242` |
| Show last app | display / displaySetting / `showLastApp` (text) | 0 within 20 s, 1 within 2 min, 2 within 1 h: the watch's own three options (`WDS_TPLATFORM_SBODY_WITHIN_*` in its display settings); the XML carries the number only | `HMSettingRadioButtonListAdapter.java:318`, `HostManagerUtils.java:1880-1886` |
| Status icons, ongoing activity icon and where it sits | watchface / watchface / `showStatus`, `ongoingIcon`, `ongoingPosition` | true/false; 0 bottom centre, 1 right, 2 left | `watchface/control/ui/UiControlWatchfacesSettings.java:173-185` |

A volume change makes the watch play a sample tone until it is told to stop (seen on the Watch3 with
0.0.22: the media volume's preview went on for a while). Samsung's volume screen stops it when it closes
with `{category: "sound", action: "prelisten", tag: "volume", parenttag: "soundSetting", value: "finish"}`
(`HMVolumeFragment.onStop`, `SettingManager.updateXML` action 5); Watch Bridge sends the same 1.5 s after
a volume change, and when the settings screen closes.

The ringtone is `sound / soundSetting / ringtoneList`, attribute `index` into the watch's own `<item><name/>
<userTone/></item>` list (the user's own tones too), followed by attribute `highlightsOnly` "false"
(`Pg:activity/mirroring/soundsetting/HMRingToneListAdapter.java:118-119`). The notification sound is
`sound / soundSetting / notificationSound`, a number 0-9 into a list the XML doesn't carry. The Watch3's
`setting-service` (`StSyncSoundManager::_setCurrentNotiTone`, read with IDA) maps it to a fixed file and stores
the path in `db/setting/sound/noti/msg_ringtone_path`: 0 `Beep`, 1 `Chirp`, 2 `Flicker`, 3 `Handbell`, 4 `Knock`,
5 `Music_Box`, 6 `Sky`, 7 `Soft_Chime`, 8 `Ticking_Clock`, 9 `Wine_Cork` (`.ogg` under
`/opt/usr/data/settings/Alerts`), and refuses any other number. These are the names Samsung's Watch3 plugin shows
(`HostManagerUtils.NOTIFICATION_SOUND_FOR_GALILEO`). The numbers can't point at other sounds: the table is in the
watch's code, not in a list the user can change. But the table differs between generations: the Gear S3's last
firmware (R760XXU2FTD4, Tizen 4.0) has 0 Beep, 1 Chirp, 2 `Ding_Dong`, 3 Flicker, 4 Handbell, 5 Knock, 6 Music_Box,
7 `Tick_Tock`, 8 Ticking_Clock, 9 Wine_Cork, the Gear S plugin's list (`_FOR_SOLIS`). Samsung picks the list by
plugin: the Gear S plugin (`gearoplugin`: Gear S2, S3, Sport) the second, every other plugin (Galaxy Watch, Watch
Active, Active2, Watch3) the first (`HMSoundSettingV2Fragment.java:414`). Watch Bridge picks it by model number
(`WatchSettings.notiSoundNames`: SM-R7xx and SM-R600 the Gear S list). The Gear S2's firmware wasn't read (its
archive is password-protected); it uses the same plugin as the S3. To
report the sound, the watch looks for those names in the stored path and sends **0 for anything else**, so a
notification sound set some other way would show as Beep. The watch's tone-list screen lists that folder with an
"is user" flag, but offers to add only ringtones ("Double tap to add ringtone from watch"). Picking either plays a
sample; Samsung's list screens stop it when they close with `{category: "sound", action: "prelisten",
value: "finish"}`, without tag or parenttag (`HMRingToneListFragment.onStop`, `HMRadioButtonListFragment.onStop`).
Watch Bridge sends that 4 s after the pick.

### Notifications and power saving (their own host-manager messages)

Plain, with deviceid (`P:notification/settings/NotificationSettingsManager.java:132-180`; the Watch3's
handlers in w-manager-service):

* `mgr_noti_screen_onoff_req {value: 0|1}` (turn the screen on), `mgr_noti_detail_gesture_req {value: 0|1}`
  (details on wrist-up), `mgr_show_noti_while_wearing_gear_req {value: bool}` (only while worn; answered with
  `{wear_status}`). The watch stores each and never reports them, and on the Watch3 the matching keys in
  `mgr_sync_init_setting_req` are ignored, so the phone keeps them and sends them on every connect, as Samsung.
  Watch Bridge sends one only once the user has chosen it (`AndroidHost.notiPref`), so a watch keeps its own
  values until then. Samsung's defaults: screen off, details on, only while worn on.
* `mgr_noti_onoff_req {value: 0|1}`: the watch's master switch for phone notifications, both ways (the watch sends
  it when switched there); its value also comes in `mgr_sync_init_setting_res.noti_onoff`. No answer.
* `mgr_ups_mode_req {status: "on"|"off"}` → `mgr_ups_mode_res {result, reason: changing | same status | mdm}`, then
  `mgr_ups_mode_ind {status}` once the watch has switched; the state also comes in
  `mgr_sync_init_setting_res.ups_status`. Samsung reads status > 0 as on. While a change is going on the watch
  refuses another, so Watch Bridge sends none until the `_ind`.
* Not used: `mgr_noti_indicator_req` (watches before Tizen 5.5; on the Watch3 that is `notiIndicator` above),
  `mgr_setting_palm_motion_req` and `mgr_setting_voice_control_req` (older plugins' screens; the Watch3's are the
  gestures above).

None of these is tried on a watch yet.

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

