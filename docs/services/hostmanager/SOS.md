# SOS and emergency contacts (host manager) — not implemented

Reverse-engineered from the Watch3 companion plugin (`gearnplugin.apk`, jadx output), as
[HOSTMANAGER.md](HOSTMANAGER.md). File references are to that output:
`SJR` = `com/samsung/android/hostmanager/jsoncontroller/SettingsJSONReceiver.java`,
`JU` = `com/samsung/android/hostmanager/jsonmodel/JSONUtil.java`,
`SOSUtil` = `com/samsung/android/hostmanager/utils/SOSUtil.java`.
The watch side (sections marked "Watch3 firmware") comes from the Watch3's own firmware
R850XXU1DWK2, decompiled 2026-12-14: the package `com.samsung.emergency-message` 2.0.56
(binaries `emergency-message`, `-start`, `-companion`, `-setting`, `-settings-view`, library
`libmsg-app-common.so`), `w-manager-service`, `/usr/bin/starter` and the Messages app's `msg-send`.
VERIFIED = read in the decompiled watch code; INFERRED = follows from it but not read end to end.

**Watch Bridge does not implement SOS.** On connecting it tells the watch that SOS is off
(`safety` `"false"` in `mgr_sync_init_setting_req`, `HostManagerSession.java:811`), answers none
of the messages below, and ignores the contacts service's `Request_Sync_Emergency_Contact`, as
Samsung does on non-Samsung phones (`docs/services/contacts/CONTACTS.md`). SOS is safety-critical:
a version that fails silently is worse than none, because the watch would show SOS as working.
This file records the protocol so that a later version can be designed and tested properly.
Nothing here is built or enabled.

## What SOS does on a Samsung setup

From the plugin's own settings text (`setting_safety_solis_desc*`, English):

- "Press the Home key quickly 3 times to make an SOS call and send SOS messages in an emergency."
- "Your emergency contacts will receive SOS messages containing information about your current
  location and how to track you for up to 1 hour."
- "Call the selected contact in emergencies. Calls will initially be set to the lowest audible
  volume level."

So SOS is mainly **text messages with your location to up to 4 emergency contacts** you chose,
plus an optional **call to one of them**. It is not a call to an emergency number such as 112.
Fall detection (the Watch3 has it: `emergency-message-start`, `com.samsung.fdam`) starts the same
SOS after a countdown.

## Messages

All on `/system/hostmanager` (JSON, `msgId`), defined in `JU:45-46,149-170,198`.

| Message | Direction | Fields | Meaning |
|---|---|---|---|
| `mgr_ns_primary_contactlist_req` | P→W (secure) | `deviceid`, `pri_contact_list` (array of numbers), `pri_contact_name` (array of names) | The emergency contacts, at most 4 (`SJR:1506-1611`) |
| `mgr_ns_primary_contactlist_res` | W→P | `result` | The watch's answer; the plugin then sends the list again (`SJR:454-458`) |
| `mgr_setting_safety_req` | P→W | `deviceid`, `safety`, `safety_cam`, `safety_voice`, `safety_location`, `safety_silent_call`, `safety_silent_call_number`, `safety_silent_call_appid`, `delay_timer`, `fall_detection` | SOS on/off and older-style settings (`SJR:1639-1690`) |
| `mgr_setting_safety_res` | W→P | `result` | Acknowledges the settings |
| `mgr_setting_safety_message_req` | W→P | `deviceid`, `cameraData`, `voiceData` | Older watches only: SOS triggered, the phone sends the texts. Never sent by the Watch3 (below) |
| `mgr_safety_declared_status_req` | P→W | `deviceid`, `safety_declared` | Sent when the phone's `block_emergency_message` setting changes (`SJR:229-242`) |
| `mgr_setting_safety_partner_app_info_req` / `_res` | P→W / W→P | `app_name`; `app_id`, `install`, `available` | A location-sharing partner app on the watch (the `no_glympse` text names Glympse) |

