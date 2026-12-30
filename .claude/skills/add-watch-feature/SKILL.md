---
name: add-watch-feature
description: Take an idea for Watch Bridge from "can we do this?" to a finished, documented feature - check that it is possible, learn what the watch expects, write the spec, then code, tests, app text and docs. Use when asked whether the watch or app can do something, to add or change something the watch sends or shows, or to handle a watch message the app doesn't handle yet.
---

# Adding a feature

docs/services/ADD-A-SERVICE.md lists every file a new service touches, with an example. This skill is
about the order, and about what goes wrong.

## 1. Can it be done?

Answer this before writing code:

- **Tried before?** Search `docs/` and FINDINGS.md. Some things are closed for good reasons, for
  example firmware updates from a file (§76).
- **Does the watch support it?** The message has to be in the watch's firmware, and reachable, not only in
  Samsung's phone app (`watch-firmware` skill). Models differ.
- **Can an ordinary Android app do the phone's part?** Samsung's apps have system permissions; Watch Bridge
  has none. Check minSdk 33, the newest Android, phones that aren't Samsung's, and what Google Play and
  F-Droid allow: the F-Droid build has only free software and no native code.
- **Did it need Samsung's servers?** They are gone. Is there a way without them?
- **Could it harm the watch?** Reset, lock, account and wipe messages are never sent.

Then tell the user what is possible, what it costs and what is uncertain, with a recommendation. If the
answer is no, give the reason, and write it down if finding out took work.

## 2. Spec first

Write the exchange in the service's file in `docs/services/` before the code: each message in both
directions, field types (`0` and `"0"` differ), plain or encrypted, the order, what the watch
answers, and what it does when the phone is silent or late. Mark each fact VERIFIED, INFERRED or
UNKNOWN.

When Samsung's phone app and the watch's code differ, find out why. Samsung's app shows what the watch
is used to getting; the watch's code shows what it needs.

## 3. Code

- **Bytes, order and timing in plain Java** (`services/`), with the time passed in. The Android side stays
  thin. This is what makes it testable without a watch.
- Copy Samsung's phone exactly in message ids, field order, types, and plain or encrypted. "Better" JSON
  has broken things.
- Reuse what is there: `ServiceChannel` to send, `SaftHub` for files, `OrderSync` for a value that has to
  survive a lost message, `Features` for the switch.
- Expect the watch to lose a message, answer late, answer twice, refuse once and accept the next time,
  disconnect at any moment, and accept a change and then undo it. Decide what the user sees in each case.
- The watch can report old values right after a change. Show the user's choice at once, and don't let a
  late report move it back.
- Log one line for each step that a later report will need, without personal values.
- Off by default if it sends personal data somewhere new, needs a sensitive permission, uses much
  battery, or is medical.

## 4. Tests

Use the first row that fits in the `emulator-testing` skill. At least:

- a unit test for each message, byte for byte, with broken input too
- a unit test for every timer and retry
- a routing test for messages from the watch
- a simulated-watch step for a new conversation, and a `ui-smoke.sh` check for a new screen.

## 5. Finish

- [ ] App text in `strings.xml`: short, plain, no protocol words, and what to do when it fails
- [ ] Works with no watch connected, with the permission denied, and after a restart
- [ ] `docs/FEATURES.md`, with "not tried yet" in the last column until someone has tried it
- [ ] The spec, and `docs/README.md` for a new file; PRIVACY.md and REMOTE-SERVICES.md if they apply
- [ ] The whole `./run-all-tests.sh`
- [ ] A short check list for a real watch (`real-device-checks` skill)

Put related small changes in one pull request and one test build.
