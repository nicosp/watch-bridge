# SAFT wire protocol (`/system/filetransfer`): what Samsung's code actually does

Source: the Samsung Accessory Service APK (`com.samsung.accessory.apk`), decompiled with jadx.
Paths below are relative to `scratchpad/re/accessory-src/sources/`, abbreviated like this:

- `ST/` = `com/samsung/accessory/safiletransfer/`
- `SDK/` = `com/samsung/android/sdk/accessoryfiletransfer/`
- `SAFTManager(re)` = the `--show-bad-code` re-decompile at `scratchpad/re/saft-mgr/sources/com/samsung/accessory/safiletransfer/core/SAFTManager.java`
- `SDKMgr(re)` = `scratchpad/re/saft-sdk/sources/com/samsung/android/sdk/accessoryfiletransfer/SAFileTransferManager.java`
- `plugin:` = `scratchpad/re/plugin-src/sources/`

Status tags: **VERIFIED** means read directly in the code. **INFERRED** means deduced from the code but not seen
working end to end. **UNKNOWN** means not determinable from the phone side.

Scope: payloads handed to `SASocket.send*()` or received in `onReceive(channel, bytes)`. The SAP
transport, encryption, fragmentation and compression sit below this layer.

---

## 0. Implementation, and what an early codec got wrong

**Implemented** per this spec: `services/filetransfer/Saft.java` (the engine: control messages,
chunked data, both directions), `app/.../SaftHub.java` (the service connection, channels 100 and
101), tested by `SaftEngineTests` and the simulated watch (both directions, terminate). Music,
gallery and voice memos use it (MUSIC-TRANSFER.md, GALLERY.md, VOICEMEMO.md).

The engine takes the sender settings per link, as Samsung picks them per transport (§2.3, §3.3):
`Saft.Settings.BLUETOOTH` (32767-byte chunks every 180 ms, 10 s for the setup and completion
answers) and `Saft.Settings.WIFI` (61608 bytes every 20 ms, 30 s). `SaftHub` keeps one pair of
engines (sender and receiver) per link to the watch (`BluetoothLink`, and `WifiDirectLink` when
Wi-Fi Direct is on, docs/re/WIFI-DIRECT.md) and sends on the preferred link, Wi-Fi Direct when it is up.

The first codec (`SaftCodec`, `MediaTransfer`, since deleted) used Samsung's internal
names, which differ from what goes on air. Its mistakes, kept because they show which of Samsung's
names are internal:

