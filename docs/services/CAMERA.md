# Camera remote: `/wearable/cameracontrol` (ch 127), phone = provider

> **Status: implemented without the live preview** (section 7's minimum set, plus touch
> focus). Protocol and state: `CameraRemote.java` (tests: `CameraTests.java`). Phone side:
> `app/.../CameraBridge.java` and `CameraActivity.java` (Camera2, no library), which opens
> over the lock screen, saves to `DCIM/Camera` and sends the thumbnail over SAFT. The
> live preview on the watch is `CameraVideo.java` (section 6.2), off by default. Not supported
> (logged as unhandled): video recording, burst. **Works on a real Galaxy Watch3** (SM-R850, Camera Controller 1.1.16, 2026-12-28):
> shutter, timer, thumbnail and live preview; without the preview, section 4.5. A user confirmed the shutter and the live
> preview on an SM-R840 too (0.1.6, issue 27). Zoom can't be controlled
> from that version of the watch app. Switching cameras works (a quick, straight swipe up or down on the watch); flash is not tried yet.
> The app isn't in the Watch3 firmware R850XXU1DWK2 and the Galaxy Store no longer offers it
> (FINDINGS §71, §81). A watch without it needs the package file (`com.samsung.cameracontroller`,
> `.tpk`), which Watch Bridge can install (INSTALL.md).

Source: decompiled `gearnplugin.apk` (jadx). Paths are relative to
`re/plugin-src/sources/com/samsung/accessory/saproviders/sacameracontrolprovider/`
(abbreviated `CC/`), where `re/` is the session scratchpad `re/` directory. Line numbers
are from the default jadx output. Tags: **VERIFIED** (read in code), **INFERRED**
(reasoned from code), **UNKNOWN** (not visible in the phone APK). Section 4.5 is from the
watch app itself, decompiled.

## 0. Bottom line

* **The plugin does not drive the camera itself.** It is a **relay** between the SAP
  socket and the **Samsung Camera app** (`com.sec.android.app.camera`). Samsung Camera
  binds to the plugin over a private AIDL (`ICameraControlAidl` and
  `ICameraControlAidlCallback`) and does all the camera work. Watch commands become AIDL
  callbacks into the camera app. Camera events become JSON messages to the watch.
  VERIFIED (`CC/ServiceConnection.java:564-728`, `CC/AidlStubBinder.java`).
* **The live preview does NOT travel over SAP.** The phone opens a **Wi-Fi Display
  (Miracast) session to the watch**. The watch is the sink, found by its Wi-Fi MAC. The
  plugin uses hidden Samsung `DisplayManager.sem*` APIs with a Samsung-only mode `15`.
  Samsung Camera then renders its preview onto the remote **480x640 Presentation
  display**. VERIFIED (`CC/WifiDisplayCtrl.java:333-385`,
  `CC/ProviderServiceImpl.java:761-780`). There are no preview-frame messages on ch 127.
  The preview format, fps and codec are those of the Samsung WFD stack (UNKNOWN; standard
  WFD would be H.264 in MPEG2-TS over RTP).
* **The captured-photo thumbnail goes over SAFT** (`SAFileTransfer.send`), not ch 127. It
  is a JPEG: the camera's bitmap scaled to 1/2, rotated 90 degrees, quality 100
  (`CC/ServiceConnection.java:957-1025`).
* **On a non-Samsung phone nothing of the Samsung path works:**
  * `SemFloatingFeature` (`SEC_FLOATING_FEATURE_CAMERA_SUPPORT_CONTROLLING_WATCH`) does
    not exist.
  * The Samsung Camera app does not exist.
  * `DisplayManager.semConnectWifiDisplay` and the other `sem*` calls do not exist.
  * The AIDL permission is signature|privileged.
* **Watch Bridge can still speak the ch-127 JSON protocol** and drive its own Camera2
  session (shutter, timer, flash, zoom, lens switch, thumbnail). **The watch-side live
  preview needs a Wi-Fi Display source.** Third-party apps cannot open one through public
  API (section 6).

## 1. Framing on channel 127

* Service profile (`res/XpG.xml`, aapt2 dump):
  * `id="/wearable/cameracontrol" name="cameracontrol" role="provider" version="1.0.1"`;
  * `serviceImpl=...ProviderServiceImpl`;
  * `serviceChannel id=127 dataRate="low" priority="low" reliability="enable"`;
  * transports `TRANSPORT_BT` and `TRANSPORT_WIFI`.

  VERIFIED. Reliability "enable" means the reliable data-frame body
  (`docs/services/SAP-REGISTRY.md`).
