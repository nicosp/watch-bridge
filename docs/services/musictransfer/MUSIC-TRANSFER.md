# Music transfer — `/system/musictransfer` (ch 1001) and `/system/samsungmusic` (ch 1000)

Source: jadx decompile of `gearnplugin.apk`. All paths below are relative to
`.../scratchpad/re/plugin-src/sources/com/samsung/accessory/goproviders/samusictransfer/`
(abbreviated `smt/`) unless stated. Line numbers are the jadx source lines.
Marks: **VERIFIED** = read in code; **INFERRED** = follows from code but not directly shown;
**UNKNOWN** = not determinable from the phone side.

Service declaration (decoded `res/XpG.xml`, VERIFIED):
```
<serviceProfile id=/system/musictransfer name=musictransfer_provider role=provider
  serviceImpl=com.samsung.accessory.goproviders.samusictransfer.service.TransferService version=0x40000000>
  <transport TRANSPORT_BT> <transport TRANSPORT_WIFI>
  <serviceChannel dataRate=high id=1001 priority=low reliability=enable>
<serviceProfile id=/system/samsungmusic name=samsungmusic_provider role=provider
  serviceImpl=com.samsung.accessory.saproviders.samusicplayer.SAMusicPlayerProviderImpl version=0x40000000>
  <transport TRANSPORT_BT>
  <serviceChannel dataRate=low id=1000 priority=low reliability=enable>
```

---------------------------------------------------------------------------------------------------
## Part A — `/system/musictransfer` (phone → watch track push)

### A.1 Framing — VERIFIED

* One channel only: **1001**. `MessageManager.java:20` `private static final int CHANNEL_ID = 1001;`
* Send variant: **plain `SASocket.send()`** (not `secureSend`), no header byte, payload = JSON text:
  `MessageManager.java:85` `String obj = baseMessage.toJSON().toString();` →
  `MessageManager.java:114` `this.mSocket.send(1001, this.mData.getBytes());`
  (`getBytes()` = platform default charset = UTF-8 on Android). No `secureSend` anywhere in `smt/` (grep).
* Receive: `MessageManager.java:34` `String str = new String(bArr);` then dispatch by
  `MessageUtils.getMsgId(str)` (`utils/MessageUtils.java:10` `new JSONObject(str).getString("msgId")`).
  Unregistered msgIds are logged and dropped (`MessageManager.java:40-42`).
* Every message is a JSON object with a string `"msgId"` (`BaseMessage.java:7` `MSG_ID = "msgId"`).
  → `MusicTransferCodec` builds exactly this. VERIFIED compatible.
* Each outgoing message is sent on a fresh thread after `getSocketAsync` (`MessageManager.java:77-95`);
  ordering between back-to-back sends is therefore not strictly guaranteed (INFERRED; harmless for us).

**Connection direction** (VERIFIED, notable): the phone accepts watch-initiated connections
(`TransferService.java:319-326` `onServiceConnectionRequested` → `super...` only if user unlocked),
**but it also initiates one itself** whenever it needs to send and has no socket:
`TransferService.java:623-634` `if (mSocket != null && mSocket.isConnected()) notifyGetSocket(); else
getBlueToothPeerAgentsAsync(... TransferService.this.requestServiceConnection(sAPeerAgent2) ...)`.
So a phone-side implementation must be able to **open** a 1001 service connection to the watch's
musictransfer agent (findPeerAgents → requestServiceConnection), not only accept one.
Socket loss → `requestStopServiceInDelayed(0L)` (`TransferService.java:393`) → service tears down.

### A.2 Message catalogue — VERIFIED (`service/message/MessageId.java:5-20`)

Direction: P = phone, W = watch. "Handled" = phone registers a receiver for it
(`TransferService.java:127-130`, `ManualTransferManager.java:141`, `AutoTransferManager.java:125-126`,
`FreeSpaceManager.java:24`).