| Early claim (SaftCodec / MediaTransfer / MEDIA.md) | Reality | Status |
|---|---|---|
| The control plane is `{"OpCode":<int>,"Parameters":{...}}` with OpCodes 500..509 | **Wrong.** The `FTJson` OpCode/Parameters envelope is only the **app → Accessory Service binder IPC** (`ISAFTManager.sendCommand(String)`), and its OpCodes there are **1..6**, not 500..509. The on-air control messages are flat JSON objects keyed by a **string `msgId`**, e.g. `"filetransfer-setup-req"`. | VERIFIED |
| OpCodes 500..509 (`MSG_FT_SETUP_REQ=500` …) are wire values | **Wrong.** They are Android `Handler` `Message.what` codes inside the Accessory Service process (`FTProviderImpl.EventHandler.handleMessage` switches on `message.what`). They never go on air. | VERIFIED |
| Param keys `FileName, FileSize, SourcePath, DestinationPath, FileURI, PeerId, AccessoryId` | These are the **IPC** keys (`SendFileRequestV2`). The on-air keys are `msgId, transId, fileName, filePath, fileSize, peerId, containerId, accId` (+ optional `fileLastModified`, `fileAuthor`). No `id`, `accepted`, `progress` (as an IPC key), `errorCode` or `errorMsg` exist on air. Acceptance is `result:0` and the error code is `reason`. | VERIFIED |
| `setupRequest(...)` carries a destination path | **Wrong.** `SetupRequest.toJson()` does not serialize `destinationFilePath`. The receiver chooses where to store the file. | VERIFIED |
| `setupResponse(id, accepted)` | Wrong shape. The real one is `{"msgId":"filetransfer-setup-rsp","result":0\|1,"reason":int,"fileName":str}`. There is no id. Samsung's sender takes a setup answer for the file in progress without checking `fileName` (a Watch3's Gallery and Music answer with a hidden `.<name>`, FINDINGS §71); cancel answers are checked by name. | VERIFIED |
| `cancel(id)` | Wrong shape. The real one is `{"msgId":"filetransfer-cancel-req","reason":int,"fileName":str}`. | VERIFIED |
| Data frame = `[0x01][chunk bytes]` | **Right.** Max payload is 32767 bytes on BT/mobile and 61608 bytes on Wi-Fi, so the frame is at most 32768 or 61609 bytes. | VERIFIED |
| Chunk size depends on the transport | Right (see §2.3). | VERIFIED |
| MediaTransfer: the SAFT payloads go on the app's own service channel (1001/4444/2738), interleaved with app messages | **Wrong.** SAFT runs over a **separate SAP service connection** for `/system/filetransfer`, on channels **100** (control) and **101** (data). The app channel only carries app-level negotiation. | VERIFIED |
| MediaTransfer: the sender emits `COMPLETE_REQ` after the last chunk | **Wrong direction.** The **receiver** sends `filetransfer-complete-req` once it has received `fileSize` bytes. The sender answers with `filetransfer-complete-rsp`. | VERIFIED |
| MediaTransfer: build the whole list and send it | **Wrong sequencing.** The sender must wait for `setup-rsp` with `result:0` before sending any data. On Samsung's side the receiver drops data that arrives before it has accepted (`mBinaryDataReceiver == null` → "Ignoring data"). | VERIFIED |
| `reassemble()` / `dataChunkPayload()` strip the 0x01 byte | Right. | VERIFIED |
| `MSG_FT_APP_*` 401..406 described as "app<->framework (AIDL side)" | Partly right. They are internal Handler codes, not AIDL opcodes. The AIDL opcodes are 1..6 (`ST/core/SAFTNative.java:55,74,89,98,122,138`). | VERIFIED |

The current engine follows §2 for the control plane and keeps the `0x01` data framing.

---

## 1. Transfer setup

### 1.1 Roles: sender = SAP provider and initiator; receiver = SAP consumer and acceptor

- The phone registers **both** roles for `/system/filetransfer`: `SAFTConsumer` → `FTConsumerImpl` and
  `SAFTProvider` → `FTProviderImpl`, both at version `"2"`. Each has channel 100 (`priority="high"`,
  `reliability="enable"`) and channel 101 (`class="filetransfer"`, `priority="low"`, `reliability="enable"`)
  (`accessory-src/resources/res/xml/accessoryservices.xml:4-53`). **VERIFIED**
- The **provider is the sender**:
  - it builds a `CommandManager` with `FileTransferServiceRole.SENDER` (`ST/FTProviderImpl.java:391`);
  - it **initiates** the SAP service connection: `super.requestPeerAgents()` (`:417`), then `requestServiceConnection(sAPeerAgent)` (`:455`);
  - it picks the peer whose accessory id matches: `if (sAPeerAgent.getAccessoryId() == this.mCurrentServingAccId)` (`:585`).

  **VERIFIED**
- The **consumer is the receiver**. It uses `FileTransferServiceRole.RECEIVER` (`ST/FTConsumerImpl.java:458`), never
  calls `requestPeerAgents` or `requestServiceConnection` (grep: none), and only handles
  `onServiceConnectionResponse` (`:582`). **VERIFIED**
- Direction mapping:
  - **Phone → watch:** the phone's SAFT provider connects to the watch's `/system/filetransfer` consumer. VERIFIED on the phone side; that the watch side is a consumer is INFERRED.
  - **Watch → phone:** the watch's SAFT provider connects to our `/system/filetransfer` consumer, and we accept. **INFERRED.** It is the mirror image, and it is the only path into `FTConsumerImpl`, because the consumer never initiates.
- So Watch Bridge must advertise **both** roles for `/system/filetransfer` (ch 100 and 101).