* **Each SAP message is one UTF-8 JSON object** `{"msgId":<string>, "value":<...>}`.
  VERIFIED.
  * **Phone to watch:** built in `ServiceConnection.mInnerHandle`
    (`CC/ServiceConnection.java:209-287`) and sent with **plain `send()`, not
    `secureSend()`**:
    `serviceConnection.send(serviceConnection.providerServiceImpl.getServiceChannelId(0), bytes);`
    (`:281`). The bytes are `jSONObject.toString().getBytes()` (`:273`).
  * `value` is typed by the overload used: int (`what=1`), double (`2`), String (`3`) or
    boolean (`4`) (`:222-272`).
  * **A null or empty String value omits the `value` key entirely**:
    `if (string2 != null && string2.length() > 0) { jSONObject.put("value", string2); }`
    (`:253-258`). Most notifications are therefore `{"msgId":"on-picture-taken"}`.
  * Several String values are themselves JSON text (a string containing JSON, not a
    nested object), for example `on-set-preview-state` (section 3.2).
* **Watch to phone:** `onReceive` does `new String(bArr)`, then
  `jSONObject.getString("msgId")` and `jSONObject.optString("value")` (`:361-392`).
  * `optString` turns a nested object into its JSON text. Structured values
    (`MAC`/`closeReopenPopup`, `touchX`/`touchY`, `popupType`/`popupShown`) are then
    re-parsed with `new JSONObject(str2)`. Either a nested object or a JSON string works.
    VERIFIED.
* **Who connects.** The watch normally connects; the phone is the provider and accepts
  (`CC/ProviderServiceImpl.java:464-471`). The plugin can also connect itself.
  * When Samsung Camera starts or stops (broadcasts `com.sec.android.app.camera.ACTION_CAMERA_START`
    and `_STOP`), it calls `findPeerAgents()`, then `requestServiceConnection(peer)` for
    `transportType == 2` (`:298-321,444-461`). It then sends `on-normal-camera-started` or
    `on-normal-camera-stopped`. VERIFIED.

## 2. Watch -> phone messages (complete list from `parseReceivedMessageFromConsumer`, `CC/ServiceConnection.java:408-729`)

AIDL codes are `AidlCallbackList.MESSAGE_TYPE_*` (`CC/AidlCallbackList.java`). Some
call sites use unrelated `SportTypeConstants` or `Constants` names that happen to have
the same numeric value. The values below are resolved.

| msgId | value | plugin action | VERIFIED line |
|---|---|---|---|
| `notify-camera-controller-app-launched` | watch **Wi-Fi MAC** (plain string) | stores MAC; `checkFoldstate()`; `checkPhoneState()`; wakes screen if off; else launches Samsung Camera (or sends `camera-is-opened` if the camera is already in front and the first-time popup is pending, or AIDL 10005 if it is already bound) | :414-457 |
| `request-camera-start` | `{"MAC":"<mac>","closeReopenPopup":<int>}` | same as above, then `launchCameraWithScreenLockCheck()` | :458-483 |
| `request-wfd-on` | none | `Settings.Global wifi_display_on=1`, restart the WFD scan (`semStartScanWifiDisplays(1)`), dismiss the black presentation | :484-496 |
| `request-wfd-disconnect` | none | unless mirroring to another device: `semDisconnectWifiDisplay()`, `wifi_display_on=0`, AIDL 10000 (close camera) | :497-512 |
| `notify-popup-shown` | `{"popupType":int,"popupShown":int}` | stored (controls the "camera already open" popup) | :513-543 |
| `notify-camera-controller-widget-launched` | none | starts `com.samsung.cameracontroltestactivity/.MainActivity` (test leftover) | :544-552 |
| `notify-mac-address` | MAC string | stores MAC | :553-562 |
| *(the rows below need the camera bound; if not bound: logged and dropped, `:564-567`)* | | | |
| `request-camera-terminate` | none | AIDL 10000 `requestCameraTerminate()` | :568-572 |
| `request-take-picture` | none | 10001 `requestTakePicture()` | :573-577 |
| `request-start-recording` | none | 10002 | :578-582 |
| `request-pause-recording` | none | 10003 | :583-587 |
| `request-resume-recording` | none | 10023 | :588-592 |
| `request-stop-recording` | none | 10004 | :593-597 |
| `request-current-states` | none | 10005 `requestCurrentStates()` (camera answers `on-set-current-states`) | :598-602 |
| `request-switch-to-photo` | none | 10024 | :603-607 |
| `set-lens-state` | (ignored) | 10011 `setLensState(null)`: sent **without** a Bundle, so the camera receives null, which is effectively a **toggle** (INFERRED) | :608-612 |
| `set-flash-state` | string | 10012 `setFlashState(value)`, Bundle key `flash-state` | :613-619 |
| `set-timer-state` | string | 10021 `setTimerState(value)`, Bundle key `timer-state` | :620-626 |
| `request-cancel-timer` | none | 10025 | :627-631 |
| `request-start-burst` / `request-stop-burst` | none | 10029 / 10030 | :632-641 |
| `set-zoom-level` | number as string | 10013 `setZoomLevel(Double.parseDouble(value))` | :642-648 |
| `set-touch-focus` | `{"touchX":double,"touchY":double}` (both must be > 0) | 10022 `setTouchFocus((float)x,(float)y)` | :649-682 |
| `notify-success-mirroring` | none | log only | :683-686 |
| `notify-provider-launched` / `notify-provider-terminated` | none | 10014 / 10015 | :687-696 |
| `notify-camera-controller-app-terminated` | none | 10017 | :697-701 |
| `notify-camera-controller-widget-terminated` | none | 10020 | :702-706 |
| `request-angle-change-event` | int as string | 10032 `requestAngleChangeEvent(int)` | :707-713 |
| `request-stop-single-take-capture` | none | 10035 `requestStopCapture()` | :714-718 |
| `increase-zoom-value` / `decrease-zoom-value` | none | 10033 / 10034 (bezel or step zoom) | :719-724 |
| `is_phone_storage_available` | none | 10037 `isPhoneStorageAvailable()` | :725-728 |
| `notify-app-version` | `{"appVersion":1}` | **not in any decompiled plugin**: ignored, no answer; the watch app has no handler for one | — |