| msgId | Dir | Fields | Phone code |
|---|---|---|---|
| `capability-feature-ind` | W→P | `features:[{id, version, storageLimit?, freeSpace?}]` | `CapabilityFeatureMessage.java:55-71`, `CapabilityFeatureReceiver.java:42-58` |
| `musictransfer-setting-ind` | P→W | `auto:"on"\|"off"` | `SettingMessage.java:21-22` |
| `musictransfer-setting-req` | W→P | (none read) | `SettingReceiver.java:39` |
| `musictransfer-setting-rsp` | P→W | `auto:"on"\|"off"` | `SettingReceiver.java:39` |
| `musictransfer-available-space-req` | P→W | (msgId only) | `FreeSpaceManager.java:49`, `AvailableSpaceMessage.java:22` |
| `musictransfer-available-space-rsp` | W→P | `freeSpace:<long bytes>` | `FreeSpaceMessage.java:28`, `FreeSpaceManager.java:34-38` |
| `musictransfer-manual-start-ind` | P→W | `list:[Track]` | `ManualStartMessage.java:36-45`, `ManualTransferManager.java:174` |
| `musictransfer-manual-start-rsp` | W→P | `list:[Track]` (= duplicates already on watch), `sendDelay?:int` | `ManualStartMessage.java:49-62`, `ManualTransferManager.java:65-87` |
| `musictransfer-start-ind` | P→W | `result,reason,list:[Track],playlist:[Playlist],version:2` | `AutoTransferManager.java:171-175,184`, `StartMessage.java:48-66` |
| `musictransfer-start-req` | W→P | (none read) | `AutoTransferManager.java:107-120` |
| `musictransfer-start-rsp` | P→W | same body as start-ind | `AutoTransferManager.java:117,184` |
| `musictransfer-send-req` | W→P | `list:[Track], totalCount?, sendIndex?, uniqueId?, result?, failedCount?, exceedStorageLimit?, sendDelay?` | `SendRequestMessage.java:56-106`, `AutoTransferManager.java:63-100` |
| `musictransfer-send-stop-ind` | P→W | `reason:"complete", success:"<n>" (string), fail:0 (int)` | `SendStopMessage.java:26-32`, `FileTransferManager.java:222` |
| `musictransfer-cancel-req` | both | `reason, success:"<n>", fail:"<n>"` (strings) | `CancelRequestMessage.java:39-45`, `CancelRequestReceiver.java:47-58` |
| `musictransfer-launch-setting-req` | W→P | (none read) | `LaunchSettingReceiver.java:42-47` (wakes screen, opens phone UI) |
| `musictransfer-bpm-ind` | P→W | `bpm:<long>` | constant only; **never referenced** by the phone (grep). The watch's `music-transfer-service` reads `bpm` and stores it for the track (firmware R850XXU1DWK2, `_process_file_bpm_ind_msg`); not needed |

**Track object** (`utils/MessageUtils.java:30-37`, keys `service/message/data/Track.java:7-10`), VERIFIED:
```json
{"size": <long bytes>, "filename": "<absolute phone path = MediaStore _data>", "title": "<title>", "albumid": <long MediaStore album_id>}
```
`filename` is the **phone's full file path** (`SendItemInfo` is built from projection
`{"_id","title","_data","album_id","_size"}`, `ManualTransferManager.java:207,217`; Track(title, mFileName...) at `:164`).
The watch echoes these paths back in `manual-start-rsp`/`send-req`, and the phone maps them back to
MediaStore ids with `_data IN (...)` (`utils/MediaDbUtils.java:65-76`). So `filename` is the identity key
of a track across the protocol. Note `fromJSON` reads `size` with `getInt` (`MessageUtils.java:24`).

**Playlist object** (`PlaylistCheckMessage.java:65-77`, `Playlist.java:8-10`), VERIFIED:
```json
{"id": "<playlist id as string, e.g. \"-14\">", "playlistName": "<name>", "list": [Track, ...]}
```

