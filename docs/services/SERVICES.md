# Watch services — master catalog & protocol map

What it takes to support each Galaxy Watch 3 function. These notes were made by
studying Samsung's decompiled phone plugin; Watch Bridge's code is written from
the notes, without copying Samsung's code. Everything here rides on the proven crypto (../wsm-test) + transport
(../sap). Two protocol families cover almost everything:

## A. Host-manager JSON bus — ONE channel, 276 message types

Most control/settings/info functions are plain JSON on a single channel, with a
uniform envelope:
```json
{ "msgId": "mgr_<name>_<req|res|ind>", ...fields }
```
The full catalog (constant -> msgId string) is in `hostmanager-messages.txt`.
`HmJsonCodec.java` encodes/decodes this envelope and is unit-tested — it serves
ALL 276 messages. The messages Watch Bridge uses (connect sequence, setup, watch
faces, package install) are built with the plugin's fields in
`HostManagerSession` (hostmanager/HOSTMANAGER.md, WATCHFACES.md, OOBE.md); the
rest are catalogued only.

Message families (count) and what they do:

| Family | ~# | Function |
|---|---|---|
| `setting_*` | 20 | settings sync (call, safety/SOS, display, …) |
| `wearable_*` | 19 | wearable status, ready/restore, call-forwarding, auto-switch |
| `watch_*`, `watchface_*` | 18 | watch faces, gallery, CMC, packages |
| `noti_*`, `notification_*` | 16 | notification settings/sync (payload service = sanotificationservice) |
| `ime_*`, `text_*`, `tts_*` | 12 | input method, text templates, TTS |
| `push_*`, `apps_*`, `app_*`, `wappslist_*` | 21 | app list / order / launch / install / push |
| `reactivationlock_*` | 8 | reactivation lock state (relevant to the reset risk!) |
| `numbersync_*`, `esim2message_*`, `datanetwork_*` | 11 | eSIM / number sync / data |
| `fmm_*`, `fmd_*`, `host_location_*` | ~8 | find my device / phone / location |
| `battery_*`, `ram_*`, `ups_*`, `systemtime_*`, `time_*` | ~13 | device status, power, time |
| `lock_*`, `wps_*`, `wifi_*`, `font_*`, `runestone_*`, … | ~20 | misc |

Examples (from the catalog):
- Device status: `mgr_wearable_status_req/res`, `mgr_host_status_req/res`, `mgr_battery_*`
- Apps: `mgr_wappslist_req/res`, `mgr_apps_order_req/res`, `mgr_application_launch_req`
- Find phone: `mgr_fmd_host_number_req/res`, `mgr_host_location_req/res`
- Time: `mgr_systemtime_*`, `mgr_time_*`
- Watch faces: `mgr_watch_face_*`, `mgr_watchface_package_*`

## B. Dedicated service providers — own protocol, own channel

Higher-bandwidth or streaming features have their own provider + wire format:

