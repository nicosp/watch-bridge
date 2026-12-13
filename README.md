# Watch Bridge — Samsung Tizen watches on modern Android

Samsung has ended support for its Tizen watches (Galaxy Watch3 and earlier). On
current Android versions Galaxy Wearable can no longer install the watch
plugins, and their cloud services are gone. **Watch Bridge**
(`io.github.nicosp.watchbridge`) is an independent companion app: it talks to
the watch directly over Bluetooth, replacing Galaxy Wearable, the watch plugin
and Samsung Accessory Service.

The protocols were reverse-engineered from Samsung's Android apps for
interoperability. This project is not affiliated with or endorsed by Samsung.
"Samsung", "Galaxy" and "Tizen" are trademarks of their owners.

> **Status: experimental.** Everything is unit-tested and runs against a
> simulated watch on the Android emulator. One real watch so far, a Galaxy
> Watch3: first from the emulator, where setup and most everyday features
> work (see the table below and [FINDINGS.md §71](FINDINGS.md)), and since
> December 2026 from a real phone with the 0.0.1 pre-release, which brought up
> the [known problems](#known-problems) below ([FINDINGS.md §72](FINDINGS.md)). Expect rough edges. Read
> [Safety](#safety) before connecting a watch you care about. To install it, see
> [Using it with a watch](#using-it-with-a-watch).

## AI use

Watch Bridge was developed with heavy use of AI: most of the code, the protocol
analysis and the documentation were written with Anthropic's Claude (Claude
Code), under the maintainer's direction. The maintainer sets the goals and
decisions and tests each build on a real Galaxy Watch3 and phone; reports from
those tests drive the fixes. Commits Claude co-wrote are marked in the git
history (`Co-Authored-By: Claude`). Everything is open source, so anyone can
review it.

## Supported phones

Android 13 or later. Nearly all watches log in with Watch Bridge's own
open-source WSM, which is plain Java and runs on any phone. Older watches
(WSM v1) need Samsung's security library, which is arm64 (x86_64 Chromebooks
and emulators with ARM translation work too). Health sync
needs Android's own Health Connect (built into Android 14 and later). Where the
phone doesn't have it, such as Android 13, health sync is off: Watch Bridge
doesn't ask the watch for health data, its switches are greyed out, and the
rest works as usual.

Tried on one real phone so far: a Xiaomi phone on Android 17 (December 2026).
It installs from the release APK once Play Protect lets it (see
[Known problems](#known-problems)), sets up a reset watch, stays connected and
reconnects by itself after the watch drops the link. Other phone makers'
battery savers may need Watch Bridge allowed to run in the background
(Developer options ▸ Health check shows it).

### Samsung phones

Not tried yet: Watch Bridge has only run on a Xiaomi phone and the emulator, so
a report from a Samsung phone is welcome. What is known from Samsung's apps:

- **Remove or disable Samsung's watch apps first.** Only one app can hold the
  watch's connection, and Samsung's apps also send their own setup messages to
  the watch, so they must not run next to Watch Bridge:
  - Galaxy Wearable (`com.samsung.android.app.watchmanager`): uninstall or
    disable it.
  - The watch's plugin: uninstall it. Galaxy Watch3
    `com.samsung.android.gearnplugin`, Galaxy Watch Active2 `…gearrplugin`,
    Galaxy Watch Active `…gearpplugin`, Galaxy Watch `…geargplugin`, Gear S2,
    S3 and Sport `…gearoplugin`.
  - Samsung Accessory Service (`com.samsung.accessory`): disable it (Settings ▸
    Apps ▸ Samsung Accessory Service ▸ Disable, or Turn off). Many Samsung phones have it
    built in, so it can't be uninstalled there. On other phones, uninstall it.
    Watch Bridge needs only its APK file, once, for older watches that use
    Samsung's library ([Samsung libraries](#samsung-libraries-optional-not-included)).
- **These can stay:** Samsung Health, Samsung Health Monitor and Galaxy Store.
  Without Accessory Service they can't reach the watch. Galaxy Store helps: the
  Store's "Show on phone" on the watch opens it.
- **Auto Blocker** (Settings ▸ Security and privacy ▸ Auto Blocker) blocks apps from outside
  Galaxy Store: turn it off while you install the APK, then back on.

With adb, `capture/switch-to-watchbridge.sh` disables Galaxy Wearable, the
Watch3 plugin and Accessory Service in one go and `capture/restore-samsung.sh`
puts them back (both accept `--dry-run`).

## Supported watches

Watch Bridge's protocols were worked out from the Galaxy Watch3 plugin (no Samsung
code is in Watch Bridge). Samsung's plugins for the other Tizen watches were
compared with it (`FINDINGS.md` §63–§64):

- **Every Tizen watch uses the same transport.** All five plugins embed the
  byte-identical Samsung Accessory Service, so the Bluetooth protocol, the WSM
  authentication and the audited WSM library are the same for all of them.
- **The watch services Watch Bridge implements are the same too.** The newer
  plugins declare exactly the services and channels the Watch3 plugin declares,
  and every message Watch Bridge sends exists in them.

| Watch | Models | Year | Samsung plugin | Expected support | Confirmed on a real watch |
|---|---|---|---|---|---|
| Galaxy Watch3 | SM-R840, SM-R850; LTE SM-R845, SM-R855 | 2020 | Galaxy Watch3 Plugin (`gearnplugin`) | Reference model | SM-R850, firmware R850XXU1DWK2, December 2026 (Features below) |
| Galaxy Watch Active2 | SM-R820, SM-R830; LTE SM-R825, SM-R835 | 2019 | Watch Active2 Plugin (`gearrplugin`) | Same as Watch3: same code, different package name | Not yet |
| Galaxy Watch Active | SM-R500 | 2019 | Watch Active Plugin (`gearpplugin`) | Same services and messages | Not yet |
| Galaxy Watch | SM-R800, SM-R810; LTE SM-R805, SM-R815 | 2018 | Galaxy Watch Plugin (`geargplugin`) | Same services and messages | Not yet |
| Gear Sport | SM-R600 | 2017 | Gear S Plugin (`gearoplugin`) | Very likely: lacks only Bixby and stickers, which Watch Bridge doesn't implement; older watch firmware is untested | Not yet |
| Gear S3 frontier, classic | SM-R760, SM-R770; LTE SM-R765, SM-R775 | 2016 | Gear S Plugin (`gearoplugin`) | As Gear Sport | Not yet |
| Gear S2, S2 classic | SM-R720, SM-R732; 3G SM-R730, SM-R735 | 2015 | Gear S Plugin (`gearoplugin`) | As Gear Sport | Not yet |

Letters after the model number (SM-R850**F**, SM-R765**V**) mark the region or carrier and
don't change support. Not covered: the Gear S (SM-R750, 2014; an older generation, doable if
someone with one can test, FINDINGS §65), Gear Fit2 and Fit2 Pro
(SM-R360, SM-R365), and the Galaxy Watch4 (SM-R860 to SM-R890) and later, which run Wear OS.

Only the Galaxy Watch3 has been tried on a real watch (one watch, FINDINGS.md §71);
the others are expected from the code. **Have one of the others?** Even "it
connected" or "it didn't" helps: open a
[watch report](../../issues/new?template=watch-report.yml), and the last column is
filled in from those reports (model number, firmware, date). LTE-only features (call
forwarding, eSIM) are not implemented for any model. Wear OS watches (Galaxy
Watch4 and later) use a different system and are not supported.

## Features

The last column is what has been tried on a real Galaxy Watch3 (FINDINGS.md §71), from the
emulator unless it says otherwise. On a real phone (FINDINGS.md §72) the watch is set up,
connects, and its services exchange messages without errors; calls from the watch first
need Android's call audio link (see [Known problems](#known-problems)).

| Area | What works (in code + tests) | On a real Watch3 |
|---|---|---|
| Transport | SAP over RFCOMM, WSM mutual authentication, AppCipher encryption, multi-channel services | Works, with Samsung's library and with the open-source WSM |
| Setup | Pair via Android's companion-device "watch" profile; optional first-time setup (OOBE) for a factory-reset watch; "Other watches" (⋮ menu) lists the other paired watches and forgets one (stops reconnecting, removes the companion association, and unpairs it on Android 16+, else in Bluetooth settings). The main screen shows the status and everyday actions; the feature switches are in Settings (the gear at the top) | Works, including setup of a factory-reset watch |
| Notifications | Forwarding with icons, dismiss sync both ways, actions / quick replies | Forwarding, reply and dismiss sync both ways work; "Show on phone" opens the app on the phone |
| Calls | Incoming call alerts, answer / reject, call log sync | Alert with the caller's name, call log and calling from the watch work; answering not testable on the emulator. Silencing the ringer and clearing missed calls from the watch work around a system-only permission (ring muted until the call is answered or ends; the dialer's missed-call notification dismissed): not tried yet |
| Messages | SMS list and reply | Replying to an SMS notification and sending a new SMS from the watch's Messages app work. "Message history on the watch" (off by default; not yet in the Google Play version) sends the phone's texts to the watch's Messages app and keeps read and deleted in step (deleting on the watch leaves the phone's copy): works on the real watch since 0.0.5. Coming from 0.0.4, turn it off and on once (0.0.6) or update past 0.0.6, which sends the history again by itself |
| Contacts | Encrypted contact sync | Works |
| Outlook | Not supported. The watch's Outlook app gets your mail from Microsoft's Outlook app on the phone through Samsung's accessory software, which Watch Bridge replaces; Outlook's mail notifications still reach the watch | Shows "install Outlook on the phone" |
| Calendar | Events, edits from the watch, alerts and reminders | Events and live changes work; events added, edited and deleted on the watch show up in the phone's calendar (Google Calendar) at the right time; a reminder reaches the watch as a calendar alert; snoozing it there alerts the watch again 5 minutes later (not tried on the watch yet) |
| Weather | Open-Meteo forecast pushed to the watch's weather app; Celsius or Fahrenheit from Android's setting | Works |
| Media | Music control, music / photo transfer to the watch (also from any app's Share menu), voice memos and photos from the watch | Music control, sending photos and music to the watch, and voice memos from the watch work; photos from the watch not tried (no send option found on the watch) |
| Location | Phone GPS for the watch (opt-in) | Works: the watch asks for a position after connecting and gets the phone's GPS fix |
| Internet | Web proxy through the phone (local-network destinations blocked) | Works: with the watch's Wi-Fi off, its apps go online through the phone (weather, voice input) |
| Health | Samsung Health data mapped to Health Connect (partial) | Steps, heart rate and blood oxygen reach Health Connect with the watch's values; sleep and exercise not checked yet |
| Open on phone | The watch asks the phone to open a calendar event, the call log, the contacts or an app; Watch Bridge opens it with your phone's own apps (with the watch association; otherwise a notification to tap). Smart relay, off by default: while a notification is on the watch, turning on or unlocking the phone within 30 seconds opens it on the phone ([services/context/CONTEXT.md](services/context/CONTEXT.md)) | Smart relay works on the Watch3 (a message notification opened Messages on the phone). Other open requests tested on the emulator only |
| Camera | Camera remote: the watch's Camera Controller takes pictures with the phone's camera (shutter, timer, zoom, flash, lens; thumbnail on the watch; no live preview on the watch) | Not testable on our Watch3: it has no Camera Controller app, and the Galaxy Store no longer offers it |
| ECG | Off by default; turned on only after accepting the terms (and a date of birth, 22+). Receives each recording from the watch's ECG app, shows the waveform with the watch's own result, exports PDF/CSV, and on Android 16+ can save it to Health Connect medical records. Not a medical device; not yet tried with a real watch ([services/ecg/ECG.md](services/ecg/ECG.md)) | The Watch3's ECG app works with it after a factory reset set up through Watch Bridge (it switched itself off when an earlier setup reported a non-Samsung vendor); the watch connects and asks for the phone app, a first recording is still to come |
| Blood pressure (beta) | Off by default, behind its own terms (22+). Calibration with your own upper-arm cuff (3 rounds, you type the cuff's numbers), readings from the watch's blood-pressure app, and Health Connect blood-pressure records if you turn that on. Not a medical device ([services/bp/BP.md](services/bp/BP.md)) | Beta, untested: protocol worked out from Samsung's phone app; no calibration has been done through it yet |
| Cycle tracking (beta) | Off by default. The watch's Women's Health with your periods kept in Health Connect (shared with cycle apps that use it); Watch Bridge estimates only the next periods (average of your recent cycles, 28 days to start), no fertile window or ovulation. Asks for your last period start when there is none ([services/health/CYCLE.md](services/health/CYCLE.md)) | Works on the Watch3: with one period start entered on the phone, Women's Health shows the next period, and "period started" on the watch reaches Health Connect. Logging flow or symptoms on the watch not tested yet |
| Watch faces and apps | See the watch's faces, switch between them, reorder them and remove ones you installed; the last list stays visible while the watch is away ([services/hostmanager/WATCHFACES.md](services/hostmanager/WATCHFACES.md)). Experimental: install a `.tpk`/`.wgt` file you already have (main screen, or open or share the file with Watch Bridge); the watch accepts files with their original Galaxy Store signature ([services/packages/INSTALL.md](services/packages/INSTALL.md)) | Listing, switching, reordering, "Edit on phone" and installing work (a 2017 Galaxy Store face installed); removing not tried |
| Reminders | Off by default. Kept in [Tasks.org](https://tasks.org) 15.12 or later (offered for install when turned on; reminders kept in OpenTasks by earlier versions are copied over once): title, done, due time, repeat and check list both ways ([services/reminder/REMINDER.md](services/reminder/REMINDER.md)) | Works with the Watch3 now that Watch Bridge reports vendor "samsung" (the default): a reminder created on the watch arrived with its due time (in OpenTasks, before the move to Tasks.org). The other directions were tested on the emulator against OpenTasks; against Tasks.org only the copy is tested so far |
| Other | Find my phone, alarms | Find my phone works; alarms show and dismiss from the watch, which offers no snooze |

[ARCHITECTURE.md](ARCHITECTURE.md) maps the code and explains the protocol terms.
Per-feature protocol notes live next to the code in `services/*/*.md`;
`FINDINGS.md` is the running research log.

## How the protocols were worked out

Samsung never documented these protocols. Their phone side was read from
Samsung's own Android apps (the watch plugin, Samsung Accessory Service and
Galaxy Wearable), decompiled for interoperability, and written down per service
with every statement marked as verified in the code, inferred, or unknown. The
watch's security protocol (WSM), which lives in a closed native library, was
reconstructed by tracing that library until an independent model reproduced it
byte for byte. Each finding is then tested against a simulated watch on the
emulator and, where possible, a real watch, using Watch Bridge's frame
recordings and the watch's own log. No Samsung code is in this repository.
[REVERSE-ENGINEERING.md](REVERSE-ENGINEERING.md) has the method, the tools and
how to get Samsung's APKs for research.

## Layout

| Path | Contents |
|---|---|
| `app/` | The Android app (plumbing, UI, Android integrations) |
| `app/wsm-min/` | Our minimal JNI wrapper for Samsung's WSM crypto library (no Samsung code) |
| `app/wsm-jni/` | Optional open-source replacement for Samsung's `libwsm2_jni.so` (`WSM_JNI=open`) |
| `sap/` | SAP transport: framing, reliability, service connections, encryption |
| `services/` | One folder per watch service: pure-Java codecs, tests and protocol specs |
| `sim-test/` | A simulated watch that runs on the emulator and drives the real app |
| `wsm-test/` | Integration test of Samsung's WSM handshake and AppCipher |
| `capture/` | Tools for recording a real session, switching between Samsung's apps and Watch Bridge, `decode-frames.sh` for reading Watch Bridge's frame recordings and `watch-log-decode.py` for the watch's own log |
| `re/` | Reverse-engineering tools and the reconstructed WSM protocol ([REVERSE-ENGINEERING.md](REVERSE-ENGINEERING.md)); also `verify-release.sh` and the app's API and text checks |
| `doctor.sh`, `run-all-tests.sh`, `test-emulator.sh` | Prerequisite check, the full test suite, and the test emulator |
| `env.sh` | Shared paths for all scripts (SDK, Samsung APK location) |
| `private/` | **Gitignored.** Your Samsung APKs, extracted libraries, logs, tools |

Java packages: `app/src/main/java` holds `io.github.nicosp.watchbridge.app` and
`sap/src/main/java` holds `io.github.nicosp.watchbridge.transport`, in the usual
package folders. The codecs (`io.github.nicosp.watchbridge.services`) are the
exception: each lives in `services/<name>/` next to its protocol spec and real
watch messages. The unit tests (JUnit) are in each module's `src/test/java`
(`sap/`, `services/`, `app/`); `./gradlew test` runs them all.

## Samsung libraries (optional, not included)

Galaxy watches check the phone with Samsung's security protocol (WSM) before
they connect. Watch Bridge has its own open-source implementation of WSM
protocol v2 (`JavaWsmCrypto`, reconstructed in
[re/WSM-PROTOCOL.md](re/WSM-PROTOCOL.md) and tested against Samsung's library),
and uses it by default. Watches that speak v2 (SAP version 773 or later) need
no Samsung code at all. A real Galaxy Watch3 (SM-R850) logged in with it and
worked normally (FINDINGS §71). Every connection is a fresh login, as with
Samsung's own phone app.

Samsung's library, `libwsm2.so`, is needed only:

- for older watches that speak WSM v1 (below SAP version 773, SAP 3.5: the same
  cut-off as Samsung's own phone app; the Watch3 reports 1025, SAP 4.1). v1
  depends on a secret table inside Samsung's library, which we haven't extracted
  and won't publish. The SAP version comes with the watch's firmware, not its
  model, and Samsung doesn't publish it per firmware. Watches on Tizen 5.5
  (Galaxy Watch, Watch Active, Active2, Watch3) very likely all speak 4.1. The
  Gear S2 (last Tizen 2.3.2), Gear S3 and Gear Sport (last Tizen 4.0) are
  unknown. The Gear S (SM-R750, not supported) on its 2014 firmware speaks SAP
  518, so v1 does occur on real watches (FINDINGS §65). The app asks for the library when such a watch
  connects.
- if you turn off **Use the open-source WSM** in Developer options, to use
  Samsung's implementation instead. The switch applies from the next connection.

The APKs on the [Releases](https://github.com/nicosp/watch-bridge/releases) page
contain no Samsung code: our open-source bridge (`app/wsm-jni/wsm_jni.c`) is
built in, so the one file, `libwsm2.so`, is all you add, and only in the cases
above. [GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md) explains how to get it
(the app links there).

There are two ways to give Watch Bridge Samsung's library:

- **Add it in the app** (any build): open **Samsung's security library** (**Add
  the library** on the status card when a watch asks for it, or Developer options) and tap **Use Samsung Accessory Service
  on this phone**, or choose its APK or an APK bundle (`.apks`, `.xapk`,
  `.apkm`), or `libwsm2.so` itself. The app copies only `libwsm2.so` into its
  own storage, and accepts only the audited build (the hashes in `env.sh`). You
  can uninstall Samsung Accessory Service afterwards.
- **Bundle it at build time**, as below. Only for your own APK.

An APK built without it (`WSM_LIBS=none`, see [Building](#building)) contains no
Samsung code and can be shared.

When it is used, Samsung's library runs only in a separate **isolated process**
(`app/.../secure/WsmService`, `android:isolatedProcess`). That process has no
permissions and can't reach Watch Bridge's files, contacts, notifications or
the network. It exists only while a watch is connected, so the library is
unloaded whenever no watch is connected, and a crash there doesn't take Watch
Bridge down. The app hands it the added `libwsm2.so` as an open file, because
the isolated process can't open the app's files.

The watch authenticates the phone with Samsung's WSM protocol, implemented in a
closed native library. Watch Bridge loads Samsung's own copy of it at runtime:

| File | From |
|---|---|
| `lib/arm64-v8a/libwsm2.so` | Samsung Accessory Service (`com.samsung.accessory`) |
| `lib/arm64-v8a/libwsm2_jni.so` | same APK |

[SAMSUNG-BLOB.md](SAMSUNG-BLOB.md) explains why the app needs them and shows
our audit: they have no network, file, process or Android API access. You can
re-run the audit yourself.

We **cannot redistribute** these files, so this repository contains no Samsung
binaries or decompiled Samsung code. You extract them yourself from an APK you
obtained, and the build bundles them into your own local APK. Do not publish
APKs built this way.

### 1. Get the Samsung Accessory Service APK

Install **Samsung Accessory Service** from Google Play on any arm64 Android
phone (it installs on non-Samsung phones too), then pull it to your PC:

```sh
mkdir -p private/apk
adb shell pm path com.samsung.accessory
#   package:/data/app/~~.../com.samsung.accessory-.../base.apk
#   package:/data/app/~~.../split_config.arm64_v8a.apk   (only on some installs)
adb pull /data/app/~~.../base.apk private/apk/com.samsung.accessory.apk
```

If `pm path` lists a `split_config.arm64_v8a.apk`, the native libraries are in
that split instead: pull that one and point the build at it with
`export SAMSUNG_ACCESSORY_APK=/path/to/split_config.arm64_v8a.apk`.

If you already have the APK from another source, copy it to
`private/apk/com.samsung.accessory.apk`.

### 2. Verify it is Samsung's original

```sh
"$ANDROID_HOME"/build-tools/*/apksigner verify --print-certs private/apk/com.samsung.accessory.apk | grep SHA-256
#   Signer #1 certificate SHA-256 digest: 34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42
```

To check the libraries themselves:

```sh
unzip -o private/apk/com.samsung.accessory.apk 'lib/arm64-v8a/libwsm2*.so' -d private/lib
sha256sum private/lib/lib/arm64-v8a/*.so
```

Tested with Accessory Service 3.1.96.61123:

```
1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8  libwsm2.so
d2f95e2d85082150fbecaec87e35ca5656123445f5c99a7d62168aed1a6bd93a  libwsm2_jni.so
```

Other versions probably work, since the JNI interface has been stable, but
the build accepts only audited versions (see
[SAMSUNG-BLOB.md](SAMSUNG-BLOB.md#check-it-yourself)). `./doctor.sh` shows
your APK's version and whether its libraries are the audited ones.

#### If the build says the libraries aren't audited

Google Play may give you a newer Accessory Service than the audited one. These
builds are known to carry exactly the audited libraries:

| Source | Accessory Service version |
|---|---|
| Samsung Accessory Service (standalone APK) | 3.1.96.61123 |
| Embedded in every Tizen watch plugin (Gear S, Galaxy Watch, Watch Active, Watch Active2, Galaxy Watch3 Plugin) | 3.1.96.41110 |

So you can either get Accessory Service 3.1.96.61123, or take the copy inside a
watch plugin APK (for example the Galaxy Watch3 Plugin from APKMirror):

```sh
unzip -p GalaxyWatch3Plugin.apk assets/GearModuleApks/SAccessoryService_signed.apk \
  > private/apk/com.samsung.accessory.apk
./doctor.sh          # checks Samsung's signature and the library hashes
```

`re/compare-plugin-wsm.sh` checks a plugin APK's signature and libraries
before you extract anything. To use a different build instead, audit its
libraries with `re/wsm_audit.py` (SAMSUNG-BLOB.md, "Check it yourself") and
open a pull request that adds their hashes to `WSM_AUDITED` in `env.sh`, with
the audit output. Until it's merged, `WSM_ALLOW_UNAUDITED=1` builds anyway.

### 3. Build

`app/build-app.sh` extracts the two libraries from `$SAMSUNG_ACCESSORY_APK`
(default `private/apk/com.samsung.accessory.apk`) at build time. Nothing is
copied into the source tree.

The libraries are arm64 only, so Watch Bridge runs on arm64 phones (and on
x86_64 emulators with ARM translation, which is how the tests run).

## Building

Run `./doctor.sh` first: it checks everything below and says how to get what's
missing.

Requirements: JDK 17+, the Android SDK (build-tools, a platform and the NDK)
and `zip`/`unzip`. The versions releases use are pinned in `env.sh`
(build-tools 37.0.0, android-37.0, NDK 27.2.12479018, with JDK 17); install them
with `sdkmanager $(. ./env.sh; echo "$SDK_PACKAGES")`. Other versions work too,
and then `./doctor.sh` points out the difference. The Samsung Accessory Service
APK (above) is needed only to bundle Samsung's library.

```sh
export ANDROID_HOME=~/Android/Sdk          # or ANDROID_SDK_ROOT
app/build-app.sh                           # -> app/build/app.apk
adb install -r app/build/app.apk
```

| `WSM_LIBS=` | APK contents | Share it? |
|---|---|---|
| `bundle` (default when the Samsung APK is present) | Samsung's two libraries included | No, for your own use |
| `none` (default otherwise; needs the NDK) | no Samsung code: our bridge and loader built in; `libwsm2.so` is added in the app, only for WSM v1 watches | Yes: this is the release build |
| `play` (no NDK needed) | for Google Play, which doesn't allow loading native code from outside the APK: no Samsung code, no native code and no way to add the library (`app/src/play` replaces `app/src/samsung`). Every watch uses the open-source WSM; WSM v1 watches (Gear S2) can't connect | Yes, but not published yet |

Releases are built by `.github/workflows/release.yml` when a GitHub release is
published: it runs the tests, builds `WSM_LIBS=none` with the version from the
tag (`v1.2.3`), checks that the APK contains our bridge and loader and no
Samsung library, and attaches the APK and its SHA-256 to the release. The
signing key is kept as secrets of the repository's `release` environment, which
only that workflow uses, and only for a published release from a `v*` tag (see
the top of the workflow).

The build is reproducible: the same commit, version and pinned tool versions
give the same APK apart from its signature. Anyone can check that a release
was built from this source:

```sh
git checkout v1.2.3
re/verify-release.sh watchbridge-1.2.3.apk   # rebuilds it, compares every file inside
```

CI checks this on every run by rebuilding the APK in a second directory.

`WSM_LIBS=none` builds two small open-source libraries from `app/wsm-jni/`:
the bridge (`wsm_jni.c`, linked against a stub `libwsm2.so` that is never
shipped) and a loader (`wsm_loader.c`) that maps the user's `libwsm2.so` from a
file descriptor. Because they are arm64, Android also runs the app as arm64 on
x86_64 devices (Chromebooks, emulators), where Samsung's library then loads
through Android's translation layer.

Machine-specific settings can go in `private/env.local.sh` (sourced by
`env.sh`, gitignored). `env.sh` uses the pinned versions when they are
installed, else the newest installed; override with `BUILD_TOOLS=` /
`ANDROID_JAR=` / `ANDROID_NDK_HOME=`. A throwaway debug signing key is generated on
the first build (gitignored).

### Optional: open-source WSM bridge

With `WSM_LIBS=bundle` the APK includes both Samsung libraries. With the Android NDK
installed (see Requirements), you can replace Samsung's small
Java-to-native bridge, `libwsm2_jni.so`, with our open-source one
(`app/wsm-jni/wsm_jni.c`):

```sh
WSM_JNI=open app/build-app.sh
```

Then the only closed-source code in the app is Samsung's WSM engine,
`libwsm2.so`, and every line that interacts with Java or Android is ours. See
[SAMSUNG-BLOB.md](SAMSUNG-BLOB.md#the-open-source-bridge).

Releases are built only by `app/build-app.sh`: it calls `javac`, `d8`, `aapt2`
and `apksigner` directly, so a release can be rebuilt byte for byte
(`re/verify-release.sh`) and is checked for what goes in. For development,
Gradle (with the Android Gradle Plugin) builds debug APKs from the same sources,
and Android Studio's Run uses them:

```sh
./gradlew :app:installGithubDebug   # as the GitHub release: our WSM bridge and loader (needs the NDK)
./gradlew :app:installPlayDebug     # as the Google Play build: no native code, no NDK needed
```

The native code is needed only for WSM v1 watches, which use Samsung's
`libwsm2.so`; newer watches work with either. A debug build is signed with
`app/debug.keystore`, as local `build-app.sh` builds are, so the two install
over each other but not over a release. Either way the APK contains only this
repository's code: no libraries from outside it.

## Testing

```sh
./doctor.sh                # once: checks prerequisites
./gradlew test             # the unit tests only (JUnit; Gradle is downloaded on the first run)
./run-all-tests.sh         # everything: the unit tests, checks, APK builds, emulator tests
./run-all-tests.sh --list  # the steps, numbered
./run-all-tests.sh weather 20   # only steps whose name contains "weather", and step 20
```

- **Unit tests** (JUnit, `./gradlew test`) for the transport, every codec, the
  frame decoder, the real watch messages in `services/*/fixtures` and the app's
  plain-Java parts. These need no device, only a JDK and `android.jar`; Gradle
  fetches JUnit and `org.json`. Reports: `sap/build/reports/tests`, and
  `build/services/reports/tests` and `build/app/reports/tests` at the top.
  The project opens in Android Studio or IntelliJ as a Gradle project, where the
  tests run one by one and Run builds and installs a debug APK (above).
- **WSM crypto test and simulated watch**: these run only when the test
  emulator is attached (below) and Samsung's `libwsm2.so` is available: the
  same single file app users add, saved as `private/libwsm2.so`
  ([GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md), option 3), or the whole
  Samsung Accessory Service APK. With only the file they use our open-source
  bridge, which needs the Android NDK. The simulated watch exercises pairing,
  notifications, calls, file transfer, the camera remote, ECG and first-time setup against the real
  app, once per watch model (Watch3, Active2, Watch Active, Galaxy Watch,
  Gear Sport, Gear S3, Gear S2; `sim-test/.../WatchProfile.java`), so older
  protocol paths such as WSM v1 and the older health sync run too. Each value
  says whether it comes from Samsung's code, public model data, or is an
  assumption (no captures yet). `SIM_PROFILES="gears2"` runs a subset.
- **Simulated watch without Samsung's library** (`sim-test/build.sh`, the default):
  the same stages with the open-source WSM on both sides, for the six WSM v2
  watch models. It needs only an emulator, so CI runs it and so can anyone
  without the library. `SIM_WSM=library` runs them with Samsung's library
  instead, including the WSM v1 model.
- **Isolated WSM process cost** (not part of the suite): `sim-test/bench.sh`
  compares running Samsung's library in the isolated process with loading it
  in the app's own process: start-up, handshake, per-message encrypt/decrypt
  and memory. On the x86_64 emulator (ARM translation) the isolated process
  added about 150 ms per connection, 15 ms per handshake and 35–55 µs per
  message, and used about 25 MB PSS while a watch is connected (none when
  idle); loading the library in-process cost about 7 MB for the app's lifetime.
- **Codec tests on Android's runtime**: with the emulator attached, the same
  JUnit classes also run under Android's own runtime (`app_process`), whose
  `org.json`, regex and networking differ slightly from the desktop JVM's.
- **App screens** (`app/test/ui-smoke.sh`, with the emulator): opens the main
  screen, Watch faces, the install screen and dialog (a test face),
  Send a report and the camera screen (driven as the watch would), checks
  notification forwarding (a notification posted and removed on the phone gives
  the right packets), walks through ECG (off by default, the consent gate, a
  recording from the "watch", its waveform, PDF/CSV export, withdrawal), and
  fails on any crash. Runs on CI's Android 13 emulator
  too, for pull requests and pushes to main.
- **App builds**: the shareable APK (`WSM_LIBS=none`) needs the Android NDK;
  the build with Samsung's libraries bundled needs the Samsung APK.

A compile error fails the run and is printed. A step is skipped only when a
prerequisite is missing, and the summary lists every skipped step with the
reason. `STRICT=1 ./run-all-tests.sh` also fails when a pure-Java step is
skipped. GitHub Actions runs the suite that way on every push and pull request
(`.github/workflows/tests.yml`): the pure-Java tests and the shareable APK
build, and on an Android 13 emulator the codec tests, the simulated watch with
the open-source WSM and the app's screens. It keeps that APK for 30 days as a download on the run's page
(**Artifacts**), so a pull request can be tried on a phone without building it.
It is signed with a public CI test key (`app/ci-test.keystore`, see `env.sh`),
so test builds install over each other and keep the watch's pairing. They don't
install over a release or your own build: uninstall that first. Anyone can sign
with that key, so only install test builds from this repository's Actions;
releases are signed with a private key and the release workflow refuses the
test key.

### Test emulator

The device tests load Samsung's arm64 libraries, so they need an x86_64 Google
APIs image, which runs ARM code through translation. The tests look for an
attached emulator and `./doctor.sh` looks for an AVD named `watch3test`:

```sh
sdkmanager "emulator" "platform-tools" "system-images;android-37.0;google_apis_playstore;x86_64"
avdmanager create avd -n watch3test -d pixel_8 \
  -k "system-images;android-37.0;google_apis_playstore;x86_64"
```

Then:

```sh
./test-emulator.sh start   # headless, 3 GB RAM; waits until Android has booted
./run-all-tests.sh
./test-emulator.sh stop
```

To check the oldest supported Android (13, the app's minSdk), use a second AVD.
Its x86_64 images have no ARM translation, so the steps that need Samsung's
library skip there, and the start-up step installs the APK without its native
code; CI's Android-runtime job runs the same way:

```sh
sdkmanager "system-images;android-33;google_apis_playstore;x86_64"
avdmanager create avd -n wb-api33 -d pixel_6 -k "system-images;android-33;google_apis_playstore;x86_64"
AVD=wb-api33 ./test-emulator.sh start
```

`./run-all-tests.sh` also checks that the app calls no Android or Java API newer
than its minSdk without a version check: Android Lint's NewApi check for the app
(`./gradlew :app:lintGithubDebug`), and Animal Sniffer against Android's API at
minSdk for `sap` and `services` (`./gradlew animalsnifferMain`), which Lint
doesn't check. A class only used behind a version check in another method says
so with `@TargetApi` and the reason.

`test-emulator.sh` reports the emulator's own error if it fails to start (for
example too little disk space; `./doctor.sh` shows how much is free).

## Using it with a watch

1. **Install.** Download `watchbridge-<version>.apk` from the
   [Releases](https://github.com/nicosp/watch-bridge/releases) page and open it
   on the phone (Android asks you to allow installing from your browser or file
   manager; if Play Protect blocks it, see [Known problems](#known-problems)).
   Optional: compare its SHA-256 with the `.sha256` file next to it,
   or rebuild it from this source with `re/verify-release.sh` to confirm they
   match (see [Building](#building), which also explains building it yourself).
2. **Pair.** Open Watch Bridge and tap **Set up your watch**. Android's
   companion-device dialog finds the watch and grants the needed permissions.
   If the watch turns out to be new or reset (it says "Check your phone"), the
   main screen says so and offers **Set up**: Watch Bridge never sets a watch up
   from scratch unless you tap it, and you confirm once more at the end. For a
   watch in pairing mode that isn't paired yet, use ⋮ ▸ **Set up a new watch…**.
   Setting up with a new phone resets the watch, so note your faces, apps and
   settings first. `capture/NEW-WATCH.md` covers the new-watch setup in detail.
3. **Choose features.** The main screen shows the connection and a checklist
   of what's left to allow; the feature switches are in **Settings** (the gear
   at the top).
   ECG, blood pressure, cycle tracking and reminders stay off until you turn
   them on.
4. **Keep it running.** Watch Bridge has to keep running in the background to
   stay connected. Pairing exempts it from Android's own battery optimisation,
   and Developer options ▸ Health check says if that or background use is
   restricted. Phone makers add their own app killers on top, which apps can't
   see, so check these once:
   - Xiaomi: Settings ▸ Apps ▸ Manage apps ▸ Watch Bridge: turn **Autostart**
     on and set **Battery saver** to **No restrictions**.
   - Samsung: Settings ▸ Apps ▸ Watch Bridge ▸ Battery: **Unrestricted**; and
     in Settings ▸ Battery ▸ Background usage limits, keep Watch Bridge out of
     Sleeping and Deep sleeping apps (or add it to Never sleeping apps).
   - Other makers: [dontkillmyapp.com](https://dontkillmyapp.com) lists the
     settings per phone.
5. **Update.** Install a newer APK from Releases over the old one; the pairing
   and your settings are kept.

### Known problems

- **Android refuses to install the APK** ("App blocked to protect your device:
  this app can request access to sensitive data"). This is Google Play Protect,
  not a fault in the APK. In a growing list of countries it blocks any app
  installed from a browser, messaging app or file manager that declares one of
  RECEIVE_SMS, READ_SMS, a notification listener or an accessibility service
  ([Google's guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)).
  Watch Bridge declares the notification listener, which is how it forwards
  notifications to the watch, so it can't avoid the block; it also declares
  READ_SMS, used only when "Message history on the watch" is switched on. Installs
  from the Play Store or over adb aren't covered by it. Two ways round it:
  - install from a computer with `adb install watchbridge-<version>.apk`
    (USB debugging on; on Samsung phones Auto Blocker off while you do it), or
  - pause Play Protect while you install: Play Store ▸ your profile picture ▸
    Play Protect ▸ ⚙ ▸ turn off **Scan apps with Play Protect**, install, then
    turn it straight back on.

  Android then greys out notification access for Watch Bridge ("Restricted
  setting"): open its App info, tap ⋮ ▸ **Allow restricted settings**, then turn
  notification access on.
- **The watch disconnects and doesn't come back.** Watch Bridge reconnects by
  itself whenever the watch is in range again, so a gap that lasts usually
  means the phone stopped Watch Bridge in the background: check
  [Keep it running](#using-it-with-a-watch) and the Health check. With Extra
  checks on (Developer options), **⋮ ▸ Send a report…** includes a connection
  history: each disconnect with its reason, and each reconnect.
- **The watch won't make calls** and asks you to turn on call audio in the
  phone's Bluetooth settings, even though it is on. The watch makes calls over
  Android's Bluetooth hands-free link, which Watch Bridge can't connect itself,
  and Android doesn't always connect it after pairing. In the phone's Bluetooth
  settings, open the watch and turn **Calls** (call audio) off and on again; if
  that doesn't help, turn Bluetooth off and on. Developer options ▸ Health check
  shows whether call audio to the watch is connected.

If Samsung's watch apps are still on the phone, remove or disable them first
([Samsung phones](#samsung-phones)). `capture/FIRST-SESSION.md` walks through
a first connection in detail.

**Help wanted:** reports from real watches are the most useful contribution.
[CONTRIBUTING.md](CONTRIBUTING.md) explains how to export diagnostics, remove
personal data from them, read the watch's own log, and file a Watch report.

## Emulator with your PC's Bluetooth (optional)

For development, the Android emulator can use a real USB Bluetooth adapter via
Google's [Bumble](https://github.com/google/bumble) HCI bridge:

```sh
AVD=<your-avd> BT_USB_ID=8087:0029 ./bt-to-emulator.sh   # Linux loses Bluetooth while it runs
./bt-to-linux.sh                                         # give the adapter back
```

The first run creates `.venv/` with Bumble. HCI traffic is logged to
`private/logs/bridge.log`. Your user needs access to the USB device, for
example with a udev rule (adjust vendor/product IDs to your adapter):

```sh
echo 'SUBSYSTEM=="usb", ATTR{idVendor}=="8087", ATTR{idProduct}=="0029", MODE="0660", GROUP="plugdev"' \
  | sudo tee /etc/udev/rules.d/51-bt-passthrough.rules
sudo udevadm control --reload-rules && sudo udevadm trigger
```

## Safety

Samsung's servers are gone, so a watch that gets factory-reset or
reactivation-locked may not be recoverable. Watch Bridge therefore **never
sends** the host-manager messages that reset, lock, log out of, or wipe the
watch, and never builds destructive messages on other services. The block list
is enforced in `services/hostmanager/HostManagerSession.java` and covered by
tests. First-time setup (OOBE) mode is only for a watch that is already reset;
don't enable it for a watch that is set up and working.

**Your data stays on the phone.** Health data (ECG recordings, blood-pressure
readings, their consent and date of birth), diagnostics captures, crash logs, the WSM session keys and
your copy of Samsung's library are left out of Android's backups and
phone-to-phone transfers (`app/res/xml/data_extraction_rules.xml`). ECG and blood
pressure are off until you accept their terms, and Watch Bridge is not a medical device.

What the app reads, where it goes and which servers it contacts:
[PRIVACY.md](PRIVACY.md).

To report a security vulnerability, see [SECURITY.md](SECURITY.md). Please
don't open a public issue for it.

## License

Watch Bridge is free software under the **GNU General Public License v3.0 or
later** ([LICENSE](LICENSE)). Anyone who distributes the app or a modified
version must publish the complete source under the same license.

Because the app loads Samsung's closed-source WSM libraries at runtime, it adds
a GPL section 7 **permission to combine it with those libraries**
([LICENSE-EXCEPTION](LICENSE-EXCEPTION)). The permission covers only the
combination. It gives no rights to Samsung's libraries, which you still have to
obtain yourself (see [Samsung libraries](#samsung-libraries-optional-not-included)).