**Capability features** (`CapabilityFeatureMessage.java:9-17,59-71`), VERIFIED ids:
`musictransfer/playlistSend` (version), `musictransfer/autoSend` (version, `storageLimit` MB — kept only if
> 1024 default, `:63-66`), `musictransfer/manualDuplicateCheck` (version), `musictransfer/freeSpace`
(`freeSpace` bytes; default 64 MiB `67108864`). The phone stores these (`CapabilityFeatureReceiver.java:53-55`)
and replies with `musictransfer-setting-ind` unless a manual send is in progress (`:56-57`
`if (getSendState != 1) messageManager.send(new SettingMessage(MESSAGE_ID_SETTING_IND, isAutoEnabled ? "on":"off"))`).
Only autoSend version/storageLimit and freeSpace influence phone behaviour (UI). VERIFIED.

**Cancel reasons** (`CancelRequestMessage.java:16-20`): `charging-end`, `cooldown`, `sending-error`,
`no-space`, `user-cancel`. Phone→watch uses `user-cancel` (`FileTransferManager.java:366`) and
`sending-error` (`:261`). Watch→phone: `cooldown` / `charging-end` → phone cancels the running SAFT
transfers (`CancelRequestReceiver.java:50-55`); `no-space` → UI message only (`:56-57`).

### A.3 Flows

#### A.3.1 Session start — VERIFIED
1. Service created → `FreeSpaceManager` constructor immediately sends `musictransfer-available-space-req`
   (`FreeSpaceManager.java:44,49`) — this triggers a phone-initiated connection if none exists.
2. Watch sends `capability-feature-ind` → phone stores, replies `musictransfer-setting-ind {auto}`.
3. Watch may send `musictransfer-setting-req` → phone `musictransfer-setting-rsp {auto}`.
4. Toggling auto-sync in the phone UI: `setting-ind`, then 500 ms later either an auto "save"
   (A.3.3) or a cancel of a running auto transfer (`TransferService.java:195-208`).

#### A.3.2 Manual send (user picks tracks on phone) — VERIFIED
Entry: phone UI track picker / share-intent (`ui/SendActivity.java:263-338` handles `ACTION_SEND[_MULTIPLE]`
`EXTRA_STREAM`) → `ACTION_SEND_MANUAL` with MediaStore audio ids.
1. Phone queries MediaStore.Audio.Media (`MediaContents.Tracks.CONTENT_URI = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI`,
   `basics/utils/MediaContents.java:97`) with `title != '' AND is_music=1 AND _id IN (...)` in chunks of 990
   (`ManualTransferManager.java:187-208`).
2. Phone → `musictransfer-manual-start-ind {list:[Track...]}` (`ManualTransferManager.java:174`). Send state = 1.
3. Watch → `musictransfer-manual-start-rsp {list:[duplicates], sendDelay}`.
   * empty list → phone starts SAFT for all selected (`ManualTransferManager.java:72-74`);
   * non-empty → phone removes duplicates and shows a "duplicate tracks" dialog (`:76-86`); the user's choice
     ends in `ACTION_SEND_DIRECT` (`ui/list/SendInfoViewModel.java:394-405`) → `FileTransferManager.sendFiles`.
   * ignored if already sending (`:53`).
4. File push (A.3.4), then `musictransfer-send-stop-ind {reason:"complete", success:"<n>", fail:0}`.

#### A.3.3 Auto sync (playlist mirror) — VERIFIED
Phone UI picks playlists (ids; Samsung-Music-less phones are forced to `{-14}` = "Recently added",
`AutoTransferManager.java:141-143`). Saved to SharedPreferences
`com.samsung.accessory.goproviders_music_preferences` keys `music_auto_transfer_playlists_size`,
`..._ids_<i>`, `..._name_<i>` (`:190-232`).
1. On save → phone sends `musictransfer-start-ind` (`:171-175`); on watch `musictransfer-start-req` →
   phone sends `musictransfer-start-rsp` (`:114-119`). Body (`:182-184`):
   `result:"success"`, `reason:"enable"` if any tracks else `"disable"`, `list` = all tracks of the selected
   playlists (flattened), `playlist` = per-playlist objects **with** their track lists (only when Samsung Music
   is installed; otherwise `playlist:[]` and list = recently-added), `version:2`.
   Track rows come from `PlaylistTrackSupportFormatQueryArgs` = playlist query + extension filter
   (`list/query/PlaylistTrackSupportFormatQueryArgs.java:10-11`) — **only mp3, m4a, aac, ogg, wma**
   (`MediaContents.java:64`).
