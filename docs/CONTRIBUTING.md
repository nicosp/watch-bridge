# Contributing to Watch Bridge

The most useful contribution right now is a **report from a real watch**. The
protocols were reverse-engineered from Samsung's phone apps and tested against a
simulated watch, so some details can only be confirmed by a real Tizen watch
connecting to Watch Bridge. Reports from other Tizen models are just as
welcome: Galaxy Watch, Watch Active / Active2, Watch3 LTE, and Gear S2 / S3 /
Sport.

## Before you start: protect your watch

Samsung's servers are gone. A factory reset on its own is recoverable — Watch
Bridge can set the watch up again — but if **Reactivation Lock** is on, a reset
watch first demands its Samsung account, which now takes Samsung's own software
on a phone with an older Android version. "Connect to new phone" also resets the
watch and throws away the Bluetooth pairing this capture route reuses.

- Use the route in [docs/capture/FIRST-SESSION.md](capture/FIRST-SESSION.md). It
  reuses the Bluetooth pairing your watch already has, and switching back to
  Samsung's apps is one script away.
- Never reset the watch or use "Connect to new phone" to "fix" a problem.
- Watch Bridge itself never sends reset, lock or account messages to the
  watch.

## 1. Report a session (phone side)

1. Build and install the app (see [README.md](../README.md)) and follow
   [docs/capture/FIRST-SESSION.md](capture/FIRST-SESSION.md).
2. In the app's menu, open **Developer options** and switch on **Record raw
   Bluetooth frames** before connecting. If you'd rather not record message contents,
   leave it off; the logs are still useful.
3. Connect, try the feature you are reporting on, and note what the watch
   showed.
4. In the app's menu, tap **Send a report…**. The app builds a report with
   personal data removed and shows it before anything is sent:
   - the status and Watch Bridge's log, with Bluetooth addresses, e-mail
     addresses, phone numbers and IP addresses masked;
   - the newest frame recordings (30 at most, and up to about 10 MB), decoded:
     services, message types and field names, but no values (`"body":"<text 23>"`), no watch name and no raw bytes;
   - the watch messages Watch Bridge didn't understand, as field names only;
   - crashes, with their stack traces, and how Android says the app's
     processes ended (crashes, "not responding", killed for memory).

   Health records and the raw recordings are left out. **Read the preview before
   sharing.** The filter is best effort.
5. Tap **Share…** and save or send the zip (Drive, e-mail, …), then open an
   issue with the **Watch report** form and attach it.

The full, unredacted export is still in **Developer options → Export full
diagnostics**. For it, `python3 capture/redact-diagnostics.py <zip>` makes a
share-safe copy on a computer (status and log only).

If a maintainer needs the files that were left out, they will ask in the issue
and agree a private way to send them. Never post them publicly.

### What's in the full export

| File | Contents | Personal data |
|---|---|---|
| `status.txt` | Connection state, feature switches, phone model, app version | Watch Bluetooth address |
| `logcat.txt` | Watch Bridge's own log | Phone numbers of SMS sent from the watch, notification keys, addresses |
| `watch-data/frames-*.txt` | Every raw Bluetooth frame (if recording was on) | Everything sent to and from the watch |
| `watch-data/health-*`, `pedometer*` | Health data from the watch | Health records |
| `watch-data/unhandled-*` | Watch messages Watch Bridge doesn't understand yet | Depends on the service |

No keys or session secrets are ever included, and neither are ECG recordings (the
log only says how many arrived).

To see what a frame recording contains, decoded message by message, run
`capture/decode-frames.sh watch-data/frames-<time>.txt` (needs a JDK; Gradle
builds the decoder on the first run). It helps you check what you'd be sharing, and it's how
maintainers read the recordings attached to reports. Under each message from
the watch it shows what Watch Bridge did with it (or that nothing handles it
yet, which is exactly what we want to hear about). Encrypted messages show as
`[encrypted]`.

## 2. Information from the watch itself (optional, advanced)

