# Gallery: `/app/gallery/transfer` and `/app/gallery/receiver` (ch 4444)

Source: jadx decompile of `gearnplugin.apk`. Paths are relative to
`.../scratchpad/re/plugin-src/sources/com/samsung/accessory/goproviders/sagallery/` (written `sg/`)
unless stated. `TX` = `sg/service/SAGalleryTransferFTService.java`, `RX` = `sg/service/SAGalleryReceiverFTService.java`,
`IMPL` = `sg/datamodel/SAGalleryTransferServiceImpl.java`, `JM` = `sg/datamodel/SAGalleryJSONModel.java`.
Methods that jadx could not decompile were re-decompiled with `--show-bad-code` into
`scratchpad/jadx-ga/` (SAGalleryAutoSyncImages) and `scratchpad/jadx-gr/` (SAGalleryResizeUtil). Those
are cited as `GA:` and `GR:` line numbers.
Marks: **VERIFIED** means read in the code. **INFERRED** means it follows from the code but is not shown
directly. **UNKNOWN** means it cannot be determined from the phone side.

Service declarations (decoded `res/XpG.xml`; version floats decoded from the raw ints). VERIFIED:
```
/app/gallery/transfer  name=gallerytransfer_provider  role=provider  version=3.0 (0x40400000)
  impl=com.samsung.accessory.goproviders.sagallery.service.SAGalleryTransferFTService
  transports BT, WIFI ; serviceChannel id=4444 dataRate=high priority=low reliability=enable
/app/gallery/receiver  name=SAGalleryReceiverService  role=provider  version=2.1 (0x40066666)
  impl=com.samsung.accessory.goproviders.sagallery.service.SAGalleryReceiverFTService
  transports BT, WIFI ; serviceChannel id=4444 dataRate=high priority=low reliability=enable
```
The two profiles are **separate services and separate sockets** that happen to use the same channel number.
- `/app/gallery/transfer` sends phone photos to the watch.
- `/app/gallery/receiver` receives watch photos on the phone.

---------------------------------------------------------------------------------------------------
## 1. Framing (both services). VERIFIED

* There is one data channel, **4444**: `IMPL:16` `public static final int SACAMERA_CHANNEL_ID = 4444;`
* **Plain `SASocket.send()`** is used, with no `secureSend` and no header byte. The payload is the JSON text's bytes:
  - TX:1666 `SAGalleryTransferFTService.this.mSocket.send(SAGalleryTransferServiceImpl.SACAMERA_CHANNEL_ID, this.mData.getBytes());`
  - RX:590 `SAGalleryReceiverFTService.this.mSocket.send(SAGalleryTransferServiceImpl.SACAMERA_CHANNEL_ID, this.mData.getBytes());`
  - `grep secureSend sg/` finds nothing. Each write runs on a new `SocketThread` (TX:1642-1674, RX:577-598).
* Receive: `new String(bArr, "UTF-8")`, then `new JSONObject(str).getString("msgId")` (TX:1169, TX:1826-1827;
  RX:241, RX:447-448). The receive side ignores the channel id.
* Every message is a JSON object with `"msgId"`. Most messages also carry an integer **`"tID"`** (transaction id),
  which is omitted when it is -1:
  `IMPL:28-29` `if (this.mTransactionId != -1) { jSONObject.put("tID", this.mTransactionId);`
  Incoming messages read `tID` optionally (`try { getInt("tID") } catch`).
* The phone generates transaction ids from a 1..999 rolling counter in prefs (`sg/data/SAGallerySettings.java:314-324`,
  `TRANSACTION_ID_MAX = 999`).
* TX on the phone only processes incoming data when auto-sync is supported (it always is) or a manual send is in progress:
  TX:1168 `if (SAGalleryAppFeatures.isSupoortAutoSync() || ...mSendMode == 2)`.
  `isSupoortAutoSync()` always returns `true`.
* **Connection direction.** The registry says "watch connects to providers", but this is not the whole story:
  - VERIFIED: **TX opens the connection itself**. `send(null)` calls `findPeers(2,2)`, which calls
    `findPeerAgents()` (TX:833-837, TX:858-864). `onFindPeerAgentsResponse` then calls
    `requestServiceConnection(peer)` (TX:689-722).
  - TX does not override `onServiceConnectionRequested`. INFERRED: the SDK default accepts a watch-initiated connection.
  - RX **only accepts** connections. `onServiceConnectionRequested` calls `super` (RX:184-191), and RX never looks for peers.
  - So the Watch Bridge must be able to **open an SAP service connection to the watch's
    `/app/gallery/transfer` consumer** as well as accept one.
