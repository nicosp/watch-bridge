# /system/music — music remote control (phone = PROVIDER, channel 100)

Wire spec for the PHONE side of the Watch3 "music control" SAP service, recovered
from the Samsung companion plugin (jadx output). This is the media remote:
the watch shows what the phone is playing and sends play/pause/next/prev/volume.
It has nothing to do with `/system/musictransfer` (file transfer, see `../musictransfer/MUSIC-TRANSFER.md`) or
`/system/samsungmusic` (channel 1000). Nothing in the `samusic` package references
either of them. The only code that calls `onCallFindPeerAgents` is the default
no-op and the listener impl.

**Source root** (all citations are relative to it):
`scratchpad/re/plugin-src/sources/com/samsung/accessory/goproviders/samusic/`
Line numbers are jadx line numbers (`cat -n`). Where jadx failed to decompile, the
quoted logic comes from the jadx "instructions dump" comment in the same method,
or from the dex disassembly `scratchpad/re/plugin/classes2.dis` where noted.

Registry row (`../SAP-REGISTRY.md:15`): `/system/music | music control | provider | 100 | enable | low/low | 2`.

---

## 1. Framing

* **Plain UTF-8 JSON text. No prefix, no header byte, no length field, and no
  envelope.** One JSON object per SAP message.
  * Send: `byte[] bytes = this.$message.getBytes(Charsets.UTF_8);` then
    `sMediaNodeHelper.send(100, bytes);`
    (`message/SMediaNodeHelper$sendDataInternal$1.java:53-55`).
    The string is `message.toString()` of an `org.json.JSONObject`
    (`message/SMediaMessageManager.java:191-193`).
  * Receive: `JSONObject jSONObject = new JSONObject(new String(msg, Charsets.UTF_8));`
    (`mediasession/SMediaController.java:365`). The bytes come directly from
    `SASocket.onReceive(int, byte[])` (`message/SMediaNodeHelper.java:63-66`) through
    `onReceiveSAPMessage` (`message/SMediaNodeHelper$onReceive$1.java:51`).
* **It uses `send()`, not `secureSend()`.** The only send call is `send(100, bytes)`.
  The channel is the constant `SAMusicSAPChannelID = 100` (`util/SMediaContracts.java:10`).
  The receive side ignores the channel argument.
* **The message type key is `"msgId"`** (`util/SMediaContracts.java:53` `messageId = "msgId"`),
  read with `jSONObject.optString("msgId")` (`SMediaController.java:367`). If msgId is
  empty, the message is dropped (`:369-374`). An unknown msgId is logged and ignored (`:474-476`).
  **The phone never sends an error reply.**
* There is no request/response correlation id. Responses are matched only by msgId.
* **Common header** on every phone→watch message except `music-applist-rsp`
  (`data/SMediaResponseData.java:65-68`, and the same lines in every `*Data.toJSON()`):
  | key | JSON type | value |
  |---|---|---|
  | `msgId` | string | message name |
  | `result` | string | `"success"` / `"fail"` (`SMediaContracts.java:111,32`). Some messages reuse it for other data (see below) |
  | `reason` | number (int) | always `0` (`successReason = 0`, `SMediaContracts.java:110`, and every builder call passes `0`) |
  | `appId` | string | Android package name of the active media session, or `""` |
* Wire details of org.json:
  * Before sending, the internal debug key `"print"` is removed:
    `message.remove(SMediaContracts.messagePrint)` (`SMediaMessageManager.java:182-184`).
  * `jSONObject.put(key, (Object) null)` **removes** the key in Android's org.json. The keys
    `albumArt`, `artistId`, `albumId`, `favoriteStatus` and `playstatus` in the metadata
    message are therefore **absent** on the wire (`data/session/SMediaMetaData.java:174-178`).
  * org.json escapes `/` as `\/`, so the base64 album art contains `\/`. Any JSON parser
    on the watch decodes that.

---

## 2. Delivery gating: the phone is silent until the watch "subscribes"

Each outgoing message has a send *pattern* (`SMediaContracts.java:102-105`):
`sendOnCommon = 0`, `sendPlaybackStateOnCommon = 1`, `sendOnUnconditional = 2`,
`sendPlaybackStateOnce = 3`. The check is in `SMediaNodeHelper.isValidCondition`
(`message/SMediaNodeHelper.java:138-158`):

| pattern | sent when | used by |
|---|---|---|
| 0 | `activeSocket()` = `isConnected() && getMessageAllowed().nodeOn()` (`:160-162`) | **every response and push except the ones below** (`SMediaMessageManager.java:173-178` default `i = 0`) |
| 1 | `activeSocket() \|\| canSendPlaybackStateResponse()` | `music-playstatechange-rsp` pushed on change (nodeId `""`) |
| 2 | always (any value other than 0, 1 or 3 passes, `:146`) | `music-appcountchanged-ind` (`SMediaMessageManager.java:107`) |
| 3 | `canSendPlaybackStateResponse()` | `music-playstatechange-rsp` sent in answer to `music-playbackstate-req` (`SMediaMessageManager.java:145`: `nodeId.length() > 0 ? 3 : 1`) |