### 1.2 The app-level service negotiates first; SAFT carries only the bytes

- A sending app calls `SAFileTransfer.send(SAPeerAgent, path)`. The `SAPeerAgent` is the **peer agent of the
  app's own service connection**. Example: music transfer calls `mFileTransferWrapper.send(sAPeerAgent, peek.mFileName)`
  (`plugin:com/samsung/accessory/goproviders/samusictransfer/service/FileTransferManager.java:331`), after
  looking up a BT or Wi-Fi peer agent (`:294-317`). Start, stop and cancel are signalled on the app channel:
  `mMessageManager.send(new SendStopMessage("complete", ...))` (`:222`) and `new CancelRequestMessage(...)` (`:261,366`). **VERIFIED**
- A receiving app (voice recorder, watch → phone) does its own negotiation on channel `VOICEMEMO_CHANNEL_ID`,
  for example `TransferOkReqMsg` and `TransferNowReqMsg`
  (`plugin:com/samsung/accessory/goproviders/savoicerecorder/SAVoiceRecorderProviderImpl.java:298,828`).
  It then gets `onTransferRequested(int transId, String filePath)` and picks the destination itself:
  `String str5 = str4 + '/' + substring;` … `receiveFile(i, str2, true)` (`:1049-1100`). **VERIFIED**
- The SDK fills the IPC request from the peer agent, and the Accessory Service copies it into the on-air setup request:
  - `SDKMgr(re):343-349`: `String peerId = sAPeerAgent.getPeerId(); long accessoryId = sAPeerAgent.getAccessoryId(); long length = file.length(); String name = file.getName(); … new FTJson(4, new SendFileRequestV2(str3, "", peerId, str5, accessoryId, length, name, str2, packageName, str))`. Here `str5` is the app's **own local agent id**, read from prefs (`:334`), and the destination is `""`. **VERIFIED**
  - `ST/core/SAFTManager.java:795`: `new SetupRequest(id, name, source, dest, size, agent.getAccessoryId(), agent.getLocalAgentId(), agent.getPeerAgentId())`, which maps to the constructor fields `(transactionId, fileName, sourceFilePath, destinationFilePath, fileSize, accessoryId, containerId, peerId)` (`ST/datamodel/SetupRequest.java:138-148`). **VERIFIED**
- **Routing on the receiver:** the wire `peerId` is the **receiver-side local agent id** of the target app
  service, and the wire `containerId` is the **sender's own** agent id.
  - `ST/FTConsumerImpl.java:418`: `getAgentPackagename(setupRequest.getPeerId())`. If that returns null, it rejects with reason 3 (`:421-423`).
  - The SDK resolves the agent class with `getSharedPreferences(...).getString(intent.getStringExtra("peerId"), null)` (`SDK/SAFileTransfer.java:461`).

  **VERIFIED**
- **Consequence for Watch Bridge:**
  - **Watch → phone:** `peerId` will be the agent id that *we* gave the watch for the app service (for example our `/system/voicememo` agent). We route on it. INFERRED.
  - **Phone → watch:** `peerId` must be the watch's agent id for its app service (the `SAPeerAgent` from that service's connection), and `containerId` our own agent id for that app service. **INFERRED**; how Tizen routes is UNKNOWN.

### 1.3 Identifiers and metadata