* RX keeps two sockets, one for BT (transport 2) and one for Wi-Fi (transport 1), and replies only on the BT socket
  (RX:156-174, RX:506, RX:548). TX uses Wi-Fi Direct only when the peer supports it (§2.4).

### SAFT calls (both services). VERIFIED
* Setup: `new SAft().initialize(ctx)`, then `new SAFileTransfer(this /*SAAgentV2*/, this /*EventListener*/)`.
  This happens in TX:920-925 (lazily, at the first file send) and in RX:195-199 (in `create()`).
* TX sends with `int id = mSAFileTransfer.send(mCurrentPeerAgent, localPath)` (TX:341).
  - The path is either the resized temp file or the original. The **basename of that path** is the only
    name the watch sees.
  - Files go one at a time. The next file is scheduled only from `onTransferCompleted(id, path, 0)`:
    **50 ms later on BT** (transport 2) and **3000 ms later on Wi-Fi** (TX:1308-1321).
  - The phone sends no destination path and no other metadata through SAFT.
* TX cancels with `mSAFileTransfer.cancel(id)` for every outstanding id. This happens on cancel, finish and
  low-memory (TX:941-957, TX:1072-1088, TX:2147-2163).
* TX `onTransferCompleted(id, path, err)` (TX:1269-1338):
  - `err==0` means success, then the next file.
  - `err==11` is `ERROR_SPACE_NOT_AVAILABLE` (watch full), which triggers low-memory handling.
  - `err==9` is `ERROR_PEER_AGENT_REJECTED`.
  - Any other code goes to `handleErrorProcess(4, err)`. Auto modes retry up to **5 times, 2000 ms apart**
    (TX:82 `AUTO_RETRY_DELAY_MILLIS_DEFAULT = 2000`, TX:1591-1597).
* TX `onTransferRequested` only logs (TX:1343): TX never receives files.
* RX `onTransferRequested(id, watchPath)` calls `receiveFile(id, basename(watchPath), true)` (RX:361-364).
  `receiveFile` calls `mSAFileTransfer.receive(id, ctx.getFilesDir()+"/"+basename)` (RX:431-434).
  - It calls `mSAFileTransfer.reject(id)` if the target directory cannot be created (RX:398-405).
  - There is never a size or type check, so RX accepts everything.
* RX `onTransferCompleted(id, path, 0)` copies the received file to the final folder, deletes the temporary file
  and runs a media scan (RX:307-342; see §3). On a failure it deletes the partial file and restores any
  file it had moved aside (RX:344-357).
* RX `onProgressChanged(id, pct)` only updates the notification (RX:297-304).

---------------------------------------------------------------------------------------------------
## 1b. Message catalogue

All ids are VERIFIED constants in `JM:7-31` and their field sets are VERIFIED in `IMPL`. Direction is
VERIFIED from the send and receive sites.