The watch keeps its own log, which often explains why it rejected something.
Tizen's debug bridge (`sdb`, part of
[Tizen Studio](https://developer.tizen.org/development/tizen-studio/download))
can read it over Wi-Fi. These steps work on a retail Galaxy Watch3
(FINDINGS.md §71); other firmware may differ, so please report what works on yours.

**Read-only only.** Use only the commands below (the recording uses the watch's
`/tmp` and deletes it afterwards). Don't run `sdb root`,
`sdb push`, `sdb install` / `uninstall`, or any shell command that changes,
deletes or installs something.

1. On the watch: **Settings → About watch → Software information**, tap
   **Software version** about five times until "Developer mode turned on"
   appears. Then turn on **Debugging** (in About watch or in the new Developer
   options), turn on Wi-Fi, and note the watch's IP address (Wi-Fi → your
   network).
2. On the PC (same Wi-Fi):

   ```sh
   sdb connect <watch-ip>:26101     # accept the prompt on the watch
   sdb devices
   sdb capability                   # platform and protocol versions
   ```

   If the watch shows no prompt and stays "unauthorized", restart the watch and
   connect again.
3. Record the log while you try the feature. Retail firmware refuses `sdb dlog`,
   but the log devices themselves can be read:

   ```sh
   sdb shell "cat /dev/log_main > /tmp/wl_main.bin" &
   sdb shell "cat /dev/log_system > /tmp/wl_system.bin" &
   # ... connect the watch to Watch Bridge and try the feature ...
   sdb shell "pkill -f 'cat /dev/log_'"
   sdb pull /tmp/wl_main.bin . && sdb pull /tmp/wl_system.bin .
   sdb shell "rm -f /tmp/wl_main.bin /tmp/wl_system.bin"
   python3 -I capture/watch-log-decode.py wl_main.bin wl_system.bin > watch-log.txt
   ```

   Each device starts with what the watch logged in the last few minutes, so
   start recording shortly before you try the feature.
4. Make the watch log share-safe and read it before posting:

   ```sh
   python3 capture/redact-diagnostics.py watch-log.txt   # -> watch-log-public.txt
   ```

5. Turn **Debugging** off on the watch afterwards.

Don't post files or programs copied from the watch's system. Samsung's
binaries can't be redistributed. If a maintainer needs a specific detail from
one (a string, a version, a setting), they will ask for that detail.

## What we most want to learn

Each of these is marked `TODO(capture)` or "unconfirmed" in the code and specs
(`re/open-questions.sh` lists them all by file; `re/open-questions.sh health` for one area):

- Whether the watch accepts Watch Bridge's WSM identity and authentication
  (log line `WSM auth complete`).
- Which host-manager setup steps the watch requires before it shows itself as
  connected (`host manager ...` lines).
- Whether notifications look right on the watch: title, body, icon, actions,
  replies.
- File transfer, voice memos, gallery, music: whether transfers start and
  finish (`SAFT` lines).
- Contacts and call log: whether they appear on the watch.
- Installing a watch face or app file (main screen):
  whether the watch accepts it, and the watch's result and error code
  (open questions in `docs/services/INSTALL.md` §4). Record frames
  while you try it.
- Health: which tables and fields the watch sends (`health-*` dumps; share
  these privately only).
- ECG (off by default; on after accepting its terms): whether the watch's ECG
  app records with Watch Bridge and its recordings arrive (`EcgBridge` lines:
  `information`, `sync: 1 recording(s)`). Share the log, never the recordings
  (open questions in `docs/services/ECG.md`).
- The open-source WSM (the default, **Use the open-source WSM** in Developer
  options): whether the watch logs in and reconnects (`WSM identities: ...
  (open-source WSM)`, then `WSM auth complete` on every connection). A watch
  that asks for Samsung's library instead speaks WSM v1: please report its
  model and the status screen's `Link:` line.
- The watch's protocol version: the status screen's `Link:` line (`protocol … (watch N), WSM vN
  …`). So far only a real Galaxy Watch3's is known (1025, WSM v2; FINDINGS §71), so this tells
  us which other models and firmwares use the older WSM v1 (FINDINGS §65).