* **String vocabularies are opaque to the plugin.** It passes them straight to and from
  Samsung Camera. This covers the flash and timer state strings, `modeName`, the
  `on-set-current-states` JSON, the `on-error` strings and the lens values. Section 4.5 has
  them from the watch app.
* Touch coordinates: preview pixels (section 4.5). The plugin only checks `> 0`.

## 3. Phone -> watch messages

### 3.1 Sent by the plugin itself (`CC/ServiceConnection.java`, `CC/ProviderServiceImpl.java`)

| msgId | value | when | line |
|---|---|---|---|
| `phone-camera-not-support-controller` | none | `SEC_FLOATING_FEATURE_CAMERA_SUPPORT_CONTROLLING_WATCH` is false | SC:773-777 |
| `phone-video-call` | none | a video call is ongoing | SC:783-787 |
| `phone-mirrored-with-other` | none | WFD is busy with another sink, or Wi-Fi Direct is already a group client | SC:788-797 |
| `camera-is-opened` | none | the camera is already in front; first-time "reopen" popup | SC:436-439 |
| `on-wfd-frequency` | **int**: the phone's current Wi-Fi STA frequency in MHz (`WifiInfo.getFrequency()`, -1 becomes 0) | before each camera launch, and on `onCameraStarted` | SC:812-816; `CC/WifiDisplayCtrl.java:136-152` |
| `screen-locked` / `screen-unlocked` | none | after launch: secure keyguard locked or not | SC:756-762 |
| `on-normal-camera-started` / `on-normal-camera-stopped` | none | the user opened or closed Samsung Camera on the phone | PSI:298-321,482-506 |
| `on-folded-device-state` | `true` (boolean) | foldable is folded at app launch | PSI:700-704 (bad-code body) |
| `on-fold-state` | `"opened"` | a Flip was unfolded | PSI:730-737 |
| `camera-af-supported` | int 1/0 | after a lens change: front camera has `CONTROL_AF_MODE_AUTO` (via Camera2 characteristics of id "1"); back camera is always 1 | SC:829-834; PSI:800-826 |
| `file-transfer-failed` | int SAFT error code | thumbnail transfer failed | SC:193-198 |

(SC = ServiceConnection.java, PSI = ProviderServiceImpl.java.)

### 3.2 Relayed from Samsung Camera AIDL calls (`CC/AidlStubBinder.java`)