`nodeOn()` is `lastWatchState == 1` (`message/SMediaMessageAllowed.java:29-31`). It starts at 0
on every connection (`:33-39`) and is set **only** by the watch's
`music-mediachanged-req` (see 3.1). **So a phone that follows Samsung's logic sends
nothing on channel 100 until the watch sends `music-mediachanged-req` with
`value=true`.** That includes replies to device-name, capability and attribute requests.
The exceptions are `music-appcountchanged-ind` and the playback-state-request path.

---

## 3. Messages

Direction: W→P = watch to phone (the phone receives it). P→W = phone to watch.
All msgId strings are in `util/SMediaContracts.java:59-85`. The dispatch switch is
`mediasession/SMediaController.java:375-477`.

### 3.1 `music-mediachanged-req` (W→P): subscribe or unsubscribe to now-playing pushes
`SMediaContracts.java:74`. Handler `SMediaController.java:572-578`:
```java
getMessageManager().setMediaChanged(nodeId, StringsKt.equals(json.optString("value"), "true", true), json.optInt("timeout"));
```
| key | type | meaning |
|---|---|---|
| `value` | string or bool | `"true"` (case-insensitive; a JSON `true` also works because `optString` turns it into `"true"`) means subscribe. Anything else means unsubscribe |
| `timeout` | int (optional, default 0) | ms. See the quirk below |

Effect (`message/SMediaMessageAllowed.java:48-80`, `SMediaNodeHelper.java:107-113`):
* Sets `lastWatchState` to 1 or 0, and also calls `getMessagePlaybackState().resetValues()`.
* If `value` is true (whether the state changed 0→1 or was already 1), it calls
  `onAllowedChanged`. That goes to `SMediaController.java:265-276`:
  `requestToFindActive(false)` → `findActiveAndSendInfo()` (`SMediaSessionHelper.java:456-461`)
  → `onActiveControllerInfoNeeded` → **sends the full now-playing snapshot**
  (`SMediaController.java:180-195` → `sendActiveMediaInfo` `:685-691`):
  `music-mediachanged-ind`, `music-playstatechange-rsp`, `music-queuechanged-ind`,
  `music-volumechange-rsp`, in that order. If there is no valid session, the same four
  messages go out empty (`sendEmptyMediaInfo`, `:694-700`). It then calls `countApps(false, …)`,
  which always produces `music-appcountchanged-ind` (`mediasession/SMediaAppManager.java:175-179`).
* **No direct reply** to the request itself.
* Quirk with `timeout > 0` and value true: a coroutine waits `timeOut` ms and then calls
  `saveState(prev, 1)`, which sets the state to 1 again (`SMediaMessageAllowed$doWaitingJob$1.java:52-63`).
  The timeout therefore does **not** expire the subscription. It only re-asserts it.
  A later value=false with timeout>0 cancels the job (`SMediaMessageAllowed.java:54-55`).
  A value=false with timeout 0 does not cancel the job, so a pending job could turn the
  state back on. For our implementation, treat `timeout` as irrelevant.

### 3.2 `music-mediachanged-ind` (P→W): track metadata
Built in `message/SMediaMessageBuilder.java:20-30` and `message/SMediaMessageUtils.java:55-58`.
The fields are in `data/session/SMediaMetaData.java:160-178`:
```java
return new SMediaMetaData(head, queuePositionForJSON(metadata), String.valueOf(queueItemId),
  stringForJSON(metadata.getString("android.media.metadata.TITLE")), artistForJSON(metadata),
  stringForJSON(metadata.getString("android.media.metadata.ALBUM")),
  metadata.getLong("android.media.metadata.DURATION"), albumArtForJSON(metadata));
```
| key | JSON type | source / meaning |
|---|---|---|
| header | | `result:"success"`, `reason:0`, `appId` = active package (or `""` when empty) |
| `index` | **string** | `METADATA_KEY_QUEUE_POSITION` (`"com.google.android.music.mediasession.METADATA_KEY_QUEUE_POSITION"`) as a string, or `"-1"` if the key is missing (`SMediaMessageUtils.java:151-153`) |
| `audioId` | **string** | `String.valueOf(PlaybackState.getActiveQueueItemId())`, or `"-1"` with no controller or state (`mediasession/SMediaSessionUtils.java:110-125`) |
| `title` | string | `METADATA_KEY_TITLE`, `""` if null |
| `artist` | string | `METADATA_KEY_ARTIST`, else `METADATA_KEY_DISPLAY_SUBTITLE`, else `""` (`SMediaMessageUtils.java:155-161`) |
| `album` | string | `METADATA_KEY_ALBUM`, `""` if null |
| `duration` | number (long, ms) | `METADATA_KEY_DURATION` (0 if missing) |
| `image` | string | album art as base64 JPEG, or `""` (see below). The key is `albumArt = "image"` (`SMediaContracts.java:14`) |

`albumArt`, `artistId`, `albumId`, `favoriteStatus` and `playstatus` are put as null, so they are
**not sent** (`SMediaMetaData.java:174-178`).