- Other models. Watch Bridge was built against the Galaxy Watch3, and Samsung's
  plugins suggest the Galaxy Watch, Watch Active, Watch Active2 and Gear
  S2/S3/Sport speak the same protocol ([WATCHES.md](WATCHES.md)). A report
  from any of these, even "it connected" or "it didn't", tells us whether that
  holds. The Gear S models run much older firmware, so they are the most
  likely to differ.

For each, say what you expected, what the watch did, your watch model and
software version (**Settings → About watch → Software information**), and your
phone model and Android version. Don't include the watch's serial number or
IMEI.

## Code contributions

### Setup

Start with [ARCHITECTURE.md](ARCHITECTURE.md): a one-page map of the layers,
how a message travels, and a glossary of the protocol terms.

```sh
./doctor.sh                # checks the JDK, Android SDK, NDK, emulator
./run-all-tests.sh         # pure-Java tests need no device and no Samsung files
./run-all-tests.sh --list  # the steps; ./run-all-tests.sh <name part or number>... runs some
```

What needs what:

| To | You need |
|---|---|
| Work on the codecs and transport, and run their tests | A JDK and the Android SDK (`./doctor.sh`) |
| Build the app | The Android NDK too. The APK has no Samsung code; it uses the open-source WSM, and `libwsm2.so` is added in the app only for WSM v1 watches ([GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md)). Without the NDK, `./gradlew :app:installFdroidDebug` builds one that works with every watch but WSM v1 ones |
| Run and debug the app from Android Studio | Open the repository as a Gradle project; Run uses the `githubDebug` variant (`fdroidDebug` without the NDK). Releases are built by `app/build-app.sh`, which has Gradle build them unsigned and signs them |
| Run the simulated watch and the app's screens | An emulator (DEVELOPMENT.md, "Test emulator"); the simulated watch uses the open-source WSM by default |
| Also run them with Samsung's library (WSM test, WSM v1 watch model) | Samsung's `libwsm2.so` saved as `private/libwsm2.so` (GET-SAMSUNG-LIBRARY.md, option 3), or the whole Samsung Accessory Service APK |

To try a pull request on a phone without building it, download the APK from
the **Artifacts** of its Tests run.

### Testing without a watch

Adding a service? [docs/services/ADD-A-SERVICE.md](services/ADD-A-SERVICE.md) walks through every
file, with find my phone as the example, and `re/new-service.sh` starts one.

Four layers, from fastest to closest to a real watch:

- **Unit tests** (JUnit) in `services/src/test/java/`, `sap/src/test/java/` and
  `app/src/test/java/`, run by `./gradlew test` (and by `run-all-tests.sh`). A test extends
  `testing.Checks` and records named checks with `ok("what", condition)`; every failed check is
  listed by name at the end. A new codec or test needs no registration: Gradle finds it.
  `./gradlew :services:test --tests FmpTests` runs one class.
- **Real watch messages, replayed** (`services/*/fixtures/*.txt`): what a real watch sent, one
  message per line, replayed through the router by `services/src/test/java/FixtureReplayTests.java`. A
  message that throws or ends up unhandled fails the run. Make one from a frame recording with
  `capture/make-fixture.sh`, and read it for personal data before committing it.
- **The simulated watch** (`sim-test/`, emulator): a scripted watch talks to the real transport
  and codecs. To check a new conversation, make `SimWatch.java` play the watch's side and log a
  marker such as `FOO_OK`, then add `need "FOO_OK" "what it proves"` in `sim-test/build.sh`.
  `SIM_PROFILES="watch3" sim-test/build.sh` runs one watch model. It uses the open-source WSM;
  `SIM_WSM=library` runs it with Samsung's library; a failing run's full log is kept in `sim-test/out/failed/`.
- **The app itself** on the emulator, driven by `adb`: the screens through
  `app/test/ui-smoke.sh` (add `check "<what>" "<text on screen>"` lines), and watch messages through
  `DebugInject`, a test receiver only the system and `adb shell` can call (it needs
  `android.permission.DUMP`). Its log tag is `WBInject`.