### `/app/gallery/transfer` (photos from phone to watch)
| msgId | dir | fields | site |
|---|---|---|---|
| `gallerytransfer-start-ind` | P→W | `tID`, `result:"enable"`, `reason:"enable"`, `list:[{size:long, filename:str}]`, `version:3` | TX:1677-1702 (phone-initiated auto-sync offer) |
| `gallerytransfer-start-req` | W→P | `tID` | TX:1830-1839 (watch says "start auto-sync", e.g. charging began) |
| `gallerytransfer-start-rsp` | P→W | same as start-ind; `result`=`reason`=`"enable"` or `"disable"` (no images); `tID` echoes the req | TX:1705-1719 |
| `gallerytransfer-send-req` | W→P | `tID`, `result`, `list:[{filename,size}]` (only when result≠"disable") | TX:1865-1899. These are the images the watch accepts. |
| `gallerytransfer-manual-start-ind` | P→W | `result:"success"`, `reason:"enable"/"disable"`, `list`, `version:3`; **no `tID`** (not set) | TX:1721-1729. Sent only for a manual send to peers with profile ≥ 3.0 (TX:892) |
| `gallerytransfer-manual-start-rsp` | W→P | `result`, `list:[{filename,size}]` = images the **watch already has**; a Watch3 also sends `sendDelay` (ms) and `version`, e.g. `{"result":"success","sendDelay":3000,"list":[],"version":3}` (FINDINGS §71). Samsung reads only `list` | TX:1901-1918 → replace/skip dialog |
| `gallerytransfer-send-start-ind` | P→W | `tID` | TX:1761-1772. Sent at the start of every `sendFilesToPeer` |
| `gallerytransfer-send-face-data` | P→W | `tID`, `filename`, `orientation`, `width`, `height`, `count` (**all strings**), `list:[{pos_left,pos_top,pos_right,pos_bottom}]` (ints) | IMPL:347-401, TX:1775-1793. Sent once **before each file** |
| `gallerytransfer-send-stop-ind` | P→W | `tID`, `reason:"cancel"` or `"complete"` | TX:1732-1740 |
| `gallerytransfer-end-ind` | P→W | `tID`, `count` (files sent) | auto mode, TX:1743-1759 |
| `gallerytransfer-manual-end-ind` | P→W | `tID`, `count` | manual mode, TX:1743-1759 |
| `gallerytransfer-end-rsp` / `gallerytransfer-manual-end-rsp` | W→P | (msgId only is checked) | TX:1920-1927 → close the socket after 2 s |
| `gallerytransfer-cancel-req` | W→P | `tID`, `reason` | TX:1841-1864. The phone acts on `reason` = `"charging-end"` (stops auto mode) and `"no-space"` (low memory). Reason strings come from `samusictransfer/service/message/CancelRequestMessage.java:16-20` (`cooldown`, `sending-error`, `user-cancel` also exist). |

* VERIFIED: a reply whose `tID` is set and differs from the current one is ignored (TX:1844, TX:1870).
* `filename` in every list is the phone's **absolute `_data` path** (`AutoSyncListMsg.JSONImage`, IMPL:316-325).
  The watch must echo the same strings. The phone maps them back through a MediaStore `_data` lookup
  (`SAGalleryLocalImageList.getPathtoLocalImageList`, TX:1880, TX:1911).
* INFERRED: the watch compares `filename` and `size` to decide what it already has.

### `/app/gallery/receiver` (photos from watch to phone)
| msgId | dir | fields | site |
|---|---|---|---|
| `sacamera-transfer-cnt` | W→P | `tID`, `transfer_count:int` | RX:451-467 (starts a notification) |
| `sacamera-transfer-cnt-ack` | P→W | `tID` | RX:546-559 |
| `sacamera-transfer-done` | W→P | `transfer_done_reason:int` (**required**), `tID` | RX:468-480. `1` means success; anything else ends with the "failed/cancel" notification |
| `sacamera-start-req` | W→P | — | RX:481-484 → phone opens its "send pictures to watch" screen (`SAGalleryTransferSendActivity`, extra `ShowOnDevice=true`, RX:638-643) |
| `gallerytransfer-cmd-req` | W→P | `tID`, `key` | RX:485-522. `key="open-dialog-send-media"` → phone wakes and opens `TransferMainActivity` |
| `gallerytransfer-cmd-res` | P→W | `tID`, `key` (echo) | RX:506-514. Sent for any `key` |
| `gallerytransfer-gear-manual-start-ind` | W→P | `list:[{filename,size}]` (+`result` required by the parser) | RX:523-540. The watch offers files before sending them |
| `gallerytransfer-gear-manual-start-rsp` | P→W | `result:"success"`, `reason:"enable"/"disable"`, `list` = entries the phone already has, `version:3`; no `tID` | RX:561-575 |

VERIFIED parser detail: `AutoSyncListMsg.fromJSON` does `getString("result")`, then returns early if it is
`"disable"`, otherwise reads `getJSONArray("list")` (IMPL:289-301). So `result` is mandatory in every
list message, and `list` is mandatory unless `result=="disable"`.

---------------------------------------------------------------------------------------------------
## 2. Flows

### 2.1 Manual send, phone → watch (the user picks photos). VERIFIED
1. **Trigger.** There are three ways in:
   - The phone UI picker: `SAGalleryTransferSendActivity` opens Samsung Gallery multi-pick, or
     `ACTION_PICK image/*` with `ALLOW_MULTIPLE`, preferring Google Photos (`SAGalleryTransferSendActivity.java:400-435`).
   - The share sheet: `SAGAlleryShareActivity` handles `SEND`/`SEND_MULTIPLE` (`SAGAlleryShareActivity.java:46`).
   - A watch request: `sacamera-start-req` or `gallerytransfer-cmd-req` arrives on RX and opens that UI.