2. The watch diffs this against its storage and requests what it wants:
   `musictransfer-send-req {list:[Track...], totalCount, sendIndex, uniqueId, result, failedCount, exceedStorageLimit, sendDelay}`.
   Phone (`AutoTransferManager.java:63-100`): if already sending → ignore; if auto enabled and
   `result` ∈ {`success`,`retry`} (`SendRequestMessage.java:130`) and list non-empty → map `filename`s to
   MediaStore ids (`MediaDbUtils.getAudioIds`, `_data IN (...)`) → SAFT push of those ids; send state = 2.
   Empty list (e.g. `exceedStorageLimit:"true"`) → nothing sent.
3. File push (A.3.4) → `send-stop-ind`.
   **Deletion**: there is no delete message. Removal of tracks no longer in the mirrored playlists is
   decided watch-side from the start-ind/rsp list. Answered 2026-12-14 from the Watch3 firmware
   R850XXU1DWK2 (`com.samsung.w-music-player`, `music-transfer-service`, `mpt-controller.c` /
   `mpt-auto-transfer.c`), VERIFIED in watch code:
   * On every `start-rsp` / `start-ind` the watch first checks its battery. If that fails it answers
     `musictransfer-send-req {result:"disable"}` and waits for charging. Otherwise it **replaces** its
     saved auto-sync playlist and track lists with the message's `playlist` and `list` (an empty or
     missing one leaves them empty), whatever the `reason`.
   * `reason` other than `"enable"` (so `"disable"`): it logs "AutoTransfer disabled" and stops there.
     Nothing is deleted and nothing is requested.
   * `reason:"enable"`: it builds the request list and, in `_mpt_auto_transfer_remove_excluded_files`,
     **deletes the files in its auto-sync music folder** that are not in the new `list` (and not
     marked duplicate), then sends `send-req` (`result:"success"`, or the no-space message).
   * Only that auto-sync folder is touched. Tracks sent by hand go to the normal music folder and
     are never deleted by sync (INFERRED: the folder strings `media/Music` and `AutoUpdate`); a hand-sent file of the same name removes the auto-sync copy
     (`_remove_same_file_in_auto_folder`, on receive complete).

#### A.3.4 File push via SAFT — VERIFIED (`service/FileTransferManager.java`)
* SAFT object: `new SAft().initialize(ctx); new SAFileTransfer(this.mAgent /*TransferService*/, listener)`
  (`:514-515`) — i.e. bound to the **musictransfer agent**; the SAFT transfer goes over `/system/filetransfer`,
  **not over channel 1001**.
* Per file, strictly sequential (queue, `:199-202`, next only after completion `:105-106,229`):
  `this.mCurrentId = Integer.valueOf(mFileTransferWrapper.send(sAPeerAgent, peek.mFileName));` (`:331`)
  → **`SAFileTransfer.send(watchMusicTransferPeerAgent, "<absolute _data path>")`**. No destination path,
  no per-file control message on 1001. A missing/zero-length file is counted failed and skipped (`:330-337`).
* Peer agent: the watch's musictransfer peer. Transport preference: first `sendWithWifi()` — asks HostManager
  `IUHostManagerInterface.connectWifiDirect(btAddress, ...)` (`TransferService.java:807`), uses the Wi-Fi peer if
  found, else falls back to the BT peer (`:293-318`). For us: the BT peer, or the watch's peer on Watch
  Bridge's own Wi-Fi Direct link when that setting (off by default) is on, for batches of 2 MB or more
  (docs/re/WIFI-DIRECT.md §9; not tried yet for music).