**Album art encoding** (`util/SMediaImageHelper.java:31,38-40,74-98`):
* Source bitmap: `METADATA_KEY_ALBUM_ART`, falling back to `METADATA_KEY_ART`
  (`SMediaMessageUtils.java:142-149`). `METADATA_KEY_ALBUM_ART_URI` and `ART_URI` are **not** used.
  If there is no bitmap, the value is `""`.
* `convertBitmapToBase64String(albumArt, 320, 320, Bitmap.CompressFormat.JPEG, 50, 2)`:
  scaled with `createScaledBitmap(..., true)` so the **longest side is 320 px** and the aspect
  ratio is kept. jadx hides the float math, so this was confirmed in the dex:
  `int-to-float … div-float … mul-float … float-to-int` (`classes2.dis` ~756196-756206).
  Small images are **scaled up** to 320.
* JPEG quality **50**. Base64 flag `2` = `Base64.NO_WRAP` (no newlines).
* The art is **re-sent in full with every `music-mediachanged-ind`**. There is no caching or
  art-only message. `sameAlbumArts()` exists (`SMediaImageHelper.java:67-72`) but is never
  called from the send path.

Empty form (no session, `SMediaController.java:635-638`): `appId:""`, `index:"-1"`,
`audioId:"-1"`, `title/artist/album:""`, `duration:0`, `image:""`.

### 3.3 `music-playbackstate-req` (W→P): request play state
`SMediaContracts.java:75`. Handler `SMediaController.java:580-591`:
| key | type | meaning |
|---|---|---|
| `active` | bool (`optBoolean`, so `"true"` also works) | request on/off |
| `watchmode` | string | `"remote"` or `"local"` (compared case-insensitively against `SAFindMyPhoneModel…REMOTE = "remote"` and `ImagesContract.LOCAL = "local"`) |
| `timeout` | int | stored only (`message/SMediaMessagePlaybackState.java:46`). Never read |

Logic (`message/SMediaMessagePlaybackState.java:41-59`):
```java
if (!this.active || StringsKt.compareTo(this.watchMode, "remote", true) != 0) {
    return this.active && StringsKt.compareTo(this.watchMode, "local", true) == 0;
}
resetValues();
return true;
```
* `active=true, watchmode="local"`: a persistent flag. Replies **and** pattern-1 state
  pushes are allowed even without the mediachanged subscription.
* `active=true, watchmode="remote"`: one-shot. **Caveat:** `setPlaybackStateRequest`
  calls `canSendPlaybackStateResponse()` itself (`:47`), which uses up the one-shot. The
  synchronous reply then goes out with pattern 3 and re-checks, which now fails
  (`SMediaNodeHelper.java:146`). So with `"remote"` the reply appears to be **dropped**,
  unless pattern-1 rules apply later. This is probably a Samsung bug, or the watch only
  relies on this with `"local"`. Our phone should simply always answer.
* Reply: `music-playstatechange-rsp` (3.4). It is triggered via `onPlaybackStateRequested`
  → `sendPlaybackState(true, nodeId)` (`SMediaController.java:279-283`).

### 3.4 `music-playstatechange-rsp` (P→W): play state and position
Used both as the reply and as the on-change push. `data/session/SMediaStateData.java:94-103`
and `SMediaMessageUtils.java:61-65`:
```java
return new SMediaStateData(head, stateForJSON(playbackState.getState()), playbackState.getPosition());
```
| key | JSON type | meaning |
|---|---|---|
| header | | `appId` = active package or `""` |
| `playstate` | number (int) | `PlaybackState.getState()` after this mapping (`SMediaMessageUtils.java:41-46`): `if (state <= 2 \|\| state == 6 \|\| state == 7) return 2; return state;` So NONE(0), STOPPED(1), PAUSED(2), BUFFERING(6) and ERROR(7) all become **2 (paused)**. PLAYING = **3**. FAST_FORWARDING 4, REWINDING 5, CONNECTING 8, SKIPPING_TO_PREVIOUS 9, SKIPPING_TO_NEXT 10 and SKIPPING_TO_QUEUE_ITEM 11 pass through unchanged |
| `position` | number (long, ms) | `PlaybackState.getPosition()`: the raw position at `lastPositionUpdateTime`. It is **not** extrapolated, and update time and speed are not sent |

No duration here (duration is in 3.2). Empty form: `PlaybackState.Builder().build()`, giving
`playstate:2, position:0`.

### 3.5 `music-remotecontrol-req` (W→P): transport keys
`SMediaContracts.java:80`. Handler `SMediaController.java:609-621`:
```java
mediaCommander.handleControlRequest(activePackageName, json.optString("action"), json.optString("status"));
```
| key | type | values |
|---|---|---|
| `action` | string | key name, mapped by `SMediaSessionUtils.convertKeyCode` (`mediasession/SMediaSessionUtils.java:272-342`, jadx dump): `"playpause"`→85 `KEYCODE_MEDIA_PLAY_PAUSE`, `"play"`→126, `"pause"`→127, `"forward"`→87 `MEDIA_NEXT`, `"backward"`→88 `MEDIA_PREVIOUS`, `"fastforward"`→90, `"rewind"`→89, `"stop"`→86. Anything else→0 (ignored) |
| `status` | string | `"pressed"`→`KeyEvent.ACTION_DOWN`(0), `"released"`→`ACTION_UP`(1), else -1 (ignored) (`SMediaSessionUtils.java:347-358`, constants `keyDown="pressed"`, `keyUp="released"` `SMediaContracts.java:40,49`) |

