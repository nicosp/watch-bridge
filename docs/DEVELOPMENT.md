# Developing Watch Bridge

How to build Watch Bridge, how the repository is laid out, and how to run the
tests. Using the app is covered in the [README](../README.md);
[CONTRIBUTING.md](CONTRIBUTING.md) explains how to help and
[ARCHITECTURE.md](ARCHITECTURE.md) maps the code.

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

## Building

Run `./doctor.sh` first: it checks everything below and says how to get what's
missing.

Requirements: JDK 17+, the Android SDK (build-tools, a platform and the NDK)
and `zip`/`unzip`. The versions releases use are pinned in `env.sh`
(build-tools 37.0.0, android-37.0, NDK 27.2.12479018, with JDK 17); install them
with `sdkmanager $(. ./env.sh; echo "$SDK_PACKAGES")`. Other versions work too,
and then `./doctor.sh` points out the difference. The Samsung Accessory Service
APK ([below](#bundling-samsungs-libraries-in-your-own-build)) is needed only to bundle Samsung's library.

```sh
export ANDROID_HOME=~/Android/Sdk          # or ANDROID_SDK_ROOT
app/build-app.sh                           # -> app/build/app.apk
adb install -r app/build/app.apk
```

`app/build-app.sh` has Gradle build the APK unsigned
(`./gradlew :app:assemble<Flavor>Release`, one flavor per build), then signs it
with `apksigner`. Which build is `WSM_LIBS`:

| `WSM_LIBS=` | Gradle flavor | APK contents | Share it? |
|---|---|---|---|
| `bundle` (default when the Samsung APK is present) | `bundle` | Samsung's two libraries included | No, for your own use |
| `none` (default otherwise; needs the NDK) | `github` | no Samsung code: our bridge and loader built in; `libwsm2.so` is added in the app, only for WSM v1 watches | Yes: the GitHub release, `watchbridge-<version>.apk` |
| `fdroid` (no NDK needed) | `fdroid` | only free software, for F-Droid: no native code and no way to add the library (`app/src/nolib` replaces `app/src/samsung`; `app/src/fdroid/AndroidManifest.xml` removes the library's process and screen). Every watch uses the open-source WSM; WSM v1 watches (Gear S2 launch firmware) can't connect | Yes: `watchbridge-fdroid-<version>.apk`, and F-Droid ([below](#f-droid)) |
| `play` (no NDK needed) | `play` | as `fdroid`, for Google Play, which doesn't allow loading native code from outside the APK; also no `READ_SMS` until Google approves its SMS permissions declaration | Yes, but not published yet |

The version is `app/version.properties` (`VERSION_NAME` and `VERSION_CODE` in
the environment override it). The signing key is `SIGN_KEYSTORE`,
`SIGN_STOREPASS`, `SIGN_ALIAS` and `SIGN_KEYPASS`; without them a throwaway debug
key is generated on the first build (gitignored).

`WSM_LIBS=none` builds two small open-source libraries from `app/wsm-jni/`:
the bridge (`wsm_jni.c`, linked against a stub `libwsm2.so` that is never
shipped) and a loader (`wsm_loader.c`) that maps the user's `libwsm2.so` from a
file descriptor. Because they are arm64, Android also runs the app as arm64 on
x86_64 devices (Chromebooks, emulators), where Samsung's library then loads
through Android's translation layer.

Machine-specific settings can go in `private/env.local.sh` (sourced by
`env.sh`, gitignored). `env.sh` uses the pinned versions when they are
installed, else the newest installed; override with `BUILD_TOOLS=` /
`ANDROID_JAR=` / `ANDROID_NDK_HOME=`.

### Making a release

1. Set `app/version.properties` to the new version: `versionName` like `1.2.3`,
   and `versionCode` = major × 1000000 + minor × 1000 + patch (1.2.3 → 1002003).
   Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, what's
   new in at most 500 characters, which F-Droid shows. Commit and push.
2. Publish a GitHub release with the tag `v<versionName>`.

`.github/workflows/release.yml` then runs the tests, checks that the tag and
the version file agree, builds `WSM_LIBS=none` and `WSM_LIBS=fdroid`, checks what
each contains, rebuilds both in a second directory to check they are
reproducible, and attaches both APKs and their SHA-256 to the release. The
signing key is kept as secrets of the repository's `release` environment, which
only that workflow uses, and only for a published release from a `v*` tag (see
the top of the workflow).

### Reproducible builds

The same commit, version and pinned tool versions (env.sh, and JDK 17: javac's
output differs between JDK versions) give the same unsigned APK, byte for byte.
`app/build/app-unsigned.apk` is that APK, and `app/build/app.apk` is it signed:
v2/v3 signing adds only a signing block (`apksigner --alignment-preserved`), so
taking it out (`re/apk-unsign.py`) gives the unsigned APK back. Anyone can check
that a release was built from this source:

```sh
git checkout v1.2.3
re/verify-release.sh watchbridge-1.2.3.apk   # rebuilds it, compares it without its signature
```

CI checks this on every run by rebuilding the APK in a second directory. To keep
the Gradle build reproducible, `app/build.gradle` leaves out what depends on the
machine or the checkout: no version-control file (`vcsInfo`), no dependency
list in the signing block (`dependenciesInfo`), no minifying, and our native
libraries as `env.sh` builds them (`keepDebugSymbols`: not stripped again).
Releases up to 0.1.0 were built without Gradle: check those with the
`re/verify-release.sh` of their own tag.

### F-Droid

F-Droid builds the `fdroid` flavor from each release's tag with the recipe in
`fdroid/io.github.nicosp.watchbridge.yml` (a copy of the one in
[fdroiddata](https://gitlab.com/fdroid/fdroiddata)), checks that it matches the
release's `watchbridge-fdroid-<version>.apk` without its signature, and then
ships that APK as it is, signed with the release key. So the F-Droid and GitHub
builds install over each other, keeping the watch's pairing. Its store listing
(descriptions, icon, screenshots, changelogs) is `fastlane/metadata/android/en-US/`.

It finds new releases from the tags and reads their versions from
`app/version.properties`, so a release needs nothing more for F-Droid. A change
to how the app is built (a new SDK, NDK or JDK version, or a new build step)
also needs the recipe changed: change the copy here and send the same change to
fdroiddata. The first submission is a merge request there that adds the recipe
as `metadata/io.github.nicosp.watchbridge.yml`, without its header comment, and
with `commit:` set to the full hash of the release's tag (fdroiddata takes no tag
names there).

Check a recipe change with [fdroidserver](https://gitlab.com/fdroid/fdroidserver)
before sending it, in a copy of fdroiddata's configuration. `fdroid build` runs
the recipe as F-Droid's build server does (it skips the `sudo:` lines, so give it
JDK 17 yourself) and compares its APK with the release's:

```sh
git clone --depth 1 --filter=blob:none --sparse https://gitlab.com/fdroid/fdroiddata.git
cd fdroiddata && git sparse-checkout set config && mkdir metadata
sed -n '/^Categories:/,$p' ../watch-bridge/fdroid/io.github.nicosp.watchbridge.yml \
  | sed "s/^    commit: v.*/    commit: $(git -C ../watch-bridge rev-parse 'v1.2.3^{commit}')/" \
  > metadata/io.github.nicosp.watchbridge.yml
fdroid lint io.github.nicosp.watchbridge
fdroid rewritemeta io.github.nicosp.watchbridge && git status --short metadata   # must not change it
fdroid checkupdates --allow-dirty io.github.nicosp.watchbridge    # finds the newest tag's version
JAVA_HOME=/path/to/jdk-17 fdroid build -v -l io.github.nicosp.watchbridge
```

`fdroid build` needs `gradle` (F-Droid's server runs the Gradle version the
wrapper names, without the wrapper jar) and `sdkmanager` on the `PATH`, and
`ANDROID_HOME`. It removes signing settings from `app/build.gradle` before
building, the `signingConfigs` block and each line that is only a `signingConfig`
setting, so those must stay on their own lines. It ends with "compared built
binary to supplied reference binary successfully" when the release's APK
matches. Releases before 0.1.2 can't be built by F-Droid: their debug signing
setting shared a line with another one.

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

For development, Gradle builds debug APKs of the same flavors, and Android
Studio's Run uses them:

```sh
./gradlew :app:installGithubDebug   # as the GitHub release: our WSM bridge and loader (needs the NDK)
./gradlew :app:installFdroidDebug   # as the F-Droid build: no native code, no NDK needed
```

The native code is needed only for WSM v1 watches, which use Samsung's
`libwsm2.so`; newer watches work with either. A debug build is signed with
`app/debug.keystore`, as local `build-app.sh` builds are, so the two install
over each other but not over a release. Either way the APK contains only this
repository's code and one library: ZXing's `core` (Apache License 2.0), which
reads Wi-Fi QR codes.

Gradle checks every plugin and library it downloads (the Android Gradle Plugin,
Lint, JUnit, Animal Sniffer and what they pull in) against the SHA-256 sums in
`gradle/verification-metadata.xml`, and stops at one that differs or isn't
listed. After changing a version in a `*.gradle` file, record the new sums with
the tasks the tests and the release run, then check the changes in the file
before committing them. Use an empty Gradle cache, as below: files already in
yours can be left out of the list, and then the build fails on a fresh clone
(CI checks this in `.github/workflows/clean-build.yml`):

```sh
GRADLE_USER_HOME="$(mktemp -d)" ./gradlew --no-daemon \
  --write-verification-metadata sha256 --rerun-tasks test :services:testClasses \
  :services:androidTestLibs :app:assemblePlayDebug :app:assembleGithubDebug \
  :app:assembleGithubRelease :app:assembleFdroidRelease :app:assemblePlayRelease \
  :sap:animalsnifferMain :services:animalsnifferMain :app:lintGithubDebug
```

## Bundling Samsung's libraries in your own build

Most watches need no Samsung code: when and why a watch needs Samsung's WSM
library, and how app users add it, is in the
[GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md#which-watches-need-it). For your own use you
can also bundle Samsung's libraries into the APK at build time:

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
  too, for pull requests and pushes to main. `app/test/screenshots.sh` takes the
  README's screenshots the same way, with made-up data (`docs/screenshots/`).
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

