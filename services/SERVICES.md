# Watch services — master catalog & protocol map

What it takes to support each Galaxy Watch 3 function. Built from the decompiled
plugin. Everything here rides on the proven crypto (../wsm-test) + transport
(../sap). Two protocol families cover almost everything:

## A. Host-manager JSON bus — ONE channel, 276 message types

Most control/settings/info functions are plain JSON on a single channel, with a
uniform envelope:
```json
{ "msgId": "mgr_<name>_<req|res|ind>", ...fields }
```
The full catalog (constant -> msgId string) is in `hostmanager-messages.txt`.
`HmJsonCodec.java` encodes/decodes this envelope and is unit-tested — it serves
ALL 276 messages; per-message work is only filling in each message's fields
(TODO(capture) for exact field names).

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

| Service | Function | Format | Status (2026-11-22) |
|---|---|---|---|
| hostmanager | setup handshake, time, settings | 2-byte frame + JSON | **implemented** (hostmanager/HOSTMANAGER.md); never-send guard |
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
| sacontact | contacts | JSON/bare tokens + AES files over SAFT | **implemented** (contacts/CONTACTS.md) |
| sareminder | reminders | JSON msgId | **implemented** as Samsung without its Reminder app: "not supported" |
| SAFT | file transfer for all the above | JSON ch 100 + data ch 101 | **implemented** (filetransfer/SAFT-WIRE.md) |
| sagallery / savoicerecorder | photos / voice memos | JSON + SAFT | **implemented** (gallery/, voicememo/) |
| sacameracontrolprovider | remote shutter | JSON msgId (+ Wi-Fi Display preview) | implemented without the preview (camera/CameraRemote.java, CAMERA.md) |
| savrcontroller / sabuddy / sasticker | misc | JSON msgId | not planned |

## What "support" takes per service (the template)

1. Open its SAP service channel (service-connection create; channel/profile id =
   TODO(capture)).
2. Encode/decode its messages: for family A, reuse `HmJsonCodec`; for family B,
   per-service codec (notification/ is the worked example).
3. Fill exact field names from a capture, plumb into Android (listeners/senders).

Calls use standard Bluetooth HFP — Android handles the audio; sacallhandler only
does the on-screen call UI control.

## Honest status

- Transport + crypto: DONE/verified.
- Host-manager JSON envelope: codec done + tested; 276 message *names* catalogued;
  per-message *fields* are TODO(capture).
- Dedicated providers: classified; only notifications spec'd in depth.
- Nothing above the crypto is watch-verified — all field-level detail needs a
  capture from a real Watch3.

## C. Dedicated providers — what each entails (effort tiers)

Three building blocks: (1) JSON control msgs, (2) SAFT = Samsung Accessory File
Transfer (shared: JSON control SendFileRequest/OnTransferProgress/Complete/Error
+ binary chunked data; used by music/gallery/voice), (3) protobuf + local DB.

LIGHT — JSON control only (same shape as notifications):
- sacallhandler (17 files): call UI control. Fields call_state_change,
  answer_call, call_control_command, caller_image_exist, cnap_active,
  application_label. Audio = standard Bluetooth HFP (Android handles). Easiest.
- safindmyphone: already on host-manager bus (mgr_fmd_*). Trivial ring.
- sacameracontrolprovider, savrcontroller: small remote-control JSON.

MEDIUM — build SAFT once, then per-provider glue:
- SAFT core (safiletransfer): chunked transfer engine, ~12 msg types, binary.
- sagallery (37), savoicerecorder (33): send file over SAFT + small sync DB.
- samusictransfer (307 files, 44 DB): control=easy JSON; transfer=heavy (files
  + playlists + DB).

HEAVY — protobuf + DB:
- shealthproviders (145 files): PROTOBUF (HealthServiceMessage/getProto;
  exercise/heart_rate/sleep/step_count) + Samsung Health DB + versioned schemas.
  Hardest; needs .proto reconstruction.
- samessage (233 files, 55 DB, 18 binary): SMS/MMS sync, binary attachments,
  heavy DB. saemail/sacontact/sacalendar: similar DB-sync, mostly JSON.

All still need a capture for exact field names + service channel ids.

## D. SAP service channel ids (VERIFIED from code — resolves part of TODO(capture))

Channel/acceptor ids extracted from the providers' *_CHANNEL_ID constants:
| Service | channel id |
|---|---|
| sacallhandler (calls) | 104 |
| safindmyphone (FMP) | 103 |
| saalarm | 100 |
| sacalendar | 101 |
| sareminder | 103 |
| sacontext | 100 |
| saemail | 100 |
| saweather | 109 |
| salbsserver (location) | 169 |
| sacameracontrolprovider | 127 (not 4444: SAP-REGISTRY.md) |
| savoicerecorder (voice memo) | 2738 |
| voicetext | 3737 |
| default SAP provider | 999 / 4562 |

(ids repeat across different service *profiles*, which is fine — they're scoped
per profile.) Still TODO(capture): the profile-id strings these pair with in the
SERVICE_CONNECTION_CREATION message, confirmed against a real session.

## E. Light tier — DONE (codecs + tests)

- call/SaCallCodec.java (+SaCallTests): channel 104, envelope
  {"identifier":"<type>",...}. Encodes call-state-change (phone->watch), parses
  control-command / reject (watch->phone). Command integer codes = TODO(capture).
  Audio = Bluetooth HFP (Android), not this provider.
- safindmyphone: host-manager bus (mgr_fmd_host_number_*, mgr_host_location_*);
  use HmJsonCodec. Channel 103. Ring = send mgr_fmd_* request.
- camera (ch 127, camera/CameraRemote.java), vr controller (ch 104): small JSON
  remote-control.

## F. Medium tier — SAFT file-transfer engine DONE (codec + tests)

filetransfer/SaftCodec.java (+14 tests). VERIFIED from Accessory Service
(SAMexManager/BinaryDataSender/FT_* constants):
- CONTROL plane: FTJson envelope {"OpCode":<int>,"Parameters":{...}}. OpCodes:
  SETUP_REQ=500, SETUP_RSP=501, COMPLETE_REQ/RSP=502/503, APPALIVE_REQ/RSP=504/505,
  CANCEL_REQ/RSP=506/507, PROGRESS_DATA=508, TRANSFER_COMPLETE=509 (app/AIDL:
  PUSH_FILE=401, REQ_CANCEL=402, DISCONNECT=403, SASOCKET_RECEIVE=404,
  SERVICE_RESPONSE=405, REQ_CONFIRM=406).
- DATA plane: chunk frame = [0x01 CHUNK_MSG_ID][file bytes]; chunk size is
  transport-dependent.
- Parameters fields verified: FileName, FileSize, SourcePath, DestinationPath,
  FileURI, id, progress, accepted, errorCode, errorMsg.
With SAFT done, gallery/voice/music-transfer are mostly glue (send file via SAFT
+ a small sync DB). TODO(capture): per-OpCode required field set.