* Each message carries **one** key action. The watch probably sends a pressed message and
  then a released one (Samsung's own app-select path does exactly that,
  `SMediaController.java:560-561`). The watch side is not visible here (UNKNOWN).
* **Volume is not sent through this message.** It uses `music-setattribute-req` (3.8).
* Routing (`mediasession/SMediaCommander.java:173-207`): the target is the active controller.
  With a controller: `controller.dispatchMediaButtonEvent(new KeyEvent(keyAction, keyCode))`
  (`:242-249`). With no active controller: `SMediaAudioResponse.sendKey`
  (`mediasession/SMediaAudioResponse.java:66-83`). For 85, 126 and 127 that is
  `AudioManager.dispatchMediaKeyEvent(keyEvent)`. For other keys it broadcasts
  `Intent("android.intent.action.MEDIA_BUTTON")` with `EXTRA_KEY_EVENT`.
* **No ack is sent.** The watch learns the result from the following `playstatechange-rsp`
  and `mediachanged-ind` pushes.
* "No response" watchdog: on ACTION_DOWN of 85, 86, 87, 88, 126 or 127
  (`SMediaSessionUtils.java:36-49`, `SMediaCommander.java:251-253`), the phone waits 6000 ms
  (`util/SMediaConstants.java:10`). If the target app's state turns `7` (ERROR), or nothing
  happens within the window (`SMediaAppResponse$doWaitingJob$1.java:51-66`), it runs
  `onNoAppResponse` (`SMediaController.java:241-252`). That sends the empty snapshot
  (`sendEmptyMediaInfo`), then **`music-remoteinitexec-rsp`** (3.12), then re-finds the
  active session. Any playback-state or metadata change cancels the watchdog
  (`SMediaCommander.java:115-125,267-280`).

### 3.6 `capability-feature-ind` (W→P) → `capability-feature-rsp` (P→W)
Note that the request msgId is `capability-feature-ind` (`SMediaContracts.java:63`,
`SMediaController.java:404-406`). It has no request fields. The reply
(`SMediaController.java:487-489`, `data/device/SMediaCapabilityFeatureData.java:112-122`):
| key | type | value |
|---|---|---|
| `distinct-state` | string | always `"true"` |
| `warning-volumemax-state` | int | ear-protection (loud-volume warning) index. Samsung devices use the hidden `getEarProtectLimitIndex`. Other devices use `streamMaxVolume(null)*2/3` (`util/SMediaAudioHelper.java:490-499`) |
| `volumemax-state` | int | `AudioManager.getStreamMaxVolume(STREAM_MUSIC)` (it passes `null`, so it never uses the controller) (`SMediaAudioHelper.java:474-481`) |

### 3.7 `music-getattribute-req` (W→P) → `music-getattribute-rsp` (P→W)
The request has no fields. The reply (`SMediaController.java:513-515`, `data/device/SMediaAttributeData.java:145-155`):
| key | type | value |
|---|---|---|
| `repeat` | string | `"repeatoff"` / `"repeatone"` / `"repeatall"` (`SMediaContracts.java:98-101`), read from the controller extras `"com.sec.android.app.music.EXTRA_REPEAT"` (0/1/2). This works for Samsung Music only. Everything else gets `"repeatoff"` (`SMediaSessionUtils.java:208-223`) |
| `shuffle` | string | `"on"` / `"off"`, read from extras `"com.sec.android.app.music.EXTRA_SHUFFLE"` (`:225-240`) |
| `volume` | int | `PlaybackInfo.getCurrentVolume()` of the active controller. With no controller it is `AudioManager.getStreamVolume(3)` (`SMediaAudioHelper.java:375-393`) |
| `earjack` | **bool** | headset connected. On API 23 and later this is true if any output device has type 3, 4, 8 or 22 (wired headset, wired headphones, BT A2DP, USB headset) (`SMediaAudioHelper.java:403-451`, jadx dump) |

It is also pushed whenever controller extras change (`SMediaController.java:216-220`).

### 3.8 `music-setattribute-req` (W→P) → `music-setattribute-rsp` (P→W): volume, mute, repeat, shuffle
Handler `SMediaController.java:491-510`:
```java
audioHelper.controlVolume(activeController, json.optString("mute"), json.optString("volume"));
sessionHelper.setRepeatAndShuffle(json.optString("repeat"), json.optString("shuffle"));
getMessageManager().sendSetAttribute();
```
| key | type | values / effect |
|---|---|---|
| `volume` | string (optional) | `"up"` → `controller.adjustVolume(+1, FLAG_SHOW_UI)`. `"down"` → `adjustVolume(-1, 1)`. With no controller: `AudioManager.adjustStreamVolume(3, ±1, 1)` (`SMediaAudioHelper.java:357-364,522-535`). **There is no absolute volume set.** |
| `mute` | string (optional) | `"on"` saves the current volume, then `setVolumeTo(0, 1)`. `"off"` restores the saved volume (or 1 if it was 0) (`:342-356,505-520`). Mute is applied before volume |
| `repeat` | string (optional) | `"repeatoff"`, `"repeatone"`, `"repeatall"` or `"nochange"` |
| `shuffle` | string (optional) | `"on"`, `"off"` or `"nochange"`. Repeat and shuffle are applied **only if the active app is Samsung Music** (`com.sec.android.app.music` / `.chn`, `SMediaSessionHelper.java:364-371,587-596`), via `transportControls.sendCustomAction("com.samsung.android.bt.AVRCP", {repeat:int, shuffle:int})` (`SMediaSessionUtils.java:175-206`) |

