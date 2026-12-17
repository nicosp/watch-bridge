# Adding a watch service

This guide walks through every place a watch service touches, using **find my phone**
(`/system/fmp`) as the worked example: it is small, plain JSON, and goes all the way from the
watch to something the phone does (ringing). [ARCHITECTURE.md](../ARCHITECTURE.md) explains the
layers this list refers to.

`re/new-service.sh <folder> <Name> <profile>` makes the first three files (codec, test, spec) and
registers the test; the rest of the list is yours.

## 1. Learn the protocol

- **The registry.** [SAP-REGISTRY.md](SAP-REGISTRY.md) lists each service's profile name, the
  phone's role, the channel and the QoS Samsung declares. Find my phone:
  `| /system/fmp | find my phone | provider | 103 | enable | low/low | 2 |`.
- **Samsung's phone side**, decompiled from the companion plugin (see
  [REVERSE-ENGINEERING.md](../REVERSE-ENGINEERING.md)): the message names, the fields and their
  JSON types, what the phone answers and when. Find my phone came from
  `SAFindMyPhoneProviderServiceImpl` and `SAFindMyPhonejSonDataModel`.
- **A recording**, if you have the watch: turn on *Developer options → Record raw Bluetooth
  frames*, use the feature on the watch, then *Export full diagnostics* and read it with
  `capture/decode-frames.sh frames-....txt -p /system/fmp`. Messages Watch Bridge doesn't handle yet
  are marked `unhandled(...)`.
- Write it down in `services/<folder>/<NAME>.md`: framing, every message both ways with field
  types, the order of a conversation, and what is still unconfirmed (`TODO(capture)`). Cite
  Samsung's class and line for each fact, but don't paste long code.

## 2. The codec: `services/<folder>/<Name>Codec.java`

Pure Java in package `io.github.nicosp.watchbridge.services`, with no Android classes, so it
runs in the plain-JVM tests and the frame decoder. It turns bytes from the watch into something
the router can act on, and builds every reply exactly as Samsung's phone does: same field
order, same types (`"result":0` and `"result":"0"` are different on the wire).

Find my phone: [findphone/FmpCodec.java](../../services/findphone/FmpCodec.java) has the message names,
`kind(payload)`, and `startAlertResponse(result, reason)`, `stopAlertResponse()`,
`foundDeviceRequest()`.

Every build compiles every codec automatically.

## 3. Its tests: `services/src/test/java/<Name>Tests.java`

Check each reply byte for byte against the spec, check field types, and give the parser
broken input (no msgId, wrong types, empty). The test is JUnit: it extends `testing.Checks` and
records named checks with `ok("what", condition)`. `./gradlew test` finds it by itself;
`./gradlew :services:test --tests FmpTests` runs only it.

## 4. Register the service: `sap/.../transport/SapService.java`

`SapService.defaults()` is what the phone tells the watch it offers. Add a line with the
profile, role, channel and QoS from the registry:

```java
s.add(new SapService(componentId("/system/fmp", P, t), "/system/fmp", "fmp_provider", P, 103, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
```

The watch opens only services both sides list, so nothing reaches the router until this line
exists.

**A phone message can be lost while the watch sets up its side of a new connection.** The
watch's security library can't decrypt it yet, and the watch app gets an empty message. Two
cases are known on a real Watch3 (in a decoded watch log, a failed decrypt is
`WSM_I dicmd.10.0x380` followed at once by a `WSM_I @3177:begin` dump):

- **Both sides open the same connection.** If the watch app opens the connection itself after a
  reconnect, set `watchOpensMs`. The phone then never opens it at connect, only when it has
  something to send, and within that time of a reconnect it waits for the watch's open first.
  Health, ECG/BP and contacts do this, with 30 s (after a cold boot a Watch3 opened health 22 s after the link) ([health/HEALTH-WIRE.md](health/HEALTH-WIRE.md) §2).
- **A watch app that has only just started** loses the first message. If that message
  matters (a key, a setting), wait for the watch app to answer it and send it again if it
  doesn't. Contacts does this ([contacts/CONTACTS.md](contacts/CONTACTS.md) §1.3).

Other messages, such as notifications, calendar and weather, are pushed as soon as there's
something to send; none of them were lost on a Watch3 in the logs checked.

## 5. Route it: `services/router/WatchRouter.java`

- A profile constant (`P_FMP = "/system/fmp"`) and a `case` in `route()` that calls your handler
  (`case P_FMP: fmp(p); break;`).
- The handler reads the message with your codec, calls the Android side through `Actions`, and
  replies with `replier.reply(profile, bytes)` (or `reply(profile, bytes, false)` for plain
  messages where Samsung uses `send()` rather than `secureSend()`). Anything it doesn't
  understand goes to `actions.unhandled(profile, reason, payload)`, so it shows in reports.
- The phone-side calls go into the `Actions` interface, with a default where a no-op is safe.
  Find my phone adds `boolean startRinging(String time)` and `void stopRinging()`.
- Test the routing in [WatchRouterTests.java](../../services/src/test/java/WatchRouterTests.java): the test's
  `Actions` stand-in records the calls, so you can check that `fmp-startalert-req` rings and
  replies `result 0`, and that a phone that can't ring replies `result 1`.

## 6. The Android side: `app/src/main/java/io/github/nicosp/watchbridge/app/`

- Implement the new `Actions` methods in `WatchActions.java`. Keep them thin: find my phone
  calls `FindPhoneRinger.start(ctx, time)`, which owns the sound, the notification and the
  stop button.
- Add the feature switch in `Features.java` (`ALL.put("/system/fmp", "Find my phone")`, a label
  in `LABELS`, and the string `feature_system_fmp` in `app/res/values/strings.xml`), so people can
  turn it off.
- Ask for any Android permission where the feature is used, and explain why on screen.

## 7. Check it end to end without a watch

- **The app on the emulator:** route a message "from the watch" with `DebugInject`
  (CONTRIBUTING.md, "Testing without a watch"):
  `adb shell am broadcast -n io.github.nicosp.watchbridge/.app.DebugInject --es profile /system/fmp --es json '{"msgId":"fmp-startalert-req","time":"30"}'`
- **The simulated watch** (`sim-test/`): make `SimWatch.java` play the watch's side and log a
  marker, then add a `need` line to `sim-test/build.sh`. Find my phone has
  `need "ROUTED_RING" ...` and `need "FMP_OK" ...`.

## 8. Real watch messages as tests

Once it works with a real watch, keep what the watch sent: with a frame recording,

```sh
capture/make-fixture.sh frames-....txt /system/fmp services/findphone/fixtures/watch3-ring.txt
```

writes the watch's messages on that service, one per line. `run-all-tests.sh` replays every
`services/*/fixtures/*.txt` through the router (`services/src/test/java/FixtureReplayTests.java`) and fails
if one throws or ends up unhandled. Add `# allow-unhandled: <text>` to a fixture for a message
that is ignored on purpose.

**Read the fixture before committing it.** The script flags addresses, e-mail, long numbers and
IP addresses, but names, titles, places and message text are up to you. Leave out message types
that carry them, or the whole service if most of it is personal (contacts, notifications,
messages, health, location).

## 9. Before the pull request

- `./run-all-tests.sh` passes.
- The spec says what is confirmed on a real watch (model and date) and what isn't.
- Nothing from Samsung beyond short quoted excerpts, and no code that sends reset, lock,
  account or wipe messages (CONTRIBUTING.md, "Rules").