* Callbacks used: `onProgressChanged(id, pct)` (UI progress), `onTransferCompleted(id, fileName, err)`:
  `err==0` → next file; `err==11` (`ERROR_SPACE_NOT_AVAILABLE`) → cancel all + "low memory" UI (`:115-117`, `:269-273`);
  any other error → `SAFileTransfer.cancel(id)` + send `musictransfer-cancel-req {reason:"sending-error"}` (`:255-265`).
  `onTransferRequested` and `onCancelAllCompleted` are no-ops (`:126-133`) — **the phone never receives music files**.
* User cancel → `SAFileTransfer.cancel(currentId)` + `musictransfer-cancel-req {reason:"user-cancel", success, fail}` (`:360-370`).
* All done → `musictransfer-send-stop-ind {reason:"complete", success:"<total-failed>", fail:0}` (`:221-222`).
* `sendDelay` from the watch is parsed and stored (`:407-410`) but **never used** (grep: only the setter) — VERIFIED.
* Local bookkeeping only: rows in the plugin's own provider `content://<authority>/send_tracks`
  (`transfer/message/TransferConstants.java:62-66`), status 1=queued, 2=sending, 3=done — UI only, not protocol.

#### A.3.5 What the watch requests — VERIFIED (phone side)
`setting-req`, `start-req`, `send-req` (the actual "send me these"), `available-space-rsp`,
`manual-start-rsp`, `cancel-req`, `launch-setting-req` (open phone settings UI), `capability-feature-ind`.
The watch never requests album art, metadata beyond Track fields, or a browse of the phone library.

#### A.3.6 Limits — VERIFIED unless noted
* Formats: mp3/m4a/aac/ogg/wma. Enforced for auto sync by SQL (`PlaylistTrackSupportFormatQueryArgs.java:10`)
  and in the manual UI by disabling unsupported rows (`ui/list/repository/Track.java:277`,
  `ui/list/AllTrackFragment.java:356`) and an "unsupported files won't be added" dialog for shares
  (`ui/SendActivity.java:405-452`). The manual service path itself does not filter by extension.
* No transcoding/resizing — the original file is sent (VERIFIED: path goes straight to SAFT).
* Recently added = MediaStore query limit 900, order `date_modified DESC` (`list/query/PlaylistTrackQueryArgs.java:35-41`);
  most/recently played limit 100 (`:26,31`) — those two need Samsung Music's provider.
* Free space / storage limit come from the watch (`freeSpace`, `storageLimit`); phone only displays them.

### A.4 Phone data access and Android 17 equivalent
| Samsung | Watch Bridge (non-Samsung, Android 17) |
|---|---|
| `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI`, cols `_id,title,_data,album_id,_size`, `is_music=1 AND title!=''` | same query; permission **`READ_MEDIA_AUDIO`**. `_data` is still populated and readable; keep sending it as `filename` (opaque identity key the watch echoes back). |
| `MediaDbUtils` `_data IN (...)` reverse lookup | same; or keep our own path→id map from the last list sent. |
| SAFT `send(peer, path)` reads the file by path | our SAFT engine should read via `ContentResolver.openInputStream(ContentUris.withAppendedId(Audio.Media.EXTERNAL_CONTENT_URI, id))` (path open also works with READ_MEDIA_AUDIO via FUSE, but URI is safer). The file name the watch sees: our SAFT should use the basename of `_data` (INFERRED to match Samsung; the SAFT engine is `filetransfer/Saft.java`). |
| Playlists: `MediaStore.Audio.Playlists` or `content://com.sec.android.app.music.restricted/...` (`MediaContents.java:115-148`) | MediaStore playlists are deprecated/often empty on modern Android; implement "Recently added" (`Audio.Media` order by `date_added`/`date_modified` DESC limit 900) plus our own app-defined playlists (stored locally). |
| Wi-Fi Direct via HostManager AIDL | Watch Bridge's own Wi-Fi Direct link (docs/re/WIFI-DIRECT.md), off by default; otherwise BT. |
Nothing is written to phone storage by this service (VERIFIED).