`DebugInject` hooks (`adb shell am broadcast -n io.github.nicosp.watchbridge/.app.DebugInject …`):

| Extras | Does |
|---|---|
| `--es profile /system/calendar --es json '{"msgId":"…"}'` (or `--es hex …`) | Routes one message "from the watch" through the real router; replies are logged, not sent |
| `--es feature <profile> --ez on true\|false` | Turns a feature switch on or off |
| `--es remember_watch AA:BB:CC:DD:EE:FF` | A watch in use that isn't paired, with a contacts file it never got, to test forgetting it |
| `--es faces '<ClockList>…' [--es current <pkg>]` | Saves a watch-face list as if the watch sent it (`""` clears it) |
| `--es ecg <id> [--ei classification N]` | A synthetic 30 s ECG recording "from the watch" (stored only while ECG is on) |
| `--es ecg_export <id>` | Writes that recording's PDF and CSV to the cache and logs their sizes |
| `--es ecg_reset 1` | Withdraws ECG consent and deletes the recordings |
| `--es calllog initial\|delta\|upload [--es json …]` | Runs the call-log sync (an upload takes the watch's JSON file) |
| `--es contactsdump 1` | Logs the initial contacts file Watch Bridge would send |
| `--es savetest voice\|picture` | Saves a test voice memo or picture through the real MediaStore code |
| `--es findwatch start\|stop` | Rings the watch (find my watch, 180 s) or stops it |
| `--ez reminder_dump true` | Logs the Tasks.org tasks and what the app keeps of each reminder (tag `ReminderBridge`) |
| `--ez reminder_push true` | Logs the reminder changes the phone would push to the watch now, without sending them |
| `--es crash main\|event\|show` | Crashes the app, records a test event, or logs the crash log |

### Good first tasks

- **Issues labelled [`help wanted`](https://github.com/nicosp/watch-bridge/labels/help%20wanted)
  or [`good first issue`](https://github.com/nicosp/watch-bridge/labels/good%20first%20issue).**
  (`services/email` is specified but not planned: mail apps' notifications
  already reach the watch, and an inbox would need a mail client in the app.)
- **Open questions** in the specs, marked `TODO(capture)` or "unconfirmed"
  (`re/open-questions.sh`). Many can be settled from Samsung's decompiled apps without a watch.
- **Translations.** The app's text is in
  [app/res/values/strings.xml](../app/res/values/strings.xml). Copy it to
  `app/res/values-<language>/strings.xml` (for example `values-de`) and
  translate the values; keep the names, the `%1$s`-style placeholders and the
  `\'` escapes. Developer diagnostics (Connection details, compatibility
  options, reports) stay in English so maintainers can read them.

### Rules

- Security vulnerabilities go through [SECURITY.md](SECURITY.md), not public
  issues or pull requests.
- Run `./run-all-tests.sh` before opening a pull request. CI runs the
  pure-Java tests and builds the app on every pull request, and runs the codec
  tests, the simulated watch (open-source WSM) and the app's screens on an emulator. The runs
  with Samsung's library run only locally.
- Keep Samsung material out of the repository: no APKs, `.so` files, decompiled
  sources or long code excerpts. Short excerpts quoted to explain a protocol
  detail, with a source reference, are fine in the specs.
- Write code from the specs, never from decompiled code: read Samsung's apps only
  to write or check the specs, and don't copy their code, comments or structure
  (REVERSE-ENGINEERING.md, "Ground rules").
- Follow standard Java conventions: import the classes you use and write their
  simple names. Write a fully qualified name only when two classes share a
  simple name (for example `android.R` next to the app's own `R`).
- Never add code that sends reset, lock, reactivation-lock, account or wipe
  messages. `services/hostmanager/HostManagerSession.java` blocks them and the
  tests check it.
- By contributing you agree that your contribution is licensed under
  GPL-3.0-or-later with the additional permission in
  [LICENSE-EXCEPTION](../LICENSE-EXCEPTION).
