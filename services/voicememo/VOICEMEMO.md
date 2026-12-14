# Voice memo: `/system/voicememo` (channels 107, 108, 2738, 3737, 7373)

Source: jadx decompile of `gearnplugin.apk`. Paths are relative to
`.../scratchpad/re/plugin-src/sources/com/samsung/accessory/goproviders/savoicerecorder/` unless stated.
Abbreviations:
- `PI` = `SAVoiceRecorderProviderImpl.java`
- `MI` = `SAVoiceRecorderModelImpl.java`
- `JM` = `SAVoiceRecorderJSONModel.java`
- `SM` = `SAVoiceRecorderStorageManager.java`
- `PI*` = the `--show-bad-code` re-decompile of PI in `scratchpad/jadx-vm/` (used for `sendText`)

Marks: **VERIFIED** means read in the code. **INFERRED** means it follows from the code but is not shown directly.
**UNKNOWN** means it cannot be determined from the phone side.

Service declaration (decoded `res/XpG.xml`). VERIFIED:
```
/system/voicememo name=VoiceMemo role=provider version=2.0
  impl=com.samsung.accessory.goproviders.savoicerecorder.SAVoiceRecorderProviderImpl
  transports BT, WIFI
  ch 107  low/high  rel=enable      ch 108  high/low  rel=enable
  ch 2738 low/low   rel=enable      ch 3737 high/high rel=enable    ch 7373 high/high rel=enable
```

---------------------------------------------------------------------------------------------------
## 1. Framing and messages

### Framing. VERIFIED
* **Plain `SASocket.send()`** is used, with no `secureSend` and no header byte. The payload is UTF-8 JSON (`toJSON().toString().getBytes()`).
* All control messages go **phone→watch on channel 2738**: `MI:9` `VOICEMEMO_CHANNEL_ID = 2738`. The send sites are
  PI:278, 298, 340, 413, 828, 850, 917.
* **Channel 3737** (`PI:77` `VOICETEXT_CHANNEL_ID = 3737`) is used only by `sendText` (PI*:635-660
  `sAVoiceMemoProviderConnection.send(VOICETEXT_CHANNEL_ID, bArr)`). That path is dead in this build (see below).
* **Channels 107, 108 and 7373 never appear in the phone code** (grep of the package finds no use). INFERRED: they are
  declared for the watch side or are legacy. We must still advertise all five channels in our service record,
  because the record has to match (INFERRED).
* Receive: `onReceive(int channel, byte[])` → `new String(bArr, "UTF-8")` → `onDataReceivedThroughChannel` (PI:550-557).
  **The channel id is ignored** (only logged).
* Dispatch is done with **`str.contains(<msgId>)` on the raw JSON text**, not by parsing `msgId` (PI:270-345).
  The order of the checks is significant (PI:270, 289, 319, 323, 328, 332, 336).
* Every message is `{"msgId": "<id>", ...}` (`JM:8` `MSG_ID = "msgId"`, `JM:24-38`).

