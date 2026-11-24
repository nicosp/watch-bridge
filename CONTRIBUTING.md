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
2. In the app's menu, open **Developer options** and switch on **Record raw
   Bluetooth frames** before connecting. If you'd rather not record message contents,
   leave it off; the logs are still useful.
3. Connect, try the feature you are reporting on, and note what the watch
   showed.
4. In the app's menu, tap **Send a report…**. The app builds a report with
   personal data removed and shows it before anything is sent:
   - the status and Watch Bridge's log, with Bluetooth addresses, e-mail
     addresses, phone numbers and IP addresses masked;
   - each frame recording, decoded: services, message types and field names,
     but no values (`"body":"<text 23>"`), no watch name and no raw bytes;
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
- Installing a watch face or app file (Developer options, experimental):
  whether the watch accepts it, and the watch's result and error code
  (open questions in `services/packages/INSTALL.md` §4). Record frames
  while you try it.
- Health: which tables and fields the watch sends (`health-*` dumps; share
  these privately only).
- ECG (off by default; on after accepting its terms): whether the watch's ECG
  app records with Watch Bridge and its recordings arrive (`EcgBridge` lines:
  `information`, `sync: 1 recording(s)`). Share the log, never the recordings
  (open questions in `services/ecg/ECG.md`).
- The experimental open-source WSM (**Use the open-source WSM** in Developer
  options, then pair the watch again): whether the watch pairs and reconnects
  (`WSM identities: ... (open-source WSM)`, then `WSM auth complete` and, on
  reconnects, `WSM re-auth complete`).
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
./doctor.sh --fix          # checks the JDK, Android SDK, NDK, test dependency, emulator
./run-all-tests.sh         # pure-Java tests need no device and no Samsung files
./run-all-tests.sh --list  # the steps; ./run-all-tests.sh <name part or number>... runs some
```

What needs what:

| To | You need |
|---|---|
| Work on the codecs and transport, and run their tests | A JDK and the Android SDK (`./doctor.sh --fix`) |
| Build the app | The Android NDK too. The APK has no Samsung code; add `libwsm2.so` in the app ([GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md)), or try the experimental open-source WSM (README, "Samsung libraries") |
| Run the emulator tests (WSM, simulated watch) | The test emulator (README, "Test emulator") and Samsung's `libwsm2.so` saved as `private/libwsm2.so` (GET-SAMSUNG-LIBRARY.md, option 3), or the whole Samsung Accessory Service APK |

To try a pull request on a phone without building it, download the APK from
the **Artifacts** of its Tests run.

### Good first tasks

- **Issues labelled [`help wanted`](https://github.com/nicosp/watch-bridge/labels/help%20wanted)
  or [`good first issue`](https://github.com/nicosp/watch-bridge/labels/good%20first%20issue).**
  (`services/email` is specified but not planned: mail apps' notifications
  already reach the watch, and an inbox would need a mail client in the app.)
- **Open questions** in the specs, marked `TODO(capture)` or "unconfirmed".
- **Translations.** The app's text is in
  [app/res/values/strings.xml](app/res/values/strings.xml). Copy it to
  `app/res/values-<language>/strings.xml` (for example `values-de`) and
  translate the values; keep the names, the `%1$s`-style placeholders and the
  `\'` escapes. Developer diagnostics (Connection details, compatibility
  options, reports) stay in English so maintainers can read them.

### Rules

- Security vulnerabilities go through [SECURITY.md](SECURITY.md), not public
  issues or pull requests.
- Run `./run-all-tests.sh` before opening a pull request. CI runs the
  pure-Java tests and builds the app on every pull request, and runs the codec
  tests and the app's screens on an emulator. The tests that need Samsung's library run only locally.
- Keep Samsung material out of the repository: no APKs, `.so` files, decompiled
  sources or long code excerpts. Short excerpts quoted to explain a protocol
  detail, with a source reference, are fine in the specs.
- Never add code that sends reset, lock, reactivation-lock, account or wipe
  messages. `services/hostmanager/HostManagerSession.java` blocks them and the
  tests check it.
- By contributing you agree that your contribution is licensed under
  GPL-3.0-or-later with the additional permission in
  [LICENSE-EXCEPTION](LICENSE-EXCEPTION).