* The whole handler is skipped if the Samsung "mute all sounds" setting is on
  (`SMediaAudioHelper.java:338-341`).
* Reply `music-setattribute-rsp`: header only, `result:"success"`, `appId:""`
  (`SMediaMessageManager.java:78-80`).
* The new volume value reaches the watch through `music-volumechange-rsp` (3.9). That
  push is triggered by `MediaController.Callback.onAudioInfoChanged` or by the
  `VOLUME_CHANGED_ACTION` broadcast.

### 3.9 `music-volumechange-rsp` (P→W, push)
`SMediaController.java:680-682`, `data/device/SMediaVolumeData.java:106-114`:
| key | type | value |
|---|---|---|
| header | | `appId` = active package |
| `volume` | int | same source as 3.7 `volume` |
| `earjack` | bool | headset connected |

Pushed: as part of every snapshot; on `onAudioInfoChanged` (`SMediaController.java:222-226`);
on the `android.media.VOLUME_CHANGED_ACTION` broadcast with `EXTRA_VOLUME_STREAM_TYPE == 3`;
on `STREAM_DEVICES_CHANGED_ACTION`; on A2DP connection changes
(`SMediaAudioHelper.java:148-224` dump, `:297-301`). The receiver registers
`"android.bluetooth.adapter.action.CONNECTION_STATE_CHANGED"` but the handler matches the
a2dp action string, so that branch probably never fires. On Samsung API 28+ it also fires on
changes to `zen_mode_config_etag` and `all_sound_off` (`:288-292`).

### 3.10 `music-queue-req` (W→P) → `music-queuechanged-ind` (P→W)
The request has no fields (`SMediaController.java:425-428`). Reply and push
(`data/session/SMediaQueueData.java:120-137`, `data/session/SMediaQueueItemData.java:101-107`):
| key | type | value |
|---|---|---|
| header | | `appId` = active package |
| `appName` | string | the app label of the active package (`SMediaAppManager.getAppTitle`) |
| `count` | int | `queue.size()` |
| `list` | array | `[{ "queueID": string(QueueItem.getQueueId()), "title": description.title, "artist": description.subtitle }]` |

This sends the whole queue with no paging. It is also pushed on `onQueueChanged` and in every snapshot.

### 3.11 `music-queueitemselected-req` (W→P)
`{ "queueID": "<long as string>" }` → `transportControls.skipToQueueItem(Long.parseLong(queueId))`
(`SMediaController.java:598-607`, `SMediaSessionUtils.java:158-173`). **No reply.**

### 3.12 `music-remoteinitexec-rsp` (P→W): "app did not respond"
Sent by the watchdog (3.5) and by the app-select path. `data/app/SMediaAppResponseData.java:84-91`:
header (`appId` = the app that was waited on, or `""`) plus `"remoteInitexec": "1"`
(`booleanForJSON(true)`, `SMediaMessageUtils.java:37-39,79-82`, `SMediaMessageManager.java:110-113`).

### 3.13 `music-appcountchanged-ind` (P→W, unconditional push)
`SMediaMessageManager.java:105-108`: header only, with **`result` = `"true"` / `"false"`**
(meaning "at least one controllable media session exists"), `reason:0`,
`appId` = active package. Sent with pattern 2, so it bypasses the subscription gate.
It fires when the count of non-blocked sessions changes 0→n or n→0
(`SMediaAppManager.java:139-182`), and always after a subscribe.