### Message catalogue. VERIFIED (ids `JM:9-22`, fields in `MI`)
| msgId | dir | fields | phone behaviour (site) |
|---|---|---|---|
| `voicememo-autotransfer-req` | W→P | — | replies `voicememo-autotransfer-rsp` (PI:270-287) |
| `voicememo-autotransfer-rsp` | P→W | `transfer_state:int` (0 = always, 1 = only while charging, 2 = off; `SAVoiceRecorderSettings.java:9-12`, default 0) | also sent unsolicited when the setting changes or on restore (PI:840-858) |
| `voicememo-transfernow-req` | P→W | — | user taps "Transfer now" in phone settings (PI:819-836; `SAVoiceRecorderSettingFragment.java:155`) |
| `voicememo-autotransfer_cnt-rsp` | W→P | `transfer_cnt:int` | sets up the notification for N files, then replies `voicememo-autotransfer_ok-req` (PI:289-317) |
| `voicememo-autotransfer_ok-req` | P→W | — | "go ahead" (MI:69-73) |
| `voicememo-autotransfer_filesize-req` | W→P | `transfer_filepath:str`, `transfer_filesize:int` (read with `getInt`!), `stt_data:str` | storage check, then reply (PI:323-326, PI:353-380) |
| `voicememo-autotransfer_filesize-rsp` | P→W | `transfer_filepath` (echo), `transfer_rest_memory:long` = freeBytes − (fileSize + 30 MiB) | a negative value means no room. The phone also shows a "memory full" toast (PI:370-379, `SM:58-60`, `SM:19` `LOW_STORAGE_SAFTY_THRESHOLD = 31457280`) |
| `voicememo-transfer_no_files-res` | W→P | `stored_cnt:int` | toast "no data" (0) or "already downloaded N" (PI:328-331, PI:385-404, handler PI:127-146) |
| `voicememo-cancel_transfer-req` | W→P | — | cancels the notification (PI:319-322) |
| `voicememo-service-stop-req-rsp` | W→P | — | re-arms the 20 s idle stop (PI:332-335) |
| `voicememo-emergency-req` | W→P | — | replies `voicememo-emergency-rsp` (PI:336-347) |
| `voicememo-emergency-rsp` | P→W | — | |
| `voicememo-version-check-req` | P→W | — | sent on the internal `VERSION_CHECK_ACTION` intent. No reply is handled (PI:913-925) |
| `voicememo-send_convert_data-request` | P→W, **ch 3737** | `convert_file_name`, `convert_data` (text) | legacy phone-side STT result return (PI*:635-780, `MI:75-104`). **Dead:** `text_sending_queue_table` is never inserted into (`SAVoiceRecorderDB.java` has only read/remove, lines 85-95) |

Parser notes. VERIFIED:
* `TransferFileSizeReqMsg.fromJSON` reads `transfer_filepath`, then `getInt(transfer_filesize)`, then `getString(stt_data)` (`MI:128-133`).
* A missing `stt_data` throws *after* path and size are set. The exception is caught and processing continues (PI:362-367).
* So `stt_data` is effectively optional.

---------------------------------------------------------------------------------------------------
## 2. Flows

### 2.1 Connection. VERIFIED
* The phone acts as **provider but also initiates**:
  - 3 s after the agent is created, if prefs `version` is unset, it saves the version and calls `findPeerAgents()` (PI:241, PI:166-181).
  - On "Transfer now" / auto-transfer intents with no socket, it calls `connectSAP()` (PI:969-980): `findPeerAgents()` if there is no peer, else
    `requestServiceConnection(peer)`.
  - `onFindPeerAgentsResponse` calls `requestServiceConnection` for each peer (PI:497-515).
* After a connection succeeds, the phone **replays queued intents** (e.g. a pending transfer-now) and, 5 s later, runs `sendTextInQueue` (PI:455-488; PI:462).
* Connection loss releases the agent (PI:530-548). With no traffic, the agent stops itself after 20 s (PI:995-1003, PI:149-158).
* For us: accept the watch's connection, and be able to open one ourselves when the user taps "Transfer now".

### 2.2 Watch recordings → phone (the only data flow). VERIFIED except where marked
1. (Optional) The phone sends `voicememo-transfernow-req`, or the watch decides to auto-transfer per `transfer_state`.
   The watch asks for the setting with `voicememo-autotransfer-req`.
   INFERRED: the watch applies the "only while charging" logic, since the phone just reports the setting.
2. The watch sends `voicememo-autotransfer_cnt-rsp {transfer_cnt:N}`. The phone replies `voicememo-autotransfer_ok-req`.
   If there is nothing to send, the watch sends `voicememo-transfer_no_files-res {stored_cnt}` instead.
