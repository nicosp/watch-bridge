# Contributing to Watch Bridge

The most useful contribution right now is a **report from a real watch**. The
protocols were reverse-engineered from Samsung's phone apps and tested against a
simulated watch, so some details can only be confirmed by a real Tizen watch
connecting to Watch Bridge. Reports from other Tizen models are just as
welcome: Galaxy Watch, Watch Active / Active2, Watch3 LTE, and Gear S2 / S3 /
Sport.

## Before you start: protect your watch

Samsung's servers are gone. A watch that is factory-reset, or that you pair
with a new phone through "Connect to new phone", may never work again.

- Use the route in [capture/FIRST-SESSION.md](capture/FIRST-SESSION.md). It
  reuses the Bluetooth pairing your watch already has, and switching back to
  Samsung's apps is one script away.
- Never reset the watch or use "Connect to new phone" to "fix" a problem.
- Watch Bridge itself never sends reset, lock or account messages to the
  watch.

## 1. Report a session (phone side)

1. Build and install the app (see [README.md](README.md)) and follow
   [capture/FIRST-SESSION.md](capture/FIRST-SESSION.md).
2. In the app's **Compatibility** section, switch on **Record raw Bluetooth
   frames** before connecting. If you'd rather not record message contents,
   leave it off; the logs are still useful.
3. Connect, try the feature you are reporting on, and note what the watch
   showed.
4. Tap **Export diagnostics** and save the zip.
5. Make a share-safe copy of it:

   ```sh
   python3 capture/redact-diagnostics.py watchbridge-diagnostics-XXXX.zip
   ```

   This writes `...-public.zip` with only the status and the app log, with
   Bluetooth addresses, e-mail addresses, phone numbers and IP addresses masked.
   It leaves out the raw frames and the saved watch messages, because those can
   contain message text, contacts and health data.

   **Read the result before posting it.** Names, for example, can't be detected
   automatically.
6. Open an issue with the **Watch report** form and attach the `-public.zip`.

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

No keys or session secrets are ever included.

To see what a frame recording contains, decoded message by message, run
`capture/decode-frames.sh watch-data/frames-<time>.txt` (needs a JDK and
`./doctor.sh --fix`). It helps you check what you'd be sharing, and it's how
maintainers read the recordings attached to reports. Under each message from
the watch it shows what Watch Bridge did with it (or that nothing handles it
yet, which is exactly what we want to hear about). Encrypted messages show as
`[encrypted]`.

## 2. Information from the watch itself (optional, advanced)

The watch keeps its own log, which often explains why it rejected something.
Tizen's debug bridge (`sdb`, part of
[Tizen Studio](https://developer.tizen.org/development/tizen-studio/download))
can read it over Wi-Fi. These steps are **not yet tested by the project**, and
retail firmware may restrict some of them. Please report what works on yours.

**Read-only only.** Use only the commands below. Don't run `sdb root`,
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
   sdb shell cat /etc/info.ini      # firmware build details (if present)
   sdb dlog -v time > watch-dlog.txt
   ```

   Start the `dlog` command, connect the watch to Watch Bridge, try the
   feature, then stop it with Ctrl+C.
3. Make the watch log share-safe and read it before posting:

   ```sh
   python3 capture/redact-diagnostics.py watch-dlog.txt   # -> watch-dlog-public.txt
   ```

4. Turn **Debugging** off on the watch afterwards.

Don't post files or programs copied from the watch's system. Samsung's
binaries can't be redistributed. If a maintainer needs a specific detail from
one (a string, a version, a setting), they will ask for that detail.

## What we most want to learn

Each of these is marked `TODO(capture)` or "unconfirmed" in the code and specs:

- Whether the watch accepts Watch Bridge's WSM identity and authentication
  (log line `WSM auth complete`).
- Which host-manager setup steps the watch requires before it shows itself as
  connected (`host manager ...` lines).
- Whether notifications look right on the watch: title, body, icon, actions,
  replies.
- File transfer, voice memos, gallery, music: whether transfers start and
  finish (`SAFT` lines).
- Contacts and call log: whether they appear on the watch.
- Health: which tables and fields the watch sends (`health-*` dumps; share
  these privately only).
- Other models. Watch Bridge was built against the Galaxy Watch3, and Samsung's
  plugins suggest the Galaxy Watch, Watch Active, Watch Active2 and Gear
  S2/S3/Sport speak the same protocol (README, "Supported watches"). A report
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
./doctor.sh --fix      # checks the JDK, Android SDK, test dependency, emulator
./run-all-tests.sh     # pure-Java tests need no device and no Samsung files
```

You can work on the codecs and their tests without Samsung's APK. Building the
app needs it (README, "Samsung libraries"), and so do the emulator tests
(README, "Test emulator").

### Good first tasks

- **Dedicated codec tests.** Every codec is exercised through the router tests
  (`services/router/WatchRouterTests.java`), but these have no tests of their
  own for edge cases and malformed input: `alarm/AlarmCodec`,
  `calendar/CalendarCodec`, `findphone/FmpCodec`, `gallery/GalleryCodec`,
  `health/HealthWireCodec` and `ShealthSync`, `location/LbsCodec`,
  `messages/MessagesCodec`, `music/MusicControlCodec`,
  `musictransfer/MusicTransferCodec`, `voicememo/VoiceMemoCodec`. The thinnest
  are find-my-phone and voice memos. Follow `services/call/SaCallTests.java`
  and add a step to `run-all-tests.sh` (the first step fails if a
  `*Tests.java` isn't run by any step).
- **Unimplemented services.** `services/camera`, `email`, `media` and
  `reminder` have a protocol spec but no code yet.
- **Open questions** in the specs, marked `TODO(capture)` or "unconfirmed".

### Rules

- Security vulnerabilities go through [SECURITY.md](SECURITY.md), not public
  issues or pull requests.
- Run `./run-all-tests.sh` before opening a pull request. CI runs the
  pure-Java tests on every pull request. The emulator tests run only locally.
- Keep Samsung material out of the repository: no APKs, `.so` files, decompiled
  sources or long code excerpts. Short excerpts quoted to explain a protocol
  detail, with a source reference, are fine in the specs.
- Never add code that sends reset, lock, reactivation-lock, account or wipe
  messages. `services/hostmanager/HostManagerSession.java` blocks them and the
  tests check it.
- By contributing you agree that your contribution is licensed under
  GPL-3.0-or-later with the additional permission in
  [LICENSE-EXCEPTION](LICENSE-EXCEPTION).