### 3.14 Secondary and app-picker messages (not needed for an MVP)
| W→P request | P→W reply | content |
|---|---|---|
| `music-applist-req` `{iconRequired: bool}` | `music-applist-rsp` | **no `appId` in the header**. `count:int`, `list:[{appId, appName}]`, and if iconRequired `iconList:[{appId, appIcon}]`. Icons are 36×36 PNG, base64 **DEFAULT flag (contains `\n`)** (`data/app/SMediaAppListData.java:141-151`, `data/SMediaAppDataManager.java:103-129`, `util/SMediaImageHelper.java:42-45`). It is also pushed (without icons) whenever the active-session list changes (`SMediaController.java:228-232,538-551`) |
| `music-appselect-req` `{appId}` | none directly | sends PLAY_PAUSE down and up to that app's controller if it has an active session. Otherwise it only starts the 6 s watchdog, which ends in `remoteinitexec-rsp` (`SMediaController.java:553-565`, `SMediaCommander.java:173-221`, `SMediaCommander$handleAppSelectRequest$1.java:53`) |
| `music-devicename-req` | `music-devicename-rsp` | header only. **The device name is put in `result`** (`Settings.System "device_name"`), and `appId` is `""` (`SMediaController.java:483-485`, `SMediaMessageManager.java:68-71`, `util/SMediaDeviceHelper.java:34-39`) |
| `music-checkinginstallation-req` | `music-checkinginstallation-rsp` | `result` = `"success"` if Samsung Music is installed and enabled, otherwise `"fail"` (`SMediaMessageManager.java:97-99`, `SMediaAppManager.java:112-119`) |
| `music-getsoundpath-req` | `music-getsoundpath-rsp` | `soundPath:"speaker"` (hard-coded, `SMediaAudioHelper.java:74-76`) |
| `music-setsoundpath-req` `{soundPath}` | `music-setsoundpath-rsp` | always `result:"fail"` (`setSoundPath` returns false, `SMediaAudioHelper.java:78-81`) |

---

## 4. Flow and timing

### Connection
* The watch is the SAP consumer and connects to us. `onServiceConnectionRequested` →
  `acceptServiceConnectionRequest` (only if the user is unlocked, `SAMusicProviderImpl.java:97-111`).
  `onServiceConnectionResponse` → `SMediaController.onDeviceConnectionStateChanged` →
  `start()` + `addSocket` (`SAMusicProviderImpl.java:113-129`, `SMediaController.java:342-348`).
* **The phone sends nothing on connect.** All state starts as "not allowed".
* Connection lost → `SMediaController.stop()` tears everything down (`SMediaController.java:293-297`).

### Typical session (the order the watch uses is UNKNOWN; this is what the phone allows)
```
W→P  capability-feature-ind / music-getattribute-req / music-devicename-req …  (dropped until subscribed!)
W→P  {"msgId":"music-mediachanged-req","value":"true","timeout":N}
P→W  music-mediachanged-ind   (title/artist/album/duration/image)
P→W  music-playstatechange-rsp (playstate, position)
P→W  music-queuechanged-ind
P→W  music-volumechange-rsp
P→W  music-appcountchanged-ind (result "true"/"false")
...  pushes on change (below)
W→P  {"msgId":"music-remotecontrol-req","action":"playpause","status":"pressed"}
W→P  {"msgId":"music-remotecontrol-req","action":"playpause","status":"released"}   (presumed)
P→W  music-playstatechange-rsp … (from the session callback)
W→P  {"msgId":"music-setattribute-req","volume":"up"}
P→W  music-setattribute-rsp ; later music-volumechange-rsp
W→P  {"msgId":"music-mediachanged-req","value":"false"}   (presumed, when the watch UI closes)
```

### When the phone pushes (event-driven, no polling)
Sessions come from `MediaSessionManager.getActiveSessions(notificationListenerComponent)` plus
`addOnActiveSessionsChangedListener(listener, component, mainHandler)`
(`mediasession/SMediaSessionHelper.java:396-418`). `MediaController.Callback` is registered on
every active controller (`:542-563`). On Samsung devices with API 30 or lower, only the
index-0 controller is used (`zeroIndexIsActive`, `:124-125`).

| trigger | sent |
|---|---|
| `onMetadataChanged` | `music-mediachanged-ind` (`SMediaController.java:205-208`) |
| `onPlaybackStateChanged` | `music-playstatechange-rsp` (pattern 1) (`:199-202`). **Also**, when `zeroIndexIsActive` is false (any non-Samsung phone or API > 30), the session helper first calls `findActive(false)` (`SMediaSessionHelper.java:227-240`). That fires `onActiveControllerSet`, which **always** calls `sendActiveMediaInfo` (`SMediaController.java:170-177`). So every state change re-sends the full snapshot including album art, and then the state again |
| active sessions changed | `findActive` → full snapshot (`SMediaSessionHelper.java:202-211,449-453`), plus `music-applist-rsp` and possibly `music-appcountchanged-ind` |
| `onQueueChanged` | `music-queuechanged-ind` |
| `onExtrasChanged` | `music-getattribute-rsp` |
| `onAudioInfoChanged` / volume broadcasts | `music-volumechange-rsp` |

There is **no periodic position update**. Position is only sent with state messages.

### Active-session selection (`SMediaSessionUtils.java:360-434`)
If there is one controller, use it. Otherwise use the one in `STATE_PLAYING` (3) with the
latest `lastPositionUpdateTime`. Otherwise use the non-playing one that has metadata and the
latest `lastPositionUpdateTime`. Packages in `assets/samusic/mediacontrol_phone.json` are ignored
(VoIP apps such as WhatsApp, Telegram, Meet and Zoom; Chrome; Samsung Internet; Gallery; Telecom …,
`util/SMediaAssetReader.java:28-80`, `data/SMediaAppDataManager.java:52-67`).

### Acks and errors
* Requests that get replies: capability, getattribute, setattribute, queue, applist,
  devicename, checkinginstallation, get/setsoundpath, playbackstate.