3. For each file, the watch sends `voicememo-autotransfer_filesize-req {transfer_filepath, transfer_filesize, stt_data}`.
   The phone replies `voicememo-autotransfer_filesize-rsp {transfer_filepath, transfer_rest_memory}`.
   - If `stt_data` is present **and** the reply is > 0, the phone remembers `stt_data` keyed by `transfer_filepath` (PI:374-377).
4. The watch starts a **SAFT push**. In `onTransferRequested(id, watchPath)` (PI:1049-1106):
   - **Permission gate:** without `READ_MEDIA_AUDIO` (API≥33, `SAVoiceRecorderUtils.java:16`) the phone posts a
     permission notification and **returns without receive() or reject()**. The watch is left waiting. UNKNOWN timeout.
   - The final folder is `"/sdcard" + SAVE_ROOT`, or `"/sdcard/Emergency"` if the name ends with **`.amr`**. Those are
     SOS/emergency recordings, tracked in `mSafetyVoices`, and get no per-file notification (PI:1058-1067, `SM:18`).
   - The final name is the **basename of the watch path** (PI:1069-1070). An existing file of that name is deleted first,
     both the file and its MediaStore row (PI:1074-1081, `deleteFile` PI:771-802).
   - API≥30: the receive target is `getExternalFilesDir(null).getPath() + basename`.
     **Samsung bug:** there is no `/` separator, so the file lands at `.../Android/data/<pkg>/files<name>` (PI:1090-1096).
     Otherwise the target is the final path directly.
   - SAFT call: **`mSAFileTransfer.receive(id, targetPath)`** (PI:1100 → PI:1260-1269). The phone never calls `reject` here.
5. `onProgressChanged(id, pct)` updates the notification.
   - Without the permission, it calls **`cancel(id)`**.
   - If progress stalls for more than 5 identical ticks and free storage is < 0, it shows "memory full" and calls **`cancel(id)`** (PI:1163-1184, PI:565-574).
6. `onTransferCompleted(id, path, err)` (PI:1108-1160):
   - `err≠0`: delete the partial file and cancel the notification.
   - `err==0`: on API≥30, copy from app-private storage to the final path and delete the temp file (PI:1132-1139,
     `copyFileToStorage` PI:1211-1233). Then `updateMediaDB(final)`.
   - For normal memos it also calls `WriteSttDatatofile(final)` and updates the completion notification, whose
     tap opens Samsung Voice Recorder.
7. **STT (speech-to-text):** the **watch** supplies the transcript in `stt_data`. **The phone runs no recognizer.**
   - The phone looks up the transcript by `basename(finalPath)` (PI:659-660), but it stored it keyed by `transfer_filepath`.
     So the transcript is only applied if the watch sends `transfer_filepath` as a bare basename. INFERRED; else STT
     is silently dropped.
   - Applying it means writing one `TextData` into a proprietary MP4 **`sttd` atom** in the `.m4a`
     (`SAVoiceRecorderMemoData.java:26-40`, `SAVoiceRecorderSttdHelper.java:13`). On API≤29 it also sets MediaStore
     `recording_mode=4` (PI:933-946).
   - That is readable only by Samsung Voice Recorder.
   - `SAVoiceRecorderSttdHelper.exportToFile` (it writes `<name>_memo.txt`) exists, but no caller was found. INFERRED: unused.
   - `SAVoiceRecorderVRUtils.isValidSpeechToText()` is always `false`, so the STT settings UI is hidden.

### 2.3 Phone → watch
* **No file flow.** VERIFIED: the phone never calls `SAFileTransfer.send` in this package.
* Phone→watch traffic is limited to the settings and commands above: autotransfer-rsp, transfernow-req, ok-req,
  filesize-rsp, emergency-rsp and version-check-req.
* There is no deletion sync, either way.
  INFERRED: whether the watch deletes or marks memos after transfer is a watch-side decision. UNKNOWN.