Newer watches ("safety assistance" version 2 or later, `SOSUtil.getSupportSafetyAssistanceVersion`),
the Watch3 included, also use `sosrequests-*` messages. The phone sends them inside
`mgr_host_message_delivery_req` to the watch app **`com.samsung.emergency-message.companion`**
(`SJR:1693-2040`); the watch answers through `mgr_app_message_delivery_req` (watch apps'
`companion_request_send_message`, as for [WatchSettings](../../../services/hostmanager/WatchSettings.java)). Directions and fields
below are VERIFIED in the Watch3 firmware (`emergency-message-companion`, the `wms-message-delivery`
metadata in the package's `tizen-manifest.xml`, and `emergency-message-settings-view`):

| Message | Direction | Fields |
|---|---|---|
| `sosrequests-sendsosrequestssettings-req` | P→W | `deviceid`, `sosrequests_sos_call` (bool: make the SOS call), `sos_call_number` (string), `sos_call_appid`, `show_countdown` (bool), `falldetection_sos_call` (bool), `fall_detection_sensitivity` (bool) |
| `sosrequests-sendsosrequestssettings-rsp` | W→P | `result` `"success"` / `"failure"` |
| `sosrequests-getsossettings-req` / `-rsp` | P→W / W→P | `deviceid`; reply `deviceid`, `sendsosrequests`, `falldetection` (booleans) |
| `sosrequests-sendsosrequests-req` | **both ways** | `requestid`, `deviceid`, `sendsosrequests` (bool): turn SOS on or off. The plugin uses `requestid` `"5071"`; the watch `"19766"` |
| `sosrequests-sendsosrequests-rsp` | both ways | `requestid`, `result` |
| `sosrequests-initializesendsosrequests-req` / `-rsp` | W→P / P→W | `requestid`, `deviceid`; reply `requestid`, `result` |
| `sosrequests-falldetection-req` / `-rsp`, `sosrequests-initializefalldetection-*` | as the two above | `falldetection` instead of `sendsosrequests` (plugin `requestid` `"5073"`) |
| `sosrequests-agreementsendsosrequests-req` / `-rsp`, `sosrequests-agreementfalldetection-*` | P→W / W→P | `requestid` (`"5079"`, `"5080"`), `deviceid`, `agree` (bool); reply `requestid`, `result` |
| `sosrequests-launchsosapp-req` / `-rsp` | P→W / W→P | `requestid`, `deviceid`, `launch` (bool); reply `requestid`, `result` |

## What the Watch3 needs from the phone (Watch3 firmware)

1. **SOS on: `db/wms/safety_enable` = 1.** w-manager-service sets it from `safety` `"true"` in
   `mgr_sync_init_setting_req` or in `mgr_setting_safety_req` (`handle_mgr_setting_safety_req`;
   anything else sets 0). VERIFIED. This is the only switch the Home key checks: `starter`
   (`hw_key.c`, `_powerkey_timer_cb`) launches `com.samsung.emergency-message.start` with
   `starter_call` `"true"` after 3 or more presses only when `safety_enable` is 1 (or the watch is in
   retail mode). VERIFIED. `safetyVersion` in `mgr_sync_init_setting_req` is not read by the watch.
2. **The emergency contacts: `mgr_ns_primary_contactlist_req`.** `handle_mgr_ns_primary_contactlist_req`
   copies `pri_contact_list` and `pri_contact_name` into **fixed arrays of 4** (VERIFIED: more than
   4 entries would overrun them, so never send more than 4), launches
   `com.samsung.emergency-message.setting` and `com.samsung.w-contacts2.consumer` with the extras
   `emg_contact_number_list` / `emg_contact_name_list`, and answers `mgr_ns_primary_contactlist_res`
   `"success"` (or `"failure"` when a field is missing). The setting app stores them
   (`emg_contact_list.dat`, `emg_contact_name_list.dat`) and the count. An empty list clears them and
   sets the SOS and fall-detection states back to 2, "not set up". VERIFIED. The contacts service's
   `Request_Sync_Emergency_Contact` path (`SAEmergency.dat`) is not used: in this firmware
   `emg_msg_common_get_primary_contact_transmitter` always returns 0, so `emg_msg_setting_read_create`
   reads the list from `mgr_ns_primary_contactlist_req`. VERIFIED.
3. **The SOS state: `sosrequests-sendsosrequests-req` `{sendsosrequests:true}`.** The companion
   (`__emg_msg_request_message_delivered_cb`) stores it only when at least one contact is stored,
   and answers `-rsp` `"failure"` otherwise; turning it off with no contacts stored also answers
   `"failure"`. VERIFIED. Send the contacts first.
4. **The call and countdown: `sosrequests-sendsosrequestssettings-req`.** The companion stores
   `sosrequests_sos_call`, `sos_call_number`, `show_countdown`, `falldetection_sos_call`,
   `fall_detection_sensitivity` and answers `-rsp` `{result}`. VERIFIED. The plugin fills them from
   Samsung's phone settings: `sosrequests_sos_call` is false when the call setting is `"0"` or
   `"none"`, `show_countdown` is true when its delay timer is not 0 (`SJR:1690`, `:1693-1736`).
   `mgr_setting_safety_req` also passes `safety_silent_call*` and `delay_timer` to the setting app
   (stored as `silent_call_*`, `delay_timer`); on this model (not device model 3 or 4) the start
   screen reads `show_countdown` and `sosrequests_sos_call` from the `sosrequests` settings
   (`emg_msg_setting_read_create`). VERIFIED.
5. **Terms accepted: `sosrequests-agreementsendsosrequests-req` `{agree:true}`** (and the
   fall-detection one). Without it, turning SOS on from the watch's own settings sends
   `sosrequests-initializesendsosrequests-req` to the phone and shows "Check your phone"
   (`WDS_TPLATFORM_TPOP_CHECK_YOUR_PHONE`) instead of turning it on (`emergency-message-settings-view`,
   `__emg_msg_settings_view_send_sos_requests_item_cb`). VERIFIED. If the phone answers a watch
   `sendsosrequests-req` with anything but `"success"`, the watch's switch flips back.
6. **Gates.** No Samsung account check was found in these binaries. The host vendor
   (`db/wms/host_status/vendor` = `"samsung"`, `emg_msg_common_is_connected_to_all_samsung_vendor`)
   only chooses which app shows the "Sending to ..." progress (the Messages app on a Samsung host,
   else `emergency-message.send-view`). VERIFIED. Region: the map link is an AMap link when the MCC
   is 460 (China), Google Maps otherwise; MCC 440/460 skip waiting for the tracking link; a Korean
   CSC connected over SCS cannot send location texts; sales code `KDI` (KDDI) logs that it has no
   messages app. The MCC comes from the watch's SIM (LTE model) or `db/wms/host_status/mcc`, which
   is the `MCC` element of the phone's `mgr_host_status_res` (Watch Bridge sends it empty,
   `HostManagerSession.java:825`, so the Google link is used). VERIFIED.

