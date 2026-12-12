# The Android app

`src/main/java/io/github/nicosp/watchbridge/app/` ties the transport (`../sap`) and the
service codecs (`../services`) to Android. ARCHITECTURE.md has the overall map.

| Area | Classes |
|---|---|
| Connection | `WatchService` (foreground service: owns `SapConnection`, reconnects, picks the WSM implementation), `WatchStore`, `ServiceChannel`, `WatchPresenceService`, `BootReceiver` |
| WSM | `secure/` (Samsung's library in the isolated process: `WsmService`, `WsmHost`, `RemoteWsmCrypto`, `WsmBlobCrypto`), `WsmLibrary` (adding the user's `libwsm2.so`); the open-source `JavaWsmCrypto` is in `../sap` |
| From the watch | `WatchActions` (the router's Android side), `SaftHub` (file transfer) |
| From other apps | `ShareActivity` ("Send to watch" in the share sheet: photos and music, through `MediaPush`) |
| To the watch | `NotificationForwarder`, `PhoneNotificationListener`, `CallMonitor`, `CalendarBridge`, `ContactsBridge`, `CallLogBridge`, `AlarmMirror`, `WeatherSource`, `MediaPush`, `PeriodicPushes`, `LocationBridge` |
| Features | `CameraActivity`/`CameraBridge`, `HealthBridge` + `health/`, `Ecg*` (ECG, services/ecg/ECG.md), `PackageInstall`, `WatchFacesActivity`/`FaceCache`, `SmsBridge`, `MediaBridge`/`MediaSaver`, `FindPhoneRinger` |
| Screens and settings | `MainActivity`, `SettingsActivity`, `DeveloperActivity`, `WsmLibraryActivity`, `ReportActivity`, `Features` (per-feature switches), `Compat`, `Ui` |
| Diagnostics | `FrameRecorder`, `DiagnosticsExport`, `Report`/`ReportProvider`, `CrashLog`, `DebugInject` (test hook, `adb shell` only) |

Text is in `res/values/strings.xml`; `res/xml/data_extraction_rules.xml` keeps
health data, diagnostics and keys out of backups.

## Build and test

    app/build-app.sh                  # -> app/build/app.apk (README.md, "Building")
    adb install -r app/build/app.apk
    app/test/ui-smoke.sh              # the app's screens on the emulator (also in run-all-tests.sh)

`app/test/` also holds `HealthMappingTests` and `WsmLibraryTests` (desktop JVM).
The simulated watch (`../sim-test`) drives the real transport and codecs on the
emulator.

`CaptureConfig.java` collects the few values a capture from a real watch should
confirm (`capture/`); until then the app logs that it uses defaults taken from
Samsung's code.

Status: wired end to end and tested against the simulated watch. On a real
Galaxy Watch3 most everyday features work; the README's feature table and
FINDINGS.md §71 say which, and which are untried or failing.