* **No reply:** mediachanged-req (it causes the snapshot instead), remotecontrol-req,
  queueitemselected-req, appselect-req.
* Errors: malformed JSON or exceptions are only logged (`SMediaController.java:478-480`).
  There is no error message on the wire. `result` is always `"success"` except for
  set/getsoundpath and checkinginstallation, and the `result` overloading in
  devicename-rsp and appcountchanged-ind. `reason` is always 0.

---

## 5. Mapping to the public Android API (for Watch Bridge)

Samsung uses only public `MediaSessionManager` / `MediaController` APIs gated by a
NotificationListener component (`util/SMediaDeviceHelper.java:41-53`). The exceptions are
the ear-protect index and `semGetCurrentDeviceType` (Samsung-only, with fallbacks). Our app,
which already has a NotificationListenerService, can do the same thing.

| wire | Android source |
|---|---|
| `appId` | `MediaController.getPackageName()` |
| `title` | `MediaMetadata.getString(METADATA_KEY_TITLE)` |
| `artist` | `getString(METADATA_KEY_ARTIST)` ?: `getString(METADATA_KEY_DISPLAY_SUBTITLE)` |
| `album` | `getString(METADATA_KEY_ALBUM)` |
| `duration` | `getLong(METADATA_KEY_DURATION)` (ms) |
| `image` | `getBitmap(METADATA_KEY_ALBUM_ART)` ?: `getBitmap(METADATA_KEY_ART)` → scale the longest side to 320 → JPEG q50 → `Base64.NO_WRAP` |
| `index` | `getLong("com.google.android.music.mediasession.METADATA_KEY_QUEUE_POSITION")` as a string, or `"-1"` |
| `audioId` | `PlaybackState.getActiveQueueItemId()` as a string |
| `playstate` | `PlaybackState.getState()`, with {0,1,2,6,7}→2 and others unchanged (3 = playing) |
| `position` | `PlaybackState.getPosition()` |
| `volume` | `MediaController.getPlaybackInfo().getCurrentVolume()` (fallback `AudioManager.getStreamVolume(STREAM_MUSIC)`) |
| `volumemax-state` | `AudioManager.getStreamMaxVolume(STREAM_MUSIC)` |
| `warning-volumemax-state` | non-Samsung fallback `max*2/3` |
| `earjack` | `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` contains type 3, 4, 8 or 22 |
| `repeat` / `shuffle` | Samsung Music extras only. Use `"repeatoff"` / `"off"`, or optionally map `MediaControllerCompat` repeat/shuffle modes (not done by Samsung) |
| queue `list` | `MediaController.getQueue()` → `QueueItem.getQueueId()`, `description.title`, `description.subtitle`. `appName` = `PackageManager` label |
| action `playpause`/`play`/`pause`/`forward`/`backward`/`fastforward`/`rewind`/`stop` | `controller.dispatchMediaButtonEvent(KeyEvent(action, KEYCODE_MEDIA_PLAY_PAUSE/PLAY/PAUSE/NEXT/PREVIOUS/FAST_FORWARD/REWIND/STOP))`, sending down then up as the watch sends them. Equivalent: `transportControls.play()/pause()/skipToNext()/skipToPrevious()/fastForward()/rewind()/stop()` on `"released"` or `"pressed"` (pick one so the action isn't applied twice) |
| volume `up`/`down` | `controller.adjustVolume(±1 / ADJUST_RAISE/LOWER, AudioManager.FLAG_SHOW_UI)` |
| mute `on`/`off` | `controller.setVolumeTo(0, FLAG_SHOW_UI)` / restore |
| `queueitemselected-req` | `transportControls.skipToQueueItem(id)` |
| push triggers | `MediaController.Callback.onMetadataChanged/onPlaybackStateChanged/onQueueChanged/onExtrasChanged/onAudioInfoChanged` and `OnActiveSessionsChangedListener` |

---

### Tested on a Galaxy Watch3 (2026-12-10 and 11, YouTube Music)

* Play, pause, next, previous (previous after the first seconds restarts the track, as the player
  does), picking a track from the queue (`music-queueitemselected-req`), volume up and down,
  mute and unmute all work.
* **Report the volume after it changed.** A session's `adjustVolume` lands a moment later, so
  reading it at once gave the old level and the watch lagged one step; Watch Bridge reports it
  0.3 s later.
* **But report mute and unmute at once.** The watch picks `mute:"on"` or `"off"` from the last
  volume it heard: with the report still waiting, two taps 0.6 s apart both sent `"on"`, and the
  second saved 0 as the level to restore. Watch Bridge now reports the new level straight away
  and never saves 0.
* **No repeat or shuffle buttons** on the watch for YouTube Music, so no repeat or shuffle
  requests either. Watch Bridge passes them on anyway, as the standard AndroidX/Media3 custom
  actions (`android.support.v4.media.session.action.SET_REPEAT_MODE` / `SET_SHUFFLE_MODE`), and
  reports what it last set: untested on a real watch.

## 6. Minimum viable phone implementation

1. Accept the `/system/music` connection on channel 100. Send and receive plain UTF-8 JSON
   with `send()` (no encryption).
2. Keep `subscribed=false` per connection. On `music-mediachanged-req`, set
   `subscribed = optString("value").equalsIgnoreCase("true")`. If true, immediately send
   `music-mediachanged-ind`, `music-playstatechange-rsp`, `music-queuechanged-ind`
   (an empty `list` is fine) and `music-volumechange-rsp`, then
   `music-appcountchanged-ind`.
3. While subscribed, push `mediachanged-ind` on metadata change, `playstatechange-rsp` on
   state change, and `volumechange-rsp` on volume change. Debouncing and art caching are
   optional improvements. Samsung itself re-sends art often.
4. `music-remotecontrol-req` → `dispatchMediaButtonEvent(KeyEvent(status=="pressed"?DOWN:UP, code(action)))`
   on the active controller. If there is no controller, use
   `AudioManager.dispatchMediaKeyEvent`.
5. `music-setattribute-req` → `adjustVolume`, mute or unmute, then reply with
   `music-setattribute-rsp`.
6. Cheap replies (send them even when unsubscribed, which is harmless):
   `capability-feature-ind`→`capability-feature-rsp` (gives the volume max the watch probably
   uses for its slider), `music-getattribute-req`→`-rsp`, `music-playbackstate-req`→
   `music-playstatechange-rsp`, `music-queue-req`→`music-queuechanged-ind`,
   `music-applist-req`→`music-applist-rsp` (count 1 or 0 with the active app),
   `music-devicename-req`→`-rsp`, `music-checkinginstallation-req`→`-rsp` (`"fail"`),
   `music-getsoundpath-req`→`soundPath:"speaker"`.
7. Ignore unknown msgIds silently, as Samsung does.

Example frames (exact keys; values illustrative):
```json
{"msgId":"music-mediachanged-ind","result":"success","reason":0,"appId":"com.spotify.music","index":"-1","audioId":"-1","title":"Song","artist":"Artist","album":"Album","duration":215000,"image":"/9j/4AAQ..."}
{"msgId":"music-playstatechange-rsp","result":"success","reason":0,"appId":"com.spotify.music","playstate":3,"position":42000}
{"msgId":"music-volumechange-rsp","result":"success","reason":0,"appId":"com.spotify.music","volume":7,"earjack":false}
{"msgId":"capability-feature-rsp","result":"success","reason":0,"appId":"","distinct-state":"true","warning-volumemax-state":10,"volumemax-state":15}
{"msgId":"music-getattribute-rsp","result":"success","reason":0,"appId":"","repeat":"repeatoff","shuffle":"off","volume":7,"earjack":false}
{"msgId":"music-queuechanged-ind","result":"success","reason":0,"appId":"com.spotify.music","appName":"Spotify","count":0,"list":[]}
{"msgId":"music-appcountchanged-ind","result":"true","reason":0,"appId":"com.spotify.music"}
{"msgId":"music-setattribute-rsp","result":"success","reason":0,"appId":""}
```

---

## 7. UNKNOWN / not determinable from the phone code

The watch side is `music-control-service` in `com.samsung.w-music-player` (Watch3 firmware R850XXU1DWK2).
Checked 2026-12-14 by strings only: its fixed requests are `capability-feature-ind {"distinct-state":"true"}`,
`music-applist-req {"iconRequired":"true"}`, `music-appselect-req {appId}`, `music-queue-req` and
`music-queueitemselected-req {queueID}`, all with string values. Not decompiled: music control works and the phone
accepts both forms, so the points below stay open and don't change what Watch Bridge sends.

* **What the watch sends, and in what order, on connect.** The phone code only shows what
  it accepts. It is not known which requests the Watch3 music controller issues (e.g.
  whether it sends `capability-feature-ind`, `music-getattribute-req` or `music-applist-req`
  before or after `music-mediachanged-req`), what `timeout` value it uses, or whether it
  ever sends `value:"false"`. A capture is needed.
* Whether `value` and `active` arrive as JSON booleans or strings. The phone accepts both.
* Whether the watch sends both `"pressed"` and `"released"` per tap, or only one. The phone
  handles each independently.
* How the watch uses `position`: whether it extrapolates locally while `playstate==3`. No
  timestamp or speed is sent. A periodic or extrapolated position push might improve the
  watch progress bar, but Samsung does not do it.
* What the watch does with `index`, `audioId`, `distinct-state`, `earjack`,
  `warning-volumemax-state`, `music-remoteinitexec-rsp` and `appcountchanged-ind`. Its UI
  behaviour is not visible here.
* Maximum accepted frame size or album-art size on the watch side. Samsung sends ~320 px
  JPEG q50 base64 (typically tens of KB). Fragmentation is handled below this layer.
* Whether the watch tolerates a reply to a request that arrives before it subscribed.
  Samsung drops those replies (pattern-0 gate), so the watch must cope with silence, but an
  early reply has never been observed.
* The exact intent of `watchmode` `"remote"` vs `"local"` (probably whether the watch is
  controlling the phone or playing its own music). The `"remote"` reply path looks broken
  in Samsung's code (3.3).
* The Samsung-only ear-protect index value (`AudioManagerFactory.get().getEarProtectLimitIndex`)
  was not traced further.