The plugin's own order on connect (INFERRED from `SJR` and `HandleWatchInformation.java:175-177`):
contacts (`sendPrimaryContactsWithoutCheck` on connect, again after `_res`), agreement, the SOS and
fall-detection states, then the parameters; `mgr_setting_safety_req` again after
`mgr_ns_primary_contactlist_res` / `mgr_setting_safety_res`.

## What happens when SOS triggers (Watch3 firmware)

1. **Trigger.** Home key pressed 3 or more times quickly (`starter`, above), or a fall (the start app
   with `fall_detection`). Nothing is sent to the phone to start it: `mgr_setting_safety_message_req`
   does not exist in the Watch3 firmware. VERIFIED.
2. **Start screen** (`emergency-message-start`). It reads the settings; with no contacts it exits
   ("Primary contact is not exist"). With `show_countdown` it shows "SOS" with a **5-second
   countdown** ("Sending SOSes in N seconds") and a Cancel button (also bezel counter-clockwise or a
   two-finger swipe); without it SOS starts at once. A fall shows "Fall detected", plays the
   `Fall_Detect*` sounds and counts down from a longer time (it announces 30, 20, 10 s). VERIFIED.
   It does not stop when the phone is not connected: it only logs "Can't send out SMS or make a
   call." (`app_control`, `__emg_msg_start_emergency_situation`, VERIFIED) and goes on.
3. **The call** (`emergency-message`, `emg_msg_send_request`). Before the texts, if a call number is
   set (`sos_call_number`; for a fall, the start app's `number`, which only a test app sets, else
   the same contact): any ongoing call is ended (`org.tizen.callmgr` `EndCall`) and the call is placed
   5 seconds after the call manager reports no calls, otherwise at once
   (`emg_msg_extern_end_and_make_new_call`). The call is an app control to `tizen.call`, operation
   `http://samsung.com/appcontrol/operation/call.sos`, URI `tel:<number>`, plus `dial-type`
   `FALL_DETECTION` for a fall (`emg_msg_extern_sos_call_request`). VERIFIED. For a fall,
   `com.samsung.fdam.service` is also started with the address, time, MCC and contact
   (`emg_msg_extern_launch_fdam_service2`), INFERRED to speak a message into the call. The call
   manager places calls from a Bluetooth Watch3 over the hands-free profile (it has `_callmgr_hfp_dial`
   and `_callmgr_hfp_is_fall_detection_call`), as watch-dialled calls do on the real watch (FINDINGS):
   so the SOS call is placed by Android's Bluetooth service, **not** as `identifier_request_call` on
   `/system/callhandler`, and Watch Bridge never sees it. INFERRED (the call manager's dial path was
   not decompiled). The number is the chosen contact, not an emergency number.