### A.5 Minimum useful set
1. Accept **and** be able to open the 1001 connection; plain `send()` UTF-8 JSON.
2. Handle `capability-feature-ind` → reply `musictransfer-setting-ind {"auto":"off"}`; handle `setting-req` → `setting-rsp`.
3. Handle `available-space-rsp` (optional, display).
4. Manual: `manual-start-ind {list}` → wait `manual-start-rsp` → for each non-duplicate track sequentially
   `SAFileTransfer.send(peer, path)` → on all done `send-stop-ind {"reason":"complete","success":"N","fail":0}`.
   On error → `cancel-req {"reason":"sending-error",...}`; user cancel → `cancel-req {"reason":"user-cancel",...}`.
5. Handle `cancel-req` (cooldown/charging-end → cancel SAFT) and ignore `launch-setting-req` (or open our UI).
6. Optional auto-sync: `start-req`→`start-rsp` with Recently-added (`playlist:[]` is legal), then honour `send-req`.

### A.6 Samsung dependencies / UNKNOWNs
* No Samsung server/account dependency (VERIFIED: no network code in the transfer path).
* Samsung Music app (`com.sec.android.app.music`, `device/DeviceManager.java:30`) only gates playlist sources;
  absent → recently added only (VERIFIED).
* Wi-Fi Direct needs Samsung HostManager AIDL (`IUHostManagerInterface`) — optional.
* Answered from the firmware (A.3.3, 2026-12-14): the watch's handling of `start-rsp` `reason:"disable"`
  (saves the lists, does nothing else) and its deletion policy (auto-sync folder only, on `"enable"`);
  `musictransfer-bpm-ind` (phone→watch BPM, unused by us).
* UNKNOWN (informational, phone ignores them): meaning of `uniqueId`/`sendIndex`/`totalCount` beyond
  batching; whether the watch matches a received SAFT file to its Track by basename or by full
  `filename` (manual sends work on a real Watch3, FINDINGS §71).

---------------------------------------------------------------------------------------------------
## Part B — `/system/samsungmusic` (ch 1000) — what it is

* Declared in XpG.xml with impl `com.samsung.accessory.saproviders.samusicplayer.SAMusicPlayerProviderImpl`
  (BT only, ch 1000, low rate) — VERIFIED.
* **That class does not exist** in the plugin: no `saproviders/samusicplayer/` directory in the decompile, and
  the string `samusicplayer` occurs in none of the dex files of `gearnplugin.apk`,
  `com.samsung.accessory.apk` or `com.samsung.android.app.watchmanager.apk` (checked with
  `unzip -p <apk> 'classes*.dex' | grep -a -c samusicplayer` → 0 for all three) — VERIFIED.
* It is distinct from music **control** (`/system/music`, ch 100, `goproviders/samusic/SAMusicProviderImpl`,
  media-session remote control — out of scope here).
* INFERRED: a legacy "music player" service (older Gear plugins shipped a phone-library player provider) kept
  in the XML but stripped from this build; on Samsung phones a watch connection to it cannot be served.
  The watch3 evidently works without it. **Recommendation: do not implement; do not advertise it** (or
  advertise and reject connections). Protocol: UNKNOWN (no code).