2. `checkSendList` resolves the picked URIs to `{path=_data, size, id, modifyDate}` (TX:1952-2041), then calls `performManualSend` with `sendMode=2` (TX:771-787).
3. `send(peer)`: if there is no peer yet, find one and connect (§1). Optionally Wi-Fi Direct (§2.4). Then `sendFilesToPeer`:
   - It always writes `gallerytransfer-send-start-ind` first, with a new tID for manual sends (TX:868-870, TX:1763-1765).
   - Peer profile ≥ 3.0: it writes `gallerytransfer-manual-start-ind` with the full list and waits for
     `gallerytransfer-manual-start-rsp` (TX:892-893).
   - Peer profile < 3.0: it goes straight to sending.
4. On `manual-start-rsp`, each listed duplicate triggers a "replace / skip, apply to all" dialog. Images the user
   skips are removed (TX:2081-2110), then `sendFilesToPeerByOne`.
5. Per file (TX:287-352):
   - Resize if needed (§2.3). If no resize, `checkSameName` renames on a name clash within the batch.
   - Write `gallerytransfer-send-face-data` (the `filename` is the resized temp path if resized, else the original path; TX:330-339).
   - Then `SAFileTransfer.send(peer, path)`.
6. Finish (`finishTransfer`, TX:2147-2182):
   - Cancel leftovers, then write `gallerytransfer-send-stop-ind {reason:"complete"}`.
   - Write `gallerytransfer-manual-end-ind {count}` if anything was sent.
   - The watch replies `...-end-rsp`, and the phone closes the socket after 2 s (TX:1543-1556).
7. User cancel (TX:941-983): `cancel(id)` for each outstanding id, then `send-stop-ind {reason:"cancel"}`, then `...-end-ind`.