4. **The texts.** One send per text to all contacts at once: the watch launches `com.samsung.msg-send`
   with `background_send` `"true"`, `multiple_recipient` = the numbers joined with `;`, and
   `body_text` (`__emg_msg_send_message`). VERIFIED. `msg-send` hands it to the watch's Messages
   service, which sends it through the phone ("Change sendBy [GEAR -> PHONE]" without a network of
   its own), so each text reaches the phone as an ordinary `send_message` on `/app/minimessage`
   ([MESSAGES.md](../messages/MESSAGES.md)) with `recipients` `a;b;c` (INFERRED: the step from
   `msg-send` to `msg-consumer-service` was not decompiled; it is the path watch-composed texts take).
   In order (string ids; the English text is not in the image):
   - fall only: `WDS_EMM_BODY_SOS_E_MY_WATCH_DETECTED_THAT_IVE_FALLEN_AND_IM_NOT_RESPONDING_ABB`
     (or `..._IVE_FALLEN_AND_NEED_HELP_E` when the user responded);
   - otherwise: `WDS_WMGR_BODY_SOS_E_I_NEED_EMERGENCY_HELP_HSENT_FROM_MY_WATCH`;
   - the location: `WDS_EMM_BODY_MY_CURRENT_LOCATION_C` + the map link, or
     `WDS_EMM_BODY_MY_LAST_KNOWN_LOCATION_C` + link + time when there is no fix. The link is
     `http://maps.google.com/maps?q=<lat>,<lon>` (`http://m.amap.com/?q=...` for MCC 460)
     (`__emg_msg_get_map_url`). The watch finds the location itself (GPS/WPS);
   - a tracking link (Glympse, only when the CSC enables it), else the street address the watch
     looked up online (`__emg_msg_send_google_msg`);
   - later, battery texts when the battery drops to 15 % and 5 % while sharing.
   VERIFIED (texts and order); whether Glympse is enabled on this CSC was not checked.
5. **Progress.** `msg-send` replies with the watch's message ids; the app asks
   `com.samsung.message.msg-status` for their state and waits **up to 130 s per text** for "sent" or
   "failed" (`emg_msg_send_request`, `__emg_msg_send_message_reply_cb`). It waits up to 10 s for
   `msg-send` itself. The final notice is one of "Current location shared", "Last known location
   shared", "Couldn't share your location" or **"Couldn't send SOS"** (`WDS_EMM_BODY_COULDNT_SEND_SOS`,
   when the texts failed), with a sound. VERIFIED. The app saves its progress and resumes after a
   restart, up to 3 tries.

## What the watch does on failure (Watch3 firmware)

- **No phone connected:** SOS still starts (above). The texts wait in the watch's Messages app; the
  SOS app gives up on each after 130 s and shows "Couldn't send SOS" when all failed. The call
  fails in the call manager. VERIFIED for the SOS app; how the Messages app retries later is not
  known (its own queue; the phone can be asked with `send_retry_message`).
- **The phone refuses or the SMS fails:** the watch learns it from the `respond_message_status` the
  phone sends for each text (Watch Bridge: `SmsBridge.java:85`). A text marked failed for every
  contact counts as failed (`__emg_msg_send_is_all_msg_sending_fail`, status 3). The SOS app itself
  does not resend. VERIFIED.
- **Turning SOS on from the watch with no phone:** the switch opens the Bluetooth connection popup
  (`emg_msg_util_launch_bt_weconn_popup`). VERIFIED.

## What Watch Bridge would have to build (not started)

1. A phone-side list of up to 4 emergency contacts (number and name), chosen in Watch Bridge, with
   the user's consent text. Android's own emergency contacts are not readable (below).