| AIDL call from camera | msgId to watch | value | line |
|---|---|---|---|
| `onCameraStarted(json{"cameraVersion","apiVersion"})` | `on-camera-started` (then `on-wfd-frequency`) | none | :52-100 |
| `onCameraTerminated()` | `on-camera-terminated` (also pauses WFD and shows a black presentation) | none | :106-113 |
| `onPictureTaken(path)` | `on-picture-taken` | none (the path is not forwarded) | :118-124 |
| `onStartRecording/onPauseRecording/onResumeRecording/onStopRecording` | `on-start-recording` / `on-pause-recording` / `on-resume-recording` / `on-stop-recording` | none | :129-168 |
| `onSetCurrentStates(json)` | `on-set-current-states` | the camera's JSON **string**, verbatim; then `camera-af-supported` (from `lensState`) | :173-203 |
| `onSetCameraState(mode, supported, ts)` | `on-set-camera-state` | `"{\"modeName\":s,\"isSupported\":int,\"timestamp\":int}"` | :210-224 |
| `onSetPreviewState(w,h)` | `on-set-preview-state` | `"{\"previewWidth\":int,\"previewHeight\":int}"` | :228-241 |
| `onSetLensState(s)` | `on-set-lens-state` | `"front"`/`"back"`; then `camera-af-supported` | :245-259 |
| `onSetFlashState(s)` | `on-set-flash-state` | string | :265-270 |
| `onSetTimerState(s)` | `on-set-timer-state` | string | :277-282 |
| `onTimerStart()` / `onCancelTimer()` | **`on_timer_start`** (underscores) / `on-cancel-timer` | none | :289-306 |
| `onSetOrientationState(int)` | `on-set-orientation-state` | int | :311-317 |
| `onBurstModeStart()` / `onBurstModeStop()` | `on-start-burst` / `on-stop-burst` | none | :322-341 |
| `onPictureTakenCount(int)` | `on-count-burst` (only while in burst mode) | int | :346-354 |
| `onUpdateThumbnail(Bitmap)` | `on-update-thumbnail`, **then** SAFT file send | none | :360-377 |
| `onUpdateThumbnail2(Bitmap,int)` | `on-update-thumbnail2`, then SAFT | int (meaning UNKNOWN) | :517-533 |
| `onPresentationInitialized()` | `on-presentation-initialized` | none | :384-390 |
| `onSetZoomLevel(double)` | `on-set-zoom-level` | double | :395-401 |
| `onSetZoomRange(min,max,step)` | `on-set-zoom-range` | `"{\"zoomMin\":d,\"zoomMax\":d,\"zoomStep\":d}"` | :540-552 |
| `onStartCapture/onCancelCapture/onStopCapture` | `on-start-capture` / `on-cancel-capture` / `on-stop-capture` | none | :412-440 |
| `onStart/Lock/CompleteQuickTakeRecording` | `on-start-quick-take-recording` / `on-lock-quick-take-recording` / `on-complete-quick-take-recording` | none | :445-473 |
| `onSetSupported(bool)` | `on-set-supported` | boolean | :484-489 |
| `onSetDisplayRotation(int)` | `on-display-rotation` | int | :494-499 |
| `onSetSpecificStates(json)` | `on-set-special-states` | string | :504-512 |
| `onError(s)` | `on-error` | string | :558-563 |
| `getVersion()` | — | returns 5 | :478-480 |
| `isSupportWatchApi(i)` | — | `return i <= 5;` | :406-408 |

* `ServiceConnection` also declares JSON key names that the camera presumably uses
  inside `on-set-current-states` and `on-set-special-states` (`CC/ServiceConnection.java:40-56`):
  `capturePath, flashState, isSupported, lensState, modeName, popupShown, popupType,
  previewHeight, previewWidth, recordingFilePath, thumbnailPath, timerState, timestamp,
  zoomLevel, zoomMax, zoomMin, zoomStep`.
  * Which of these keys are in `on-set-current-states` is INFERRED; only `lensState` is
    read by the plugin.
* Declared but never sent: `tizen-svc-msg-camera-app-started/terminated` (used only in
  the AsyncTask retry `:51`), `wfd-disconnected`, `request-wifi-display-on`.

### 3.3 Thumbnail (VERIFIED, `CC/ServiceConnection.java:912-1025`)
```java
matrix.postRotate(90.0f);
Bitmap createScaledBitmap = Bitmap.createScaledBitmap(bitmap, bitmap.getWidth() / 2, bitmap.getHeight() / 2, true);
Bitmap.createBitmap(createScaledBitmap, 0, 0, ..., matrix, false).compress(Bitmap.CompressFormat.JPEG, 100, fileOutputStream);
```
* The file is `<filesDir>/thumb_<currentTimeMillis>.jpg`, sent by
  `saFileTransfer.send(peerAgent, path)` on a background thread (`:933`).
* SAFT is bound to this agent (`new SAFileTransfer(this.providerServiceImpl, listener)`,
  `:303`). It runs over `/system/filetransfer` (see
  `services/filetransfer/Saft.java`).
* The `on-update-thumbnail` message is sent **before** the file.
* The source bitmap size is whatever Samsung Camera supplies (UNKNOWN). Our version
  should produce a small JPEG; 1/2 of a camera-thumbnail-sized bitmap is probably about
  320x240 or smaller (INFERRED).
* On failure the watch gets `file-transfer-failed` with the SAFT error code.

## 4. Flows (VERIFIED from code, ordering partly INFERRED)

### 4.1 Watch opens Camera Controller
1. Watch -> `notify-camera-controller-app-launched` (value = MAC), or
   `request-camera-start` `{"MAC","closeReopenPopup"}`.
2. The phone runs `checkPhoneState()`: Samsung feature flag, no video call, not
   mirroring elsewhere, not a Wi-Fi Direct client. Otherwise it sends one of the
   `phone-*` error messages and stops.