| Service | Function | Format | Status (2026-12-14) |
|---|---|---|---|
| hostmanager | setup handshake, time, settings, first-time setup, watch faces, package install | 2-byte frame + JSON | **implemented** (hostmanager/HOSTMANAGER.md, OOBE.md, WATCHFACES.md; packages/INSTALL.md); never-send guard |
| bcmservice | Bluetooth feature exchange the watch waits for before it opens the host manager; also sets up Wi-Fi Direct for file transfers | binary records | **implemented** (bcm/BCMSERVICE.md); Wi-Fi Direct off by default (docs/re/WIFI-DIRECT.md) |
| sanotificationservice | notifications | binary TLV v2 (+ v4 JSON control) | **implemented** to Samsung's wire format (notification/NOTIFICATION-WIRE.md) |
| sacallhandler | call control | JSON, string commands | **implemented** (call/) |
| safindmyphone (fmp) | ring the phone | JSON msgId | **implemented** (findphone/) |
| saalarm | alarm mirror | JSON msgId | **implemented** (alarm/ALARM.md) |
| samusic | music control | JSON msgId | **implemented** (music/MUSIC-CONTROL.md) |
| weather2 | weather | JSON, ~90 keys | **implemented**, Open-Meteo (weather/WEATHER.md) |
| sacalendar | calendar sync, edits, alerts | JSON + vcs | **implemented** (calendar/CALENDAR.md) |
| shealthproviders | health sync | WearableMessage JSON (gzip) | **implemented** → Health Connect (health/) |
| samusictransfer | music file transfer | JSON + SAFT | **implemented** (manual send) (musictransfer/) |
| samessage | SMS reply/compose from the watch | JSON ("action") | **implemented** as Samsung on non-Samsung phones (messages/MESSAGES.md) |
| saemail | email | JSON | spec only; Samsung disables it on non-Samsung phones (email/EMAIL.md) |
| webproxy | internet for watch apps | 8-byte binary frame | **implemented**, hardened (webproxy/WEBPROXY.md) |
| salbsserver | phone location for the watch | JSON | **implemented**, opt-in (location/LOCATION.md) |
| sacontact | contacts; also the favourites list ("buddies", the plugin's sabuddy) | JSON/bare tokens + AES files over SAFT | **implemented** (contacts/CONTACTS.md) |
| sareminder | reminders | JSON msgId | **implemented**, off by default, kept in Tasks.org (reminder/REMINDER.md) |
| SAFT | file transfer for all the above | JSON ch 100 + data ch 101 | **implemented** (filetransfer/SAFT-WIRE.md) |
| sagallery / savoicerecorder | photos / voice memos | JSON + SAFT | **implemented** (gallery/, voicememo/) |
| sacontext | "open on phone": calendar event, call log, contacts, an app | JSON msgId | **implemented** with standard Android intents, and smart relay (context/CONTEXT.md) |
| sacameracontrolprovider | remote shutter | JSON msgId (+ Wi-Fi Display preview) | implemented without the preview (camera/CameraRemote.java, CAMERA.md) |
| ECG (Samsung Health Monitor's service, not the plugin's) | ECG recordings from the watch's ECG app | JSON envelope, gzip+Base64 body | **implemented**, off by default, behind consent (ecg/ECG.md) |
| Blood pressure (the same app's other service) | calibration with a cuff, readings from the watch | ECG's envelope, its own ids | **beta, untested**: off by default, behind consent (bp/BP.md) |
| Outlook (Microsoft's watch app; its phone side was Microsoft's Outlook app) | mail and calendar in the watch's Outlook app | JSON "command" | **not supported**: without a mailbox, Watch Bridge could only offer what Outlook's notifications show |
| savrcontroller / sasticker | Gear VR notifications / AR Emoji and Bitmoji stickers | JSON msgId | not planned |

## Adding a service

1. Find its profile, channel(s), role and QoS in `SAP-REGISTRY.md` and add it to
   `SapService.defaults()` (sap/); Samsung's choice of `send` or `secureSend`
   sets `secure`.
2. Write the codec in `services/<name>/` with a spec (`<NAME>.md`), and its
   test in `services/src/test/java/` (JUnit; `./gradlew test` finds it). Every
   build picks up the codec by itself.
3. Route it in `WatchRouter` and do the Android work in `WatchActions` or a
   bridge class in `app/`; add a simulated-watch stage in `sim-test/` when the
   service has a conversation worth checking end to end.

Calls use standard Bluetooth HFP — Android handles the audio; sacallhandler only
does the on-screen call UI control.

## Status

- Transport and crypto: done; WSM v2 also in open-source Java (docs/re/WSM-PROTOCOL.md).
- Every service in table B marked implemented has a codec with unit tests, and
  many have a simulated-watch stage (sim-test/), run for every watch model.
- On a real Galaxy Watch3 (FINDINGS.md §71–74, docs/FEATURES.md): host manager and
  setup, bcmservice (Wi-Fi Direct too, for pictures from the watch), notifications,
  calendar, contacts, call log, call alerts, calling from the watch, SMS, find my
  phone, alarms, watch faces, package install, weather, music control, photo and music
  transfer to the watch, voice memos and pictures from the watch, location, web proxy,
  health (steps, heart rate, blood oxygen), smart relay and reminders (one made on the watch reached the phone) work. Camera
  remote and ECG/blood pressure are untested (no such app on the test watch, or no
  recording yet); docs/FEATURES.md lists what is still untried within each feature. Message
  fields come from Samsung's decompiled apps; `TODO(capture)` in the specs marks
  what a capture should confirm.
- Channel ids, profiles, roles and QoS: SAP-REGISTRY.md (from Samsung's
  service declarations).

Earlier planning notes (effort tiers, a first file-transfer codec) were
superseded by the implementations and specs above; they remain in git history.