2. `HostManagerSession`: send `mgr_ns_primary_contactlist_req` (secure; at most 4 entries) on
   connect and when the list changes; accept `mgr_ns_primary_contactlist_res` (today it falls to
   `default`, `HostManagerSession.java:421`).
3. Send `safety` `"true"` only when SOS is set up and the user turned it on
   (`HostManagerSession.java:811`), and `mgr_setting_safety_req` when it changes.
4. Tunnel the `sosrequests-*` messages to and from `com.samsung.emergency-message.companion`:
   send agreement, `sendsosrequests`, `sendsosrequestssettings` and `getsossettings` with
   `mgr_host_message_delivery_req` (pattern: `HostManagerSession.java:446-466`); answer the watch's
   `sendsosrequests-req`, `initializesendsosrequests-req` and the fall-detection ones in the
   `mgr_app_message_delivery_req` case (`HostManagerSession.java:404-419`), with `"failure"` while
   no contact is set.
5. Texts: nothing new is needed to send them (`SmsBridge.send`, `SmsBridge.java:37`, one SMS per
   recipient at `:43`, status back to the watch at `:85`). SEND_SMS is enough; the default SMS app
   role is not needed to send. What matters is that the status always comes back, so the watch can
   say "Couldn't send SOS", and that Watch Bridge is running (a stopped service means nothing is sent).
6. Call: nothing to build if the INFERRED HFP path holds (Android places it). If the watch used
   `identifier_request_call` instead, `CallControl.dial` (`CallControl.java:52`) would place it.
   Android lets only the default dialer place an emergency-number call (`CallControl.java:55`), so
   the settings screen should refuse an emergency number as the SOS call contact.
7. Optionally send `MCC` in the host status (`HostManagerSession.java:825`); only the China map link
   depends on it.

Risks: a contact list that never reached the watch while the phone shows SOS on; Watch Bridge being
stopped or SMS permission revoked (texts never leave, the watch says so only after 130 s per text);
the carrier blocking or delaying texts with links; the watch's Glympse and address lookups use
servers that may be gone (the plain location link does not need them); sending more than 4 contacts.

### A safe test plan (needs the user's own plan before anything is sent)

1. Unit tests only: message builders against the JSON above; no watch.
2. Settings only, no trigger: one contact who is the user (a second phone or SIM the user owns, or
   a person who agreed in advance), SOS call off, fall detection off. Check `getsossettings-rsp`
   and the watch's settings screen. Never an emergency number.
3. Cancel test: countdown on, trigger with the Home key, cancel within the 5 seconds; confirm
   nothing reached the phone.
4. Full test to that contact only, call still off; then with the call to the same contact. Tell
   the contact first; the texts contain a real location.
5. Failure test: phone Bluetooth off, trigger, cancel the outgoing texts if possible and check the
   watch shows "Couldn't send SOS".

## What the plugin does when an older watch triggers SOS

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

The Watch3 always reports `support.safety.solis` `"true"` (w-manager-service,
`wms_status_manager_write_wearable_status_xml_file`) and never sends this message, so this path is
not used with it. The plugin's `makeSafetyCall` (`SJR:1239`) is never called.

## Android itself

There is no public Android API for SOS: Android's Emergency SOS (Settings, or Google's Personal
Safety app) and its emergency contacts are not open to other apps. A Watch Bridge SOS would need
its own list of emergency contacts; the watch sends the texts through Watch Bridge's existing SMS
path (it already has SMS, location and call permissions).

## Unknown

- ~~Which path the real Watch3 uses~~, ~~what it sends for a fall~~, ~~what it shows when no phone
  answers~~: answered above (2026-12-14, Watch3 firmware R850XXU1DWK2).
- `support.safetyassistance.version` comes from the watch's `db/private/sos-requests/version`, set at
  run time (not in the image); the plugin needs 2 or more for the `sosrequests-*` messages.
- INFERRED, not decompiled: `msg-send` → `msg-consumer-service` → `send_message` to the phone, and the
  call manager placing `call.sos` over HFP. Both should be confirmed in a watch log (sdb, `/dev/log_*`)
  during test step 4, not by guessing.
- What the watch does with `sosrequests-initializesendsosrequests-rsp`: the settings view registers
  callbacks only for the `sendsosrequests` and `falldetection` responses (informational).
- No SOS message has been seen from the real Watch3: Watch Bridge tells it SOS is off.
