# The Android app

`src/main/java/io/github/nicosp/watchbridge/app/` ties the transport (`../sap`) and the
service codecs (`../services`) to Android. ARCHITECTURE.md has the overall map.

| Area | Classes |
|---|---|
| Connection | `WatchService` (foreground service: owns `SapConnection`, reconnects, picks the WSM implementation), `WatchStore`, `ServiceChannel`, `WatchPresenceService`, `BootReceiver`; `WatchLink` (`BluetoothLink`, and `WifiDirectLink`/`WifiDirect`/`WifiP2pGroup` for big transfers over Wi-Fi Direct) |
| WSM | `secure/` (Samsung's library in the isolated process: `WsmService`, `WsmHost`, `RemoteWsmCrypto`, `WsmBlobCrypto`), `WsmLibrary` (adding the user's `libwsm2.so`); the open-source `JavaWsmCrypto` is in `../sap` |
| From the watch | `WatchActions` (the router's Android side), `SaftHub` (file transfer) |
| From other apps | `ShareActivity` ("Send to watch" in the share sheet: photos and music, through `MediaPush`) |
| To the watch | `NotificationForwarder`, `PhoneNotificationListener`, `CallMonitor`, `CalendarBridge`, `ContactsBridge`, `CallLogBridge`, `AlarmMirror`, `WeatherSource`/`WeatherCities` (weather locations), `MediaPush`, `PeriodicPushes`, `LocationBridge` |
| Features | `CameraActivity`/`CameraBridge`, `HealthBridge` + `health/`, `Ecg*` (ECG, docs/services/ECG.md), `PackageInstall`/`KeptPackages`, `BackupActivity` (watch backup and restore, services `WatchBackup`), `WatchFacesActivity`/`FaceCache`, `SmsBridge`, `SmsHistory`/`SmsReadMarker` (message history), `CallControl`/`RingerMute`, `MediaBridge`/`MediaSaver`, `FindPhoneRinger` |
| Screens and settings | `MainActivity`, `SettingsActivity`, `DeveloperActivity`, `WsmLibraryActivity`, `ReportActivity`, `Features` (per-feature switches), `Compat`, `Ui`, `Screen` (what the screens below the main one share: Back arrow, scrolling page, Refresh), `WatchEvents`/`WatchListener` (what the watch did, for the screens showing) |
| Diagnostics | `FrameRecorder`, `DiagnosticsExport`, `Report`/`ReportProvider`, `CrashLog`, `DebugInject` (test hook, `adb shell` only) |

Text is in `res/values/strings.xml`; `res/xml/data_extraction_rules.xml` keeps
health data, diagnostics and keys out of backups.

## Build and test

    app/build-app.sh                  # -> app/build/app.apk (DEVELOPMENT.md, "Building"); releases
    adb install -r app/build/app.apk
    ./gradlew :app:installGithubDebug # or Run in Android Studio: a debug APK (installFdroidDebug: no NDK)
    app/test/ui-smoke.sh              # the app's screens on the emulator (also in run-all-tests.sh)

`src/test/java` holds the app's unit tests (desktop JVM, `./gradlew :app:test`). Code that needs only preferences or files is
tested with `FakeContext`; android.jar itself only throws there.
`build.gradle` builds into `build/app` at the top of the repository: debug APKs, and the
unsigned release APKs that `build-app.sh` signs into `app/build`. One flavor per build:
`github` (`wsm-min` and `src/samsung`: adding and running Samsung's library), `fdroid` and `play`
(`src/nolib`: no way to the library; their `AndroidManifest.xml` removes its process and screen,
and Play's READ_SMS too), and `bundle` (Samsung's libraries in the APK, for your own use).
`version.properties` is the app's version.
The simulated watch (`../sim-test`) drives the real transport and codecs on the
emulator.

`CaptureConfig.java` collects the few values a capture from a real watch should
confirm (`capture/`); until then the app logs that it uses defaults taken from
Samsung's code.

Status: wired end to end and tested against the simulated watch. On a real
Galaxy Watch3 most everyday features work; the README's feature table and
FINDINGS.md §71 say which, and which are untried or failing.
