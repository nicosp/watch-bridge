# SOS and emergency contacts (host manager) — not implemented

Reverse-engineered from the Watch3 companion plugin (`gearnplugin.apk`, jadx output), as
[HOSTMANAGER.md](HOSTMANAGER.md). File references are to that output:
`SJR` = `com/samsung/android/hostmanager/jsoncontroller/SettingsJSONReceiver.java`,
`JU` = `com/samsung/android/hostmanager/jsonmodel/JSONUtil.java`,
`SOSUtil` = `com/samsung/android/hostmanager/utils/SOSUtil.java`.

**Watch Bridge does not implement SOS.** On connecting it tells the watch that SOS is off
(`safety` `"false"` in `mgr_sync_init_setting_req`, `HostManagerSession.java`), answers none of
the messages below, and ignores the contacts service's `Request_Sync_Emergency_Contact`, as
Samsung does on non-Samsung phones (`services/contacts/CONTACTS.md`). SOS is safety-critical:
a version that fails silently is worse than none, because the watch would show SOS as working.
This file records the protocol so that a later version can be designed and tested properly.

## What SOS does on a Samsung setup

From the plugin's own settings text (`setting_safety_solis_desc*`, English):

- "Press the Home key quickly 3 times to make an SOS call and send SOS messages in an emergency."
- "Your emergency contacts will receive SOS messages containing information about your current
  location and how to track you for up to 1 hour."
- "Call the selected contact in emergencies. Calls will initially be set to the lowest audible
  volume level."

So SOS is mainly **text messages with your location to up to 4 emergency contacts** you chose,
plus an optional **call to one of them**. It is not a call to an emergency number such as 112.
Newer watches add **fall detection**, which starts the same SOS after a countdown.

## Messages

All on `/system/hostmanager` (JSON, `msgId`), defined in `JU:45-46,149-170,198`.

| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `mgr_ns_primary_contactlist_req` | P→W | `deviceid`, `pri_contact_list` (numbers), `pri_contact_name` | The emergency contacts, at most 4 (`SJR:1506-1611`) |
| `mgr_ns_primary_contactlist_res` | W→P | `deviceid`, `pri_contact_list` | The watch's answer; the phone then sends the list again (`SJR:454-458`) |
| `mgr_setting_safety_req` | P→W | `deviceid`, `safety`, `safety_cam`, `safety_voice`, `safety_location`, `safety_silent_call`, `safety_silent_call_number`, `safety_silent_call_appid`, `delay_timer`, `fall_detection` | SOS settings: on/off, attach pictures and a voice recording, location, the contact to call, countdown (`SJR:1683`) |
| `mgr_setting_safety_res` | W→P | `deviceid` | Acknowledges the settings |
| `mgr_setting_safety_message_req` | W→P | `deviceid`, `cameraData`, `voiceData` | **SOS triggered on the watch**: the phone sends the messages (below) |
| `mgr_safety_declared_status_req` | P→W | `deviceid`, `safety_declared` | Sent when the phone's `block_emergency_message` setting changes (`SJR:229-242`) |
| `mgr_setting_safety_partner_app_info_req` / `_res` | P→W / W→P | `app_name`; `app_id`, `install`, `available` | A location-sharing partner app on the watch (the `no_glympse` text names Glympse) |

Newer watches ("safety assistance" version 2 or later, `SOSUtil.getSupportSafetyAssistanceVersion`)
use `sosrequests-*` messages instead, carried inside `mgr_host_message_delivery_req` to and from the
watch app **`com.samsung.emergency-message.companion`** (`SJR:1700-1730`):

| Message | Direction | Fields |
|---|---|---|
| `sosrequests-sendsosrequestssettings-req` / `-rsp` | P→W / W→P | `sosrequests_sos_call`, `sos_call_number`, `sos_call_appid`, `show_countdown`, `falldetection_sos_call`, `fall_detection_sensitivity` |
| `sosrequests-getsossettings-req` / `-rsp` | P→W / W→P | `sendsosrequests`, `falldetection` (booleans) |
| `sosrequests-initializesendsosrequests-req` / `-rsp` | W→P / P→W | `requestid`; `result` |
| `sosrequests-sendsosrequests-req` / `-rsp` | W→P / P→W | `requestid`, `sendsosrequests`; `result` (`"failure"` when SOS is turned on with no emergency contacts, `SJR:616-660`) |
| `sosrequests-initializefalldetection-*`, `sosrequests-falldetection-*` | both | as above, for fall detection |
| `sosrequests-agreementsendsosrequests-*`, `sosrequests-agreementfalldetection-*` | both | `agree`: the user accepted the terms |
| `sosrequests-launchsosapp-req` | P→W | `launch` |

## What the phone does when SOS is triggered

`mgr_setting_safety_message_req` → `HandleSafetyMessage` (`SJR:1229-1237`):

1. Reads the emergency contacts: contact ids stored by Samsung's phone settings
   (`SOSUtil.getSOSContact_Ids`), looked up in the phone's contacts (`SJR:1217-1226`).
2. If the watch does **not** report the feature `support.safety.solis` (the default is `"false"`,
   `StatusManager.java:87`): starts a location request and, **25 seconds later**, sends each contact an
   SMS: `SOS!`, a Google Maps link (`http://maps.google.com/maps?f=q&q=(lat,lon)`; a different map
   service in mainland China) and the time; or, without a location, `SOS!` and "unable to find
   location" (`SJR:1113-1183`, `getURL`).
3. If the watch reports `support.safety.solis`: the plugin does nothing here; Samsung's safety
   app on a Samsung phone handles it.

The plugin has a method that calls the emergency contact (`makeSafetyCall`, `SJR:1239`), but
nothing calls it, so the SOS call most likely comes from the watch as an ordinary call
request on `/system/callhandler` (**inferred**, not seen).

## Android itself

There is no public Android API for SOS: Android's Emergency SOS (Settings, or Google's Personal
Safety app) and its emergency contacts are not open to other apps. A Watch Bridge SOS would need
its own list of emergency contacts and would send the texts itself (it already has SMS, location
and call permissions).

## Unknown

- ~~Which path the real Watch3 uses~~ (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2):
  w-manager-service always reports `support.safety.solis` `"true"`
  (`wms_status_manager_write_wearable_status_xml_file`), and `support.safetyassistance.version` from
  its own `db/private/sos-requests/version` (value set at run time, not in the image). So the
  plugin's SMS path above is never used with a Watch3. `mgr_setting_safety_message_req` does not
  occur anywhere in the Watch3 firmware: the watch never sends it. Its SOS settings come through the
  `sosrequests-*` messages, handled by `com.samsung.emergency-message.companion`.
- SOS on/off on the watch is `db/wms/safety_enable`, which w-manager-service sets from `safety` in
  `mgr_sync_init_setting_req` (`"true"` on, anything else off). The companion and the settings view
  read it (`emg_msg_util_is_safety_enable`). Watch Bridge sends `"false"`.
- When SOS runs, the watch app `com.samsung.emergency-message` sends the texts itself, through the
  watch's messaging app (`com.samsung.msg-send`, a reply callback per message, "all sending failed"
  check), and makes the call through the call manager (`http://samsung.com/appcontrol/operation/call.sos`).
  On a Bluetooth watch both go through the phone, so with SOS on, the texts would reach Watch
  Bridge as ordinary watch-composed SMS (INFERRED from the strings; not decompiled).
- Still open: what the watch shows when no phone answers (no decompile of the send path), and
  what it sends for a fall (the Watch3 firmware has fall-detection code in emergency-message-start).
- No SOS message has been seen from the real Watch3: Watch Bridge tells it SOS is off.