### File naming and metadata
* The name is whatever the watch sends. INFERRED: typically `Voice 001.m4a`-style, `.m4a` (MIME `audio/mp4`); `.amr` for emergency.
* MediaStore values written (`updateMediaDB`, PI:684-778):
  - `title` = basename without extension, plus `mime_type`, `duration` (from `MediaMetadataRetriever` key 9), `_size`.
  - `track=0`, `is_ringtone/alarm/notification/podcast=0`, **`album="Gear"`**.
  - API>29 adds `relative_path=getSaveRootPath()` and the title column.
  - API≤29 adds `_data`, `date_modified`, `datetaken` and `recordingtype=1` (a Samsung column).
* API>29 always broadcasts `MEDIA_SCANNER_SCAN_FILE` as well (PI:760-768).

---------------------------------------------------------------------------------------------------
## 3. Storage: Samsung versus Android 17

| | Samsung (VERIFIED) | Watch Bridge on Android 17 |
|---|---|---|
| Final folder | `SM:32-40`: API>30 → `/Recordings/Sounds/Gear`; API 30 → `/Music/Sounds/Gear`; ≤29 → `/Sounds/Gear` (under `/sdcard`). Emergency: `/sdcard/Emergency` | `MediaStore.Audio.Media.getContentUri(VOLUME_EXTERNAL_PRIMARY)` insert with `RELATIVE_PATH="Recordings/Sounds/Gear/"` (valid for audio since API 31), `DISPLAY_NAME=<basename>`, `MIME_TYPE=audio/mp4` (or `audio/amr`), `ALBUM="Gear"` (optional), `IS_PENDING=1`. Copy the SAFT temp through `openOutputStream`, then `IS_PENDING=0`. A top-level `Emergency/` folder is not allowed for MediaStore audio, so use `Recordings/Emergency/` instead. |
| Receive temp | `getExternalFilesDir(null)` + name (buggy concat) | `getFilesDir()/voicememo/<basename>` or `getCacheDir()`, with a proper separator |
| Overwrite same name | delete file + MediaStore row | query our own rows by `RELATIVE_PATH` + `DISPLAY_NAME` and delete them (no permission needed for rows we own) |
| Permission | requires `READ_MEDIA_AUDIO` or SAFT is silently dropped | **None needed to insert our own audio.** Do NOT copy Samsung's gate. Ask for `READ_MEDIA_AUDIO` only if we want to list recordings we did not create. |
| Duration | `MediaMetadataRetriever.METADATA_KEY_DURATION` | MediaStore fills it on scan after `IS_PENDING=0`. Optional. |
| Transcript | `sttd` atom in the m4a (Samsung-only) | Save `stt_data` as a sidecar `<name>.txt` (e.g. `Documents/Watch/` through MediaStore.Files or our app DB) and/or show it in the app. Match the key on both the full `transfer_filepath` and its basename. |
| Free-space reply | `StatFs(/sdcard)` available − (size+30 MiB) | `StorageManager.getAllocatableBytes(StorageManager.UUID_DEFAULT)` or `StatFs(Environment.getExternalStorageDirectory())`; same formula |

---------------------------------------------------------------------------------------------------
## 4. Minimum useful set
1. Register `/system/voicememo` with all 5 channels. Accept the watch's connection, and optionally initiate one.
2. Handle these messages on any channel and reply on **2738** with plain `send()` and UTF-8 JSON:
   - `voicememo-autotransfer-req` → `{"msgId":"voicememo-autotransfer-rsp","transfer_state":0}`
   - `voicememo-autotransfer_cnt-rsp` → `{"msgId":"voicememo-autotransfer_ok-req"}`
   - `voicememo-autotransfer_filesize-req` → `{"msgId":"voicememo-autotransfer_filesize-rsp","transfer_filepath":<echo>,"transfer_rest_memory":<free-size-30MiB>}`; remember `stt_data`
   - `voicememo-emergency-req` → `{"msgId":"voicememo-emergency-rsp"}`
   - `voicememo-transfer_no_files-res`, `voicememo-cancel_transfer-req`, `voicememo-service-stop-req-rsp`: UI/log only
