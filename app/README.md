# App plumbing — wiring real phone data to the watch

The integration layer that ties everything together into a companion app.

```
WatchService (foreground)       src/io/github/nicosp/watchbridge/app/
  owns SapConnection (RFCOMM + WSM auth + AppCipher)   -> ../sap + ../wsm-test
  opens a ServiceChannel per feature (encrypt/decrypt choke point)
  PhoneNotificationListener (NotificationListenerService)
     -> NotificationCodec.newNotification() -> notification channel
  CallMonitor (telephony)  -> SaCallCodec -> call channel 104
  sendMedia() -> MediaTransfer -> media channels (music 1001 / gallery 4444 / voice 2738)
  find-phone  -> HmJsonCodec mgr_fmd_* on the host-manager bus
```

Status: all features are wired and tested against the simulated watch
(`../sim-test`); not yet validated on a real watch. See ../README.md.

## Build & run (ready now)

    app/build-app.sh                 # needs the Samsung APK (../README.md); assembles WSM + libs + transport + codecs + plumbing -> signed APK
    adb install -r app/build/app.apk # installs; verified to launch on Android 17
    # In the app: Grant notification access, then tap your paired watch to connect.

The app BUILDS, INSTALLS and RUNS today (verified on the emulator). Components
wired: MainActivity (pick watch) -> WatchService (SapConnection + WSM + channels)
-> PhoneNotificationListener / CallMonitor / MediaTransfer / HealthMapping.

## The post-capture loop (what "ready" means)

Every value that needs a real watch is in ONE file: CaptureConfig.java. So:
1. Run the capture once: ../bt-to-emulator.sh ; ../capture/capture.sh ;
   python3 ../capture/parse.py out   ->  out/DETAILS.md
2. Copy the values from DETAILS.md into CaptureConfig.java (authMode handling,
   notification channel id, profile-id strings, call command codes), set
   CAPTURED = true.
3. app/build-app.sh ; adb install -r build/app.apk
That's it — no other code changes. Until then the app runs with clearly-labelled
unconfirmed defaults ("Capture: UNCONFIRMED defaults" on screen).