* The watch side (checked 2026-12-15, by searching each firmware image for the profile name):
  * Galaxy Watch3 R850XXU1DWK2 (Tizen 5.5): the name occurs nowhere. Its music app declares only
    `/system/music` and `/system/musictransfer` — VERIFIED.
  * Gear S3 R760XXU2FTD4 (Tizen 4.0): only as the name of a local database file
    (`samsungmusic.db`); no program declares or opens the service — VERIFIED.
  * Gear S R750XXU1ANJ4 (2014, Tizen 2.2): the media controller (`media-controller-service`,
    w-music-player 0.1.57, decompiled) has two modes. Mode 1 is `/system/music`, channel 100,
    "Media controller", the remote control we implement. Mode 0 is `/system/samsungmusic`,
    channel 1000, "Music", and at start it clears a local copy of a music library (songs,
    playlists and their tracks, artists, albums, folders, the now-playing list) in
    `.w_media.db`. Its only caller always starts mode 1, so mode 0 never runs even there —
    VERIFIED.
  * Gear S2 R720XXU2AOJ3 (2015, Tizen 2.3.1): the same two modes in `music-control-service`
    (w-music-player 0.1.61, decompiled), and again the only caller starts mode 1. The library
    tables are gone from this build; only the profile name and its channel are left — VERIFIED.
* INFERRED from the Gear S code: a planned feature for browsing the phone's music library on the
  watch, dropped before 2014 and left only as declarations and dead code. Its messages are
  unknown, because the code that would fill those tables never runs.

---------------------------------------------------------------------------------------------------
## Status

**Implemented:** `services/musictransfer/MusicTransferCodec.java` (tests `MusicTransferTests`),
routed by `WatchRouter`; files go over SAFT (`filetransfer/Saft.java`, `app/.../SaftHub`,
`MediaPush`; picked in the app or shared from another app, `ShareActivity`). Manual sends;
auto-sync mirrors one folder the user picks (`app/.../MusicSync`, main screen "Keep a folder on
the watch"): the setting is answered as on, `start-req` gets `start-rsp` with the folder's tracks
(`reason:"enable"`, `playlist:[]`, as Samsung's plugin without Samsung Music) and a change of folder
sends `setting-ind` plus `start-ind`; `send-req` is answered with those tracks over SAFT, then
`send-stop-ind` (`MediaPush.sendSynced`). The watch runs it only while it charges above 14 %
(`_request_auto_transfer`), matches tracks by file name (`ecore_file_file_get` of `filename`), and
deletes from its auto-sync folder what is no longer listed (A.3.3). Without a folder it is answered
as off (`settingInd(false)`, `startRspDisabled`). Auto-sync is not tried on a watch yet.

**On a real Watch3 it works** (FINDINGS §71). The watch's Music app answers the track's
`filetransfer-setup-req` with the hidden name it saves to (`".song.mp3"` for `"song.mp3"`); the
sender takes the answer for the file in progress whatever its name, as Samsung's does.
Over Wi-Fi Direct (A.3.4) it is not tried yet.

## Part C — History: our first code (deleted), right / wrong (music)

`docs/services/media/MEDIA.md`, `services/media/MediaTransfer.java`, `services/filetransfer/SaftCodec.java`:
* RIGHT: channel 1001 for musictransfer control; JSON `{"msgId":...}` envelope (`HmJsonCodec` matches
  plain `send()` of UTF-8 JSON); "control message then SAFT file transfer" overall shape.
* WRONG: the music msgIds in MEDIA.md (`music_auto_transfer_*`, `key_send_item_info`, `key_playlist_ids`,
  `manual_image_transfer`) are SharedPreferences keys / Intent extras, not wire messages. Real ids: table A.2.
* WRONG: metadata fields `title, uri, _id, data, _data` — real Track = `{size, filename, title, albumid}`.
* WRONG: `MediaTransfer.buildSend` emits SAFT SETUP/chunks/COMPLETE as payloads on the provider channel
  (1001). SAFT runs on its own service `/system/filetransfer` (ch 100/101) via `SAFileTransfer.send(peer, path)`;
  nothing SAFT-related goes on 1001. Also there is **no per-file control message**: one
  `manual-start-ind` (or watch `send-req`) covers the whole batch, then N sequential SAFT sends, then one
  `send-stop-ind`.
* WRONG/unused: `destPath` — the phone never specifies a destination; only the source path.
* SaftCodec has since been replaced by the SAFT engine (`filetransfer/Saft.java`, SAFT-WIRE.md).