- **transId:** a signed 32-bit int.
  - The Accessory Service uses `rng.nextInt()` (`ST/core/SAFTManager.java:375-381`), unless the source path ends in `_tx<N>`, in which case it uses N (`SAFTManager(re):1072-1077`).
  - The SDK has its own `getUniqueId()`, `mRng.setSeed(currentTimeMillis); return mRng.nextInt();` (`SDK/SAFileTransfer.java` near `getUniqueId`).
  - transId appears **only in the setup request**. Later messages carry `fileName`, and some are checked against it (`ST/FileTransferUtil.java:556-570`: `return ctrlResponse.getFileName().equals(setupRequest.getFileName());`, used for cancel requests and answers). The sender does not check it on the setup answer (`FTProviderImpl` builds it with its own request's name). A Watch3's Gallery and Music answer with the hidden name they save to, `.<name>` (FINDINGS §71), so a sender must not match the setup answer by name.

  **VERIFIED**
- **fileName:** the basename of the source file (`file.getName()`, `SDKMgr(re):346`; `SAFTManager(re):1086`). **VERIFIED**
- **filePath:** the sender's absolute source path. The receiver passes it to its app as `filePath` (`ST/core/SAFTManager.java:665`; `SDK/SAFileTransfer.java:490`), and voice recorder uses only its basename. **VERIFIED**
- **fileSize:** `file.length()`, a JSON long. **VERIFIED**
- **Zero-length files are refused by the SDK:** `if (file.length() == 0) throw new IllegalArgumentException("File length is 0");` (`SDK/SAFileTransfer.java:350`). The sender also cannot send one, because `read == -1` means error (`ST/BinaryDataSender.java:104-107`). **VERIFIED**
- **Checksum / MIME: none.** No such fields exist in any on-air model. Integrity relies on the reliable SAP channel plus exact byte count. **VERIFIED** (absence, across all `ST/datamodel/*`)
- **Destination path:** never on air (see §0). **VERIFIED**
- Optional `fileLastModified` (epoch ms, long) and `fileAuthor` (string): written only if non-null (`SetupRequest.java:117-124`). The phone's send path never sets them; the 8-argument constructor leaves them null. The receiver accepts them if present (`:57-62`). **VERIFIED**

---

## 2. Message formats

Every control message is **UTF-8 JSON text, a flat object**, sent with plain `SASocket.send(100, bytes)`,
not `secureSend`:

- `ST/CommandManager.java:165`: `channelWriter.write(str.getBytes("UTF-8"))`
- `ST/FTProviderImpl.java:509`: `this.mConnectionHelper.send(100, bArr)`
- `ST/FTConsumerImpl.java:563`: `this.mConnectionHelper.send(100, bArr)`

Parsing is `new JSONObject(new String(bArr, "UTF-8")).getString("msgId")`, and `msgId` is compared with
`equalsIgnoreCase` (`CommandManager.java:261-264`). Key order does not matter (org.json). **VERIFIED**

`result` is `ResultStatus.ordinal()`: **0 = success, 1 = failure** (`ST/datamodel/ResultStatus.java:4-16`;
`CtrlResponse.java:61`). **VERIFIED**

### 2.1 Control channel 100

`msgId` string constants are defined in `ST/FileTransferUtil.java:47-77`. **VERIFIED**

| # | msgId | Direction | Exact JSON (all keys required) | Source |
|---|---|---|---|---|
| 1 | `filetransfer-setup-req` | S→R | `{"msgId":"filetransfer-setup-req","transId":int,"fileName":str,"filePath":str,"fileSize":long,"peerId":str,"containerId":str,"accId":long[,"fileLastModified":long][,"fileAuthor":str]}` | `SetupRequest.java:107-126`; parser `:48-63` uses `getString`/`getInt`/`getLong`, so all 8 core keys are **mandatory** |
| 2 | `filetransfer-setup-rsp` | R→S | `{"msgId":"filetransfer-setup-rsp","result":0\|1,"reason":int,"fileName":str}`. On accept, `reason` is -1. | `CtrlResponse.java:58-65`; `CommandManager.java:200-202` (`new CtrlResponse(FT_SETUP_RSP, RESULT_SCCESS, -1, …)`) |
| 3 | `filetransfer-receive-progress` | R→S | `{"msgId":"filetransfer-receive-progress","progress":long}`, where progress is the **cumulative byte count**, not a percentage. | `ProgressResponse.java:25-35`; `FTConsumerImpl.java:383-388` |
| 4 | `filetransfer-complete-req` | R→S | `{"msgId":"filetransfer-complete-req","fileName":str}` | `CtrlRequest.java:46-51`; `CommandManager.java:519` |
| 5 | `filetransfer-complete-rsp` | S→R | `{"msgId":"filetransfer-complete-rsp","result":0,"reason":-1,"fileName":str}`, or `result:1,"reason":3` if it arrives in the wrong state | `CommandManager.java:532-541, 315-318` |
| 6 | `filetransfer-cancel-req` | either | `{"msgId":"filetransfer-cancel-req","reason":int,"fileName":str}` | `CancelRequest.java:49-55, 63-66` |
| 7 | `filetransfer-cancel-rsp` | either | `{"msgId":"filetransfer-cancel-rsp","result":0,"reason":<echoed reason>,"fileName":str}` | `CommandManager.java:388` |
| 8 | `filetransfer-appalive-req` | R→S | `{"msgId":"filetransfer-appalive-req","fileName":str}` (legacy profiles only, §3.3) | `CommandManager.java:97` |
| 9 | `filetransfer-appalive-rsp` | S→R | `{"msgId":"filetransfer-appalive-rsp","result":0,"reason":-1,"fileName":str}` | `CommandManager.java:308` |

Abbreviations: S = sender (SAFT provider), R = receiver (SAFT consumer).

`filetransfer-chunk_send` and `filetransfer-send-error` are **local-only**. They are used only to build
`CtrlResponse` objects for app callbacks (`FTConsumerImpl.java:53,59`; `FTProviderImpl.java:152`) and are
never passed to `sendCommand`. **VERIFIED**

Unrecognised msgIds are silently ignored: `if (!string.equalsIgnoreCase(FT_PROGRESS_SEND)) { return; }`
(`CommandManager.java:340-342`). **VERIFIED**

**Reason codes** (`FileTransferUtil.java:32-46`; descriptions at `:368-395`). **VERIFIED**

| Code | Meaning |
|---|---|
| -1 | none / ok |
| 1 | channel IO |
| 2 | file IO |
| 3 | command dropped / invalid |
| 4 | timeout |
| 5 | connection lost |
| 6 | file not found |
| 7 | provider busy |
| 8 | peer (consumer) busy |
| 9 | user cancelled / rejected |
| 10 | FT service busy |
| 11 | space not available |
| 12 | framework old |
| 13 | transaction not found |
| 14 | user locked |

### 2.2 Data channel 101

- **Frame:** `[0x01][raw file bytes]`. No offset, no sequence number, no length field, no per-chunk ack. Byte order does not apply.
  - Sender: `bArr[0] = 1; … inputStream.read(bArr, 1, getChunkLengthForSender(...))` (`ST/BinaryDataSender.java:98-101`). A short last chunk is copied to an exact-length array (`:112-119`).
  - Receiver: `if (bArr[0] != 1) { … "Not a data chunk header!!" …}` then `write(bArr, 1, length)` (`ST/BinaryDataReceiver.java:102-119`).

  **VERIFIED**
- **Send variant:** if the framework is older than 418, the sender uses `send(101, …)`. Otherwise it uses `sendCompressed(101, …)` for files whose extension is *not* one of zip/mp3/jpeg/jpg/tar/gz/rar/7z, and `sendUncompressed(101, …)` for those (`FTProviderImpl.java:525-533`; `FileTransferUtil.java:136-185`). Compression is below this layer. **VERIFIED.** It is INFERRED that our sender can always use the uncompressed variant.
- **Completion is by byte count only:**
  - The receiver adds up the bytes. When `mTotalReceivedBytes == fileSize` it fires `MSG_FT_TRANSFER_COMPLETE`, which leads to `sendCompletionRequest()`, which sends `filetransfer-complete-req` (`BinaryDataReceiver.java:135-169`; `FTConsumerImpl.java:151-153, 392-395`).
  - If the total exceeds `fileSize`, it aborts: "Some other data was received. Aborting.", then a local error that leads to cancel-req with reason 2 (`BinaryDataReceiver.java:123-128`; `FTConsumerImpl.java:56-60`).

  **VERIFIED**

### 2.3 Chunk size, pacing, windowing, acks

- **Chunk payload** (bytes after 0x01): Wi-Fi (transport 1) **61608**; BT (2) and mobile (16) **32767**; any other transport also 32767 (`FileTransferUtil.java:232-251`). The buffer is `getPacketLengthForSender`, which is 61609 or 32768 (`:346-355`). **VERIFIED**
- **Pacing:** there is no window. The sender posts the next chunk after a fixed delay of **180 ms on BT/mobile** and **20 ms on Wi-Fi** (`FileTransferUtil.java:357-366`; `BinaryDataSender.java:132`). Throughput on BT is therefore at most about 32767 B / 180 ms ≈ 178 KiB/s, plus link time. **VERIFIED**
- **Acks:** none at SAFT level, because the channels are SAP-reliable. The receiver sends `filetransfer-receive-progress` (cumulative bytes) **every 5th chunk** while incomplete, and once more at completion (`BinaryDataReceiver.java:129-137`, then `FTConsumerImpl.java:383-388`). The sender uses progress only for UI (`FTProviderImpl.java:333-338`), so **progress is not flow control**. **VERIFIED**
- **Resume: none.** There is no offset field anywhere. A receiver-side failure deletes the `_temp` file (`BinaryDataReceiver.java:186-198`). **VERIFIED**
- Samsung's receiver writes to `<dest>_temp` and renames it on completion. If the name already exists, it inserts `System.currentTimeMillis()` before the extension (`BinaryDataReceiver.java:139-162`; `FileTransferUtil.java:311-344`). This is local behaviour only. **VERIFIED**

### 2.4 Sequence (happy path)

```
SENDER (SAFT provider)                                RECEIVER (SAFT consumer)
  findPeerAgents(/system/filetransfer), match accId
  requestServiceConnection  ─────── SAP conn ────────▶  accept
  ch100 setup-req {transId,fileName,filePath,fileSize,peerId,containerId,accId}
                                                     ▶  route by peerId → app; app picks dest; space check
  (setup timer 10 s BT / 30 s Wi-Fi)                ◀  ch100 setup-rsp {result:0,reason:-1,fileName}
  ch101 [01]+32767B   (every 180 ms on BT)          ▶
  ...                                               ◀  ch100 receive-progress {progress:<bytes>} every 5 chunks
  ch101 [01]+last bytes                             ▶  total == fileSize
                                                    ◀  ch100 receive-progress {progress:fileSize}
                                                    ◀  ch100 complete-req {fileName}
  ch100 complete-rsp {result:0,reason:-1,fileName}  ▶
  if no further queued file for this accessory: close SAP service connection
  (receiver treats a close while in state 7/8 as success: FTConsumerImpl.java:217-218)
```

On the sender, the handler for an incoming **`complete-req`** calls
`sendCompletionResponse(-1)` and posts `MSG_FT_COMPLETE_REQ` (502), which leads to `handleTransferComplete()`,
which runs `closeConnection` if `isConnectionCloseRequired` (`CommandManager.java:311-323`;
`FTProviderImpl.java:64-66, 365-388`). **VERIFIED**

---

## 3. Errors, cancel, timeouts, concurrency

### 3.1 Rejecting a setup (receiver)

- User locked → `result:1, reason:14`.
- Already holding a request → `reason:8`.
- `fileSize > free − 36700160` (35 MiB margin) → `reason:11`.
- Package not found for `peerId` → `reason:3`.
- `onFileRequest` failure (for example a duplicate transId) → `reason:8`.
- App rejects → `reason:9`.
- Destination invalid → `confirmRequest(3, …)`, i.e. `reason:3`.

Sources: `FTConsumerImpl.java:398-450, 462-479`; `ST/core/SAFTManager.java:826-839`. **VERIFIED**

- The receiver's `CommandManager` also **silently drops** a setup-req arriving in state 2 (setup received) or 4
  (accepted): `"In invalid/busy state, dismiss Setup Request"` (`CommandManager.java:266-268`). The sender then
  hits its setup timeout. **VERIFIED**
- When the sender gets a setup-rsp with `result:1` and reason 9, 3, 8, 11 or 14, it either closes the connection
  or moves to the next queued file (`FTProviderImpl.java:352-361`). **VERIFIED**

### 3.2 Cancel

- Either side sends `cancel-req{reason,fileName}`. The peer replies `cancel-rsp{result:0, reason:<same>, fileName}`
  immediately, then cleans up (`CommandManager.java:379-396`). **VERIFIED**
- The cancel timer is the control timeout: 10 s on BT/mobile, 30 s on Wi-Fi. When it expires, the canceller fails
  locally with reason 4 (`CommandManager.sendCancelRequest` bad-code at `:484-489`; `handleCancelTimeout` `:107-113`). **VERIFIED**
- A user or app cancel uses reason 9 (`ST/core/SAFTManager.java:214, 245, 493`). A receiver file-IO error triggers
  cancel-req with reason 2 (`FTConsumerImpl.java:56-60`). **VERIFIED**
- A cancel-req is ignored unless its `fileName` equals the current request's (`FileTransferUtil.java:556-562`). **VERIFIED**
- If the receiver gets a cancel while in state 7 (complete-req already sent), it **deletes the received file**
  (`FTConsumerImpl.java:361-363`). **VERIFIED**

### 3.3 Timeouts

| Timer | Duration | Effect | Source |
|---|---|---|---|
| Sender setup timer | BT/mobile 10000 ms (`Config.SESSION_LAYER_REQ_RES_TIMEOUT = 10000`), Wi-Fi 30000 ms | Local fail with reason 4, and **sends cancel-req reason 4** | `FileTransferUtil.java:413-431`; `CommandManager.java:125-132, 567`; `utils/config/Config.java:26` |
| Receiver complete timer | Control timeout (10 s BT / 30 s Wi-Fi) after sending complete-req | Local fail with reason 4. The receiver still treats a connection close in state 7/8 as success. | `CommandManager.java:523, 116-122`; `FTConsumerImpl.java:217-218` |
| Receiver inter-chunk watchdog | **300000 ms** (5 min), restarted on every ch101 packet | Sends cancel-req reason 9 | `FileTransferUtil.java:105, 532-546`; `FTConsumerImpl.java:104-116` |
| App-alive keepalive | Sender waits `getSPAliveTimeout` (BT 30 s, Wi-Fi 1000 s, mobile 50 s); receiver sends appalive-req every 7 s | **Only if the peer's SAP profile version is null, "0.1" or "1.0".** Otherwise: "AppAliveTimer disabled". | `CommandManager.java:134-153`; `FileTransferUtil.java:67-68, 70, 397-411` |

Our phone advertises service version `"2"`, so with a v2 peer there is no keepalive (VERIFIED for the phone's
logic). A Galaxy Watch3 announces `/system/filetransfer` as version 2.0 (Watch Bridge report logcat, "watch service
versions", 2026-12-12), so no keepalive is expected from it (VERIFIED version; INFERRED effect). Answer `appalive-req` anyway; it is cheap.

### 3.4 Connection loss

- A sender that loses the connection mid-transfer reports reason 5 (`FTProviderImpl.java:203-212`). **VERIFIED**
- A receiver that loses the connection mid-transfer reports reason 5 (`FTConsumerImpl.java:221-226`). The
  exception is states 7/8, where it reports completion (`:217-218`). **VERIFIED**

### 3.5 Concurrency

- **One file at a time per direction**, through a global FIFO `sSendQueue` (`ST/core/SAFTManager.java:760-804`).
  The next file is sent only after `requestProcessQueue()`, which follows completion or error (`:900-912`). **VERIFIED**
- Several files to the **same accessory reuse the same SAP connection**: "Provider sending next request using old
  connection" (`FTProviderImpl.java:400-408`). The connection is closed only when `isConnectionCloseRequired`
  (`SAFTManager.java:598-610`). So a new `setup-req` can arrive on an existing connection after `complete-rsp`.
  **VERIFIED**
- The receiver holds a single `mCurrentRequest`. A second setup while one is active gets busy reason 8, or is
  dropped (§3.1). The provider and consumer are separate agents, so one send and one receive can run at the same
  time over two separate SAP connections. **INFERRED** (separate agent instances, `FTProviderImpl` / `FTConsumerImpl`).

---

## 4. Samsung server or account

**None.** The `safiletransfer` package has no network, HTTP or account code (grep for
`server|http|account` → no hits). Everything is local SAP plus Android binder/intents. **VERIFIED**

---

## 5. Minimum implementation

### (a) Push one file phone → watch

1. Have the app-level service connection up (for example music `/system/musictransfer` …) and do its own
   negotiation there. Keep that connection's watch `peerAgentId`.
2. Open a SAP service connection as **initiator** to the watch's `/system/filetransfer` **consumer**, with
   channels 100 and 101.
3. `send(100, utf8({"msgId":"filetransfer-setup-req","transId":<rand int>,"fileName":"<basename>","filePath":"<any abs path ending in basename>","fileSize":N,"peerId":"<watch app agent id>","containerId":"<our app agent id>","accId":<accessory id>}))`
4. Wait up to 10 s for `filetransfer-setup-rsp`.
   - If `result != 0`, stop (reason in §2.1).
   - If it times out, send `cancel-req{reason:4,fileName}`.
5. Send `[0x01]+≤32767 bytes` on channel 101 repeatedly. Samsung paces at 180 ms on BT. Total exactly N bytes.
6. Handle on channel 100:
   - `receive-progress`: UI only.
   - `complete-req`: reply `{"msgId":"filetransfer-complete-rsp","result":0,"reason":-1,"fileName":...}`. Done; close the SAFT connection if nothing else is queued.
   - `cancel-req`: reply `cancel-rsp{result:0,reason:<echo>,fileName}` and stop.
   - `appalive-req`: reply `appalive-rsp{result:0,reason:-1,fileName}`.

### (b) Receive one file watch → phone

1. Advertise the `/system/filetransfer` consumer (ch 100 and 101) and accept the inbound connection.
2. On `setup-req`: check `peerId` (our app agent id), free space and the app decision. Open the destination file,
   then reply `setup-rsp{result:0,reason:-1,fileName}`, or `{result:1,reason:9|8|11|3,…}` to refuse.
3. On channel 101: require `b[0]==1`, append `b[1..]`, and fail if the total goes over `fileSize`. Optionally
   send `receive-progress{progress:<bytes>}` every 5 chunks.
4. When total == `fileSize`: send `receive-progress{progress:fileSize}` (optional), then
   `complete-req{"msgId":"filetransfer-complete-req","fileName":...}`. Wait for `complete-rsp`, or treat the
   connection close as success.
5. Handle `cancel-req` (reply `cancel-rsp`, delete the partial file) and `appalive-rsp` (ignore).
6. Expect more `setup-req`s on the same connection.

---

## 6. UNKNOWNs

1. **Watch (Tizen) side:**
   - ~~its `/system/filetransfer` profile version~~: 2.0 on a Galaxy Watch3 (§3.3), so app-alive should not run;
   - whether it validates `accId` or `containerId`;
   - how it routes `peerId` to the target Tizen app;
   - whether it needs `fileLastModified` or `fileAuthor`;
   - whether it tolerates other chunk sizes or pacing (BT 180 ms is Samsung's phone choice, not a protocol requirement).

   All need an on-air capture.
2. Which `accId` value a phone→watch setup must carry. On the phone, `SAPeerAgent.getAccessoryId()` is the
   framework's local accessory handle. Watch Bridge sends 1, which a Galaxy Watch3 accepts (photos,
   music and voice memos, FINDINGS §71); whether the watch checks it at all is still unknown.
3. Agent id string lifecycle. The format is answered: decimal agent ids work on a Galaxy Watch3. It
   is in the SAP service discovery layer, not SAFT.
4. Exact app-level message sequences for music, gallery and voice memo before and after SAFT. These are per-app;
   see GALLERY.md, VOICEMEMO.md and MUSIC-TRANSFER.md.
5. `SAFTManager.onError` (739 instructions) was not decompiled. It only maps errors to app callbacks and has no
   wire effect (INFERRED from its signature `onError(int, CtrlResponse)` and its callers).
