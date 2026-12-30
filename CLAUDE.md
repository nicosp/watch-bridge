# Watch Bridge

An Android app that replaces Samsung's phone software for Tizen Galaxy watches. The protocols were
worked out from Samsung's apps and the watch's firmware; the app is written from our own notes on them.

If `private/LOCAL.md` exists, read it when starting work: it has this computer's tools and devices, and
where the work stands. `private/` is gitignored; most contributors don't have it.

## Never

- Send, or add code that sends, anything that resets, locks or wipes the watch or changes its account.
  `HostManagerSession.java` blocks those messages and tests check it. Samsung's servers are gone, so
  a locked watch may be lost for good.
- Put Samsung material in the repository, an issue or a pull request: no APKs, `.so`, `.tpk`, firmware or
  decompiled code. Write code from the specs, not from decompiled code
  (docs/REVERSE-ENGINEERING.md, "Ground rules").
- Commit or post personal data: Bluetooth addresses, names, numbers, message texts, health values, raw
  recordings, signing keys, paths with a user name.
- Say something works on a watch because a test passed. "Works on the Watch3" means that someone saw it.
  Otherwise write "not tried yet".

## Where things are

| What | Where |
|---|---|
| Transport, in plain Java | `sap/` |
| One codec per watch service, in plain Java | `services/<name>/`; routing in `services/router/WatchRouter.java` |
| Android app: screens, bridges to Android, `WatchService` | `app/src/main/java/.../app/` |
| Protocol specs (update them with the code) | `docs/services/` |
| What was tried on a real watch | `docs/FEATURES.md`, `docs/WATCHES.md` |
| Research log: why things are as they are, dead ends too | `docs/FINDINGS.md`; search it before retrying an idea |
| Simulated watch; screen tests | `sim-test/`; `app/test/ui-smoke.sh` |

`docs/README.md` lists all documents. Start with `docs/ARCHITECTURE.md`.

## Commands

```sh
./doctor.sh                                      # what is missing on this computer
./gradlew :services:test --tests FmpTests        # one test class
./run-all-tests.sh --list                        # every step; run some by number or part of the name
app/build-app.sh                                 # app/build/app.apk
```

With a phone attached, set `ANDROID_SERIAL` before any test: the emulator tests install and
uninstall apps.

## Changes

- `main` changes only through pull requests: branch, `./run-all-tests.sh`, pull request, CI passes, squash
  merge. Commit, push, merge, publish and install on a phone only when the user agrees.
- One change is code, tests, spec, app text and docs together. App text goes in
  `app/res/values/strings.xml`, short and in plain words.
- A new permission, server, or kind of personal data also needs `docs/PRIVACY.md`, and a server
  `docs/REMOTE-SERVICES.md`.
- `minSdk` is 33. Newer APIs need a version check. New libraries need a strong reason: the app has one.
- Comments and docs say why, and what the watch does; they don't tell the history of the change.

## Skills

`watch-firmware` (what does the watch really do?), `add-watch-feature` (idea to finished feature),
`emulator-testing`, `real-device-checks`, `diagnose-report` (a problem from a user or a log), `release`.