3. SAFT: on `onTransferRequested(id, path)`, call `receive(id, <private temp>/basename(path))`. On
   `onTransferCompleted(id, p, 0)`, insert into MediaStore `Recordings/Sounds/Gear/` (`.amr` → emergency folder) and
   save the transcript.
4. Optional: a "Transfer now" button → `{"msgId":"voicememo-transfernow-req"}`.

Skip: ch 3737 `send_convert_data` (dead), `version-check-req`, the `sttd` atom writer, and keyguard and Voice Recorder launching.

---------------------------------------------------------------------------------------------------
## 5. Samsung dependencies and unknowns
* **No Samsung server or account dependency.** VERIFIED: there are no network calls in the package.
* Samsung-only local extras:
  - Samsung Voice Recorder (`com.sec.android.app.voicenote`) is launched from the notification, with My Files as the fallback (PI:861-911).
  - The `recordingtype` / `recording_mode` MediaStore columns.
  - The `sttd` m4a atom (`com.sec.android.app.voicenote.common.util.TextData`).
  - The `Gear1` version check.
* UNKNOWN (checked 2026-12-14: the watch's Voice Recorder is not in the Watch3 firmware R850XXU1DWK2, so these
  need a frame recording; transfers already work, FINDINGS §71):
  - The exact format of `transfer_filepath`: full watch path or basename. This decides whether Samsung's STT lookup works. Capture it.
  - Channel use for 107/108/7373 and which channel the watch sends on.
  - The watch's timeout when the phone ignores `onTransferRequested`.
  - Whether a negative `transfer_rest_memory` makes the watch skip the file or abort the batch.
  - The encoding and language of `stt_data`.
  - SAFT byte framing: SAFT-WIRE.md (implemented in `filetransfer/Saft.java`).

---------------------------------------------------------------------------------------------------
## 6. Status

**Implemented:** `services/voicememo/VoiceMemoCodec.java` (tests `VoiceMemoTests`), routed by
`WatchRouter` on channel 2738. Recordings arrive over SAFT into `getCacheDir()/voicememo/` and
`MediaSaver` saves them to `Recordings/Sounds/Gear` (emergency `.amr` to `Recordings/Emergency`),
with any transcript as a `.txt` in `Documents/Watch`.

**On a real Watch3 it works** (FINDINGS §71): a 4.8 s recording (AAC, 16 kHz, 56 KB) arrived
in under a second and was saved to `Recordings/Sounds/Gear`. The watch sends new recordings by
itself once connected, and sends again ones that failed. On a factory-reset watch, Voice
Recorder first asks on the watch for storage and microphone permission.

## 7. History: our first code (deleted)
* `MediaTransfer.CH_VOICE = 2738`: RIGHT for control. But the direction is backwards: voice files only travel
  **watch→phone**, so `buildSend` (a phone→watch push) does not apply to voice at all. What we need is a SAFT
  *receive* path.
* MEDIA.md msgIds `voicerecorder_transfer_now`, `transfer_filepath`, `transfer_filesize` are wrong.
  - The first is a preference key (`SAVoiceRecorderSettings.java:21`). The other two are JSON field names, not msgIds.
  - The real msgIds are listed in §1. The fields `memo, _id, _data, notification_file_path` are not wire fields
    (they are prefs and MediaStore columns).
* The SAFT file does not travel as "control msg + SETUP + chunks + COMPLETE on ch 2738". It goes through the separate
  `/system/filetransfer` SAFT service. The voice layer only calls `receive(id, path)` / `cancel(id)` and gets
  `onTransferRequested(id, path)`, `onProgressChanged(id, pct)`, `onTransferCompleted(id, path, err)`,
  `onCancelAllCompleted(err)`.
* `HmJsonCodec` encoding (plain UTF-8 JSON with `msgId`) is RIGHT for this service.
