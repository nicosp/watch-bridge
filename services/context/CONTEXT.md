# /system/context: "open on phone"

Registry: | /system/context | context | provider | 100 | enable | low/low | 2 |

Code: `ContextCodec.java` (pure Java, tests in `ContextTests` and `WatchRouterTests`),
`app/.../ContextLauncher.java` (the Android side). Feature switch: "Open on phone".

Sources: Samsung's phone side in the Watch3 plugin (`goproviders/sacontext/`:
`SAContextProviderImpl`, `SAContextManager`, `SAContextModel`, `SAContextActivityHandler`,
`SAContextMotionListener`), and the watch side's message templates in the Watch3 firmware
(R850XXU1DWK2, `/usr/bin/wnoti-service2`, source file `wcontext.c`): on the watch, only the
notification service uses this channel. With the service announced, the Watch3 finds it ("[WCONTEXT]
find peer agent success", 2026-12-11); no request from a real watch seen yet.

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
| P→W | `context-motionevent-ind` | | the phone was picked up (Samsung only) |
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

**Smart relay** needs Samsung's own pick-up motion (`SAContextMotionListener`, motion 113 from
Samsung's sensor hub); Android has no public pick-up sensor. Watch Bridge declines it
(`error-no-matching`) and never sends `context-motionevent-ind`.

## Opening from the background

Android 10+ blocks background apps from opening screens, except companion apps: with the watch
association made on the main screen, Watch Bridge opens the screen at once. Without it, it
posts a notification to tap instead. Web links are limited to http and https.

## Open questions

- TODO(capture): which watch screens send these (the notification service's "open on phone",
  apps with a phone side, the call log or calendar tiles), and whether the watch shows the
  failure reason.
