# SAP service registry (authoritative, extracted statically)

Source: the binary XML service declarations in the Watch3 plugin (`res/XpG.xml`,
`res/ACh.xml`) and Accessory Service (`res/m8.xml`), decoded with aapt2. These are
the PHONE-side services. Roles are the phone's role. In SAP the CONSUMER initiates
the service connection, so for phone-side *providers* the **watch connects to us**.

| Profile ID | Name | Phone role | Channel(s) | Reliability | Rate/Prio | Ver |
|---|---|---|---|---|---|---|
| /System/Reserved/ServiceCapabilityDiscovery | capability (sapd) | both | 255 | restricted | high/high | 1 |
| /system/hostmanager | HostManager | provider | 103 | **disable** | low/high | 1 |
| /system/bcmservice | Bluetooth feature exchange (docs/services/bcm/BCMSERVICE.md) | **consumer** | 222 | disable | low/high | 2 |
| /system/NotificationService | NotificationService | provider | 104 | enable | low/low | 2 |
| /system/callhandler | callhandler | provider | 104 | enable | low/low | 2 |
| /system/fmp | find my phone | provider | 103 | enable | low/low | 2 |
| /system/music | music control | provider | 100 | enable | low/low | 2 |
| /system/samsungmusic | music player | provider | 1000 | enable | low/low | 2 |
| /system/musictransfer | music transfer | provider | 1001 | enable | high/low | 2 |
| /app/gallery/transfer | gallery transfer | provider | 4444 | enable | high/low | 3 |
| /app/gallery/receiver | gallery receiver | provider | 4444 | enable | high/low | 2.1 |
| /system/voicememo | VoiceMemo | provider | 107,108,2738,3737,7373 | enable | mixed | 2 |
| /system/watch_pedometer | pedometer (HEALTH) | **consumer** | 999 | disable | low/low | 2 |
| /system/weather2 | Weather | provider | 109 | enable | low/low | 1 |
| /system/alarm | alarm | provider | 100 | enable | low/low | 2 |
| /system/calendar | calendar | provider | 101 | enable | low/low | 2 |
| /system/reminder | reminder | provider | 103 | enable | low/low | 2 |
| /system/b2contacts | contacts | provider | 109 | enable | low/low | 2 |
| /app/minimessage | messages | provider | 674 | enable | low/low | 2 |
| /system/emailnotification | email | provider | 100 | enable | low/low | 2 |
| /system/lbs-server | location | provider | 169 | enable | low/high | 2 |
| /system/context | context | provider | 100 | enable | low/low | 2 |
| /wearable/cameracontrol | camera remote | provider | **127** | enable | low/low | 1.0.1 |
| /system/vrcontroller | VR controller | consumer | 104 | enable | low/low | 1 |
| /system/sfota | firmware update | provider | 125 | enable | high/high | 1 |
| /system/filetransfer | SAFT (consumer+provider) | both | 100 (ctrl), 101 (data) | enable | low | 2 |
| /system/webproxy | SAWebProxy | provider | 501, 502 | enable | low/low | 2.1 |
| /settings/IMEService, /settings/TTSService | keyboard, text-to-speech settings (dead: see below) | consumer | 601 | enable | low/low | 1 |
| /system/skmsa, /system/sap-se, /system/BixbyVoiceSAPService, /sample/filetransfersender | misc | — | 991, 121, 301, 107 | — | — | — |

`/settings/IMEService` and `/settings/TTSService` are unused on both sides (checked 2026-12-16).
The phone's agents (`hostmanager.setting.accessory`: one JSON message at a time through
`SAMessage`, handed to the settings manager; ids 6001 and 6002) are never started or sent
through by any code in the Watch3, Watch, Watch Active, Watch Active2 or Gear S plugins —
VERIFIED. No watch firmware read has either profile name: Gear S R750XXU1ANJ4, Gear S2
R720XXU2AOJ3, Gear S3 R760XXU2FTD4 (rootfs, user and system-data) and Watch3 R850XXU1DWK2 —
VERIFIED. Do not implement or advertise them.

The Gear S and Gear S2 carried keyboard and voice settings on the host manager instead (from
their `w-manager-service` strings, not decompiled): `mgr_ime_list_req` and `mgr_tts_list_req`
(lists of the watch's keyboards and text-to-speech engines), `mgr_ime_swift_files_req`
(SwiftKey words, sent only when the phone's status has `support.ime.wordstransfer`, which
Watch Bridge doesn't report), and `mgr_ime_lm_file_req` / `mgr_ime_json_file_req` (keyboard
language files to the watch). None of these is in the Gear S3 or Watch3 firmware; from the
Gear S3 on, only the text templates (`mgr_text_template_*`, the quick-reply texts) remain.

Declared by other Samsung apps (not the plugin):

| Profile ID | Name | Phone role | Channel(s) | Reliability | Rate/Prio | Ver | Source |
|---|---|---|---|---|---|---|---|
| /app/health/samd/ecg | ECG (Samsung Health Monitor) | **consumer** | 992 | disable | low/low | 2 | `com.samsung.android.shealthmonitor` `res/xml/accessoryservices.xml`; docs/services/ecg/ECG.md |
| /app/health/samd/bp | blood pressure (same app) | consumer | 991 | disable | low/low | 2 | same; docs/services/bp/BP.md (beta, untested) |

Corrections to earlier notes: camera control is channel **127** (4444 is gallery);
host manager is reliability **disable**; health from the watch arrives on
`/system/watch_pedometer` ch 999 with the phone as **consumer**.

Data-frame body depends on reliability (from sapd): reliable -> [u16 seq][u8 frag][data]
(+ ack control frames); reliability-disable -> [u8 frag][data]; restricted/unrestricted -> [data].