3. If the screen is off, `semWakeUp` (`PSI:598-613`), then launch on `SCREEN_ON`.
4. `launchCameraWithScreenLockCheck()` (`SC:738-763`):
   * send `on-wfd-frequency`;
   * start `com.sec.android.app.camera/.Camera` with action MAIN, category LAUNCHER,
     extras `from_watch=true` and `isSecure=true` if keyguard-secure. Flags
     `0x10008000` (NEW_TASK|CLEAR_TASK) when the camera is not in front
     (`CC/WifiDisplayCtrl.java:174-216`). With `closeReopenPopup==1` the extras
     `activity_name="com.sec.android.app.camera.shootingmode.photo"` and
     `camerafacing="back"` are added;
   * over the keyguard it also calls `ActivityManager.semKeepKeyguardWaitingForActivityDrawn`;
   * then send `screen-locked` or `screen-unlocked`.
5. Samsung Camera binds AIDL (`onBind`, `PSI:386-408`) and calls
   `onCameraStarted({"cameraVersion","apiVersion"})`. The phone resumes WFD and sends
   `on-camera-started` and `on-wfd-frequency`. It gives the camera the provider version
   `"1.0.16"` (AIDL 10031).
6. Camera state pushes follow (`on-set-lens-state`, `on-set-flash-state`,
   `on-set-zoom-range`, `on-set-preview-state`, ...). The watch may ask
   `request-current-states`.

### 4.2 Preview (Wi-Fi Display; VERIFIED phone side)
1. Watch -> `request-wfd-on`. Phone: `wifi_display_on=1`, `semStartScanWifiDisplays(1)`.
2. `DisplayDeviceListReceiver` (`CC/DisplayDeviceListReceiver.java:60-123`) receives
   `WIFI_DISPLAY_STATUS_CHANGED` while idle. It walks `semGetWifiDisplayStatus().getDisplays()`
   for an available display whose `getDeviceAddress()` equals the watch MAC, then calls
   `START_MIRRORING` -> `connectWifiDisplay(mac)`:
   * API <= 30: `semConnectWifiDisplay(15, mac)`;
   * later: `SemWifiDisplayConfig.Builder().setP2pConnection(mac).setMode(15)`
     (`CC/WifiDisplayCtrl.java:349-365`).
3. Active state 2 (connected) gives `SCM_CONNECTED`. When the presentation display of
   the remote route is exactly 480x640 (`PSI:761-780`), the camera gets AIDL 10018
   `notifySuccessMirroring(deviceName)` and draws its preview on that display. A timer
   polls every 100 ms until the display turns portrait (`PSI:328-377`).
4. Camera closed: `pauseWFD()` shows a black `Presentation` on the remote display and
   calls `semSetScreenSharingStatus(7)`. Resume uses status `6` (`SC:394-406`;
   `CC/WifiDisplayCtrl.java:472-493`).
5. SAP lost, or watch `request-wfd-disconnect`: disconnect WFD, `wifi_display_on=0`,
   close the camera (`SC:326-353,497-512`).

**Preview format:** never touches the plugin. The display is 480x640 portrait
(VERIFIED). Codec, bitrate and fps are UNKNOWN (Samsung WFD stack; Miracast normally
uses H.264 in MPEG2-TS over RTP, with RTSP control on TCP 7236).

### 4.3 Shutter
* Watch -> `request-take-picture`. Camera: `on-start-capture`, then `on-picture-taken`,
  then `on-update-thumbnail` plus a SAFT JPEG (and/or `on-update-thumbnail2`). Exact
  order and which events Samsung Camera emits per mode are UNKNOWN. Timer, burst and
  recording follow the same pattern with their `on-*` events (section 3.2).

### 4.4 Seen on a real watch without a preview (issue 27)
A Galaxy Watch3 SM-R840 (firmware R840XXU1DWK2) with a Motorola phone on Android 16. Three
builds, one reported trace each; the watch never sent `request-take-picture`.

| Our build | From the watch, after the launch | Camera screen closed after |
|---|---|---|
| as released | `notify-app-version` `{"appVersion":1}`, `request-wfd-on` | about 29 s |
| `notify-app-version` sent back | the same, then `request-switch-to-photo` twice | about 7 s |
| also states for `request-switch-to-photo` | the same, `request-switch-to-photo` once | about 20 s |

The cause was ours: `on-set-current-states` had no `isSupported`, so the watch said the mode isn't
supported and offered "Switch to Photo", which sends `request-switch-to-photo` (section 4.5).

