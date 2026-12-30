---
name: emulator-testing
description: Decide what in Watch Bridge can be tested without a watch, and run it - unit tests, replayed watch messages, the simulated watch and the app's screens on the Android emulator. Use before testing a change, when choosing or adding a test, when an emulator test fails, or when asked whether something can be tested without the watch.
---

# Testing without a watch

Details: docs/DEVELOPMENT.md, "Testing", and docs/CONTRIBUTING.md, "Testing without a watch" (with
every `DebugInject` hook). This skill is for choosing the right test and reading its result.

## Which test proves what

Use the first one that can fail for the bug you have in mind.

| Question | Test | Needs |
|---|---|---|
| Are the bytes, JSON, order or timing logic right? | Unit test: `./gradlew :services:test --tests <Class>` (also `:sap:test`) | JDK |
| Do we still understand what a real watch sent? | Fixture in `services/*/fixtures`, replayed by `FixtureReplayTests` | JDK |
| Does it work through the real transport, encryption and sessions? | Simulated watch: `SIM_PROFILES=watch3 sim-test/build.sh` | Emulator |
| Do older models' paths still work? | The same without `SIM_PROFILES`; the WSM v1 model (Gear S2) needs `SIM_WSM=library` | Emulator; Samsung's library for v1 |
| What does the app do when the watch sends X? | `DebugInject`, log tag `WBInject`; replies are logged, not sent | Emulator, app installed |
| Do the screens open and say the right thing? | `app/test/ui-smoke.sh` | Emulator, app installed |
| Does it run on the oldest Android? | The emulator steps on an Android 13 AVD | Emulator |
| Is an API too new, a permission missing, a text untranslatable? | The Lint, manifest and text steps of `run-all-tests.sh` | SDK |

The emulator can also stand in for: contacts, calendar, SMS and call-log data, Health Connect records,
an incoming call's details (`adb emu gsm call <number>`), a GPS position, posted notifications,
permission denials.

## What it can't prove

**The simulated watch is our own code, written from our own specs.** It proves the app agrees with our
notes, not that the notes are right. If the spec is wrong, both sides are wrong together and the
test passes. The first real watch showed six problems that every simulated run had missed
(FINDINGS.md §71). So never report "works on the watch" from an emulator run.

No emulator test here covers these:

- Whether a real watch accepts a message, what it shows, and what it does afterwards.
- Bluetooth: pairing, range, lost links, reconnecting, sleep.
- Call sound, Wi-Fi Direct, the real camera and its live preview.
- The phone maker's battery limits, autostart, and stopping of background apps.
- Google Play's and other makers' apps (clocks, dialers, gallery).
- Real speed. An x86 emulator that translates ARM code is no measure of it.

For those, use the `real-device-checks` skill. An emulator can use the PC's Bluetooth adapter
(`bt-to-emulator.sh`) to reach a real watch. That counts as a real-watch check, takes Bluetooth
away from the PC, and needs the user's agreement.

## Running it

**Keep the user's phone out of it.** A phone on wireless debugging may be attached at the same time.
Set the serial for every command, tests included:

```sh
export ANDROID_SERIAL=emulator-5554        # check with: adb devices
AVD=wb-api33 ./test-emulator.sh start      # Android 13, as CI; without AVD: watch3test (Android 17)
./run-all-tests.sh --list                  # numbers and names of the steps
./run-all-tests.sh "open-source WSM (no"   # one step, by part of its name
./test-emulator.sh stop                    # only if you started it
```

- Wait about a minute after "Booted": storage may not be ready, and the first run then fails
  with `EACCES`.
- The Android 13 image runs no ARM code: steps with Samsung's library are skipped there. **Skipped is
  not passed**: report the skipped steps.
- Steps run in order, and some need an earlier one: the app's screens need the start-up step, which needs
  the release APK step.
- Run the pure-Java steps at the same time as a device run if time matters, but not two builds of the app
  or two simulated-watch runs: they share `app/build`, `sim-test/build` and the emulator.
- Before a pull request: the whole `./run-all-tests.sh`. CI runs it again on Android 13.

## When a run fails

1. Read the evidence: `sim-test/out/failed/` (simulated watch) or `sim-test/out/ui-smoke/` (screen, XML,
   log). In CI, the `sim-test-logs` artifact.
2. Find the first missing marker, not the last: later ones usually fail because of it. Each `need` line in
   `sim-test/build.sh` says what its marker proves.
3. Don't rerun until it passes. If a rerun passes, find out why: a slow emulator, a 30 s test limit
   eaten by an added step, or a real race. Fix a slow test with a faster clock in the test, not by
   raising the limit or changing the app.

## Adding a test

- Put logic in a plain-Java class with the time passed in, so a unit test can step through minutes
  at once.
- Copy the real watch's behaviour when it is known (a log, a fixture, the firmware), including its bad
  habits: lost answers, refusals, late reports. In `SimWatch.java`, say where each value comes from.
- After a fix for something found on a real watch, make the simulated watch or a fixture behave that
  way, and check that the test fails without the fix.
- Use `capture/make-fixture.sh` for fixtures, and read the result for personal data before
  committing.