### 2.2 Auto-sync, phone → watch ("sync albums to watch"). VERIFIED
* **Settings** live in prefs `SAGalleryTransferPreference`:
  - `"AutoSync OnOff"`, `"Enabled Album Set"` (a set of `"<x>:<bucket_id>"` strings).
  - `"Image limit number"`: one of 20/50/100/**200 (default)** (`SAGallerySettings.java:18-25, 340-346`;
    `SAGalleryImageLimitActivity.java:34-37`).
  - `"Last Sync Time"` is written after each auto file (TX:1279-1282) but is **not** used as a query filter. INFERRED from GA.
* **Which photos** (GA:62-206):
  - The newest `limit` images whose `bucket_id` is among the enabled albums, `ORDER BY date_modified DESC LIMIT n`.
  - The columns are `_data, title, _size, _id, date_modified`. Only `_size>0` rows count.
  - On Samsung, a pseudo "Favorites" album (`is_favorite=1`) comes first.
  - With no enabled album the result is `null` (no sync).
  - On non-Samsung API>28 the code uses the `android:query-arg-sql-*` Bundle query (GA:187-192).
  - The album list for the UI includes the Camera, Screenshots, Download and "Pictures/Gear" buckets
    (`SAGalleryAppFeatures.java:101-113`).
* **Triggers:**
  - (a) The user toggles auto-sync, changes the limit or changes the albums. `SAGalleryAppFeatures.startAutoSync`
    → `ACTION_START_IMAGE_AUTO_SYNC` → `performAutoTransfer(1)` → `gallerytransfer-start-ind` (TX:249-265, TX:1796-1810).
    It runs only if BT is connected, auto is on and ultra power saving is off (`SAGalleryAppFeatures.java:178-190`).
  - (b) **The watch sends `gallerytransfer-start-req`**. INFERRED: the watch does this when charging starts,
    given the "Gear Charging Start - Check AutoSync" log at TX:1837. The phone replies `gallerytransfer-start-rsp`
    with the full candidate list after 1 s (TX:1838, TX:1705-1719).
* The watch answers with `gallerytransfer-send-req` listing the images it **wants** (INFERRED: candidates it does not
  already have and that fit). The phone then:
  - Maps each one to a local image, caps the list at `limit` and sorts it **oldest first** (`DateComparator`, TX:1939-1950).
  - Sets `sendMode=4` and sends as in §2.1 step 5 (TX:1874-1890).
  - If the list is empty and `result=="success"`, it shows "already saved" and closes (TX:1891-1898).
* Stop: the watch sends `gallerytransfer-cancel-req {reason:"charging-end"}` (stop auto) or `{reason:"no-space"}`
  (TX:1841-1864). From the phone, `ACTION_STOP_IMAGE_AUTO_SYNC` sends `send-stop-ind {cancel}` + `end-ind`
  (TX:401-418).
* Auto mode retries up to 5 times on errors if still BT-connected and auto is on (TX:380-398, TX:1591-1597).
* **Deletion sync:** there is none. No message removes images from the watch or from the phone (VERIFIED: no
  delete-type msgId in `JM`). INFERRED: watch-side eviction of old synced photos, if any, is up to the watch. UNKNOWN.

### 2.3 Resize / format / limits, phone → watch. VERIFIED (GR = re-decompiled `SAGalleryResizeUtil.resizeImage`)
* Resizing is always on (`isSupoorResize()` returns `true`).
* **GIFs are never resized** (GR:66).
* Extensions jpg/jpeg/png/heic are kept. **Any other extension is renamed `.png`** (GR:70-71).
* Normal image: if both sides are ≤ 730 px, it is sent as-is. Otherwise power-of-two subsampling, then scaling so the
  **long side = 720 px** (GR:105-129).
* "Panorama" (one side > 2× the other): the short side is scaled to **360 px** if it is > 370 (GR:82-103).
* Encoding:
  - PNG stays PNG q100. Everything else is **JPEG q100**, including `.heic`. That is a Samsung bug: JPEG bytes under a `.heic` name (GR:157-161).
  - EXIF DateTime, Orientation and GPS are copied for non-PNG files (GR:164-166; `SAGalleryResizeUtil.java:78-114`).
* Temp name: `<filesDir>/sagallery_resize_image_tmp/<base>_<originalSizeBytes>.<ext>` (GR:75; `nameAssociater = "_"`).
  **The watch therefore receives `IMG_x_<size>.jpg` for resized images.** Same-name clashes within a batch get
  `_1`, `_2`, … (`SAGallerySameNameCheckUtil.java:28-44`).
* Count limit: auto = `Image limit number` (≤200). Manual has no count limit in TX.
* Face data (`gallerytransfer-send-face-data`) comes from Samsung-only providers: `content://media/external/faces`,
  `com.sec.face.provider.FaceProvider`, `com.samsung.cmh` (`sg/data/SAGalleryFaceData.java:13-15`).
  INFERRED: on a non-Samsung phone, `getFaceRect` gives null. The message is still sent with
  `orientation/width/height:""`, `count:"0"`, `list:[]` (TX:1777-1786).

### 2.4 Wi-Fi Direct (both directions). VERIFIED, optional
* The heading said "TX only": that was the phone's sender. The watch uses Wi-Fi Direct for
  "Copy to phone" too, for 200 KiB or more (§2.5, FINDINGS §74). The protocol is in
  [docs/re/WIFI-DIRECT.md](../../re/WIFI-DIRECT.md).
* `isWiFiSupport(peer)`: peer profile version > 2.0 (TX:567-578). The phone then asks HostManager
  `IUHostManager.connectWifiDirect(btAddress, listener)` (TX:1489-1510).
* On success it calls `findPeers(1,1)` and sends over the Wi-Fi peer. On failure it falls back to BT (TX:1430-1470).
* VERIFIED that the BT path stands on its own (`mServiceCommandHandler` what=2). Watch Bridge sends
  over BT unless its Wi-Fi Direct setting (off by default) is on and a Wi-Fi Direct link is up,
  which it starts for a batch of 2 MB or more (docs/re/WIFI-DIRECT.md §9). Sending photos to the
  watch over Wi-Fi Direct is not tried yet.

### 2.5 Watch → phone (watch pictures saved on the phone). VERIFIED
1. The watch connects to `/app/gallery/receiver`.
   - Optional pre-check: the watch sends `gallerytransfer-gear-manual-start-ind`. The phone answers with the subset that
     already exists in the target folder with the **same byte size** (RX:523-540).
2. The watch sends `sacamera-transfer-cnt {transfer_count}`. The phone replies `sacamera-transfer-cnt-ack` and shows a progress notification.
3. For each file, the watch starts a SAFT push. The phone calls `receive(id, filesDir/<basename>)`, then on completion
   copies the file to the final folder and media-scans it (§3).
4. The watch sends `sacamera-transfer-done {transfer_done_reason}` (1 = OK).
* INFERRED from the `sacamera-*` naming: this path carries pictures from the watch: its camera (on older Gears), images
  saved on the watch, and screenshots via "send to phone".
* **On the Watch3** (answered 2026-12-14 from the firmware R850XXU1DWK2, `com.samsung.w-gallery`):
  the Gallery's action is **"Copy to phone"** (`WDS_GALLERY_OPT_COPY_TO_PHONE`). It is in the photo
  grid's more-options menu (with Delete), and as the send button after a long press on a picture
  (selection mode, several pictures at once); the toast then says "Image(s) copied to phone".
  VERIFIED in `w-gallery`: the option is on by default and hidden only when
  `db/wms/host_status/vendor` is `"LO"` (an iPhone host) or the watch is in standalone mode
  (`db/setup_wizard/standalone`); any other vendor, ours included, shows it. Pressing it needs the
  host connected over Bluetooth (not remote): otherwise the watch first shows its connect popup.
  In retail mode (`db/retailmode/enabled`) it only shows the toast. INFERRED: the exact gesture to
  open the grid's menu (the Tizen more-options handle on the screen edge).
  `w-gallery-consumer` then sends `gallerytransfer-gear-manual-start-ind` (`result:"success"`,
  `sendDelay:3000`, `list`), reads only `list` (filename, size; at most 200) from the phone's
  `gallerytransfer-gear-manual-start-rsp` (`result`, `reason` and `version` are ignored), asks to
  replace same-name pictures if the list is not empty (INFERRED from the
  `REPLACE_PD_IMAGE_WITH_THE_SAME_NAME_ON_YOUR_PHONE_Q` popup and `SendConfirmedDuplicate`), then `sacamera-transfer-cnt`, waits for
  `sacamera-transfer-cnt-ack`, sends the files over SAFT and ends with `sacamera-transfer-done`.
  VERIFIED on the Watch3 (2026-12-14): with the watch's Wi-Fi on, it first asks the phone for
  Wi-Fi Direct (feature exchange `6/17/1`) and sends over Bluetooth only once that fails;
  unanswered, the watch waited 60 s (FINDINGS §74). With its Wi-Fi Direct setting off (the
  default) Watch Bridge answers `6/17/3` (error), so the watch uses Bluetooth at once (one 359 KB
  picture took about 3 s); with it on, Watch Bridge sets up Wi-Fi Direct and the picture comes
  over it (sent in 0.8 to 1.3 s once the link is up, about 10 s from the tap; docs/re/WIFI-DIRECT.md §9).
  Pictures are saved to Pictures/Watch, and the notice opens the picture.
  The consumer also handles `sacamera-version` and `sacamera-terminate-indication` from the phone
  (neither needed). The "Add images from your phone" button on the empty Gallery sends
  `gallerytransfer-cmd-req {key:"open-dialog-send-media"}`.
* `.zip` files on API≥30 go to `getExternalFilesDir(null)` instead of Pictures (RX:390-392). INFERRED from
  the firmware: the zip is the watch's test-mode log dump, which `w-gallery-consumer` also sends
  through this service (`com.samsung.testmode`, "send Log Dump"); not a user path.

---------------------------------------------------------------------------------------------------
## 3. Phone storage and the Android 17 equivalent

| What | Samsung code (VERIFIED) | Watch Bridge on Android 17 |
|---|---|---|
| Reading photos for auto-sync | `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` (Samsung: `content://secmedia/images/media`), select `bucket_id IN enabled`, `date_modified DESC LIMIT n` (GA:84-206) | Same query on `MediaStore.Images.Media.getContentUri(VOLUME_EXTERNAL)` with `QUERY_ARG_SQL_SELECTION` / `QUERY_ARG_SORT_COLUMNS` + `QUERY_ARG_LIMIT`. Needs **`READ_MEDIA_IMAGES`**, or the partial-access `READ_MEDIA_VISUAL_USER_SELECTED` (then only the user-selected subset is visible). |
| Manual pick | Samsung Gallery multi-pick / `ACTION_PICK` | **Photo Picker** (`PickMultipleVisualMedia`), which needs no permission. Copy each URI to app cache (`openInputStream`) before SAFT, because SAFT takes a file path. |
| Share sheet | `SAGAlleryShareActivity` (`SEND`/`SEND_MULTIPLE`) | `ShareActivity` ("Send to watch", images and audio). The sharing app's read grant ends with the activity, so it grants read access to our own package before `MediaPush` copies the files in the background. |
| Path identity in lists | the absolute `_data` path (`filename`) | `_data` is still readable (read-only) on 17 for images we can see. Send `_data` for MediaStore items. For Photo Picker items (no `_data`), send a **stable synthetic absolute path** (e.g. `/storage/emulated/0/DCIM/Camera/<DISPLAY_NAME>`) and keep our own map from that string to the URI. INFERRED: the watch treats `filename` as an opaque key plus a basename. |
| Resized temp files | `getFilesDir()/sagallery_resize_image_tmp/` | Same (app-private), deleted after `onTransferCompleted`. |
| Received watch photos | `/sdcard/Pictures/Watch/<name>` (`PICTURES_WATCH_DIR`; `Pictures/Gear` only for Gear-era devices; `isWatchStringDevice` is true for Watch3) via `FileUtils.copyFile` + `MediaScannerConnection.scanFile` (RX:43-44, RX:319-340, `SAGalleryAppFeatures.java:359-368`) | `MediaStore.Images.Media` **insert** with `RELATIVE_PATH="Pictures/Watch"`, `DISPLAY_NAME=<basename>`, `MIME_TYPE`, `IS_PENDING=1` → `openOutputStream` → copy from SAFT temp → `IS_PENDING=0`. No permission is needed to create our own media. To detect "already exists" (gear-manual-start-rsp) or to overwrite, query our own rows by `RELATIVE_PATH` + `DISPLAY_NAME` + `SIZE`. |
| Duplicate naming on receive | Watch3: an existing file is **replaced** (moved aside to `.../sagallery_receive_image_tmp/` and restored on failure). Old Gear: `name(0).ext`, `name(1).ext`… (RX:408-427) | Replace = update/delete our own row before inserting. Files we did not create would need `createWriteRequest`, so just insert with a unique name instead. |
| SAFT receive target | `getFilesDir()/<basename>` (RX:431) | App-private too: `getCacheDir()/gallery/<basename>` (`MediaSaver`), then moved into MediaStore. |

---------------------------------------------------------------------------------------------------
## 4. Minimum useful set

**Watch → phone (/app/gallery/receiver).** This gives the biggest value for the least work:
1. Accept the service connection on `/app/gallery/receiver` (ch 4444).
2. On `sacamera-transfer-cnt`, reply `{"msgId":"sacamera-transfer-cnt-ack","tID":<echo>}`.
3. On each SAFT `onTransferRequested(id, path)`, call `receive(id, appFiles/<basename(path)>)`. On completion, insert
   into MediaStore `Pictures/Watch`.
4. Accept `sacamera-transfer-done` (log only).
5. On `gallerytransfer-gear-manual-start-ind`, reply `gallerytransfer-gear-manual-start-rsp` with
   `result:"success", reason:"disable", list:[], version:3`, meaning "nothing duplicated".
6. On `gallerytransfer-cmd-req`, reply `gallerytransfer-cmd-res` with the same `key` and `tID`.
   `sacamera-start-req` can be ignored or open our picker.

**Phone → watch, manual (/app/gallery/transfer):**
1. Open the service connection to the watch peer, or reuse the one the watch opened.
2. Send `gallerytransfer-send-start-ind {tID}`.
3. If the peer is ≥3.0, send `gallerytransfer-manual-start-ind` with the list and wait for `...-manual-start-rsp`
   (just drop the duplicates).
4. For each file: resize to 720 (JPEG, keep EXIF), send `gallerytransfer-send-face-data` with empty face info, then
   `SAFileTransfer.send(peer, path)` and wait for the completion callback.
5. Then `gallerytransfer-send-stop-ind {reason:"complete"}` + `gallerytransfer-manual-end-ind {count}`, wait for
   `...-manual-end-rsp`, and close.

**Auto-sync** (optional, second step): implement `gallerytransfer-start-req` → `start-rsp` with the newest N photos of
the chosen albums → `send-req` → send. Also honour `cancel-req`.

---------------------------------------------------------------------------------------------------
## 5. Samsung dependencies and unknowns
* **No Samsung server or account is involved** in either gallery service. VERIFIED: there are no network calls in `sg/service`.
* Samsung-only local dependencies, all optional:
  - `content://secmedia/images/media` and the `is_favorite` column (Favorites album).
  - Face providers `com.sec.face` / `com.samsung.cmh` (face rectangles).
  - HostManager `IUHostManager.connectWifiDirect` (Wi-Fi Direct).
  - `ICHostManager.getConnectedType` and the uhm `Device` content provider for "is BT connected" (`SAGalleryAppFeatures.java:140-169`).
  - Samsung Gallery multi-pick.
  We replace or skip all of them.
* UNKNOWN:
  - Exactly what the watch checks in `gallerytransfer-send-face-data` (whether empty strings are acceptable; INFERRED yes, since non-Samsung phones produce them).
  - The watch's selection rule behind `gallerytransfer-send-req`.
  - Whether the watch needs `version:3` or the `_<size>` filename suffix.
  - ~~What triggers `sacamera-*` on Watch3~~: "Copy to phone" in the watch's Gallery (§2.5; firmware, 2026-12-14).
  - ~~What the watch sends as `.zip`~~: INFERRED test-mode log dumps (§2.5).
  - Whether the watch sends `gallerytransfer-start-req` only on charging. INFERRED yes from the
    firmware strings (`w-gallery-consumer`: "AutoSync : Gear is charging", "battery is low,cannot auto
    transfer"); not decompiled, and it doesn't matter while we don't answer auto-sync.
  - Exact SAFT byte framing: SAFT-WIRE.md (implemented in `filetransfer/Saft.java`).

---------------------------------------------------------------------------------------------------
## 6. Status

**Implemented:** `services/gallery/GalleryCodec.java` (tests `GalleryTests`), routed by
`WatchRouter` for both services; sends from the phone are manual (Photo Picker or the share sheet, `MediaPush`), and
the watch's auto-sync start request gets no answer, as from Samsung with auto-sync off. Pictures and
videos from the watch arrive over SAFT into the app's cache (`getCacheDir()/gallery/`) and are
saved by `MediaSaver` to `Pictures/Watch` (videos to `Movies/Watch`), replacing our previous copy
of the same name, as Samsung does. Both directions go over Bluetooth, or over Wi-Fi Direct when
that setting is on and the link is up (§2.4, §2.5).

## 6a. On a real Watch3

Sending works (FINDINGS §71). The watch's Gallery saves the incoming file hidden as `.<name>` in
the watch's `media/Images` folder, and its `filetransfer-setup-rsp` carries that name
(`".42.jpg"` for `"42.jpg"`). The sender must take the answer for the file in progress whatever
its name, as Samsung's does; our sender used to match by name and timed out.

Pictures from the watch ("Copy to phone", §2.5) work too, saved to Pictures/Watch (FINDINGS §74).

## 7. History: our first code (`services/media/MediaTransfer.java` and `services/filetransfer/SaftCodec.java`, deleted; `MEDIA.md`, superseded)
* RIGHT: channel 4444 for gallery, and plain UTF-8 JSON with `"msgId"` (no header byte; now built by `GalleryCodec`).
* WRONG in MEDIA.md: the gallery msgIds `sending_images_list`, `sendinglist`, `max_image_limit` do not exist on the wire.
  The real set is the 21 ids in §1b, plus the `tID` field.
  The metadata fields `filename, _data, count, list` are only partly right:
  - `filename` (= the `_data` path), `size`, `list` and `count` are real.
  - `_data` is never a JSON key.
* WRONG in MediaTransfer.buildSend:
  - It sends one combined "control message + SAFT setup + chunks + complete" on the provider channel. In reality
    the gallery JSON goes on ch 4444 of the gallery socket, and the file goes through the **separate SAFT service**
    (`/system/filetransfer`, its own channels), started by `SAFileTransfer.send(peer, path)`.
  - The gallery code never sends a destination path. The watch chooses where to store the file. So a `dest` in
    SETUP_REQ comes from the SAFT layer itself (UNKNOWN to this layer), not from gallery.
  - The JSON message that precedes each file is `gallerytransfer-send-face-data`, not a generic metadata message.
  - Files must be serialised one per `onTransferCompleted`.
* SaftCodec: since replaced by the SAFT engine (`filetransfer/Saft.java`). Gallery only needs `send(peer, path) → id`,
  `receive(id, path)`, `reject(id)`, `cancel(id)` and the callbacks `onTransferRequested(id, path)`,
  `onProgressChanged(id, pct)`, `onTransferCompleted(id, path, err)` with err codes 0 / 9 (peer rejected) /
  11 (no space).