With 0.1.6 the shutter works on that watch and phone, with and without the preview (the user's report, 2026-12-29).

### 4.5 What the watch app does (Camera Controller 1.1.16, decompiled; VERIFIED unless noted)
**`on-set-current-states` decides whether there is a shutter.** The watch reads these keys; a number
that is missing counts as 0:

| Key | Meaning |
|---|---|
| `isSupported` | 0: "%s mode isn't supported" with a "Switch to Photo" button, no shutter. Must be 1 |
| `modeName` | `Photo`, `Video`, `Pro`, `Night`, `Single take photo`, ... (capital first letter) |
| `lensState`, `timerState` | as `on-set-lens-state`, `on-set-timer-state` |
| `zoomLevel`, `zoomMin`, `zoomMax`, `zoomStep` | whole **percent**: 100 = 1x. The step is ignored (always 10) |
| `previewWidth`, `previewHeight` | as the sensor has them, landscape (640, 480). The watch turns them and scales its touch points to the turned size, so 480x640 |
| `isStorageAvailable` | 2 or 3: "clear some space on your phone" |
| `callStatus` | `call_state_on` during a call |
| `orientation` | optional, 0/90/180/270 |

The watch resets its zoom level to 100 on this message and on `on-set-zoom-range`, so
`on-set-zoom-level` goes after both.

**The spinner.** Until the Wi-Fi Display plays, the watch shows a spinner, and after 30 s "Couldn't load
preview" with "Retry" (which sends `request-camera-start`). `on-presentation-initialized` doesn't end
it: without video it puts the app in a state where it ignores the shutter. What does:
1. `on-camera-started`: ends the "waiting for the camera" state, in which step 2 shows no popup.
2. `on-camera-terminated`: shows the "camera closed" popup, which removes the spinner and its timer.
3. `on-camera-started`: removes the popup, and cancels the 60 s display timer that step 2 started or
   restarts the display without an error message.
4. `on-set-current-states` with `isSupported` 1: makes the shutter button.

`CameraRemote.started()` does this when there will be no live preview (section 6.2), or when it fails. On the SM-R850 the shutter was there at
once and still worked 106 s later, and again after closing and reopening the app. The watch still
sends `request-wfd-on` and needs no answer.

**Vocabularies**
* Flash: `on`, `off`, `auto_on`, `auto_off`; the button goes off -> `auto_off` -> on -> off.
* Timer: `0`, `2`, `5`, `10`.
* `on-error`: `changing_shooting_mode_not_available`, `thumbnail_error_occurred`,
  `recording_is_not_in_progress`, `capture_not_available`, `recording_not_available`,
  `zoom_not_available`. Others are ignored.

**Zoom from the watch is off in this version.** The functions that connect the bezel and pinching
to zoom are empty, and nothing creates the zoom buttons. Turning the bezel on the SM-R850 sent nothing.

## 5. Samsung dependencies (each one blocks the stock path on a non-Samsung phone)
1. `SemFloatingFeature SEC_FLOATING_FEATURE_CAMERA_SUPPORT_CONTROLLING_WATCH`
   (`SC:157`). On a non-Samsung phone the class is missing, so `ServiceConnection` would
   not even initialise.
2. Samsung Camera (`com.sec.android.app.camera`) with the watch-control AIDL client.
   * The binding is protected by permission
     `com.samsung.accessory.saproviders.sacameracontrolprovider.CAMERA_CONTROLLER_PROVIDER`,
     `protectionLevel=0x3` (signature|privileged) (manifest).
3. Hidden APIs:
   * `DisplayManager.semConnectWifiDisplay`, `semStartScanWifiDisplays`,
     `semGetWifiDisplayStatus`, `semPauseWifiDisplay`, `semSetScreenSharingStatus`;
   * `SemWifiDisplayConfig`;
   * `Settings.Global wifi_display_on` (needs WRITE_SECURE_SETTINGS);
   * `PowerManager.semWakeUp`;
   * `SemWindowManager.FoldStateListener`;
   * `ActivityManager.semKeepKeyguardWaitingForActivityDrawn`;
   * broadcasts `com.sec.android.app.camera.ACTION_CAMERA_START/STOP`.
4. `ActivityManager.getRunningTasks(1)` to test whether the camera is in front. This is
   restricted to the caller's own tasks since API 21.
5. Not Samsung-specific but needed: SAFT for the thumbnail, and the watch's Wi-Fi MAC
   (sent by the watch).

There is **no** `isSecDevice()` gate in this package. The gates are items 1-3.

## 6. What Watch Bridge (third-party, Android 17, non-Samsung) can do

### 6.1 Control plane: fully replicable (INFERRED as workable; protocol VERIFIED)
* Register a ch-127 provider (reliable framing, plain send). Parse `{"msgId","value"}`
  and answer with the same vocabulary.
* Replace "launch Samsung Camera plus AIDL" with **our own Camera2
  session** inside our own Activity:
  * `request-take-picture` -> `CameraCaptureSession.capture` (Camera2) -> `on-start-capture`,
    `on-picture-taken`, `on-update-thumbnail` plus a SAFT JPEG built the Samsung way.
  * `set-flash-state` -> `ImageCapture.setFlashMode`.
  * `set-timer-state`/`request-cancel-timer` -> our own countdown, then `on_timer_start` /
    `on-cancel-timer`.
  * `set-zoom-level`/`increase-`/`decrease-zoom-value` ->
    `CameraControl.setZoomRatio`, echoing `on-set-zoom-level`.
  * Report `on-set-zoom-range` from `ZoomState` min/max.
  * `set-lens-state` -> toggle `CameraSelector`, echoing `on-set-lens-state`
    "front"/"back" and `camera-af-supported`.
  * `set-touch-focus` -> `FocusMeteringAction`.
  * Recording -> `VideoCapture`/`Recorder` (pause/resume supported).
  * `request-camera-terminate` -> close the session and send `on-camera-terminated`.
* Answer `request-current-states` with `on-set-current-states`. The JSON keys we would
  use are INFERRED from section 3.2. **The value strings the Tizen app expects for flash,
  timer and mode are UNKNOWN.** They must be captured from a real Samsung phone, or read
  from the watch's camera-controller widget.
* Send `on-wfd-frequency` 0 or the real STA frequency, `screen-unlocked`, and
  `on-camera-started`.
* If preview is impossible, consider answering the launch with
  `phone-camera-not-support-controller`: that is what Samsung sends on unsupported
  Samsung phones. Whether the watch then allows shutter-only use is UNKNOWN; probably it
  shows "not supported" and exits.

### 6.2 Live preview (works on a real SM-R850, 2026-12-28)
The watch is an ordinary Miracast sink, and accepts an ordinary app as the source. What it needs, from
the watch app, `wfd-manager`, `libmmfwfdsink` and its settings `mmfw_wfd_sink.ini` (firmware
R850XXU1DWK2), VERIFIED unless noted:

1. **A Wi-Fi Direct group that the phone owns** (the watch does nothing as owner). The watch listens
   after `on-wfd-frequency`; its Wi-Fi Direct MAC is in `notify-camera-controller-app-launched` and
   `request-camera-start`. As for file transfers (docs/re/WIFI-DIRECT.md): `discoverPeers`, `connect`
   with intent 15. The watch can't be found while it is still in an old group, which can outlive the
   app: `WifiP2pGroup` leaves that first.
2. **The phone's Wi-Fi Display port.** The watch connects to the RTSP port in the phone's WFD
   information element, 0 if there is none. Setting that element (`WifiP2pManager.setWfdInfo`) needs
   the system permission `CONFIGURE_WIFI_DISPLAY`, but Android itself announces port 7236 while the
   user has "Wireless display" on (`wifi_display_on`). So the user must turn that on; the app listens
   on 7236 (`WfdSource`). Not tried with it off.
3. **RTSP.** The watch app uses the sink's "connection optimization": after M1 (`OPTIONS`) it goes
   straight to `SETUP` and, 2 s later, `PLAY`, without asking for or being told the formats. The sink
   answers M16 keep-alives (`GET_PARAMETER`).
4. **Video**: H.264 baseline in an MPEG transport stream over RTP (payload type 33) to the port in
   `SETUP` (19006). No audio is needed, and no HDCP. The sink's own limits: 15 fps, 300-700 kbit/s.
5. **On its side**: 480x360 with the upright picture turned a quarter to the left. The sink's "enable
   portrait display" turns every picture by three quarters, to fill the
   360x480 area the watch app shows it in (the 360x360 screen cuts 60 off the top and bottom).
   480x360 isn't in the sink's list (only 640x480, which works too), but the SM-R850 shows it.
6. **Marked early**. The sink times frames from when its clock started, then restarts the clock at
   the first frame, once its decoder is ready (`enable reset basetime`), so every frame is shown late
   by the time between. `RtpTsPacker.early` takes 1 s off the PTS, over the first 5 s. On the
   SM-R850 the picture got jerky from 1.2 and 1.4 s (`video sink max lateness` 20 ms). With 1 s off,
   the user put the delay at about 1 s, from about 5 s without it.

`CameraVideo` draws the camera screen's own preview (`TextureView.getBitmap`) on the encoder's
surface, so lens changes and zoom need nothing extra; `RtpTsPacker` packs it. On the SM-R850 the picture
is first sent 5.8 s after the watch asks for the camera (one run: finding the watch 2.0 s, the group
0.6 s, the watch's own wait 2 s); the user saw it after about 9 s, so the rest is on the watch. Finding
the watch took 4 to 5 s with `discoverPeers`, which scans every channel first; `WifiP2pGroup` uses
`discoverPeersOnSocialChannels` where the phone has it (Android 13), and the full search after 4 s. Pictures can be taken meanwhile; the video goes on. If it can't start within
28 s the watch gets its shutter without it (4.5; the watch gives up at 30 s).

The lens can be switched with the preview on; the video goes on.

If the video ends while it plays, `CameraRemote.previewLost` waits 2 s and sends `on-camera-started`
and `on-wfd-frequency` again, up to three times: on `on-camera-started` the watch app sets up its
display again if its mirroring state is none or disconnected (decompiled 1.1.16; not yet tried on a
watch). The correction in 6 is a setting, "Live preview delay correction".

Leaving the watch app with Home only pauses it: it sends nothing and keeps the video session, so the
phone's camera stays on until Close on the phone or Back on the watch (seen on a Watch3).

**Phones without a wireless display switch.** Some have none that stays on: a de-Googled Motorola Razr 50
Ultra (Android 16), where the preview works with an SM-R840 (issue 27, the user's report). There:
* Turn it on from a computer with `adb shell settings put global wifi_display_on 1`, and check it with
  `adb shell settings get global wifi_display_on` (1 = on). Put 0 to turn it off again.
* A restart of the phone turns it off, and so does closing Motorola's Smart Connect wireless display screen, so it may
  have to be set again before each use. While it is off, the log says "no live preview: the phone's
  wireless display is off".
* Don't connect to the watch from the phone maker's cast screen. Watch Bridge connects by itself, and
  needs the "Nearby devices" permission for it.
* Watch Bridge can't set it itself: that needs `WRITE_SECURE_SETTINGS`, which Android doesn't give to
  ordinary apps.

Still open: whether tap to focus hits the right spot; phones whose Android has no wireless display at
all (Pixels, INFERRED).

### 6.3 Android background-camera rules: implications
* Camera is a **while-in-use** permission. A `foregroundServiceType="camera"` service
  (needs `FOREGROUND_SERVICE_CAMERA` plus the `CAMERA` runtime permission) can open the
  camera only if it was started while the app was in the foreground, or through one of
  the exemptions. A service started from background because a Bluetooth/SAP message
  arrived does not get camera access. (Platform rule since Android 11/14; INFERRED to
  still hold on 17.)
* **Implication: on `request-camera-start`, Watch Bridge must bring up its own camera
  Activity**, exactly as Samsung brings Samsung Camera to the front.
  * This needs a background-activity-launch exemption. A **CompanionDeviceManager
    association with the watch** is the documented exemption for launching activities
    in response to a paired device (INFERRED; verify on 17). Fallbacks are
    `SYSTEM_ALERT_WINDOW` or a full-screen-intent notification.
  * Over the lockscreen use `setShowWhenLocked(true)` and `setTurnScreenOn(true)`.
    Samsung's `semWakeUp` and secure-camera hooks are unavailable. Photos taken while
    locked should be treated like a secure camera: no gallery browsing.
  * While that Activity is visible, a camera-type FGS may also be started to keep the
    session alive during short focus loss. The session must stop when the Activity
    leaves the foreground for good.
  * If the screen is off and the device is locked, the first `request-camera-start` may
    therefore show UI on the phone. That matches Samsung's behaviour, which launches the
    camera activity over the keyguard.
  * Android can stop and restart the Activity while the display turns on (seen on Android 17,
    Xiaomi, with the phone locked), so a stop in its first 3 s closes the camera only if the
    Activity isn't back within 1.5 s.

## 7. Minimum useful set (Watch Bridge v1)
1. Accept the ch-127 connection. Store the MAC from
   `notify-camera-controller-app-launched` / `request-camera-start` / `notify-mac-address`.
2. On launch: send `on-wfd-frequency` (int) and `screen-unlocked`/`screen-locked`; start
   our camera Activity (Camera2, `CameraActivity`); on ready send `on-camera-started`, `on-set-lens-state`,
   `on-set-zoom-range`, `on-set-flash-state`, `on-set-timer-state`, `camera-af-supported`.
3. Handle `request-take-picture`, `set-zoom-level`, `increase-`/`decrease-zoom-value`,
   `set-lens-state`, `set-flash-state`, `set-timer-state`, `request-cancel-timer`,
   `request-current-states` and `request-camera-terminate`.
4. After capture: `on-picture-taken`, `on-update-thumbnail`, then a SAFT JPEG
   (half-size, rotated 90 degrees, q100).
5. `request-wfd-on` needs no answer (the preview starts with the camera, section 6.2); on
   `request-wfd-disconnect` close the camera, as Samsung does (`CameraRemote`).
6. On SAP loss: close the camera.

## 8. UNKNOWNs

Section 4.5 answered the string vocabularies, the `on-set-current-states` JSON, the touch coordinates
and the watch's behaviour without WFD. Still open:

1. The JSON of `on-set-special-states`.
2. The meaning of `closeReopenPopup`, `popupType`/`popupShown`, `request-angle-change-event`
   values and the `on-update-thumbnail2` int.
3. What Samsung's own phones send as the preview (codec profile, fps, bitrate); section 6.2 is what
   the watch accepts.
4. The SAFT destination path and name the watch expects for the thumbnail (Samsung
   passes only the source path).
5. The order of camera events per capture mode.
6. Whether the watch requires `secureSend`. The plugin uses plain `send` (VERIFIED), so
   plain is the default.
