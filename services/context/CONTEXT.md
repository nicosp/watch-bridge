# /system/context: "open on phone"

Registry: | /system/context | context | provider | 100 | enable | low/low | 2 |

Code: `ContextCodec.java` (pure Java, tests in `ContextTests` and `WatchRouterTests`),
`app/.../ContextLauncher.java` (the Android side). Feature switch: "Open on phone".

Sources: Samsung's phone side in the Watch3 plugin (`goproviders/sacontext/`:
`SAContextProviderImpl`, `SAContextManager`, `SAContextModel`, `SAContextActivityHandler`,
`SAContextMotionListener`), and the watch side's message templates in the Watch3 firmware
(R850XXU1DWK2, `/usr/bin/wnoti-service2`, source file `wcontext.c`): on the watch, only the
notification service uses this channel. With the service announced, the Watch3 finds it ("[WCONTEXT]
find peer agent success", 2026-12-11). From a real watch: the smart relay requests (below), and on
2026-12-14 "Open on phone" on the watch opened a calendar event, a link from a notification (in the
phone's browser) and an app (seen by the user; the requests themselves were not logged). The call
log and contacts are tested on the emulator only.

Marks: **V** read in Samsung's code or the watch binary, **I** inferred.

## Framing (V)

Plain UTF-8 JSON on channel 100, both ways, not encrypted (`send(100, str.getBytes())`,
`SAContextProviderImpl.sendToConsumer`). The watch is the consumer (`contextConsumer`) and
opens the connection.

## Messages

| Direction | msgId | Fields | Phone does |
|---|---|---|---|
| W→P | `context-launchapplication-req` | `name`, optional `type`, `extraData` (array of objects; `item-id` int), optional `flags` | opens the app or item, then replies |
| W→P | `context-websearch-req` | `name`, `url` | opens the web page (an e-mail address: a new mail), then replies |
| W→P | `context-registermotion-req` | `timeout` (30), `eventFilter` `["motion-smart-relay"]` | "smart relay": tell the watch when the phone is picked up within the timeout |
| W→P | `context-unregistermotion-req` | | stop |
| P→W | `context-motionevent-ind` | `event` `"motion-smart-relay"` | the phone was picked up (Watch Bridge: turned on or unlocked; see smart relay) |
| P→W | `context-launchapplication-rsp`, `context-websearch-rsp`, `context_registermotion-rsp`, `context_unregistermotion-rsp` (underscores as Samsung) | `result` `"success"`/`"failure"`, `reason` `"none"` or a code | |

The reply is always `{"msgId":…,"result":…,"reason":…}` in this order
(`SAContextModel.ResponseMessage.toJSON`). Reason codes: `error-in-json`, `error-no-matching`,
`error-illegal-message`, `error-unknown`. Anything else the watch sends, including the
`context-registerevent-req` its binary can build, gets msgId `unknown` with
`error-illegal-message`, as Samsung's `processMessage` does.

Samsung lower-cases the msgId, and turns `_` into `-` in `type` (`RequestType.getType`).

### What the Watch3 asks to open (V, wnoti-service2 templates)

| `name` | `type` | `extraData` | Samsung opened | Watch Bridge opens |
|---|---|---|---|---|
| `phone` | `history` | `[]` | `com.android.phone.action.RECENT_CALLS` | the call log (`ACTION_VIEW`, `CallLog.Calls.CONTENT_TYPE`) |
| `contacts` | `favorites` | `[]` | the contacts app's starred list | the contacts app |
| `calendar` | `detail-view-event` | `[{"item-id":N}]` | the event | the event (`CalendarContract.Events`/N); N is the phone's event id, as in the calendar sync's `UID` |
| `calendar` | `detail-view-task` | `[{"item-id":N}]` | Samsung Calendar's task | the calendar app (no standard task view) |
| a phone package | none | none | the package's launcher screen | the same (`getLaunchIntentForPackage`) |
| `accuweather`, `wallet`, `mobilemysingle` | `detail-view` | | Samsung-only apps | nothing: `error-no-matching` |

Samsung's phone also served `sms`/`mms` and other message types, `email` and a contact's
detail view; Watch Bridge opens the messaging app, the e-mail app and the contact. Its
`more.notification.ID.<n>` names (an app known by the host manager's id) are not mapped yet.
`flags` (`flag-launch-when-screen-off`, `-locked`, `-screen-on`) are ignored: Watch Bridge always
opens, and Android shows the screen after the phone is unlocked.

**Smart relay** (V, tested on the Watch3 on 2026-12-11) is how the Watch3 opens an ordinary phone
notification on the phone: its notification screens have no "Show on phone" button for phone
apps (only for the watch's own Messages app, application ids -4/-11/-12, and ids -7 and 100;
wnotiboard-popup, `w-notification-board-action.c`). Instead, while a phone notification is shown,
the watch sends `context-registermotion-req` (`timeout` 30, `eventFilter` `["motion-smart-relay"]`).
If the phone is picked up in that window, the phone sends
`{"msgId":"context-motionevent-ind","event":"motion-smart-relay"}`
(`SAContextModelImpl.MotionEventNotification`), and the watch then sends the notification
service's SHOW_ON_DEVICE for that notification (notification/NOTIFICATION-WIRE.md), which opens
it on the phone. Samsung detects the pick-up with its own motion algorithm
(`sec.sensor.smartrelay`); Watch Bridge counts the phone's screen turning on or the phone being
unlocked in the window (`app/.../SmartRelay.java`). A new request restarts the window; it ends
after `timeout` + 1 s, as Samsung's `handleTimer`.

The watch does this only when its `db/wms/smart_relay` is on. The phone controls it: the device
status's `deviceFeature` `smartrelay` says the phone can do it (the watch keeps it in
`db/wms/smart_relay_support`), and the host-manager message
`{"msgId":"mgr-smartrelay-req","value":"on"|"off","deviceid":…}` (plain; hyphens, unlike most
host-manager ids) turns it on or off; the watch answers `mgr-smartrelay-res`. Samsung's phone
sends it from its "Auto open apps on phone" setting (`BroadcastUtil.setAutoOpenAppsOnPhoneSetMessage`)
and offers the feature only on Samsung phones with an accelerometer, gyroscope and proximity
sensor (`StatusUtils.supportSmartRelay`). Watch Bridge reports `smartrelay` true while "Open on
phone" is on, and sends the request at each connection and when its switch "Open the watch's app
on the phone when you pick it up" (off by default) changes. The watch has no setting of its own.

## Opening from the background

Android 10+ blocks background apps from opening screens, except companion apps: with the watch
association made on the main screen, Watch Bridge opens the screen at once. Without it, it
posts a notification to tap instead. Web links are limited to http and https.

Watch Bridge's own screens opened for the watch (`ContextLauncher.openOwn`, for example the
weather locations for the weather service's "Add location") also check about a second later that
the screen showed, and pop up the notification if Android blocked the background start.

## Open questions

- TODO(capture): which watch screens send `context-launchapplication-req` (the binary builds it
  from a notification's wear action: call log, favorites, calendar event or task, an app), and
  whether the watch shows the failure reason. Smart relay does not use it on the Watch3.
  (Checked 2026-12-14: no `context-launchapplication-req` appears in the Watch Bridge reports of
  2026-12-13/14 or in the saved watch logs; still open.)
