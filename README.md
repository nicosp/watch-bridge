# Watch Bridge — Samsung Tizen watches on modern Android

Samsung has ended support for its Tizen watches (Galaxy Watch3 and earlier). On
current Android versions Galaxy Wearable can no longer install the watch
plugins, and their cloud services are gone. **Watch Bridge**
(`io.github.nicosp.watchbridge`) is an independent companion app: it talks to
the watch directly over Bluetooth, replacing Galaxy Wearable, the watch plugin
and Samsung Accessory Service.

What it does, in short ([Features](#features) has the details):

- Sets up a new or reset watch, and keeps it connected in the background
- Notifications with replies and dismiss sync, calls, SMS, contacts and calendar
- Weather, music control, photo and music transfer, phone GPS and internet for the watch
- Health data to Health Connect; ECG, blood pressure and cycle tracking, each off until you turn it on
- Watch faces, apps and tiles: switch, reorder, add and remove tiles, photos for photo faces, install `.tpk`/`.wgt` files; backup and restore (beta)
- The watch's own settings, power saving, storage clean-up, and locating the watch
- Find my phone, phone alarms on the watch, reminders, and "Open on phone"

The protocols were reverse-engineered from Samsung's Android apps for
interoperability. This project is not affiliated with or endorsed by Samsung.
"Samsung", "Galaxy" and "Tizen" are trademarks of their owners.

> **Status: alpha, pre-releases only.** There is no stable release yet
> and nothing on Google Play: each build on the
> [Releases](https://github.com/nicosp/watch-bridge/releases) page is a
> pre-release for testing. Everything is unit-tested and runs against a
> simulated watch on the Android emulator. The maintainer's Galaxy Watch3 has
> run with it on a real phone (a Xiaomi on Android 17) since December 2026:
> setup, staying connected, notifications, calls, messages, calendar, alarms,
> health sync, watch faces and most other features work there (the last column
> of [Features](#features); [FINDINGS.md §71–§72](FINDINGS.md)). A user reports
> a 2018 Galaxy Watch working too. The newest features, watch backup and
> restore (beta), are not yet tried on a watch. Expect rough edges. Read
> [Safety](#safety) before connecting a watch you care about. To install it, see
> [Using it with a watch](#using-it-with-a-watch).

## Screenshots

<table>
  <tr>
    <td><img src="docs/screenshots/main.png" width="200" alt="The main screen, before a watch is set up"></td>
    <td><img src="docs/screenshots/settings.png" width="200" alt="Settings: the features, grouped, each with a description"></td>
    <td><img src="docs/screenshots/faces.png" width="200" alt="Watch faces: the faces on the watch, the one showing marked"></td>
    <td><img src="docs/screenshots/ecg.png" width="200" alt="An ECG recording from the watch on ECG paper, with the watch's result"></td>
  </tr>
  <tr>
    <td>Main screen</td><td>Settings</td><td>Watch faces</td><td>ECG recording</td>
  </tr>
</table>

Taken on the Android emulator with made-up data (`app/test/screenshots.sh`).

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
A user also reports it working with a Galaxy S20 FE on LineageOS 24 and a
2018 Galaxy Watch ([#1](https://github.com/nicosp/watch-bridge/issues/1)).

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
| Galaxy Watch | SM-R800, SM-R810; LTE SM-R805, SM-R815 | 2018 | Galaxy Watch Plugin (`geargplugin`) | Same services and messages | Reported working by a user: SM-R805F, firmware R805FXXU1HVG1, Watch Bridge 0.0.10, December 2026 ([#1](https://github.com/nicosp/watch-bridge/issues/1); features not listed one by one) |
| Gear Sport | SM-R600 | 2017 | Gear S Plugin (`gearoplugin`) | Very likely: lacks only Bixby and stickers, which Watch Bridge doesn't implement; older watch firmware is untested | Not yet |
| Gear S3 frontier, classic | SM-R760, SM-R770; LTE SM-R765, SM-R775 | 2016 | Gear S Plugin (`gearoplugin`) | Very likely: its last firmware speaks SAP 4.1 (no Samsung library needed) and has the Watch3's services and host-manager messages (FINDINGS §65) | Not yet |
| Gear S2, S2 classic | SM-R720, SM-R732; 3G SM-R730, SM-R735 | 2015 | Gear S Plugin (`gearoplugin`) | As Gear Sport, but its 2015 firmware speaks SAP 3.2: Samsung's library needed there (later firmware unknown) | Not yet |

Letters after the model number (SM-R850**F**, SM-R765**V**) mark the region or carrier and
don't change support. Not covered: the Gear S (SM-R750, 2014; an older generation, doable if
someone with one can test, FINDINGS §65), Gear Fit2 and Fit2 Pro
(SM-R360, SM-R365), and the Galaxy Watch4 (SM-R860 to SM-R890) and later, which run Wear OS.

Whether a watch also needs Samsung's library depends on its firmware's SAP
version, not its model: see the table of firmwares read so far, by Tizen
version, in [Samsung libraries](#samsung-libraries-optional-not-included).

Only the Galaxy Watch3 has been tried on a real watch (one watch, FINDINGS.md §71);
the others are expected from the code. **Have one of the others?** Even "it
connected" or "it didn't" helps: open a
[watch report](../../issues/new?template=watch-report.yml), and the last column is
filled in from those reports (model number, firmware, date). LTE-only features (call
forwarding, eSIM) are not implemented for any model. Wear OS watches (Galaxy
Watch4 and later) use a different system and are not supported.

## Features

The last column is what has been tried on a real Galaxy Watch3: first with the emulator as
the phone (FINDINGS.md §71), and since December 2026 with a real phone (FINDINGS.md §72 and
later), where a version number says which pre-release it was tried with. On the real phone
the watch is set up, stays connected, and its services exchange messages without errors;
calls from the watch first need Android's call audio link (see [Known problems](#known-problems)).

| Area | What works (in code + tests) | On a real Watch3 |
|---|---|---|
| Transport | SAP over RFCOMM, WSM mutual authentication, AppCipher encryption, multi-channel services | Works, with Samsung's library and with the open-source WSM |
| Setup | Pair via Android's companion-device "watch" profile; optional first-time setup (OOBE) for a factory-reset watch; "Other watches" (⋮ menu) lists the other paired watches and forgets one (stops reconnecting, removes the companion association, and unpairs it on Android 16+, else in Bluetooth settings). The main screen shows the status and everyday actions; the feature switches are in Settings (the gear at the top) | Works, including setup of a factory-reset watch. Until 0.0.26 the watch ignored the phone's feature list (calls, messages, smart relay and the rest) sent at each connection, because one empty section was missing; fixed in 0.0.26, and the watch's own logs show it now takes the list (FINDINGS.md §75) |
| Notifications | Forwarding with icons, dismiss sync both ways, actions / quick replies | Forwarding, reply and dismiss sync both ways work; "Show on phone" opens the app on the phone |
| Calls | Incoming call alerts, answer / reject, call log sync | Alert with the caller's name, call log and calling from the watch work; answering not testable on the emulator. Silencing the ringer and clearing missed calls from the watch work around a system-only permission (ring muted until the call is answered or ends; the dialer's missed-call notification dismissed): not tried yet |
| Messages | SMS list and reply | Replying to an SMS notification and sending a new SMS from the watch's Messages app work. "Message history on the watch" (off by default; not yet in the Google Play version) sends the phone's texts to the watch's Messages app and keeps read and deleted in step (deleting on the watch leaves the phone's copy): works on the real watch since 0.0.5. Coming from 0.0.4, turn it off and on once (0.0.6) or update past 0.0.6, which sends the history again by itself. Sending your location from the watch's Messages app doesn't work: the watch's map app uses HERE's old map service, which no longer answers it, whatever the phone ([WEBPROXY.md §6](services/webproxy/WEBPROXY.md)) |
| Contacts | Encrypted contact sync; the watch's favourites list from the phone's starred contacts | Sync works; the favourites list shows on the watch, and a contact starred on the phone appears in it (0.0.19). "Edit" on the watch and unstarring not tried yet |
| Outlook | Not supported. The watch's Outlook app gets your mail from Microsoft's Outlook app on the phone through Samsung's accessory software, which Watch Bridge replaces; Outlook's mail notifications still reach the watch | Shows "install Outlook on the phone" |
| Calendar | Events, edits from the watch, alerts and reminders | Events and live changes work; events added, edited and deleted on the watch show up in the phone's calendar (Google Calendar) at the right time; a reminder reaches the watch as a calendar alert; snoozing it there alerts the watch again 5 minutes later (not tried on the watch yet) |
| Weather | Open-Meteo forecast pushed to the watch's weather app; Celsius or Fahrenheit from Android's setting. Weather locations: up to 9 cities after the current location, added under Settings (the watch's "Add location" opens the "Add a city" box on the phone, or a notification to tap when Android blocks it; [services/weather/WEATHER.md §8](services/weather/WEATHER.md)) | The current location works, and the watch's "Add location" opens the "Add a city" box on the phone. A city added there showing on the watch is not confirmed yet |
| Media | Music control, music / photo transfer to the watch (also from any app's Share menu), keeping a phone folder of songs on the watch (synced while it charges), voice memos and photos from the watch | Music control, sending photos and music to the watch, and voice memos from the watch work; pictures from the watch ("Copy to phone" in the watch's Gallery, saved to Pictures/Watch) work. Keeping a folder in sync is not yet tried. Wi-Fi Direct for big transfers (off by default) works for pictures from the watch; photos and music to the watch over it are not yet tried ([re/WIFI-DIRECT.md](re/WIFI-DIRECT.md)) |
| Location | Phone GPS for the watch (opt-in); the watch is told when the phone's GPS or network location is switched on or off | Works: the watch asks for a position after connecting and gets the phone's GPS fix. The on/off notice (0.0.19) not tried yet |
| Internet | Web proxy through the phone (local-network destinations blocked) | Works: with the watch's Wi-Fi off, its apps go online through the phone (weather, voice input) |
| Health | Samsung Health data mapped to Health Connect (partial) | Steps, heart rate and blood oxygen reach Health Connect with the watch's values; sleep and exercise not checked yet |
| Open on phone | The watch asks the phone to open a calendar event, the call log, the contacts or an app; Watch Bridge opens it with your phone's own apps (with the watch association; otherwise a notification to tap). Smart relay, off by default: while a notification is on the watch, turning on or unlocking the phone within 30 seconds opens it on the phone ([services/context/CONTEXT.md](services/context/CONTEXT.md)) | Works on the Watch3: smart relay (a message notification opened Messages on the phone), and "Open on phone" opened a calendar event, a link from a notification (in the phone's browser) and an app. Opening the call log and contacts tested on the emulator only |
| Camera | Camera remote: the watch's Camera Controller takes pictures with the phone's camera (shutter, timer, zoom, flash, lens; thumbnail on the watch; no live preview on the watch) | Not testable on our Watch3: it has no Camera Controller app, and the Galaxy Store no longer offers it |
| ECG | Off by default; turned on only after accepting the terms (and a date of birth, 22+). Receives each recording from the watch's ECG app, shows the waveform with the watch's own result, exports PDF/CSV, and on Android 16+ can save it to Health Connect medical records. Not a medical device; not yet tried with a real watch ([services/ecg/ECG.md](services/ecg/ECG.md)) | The Watch3's ECG app works with it after a factory reset set up through Watch Bridge (it switched itself off when an earlier setup reported a non-Samsung vendor); the watch connects and asks for the phone app, a first recording is still to come |
| Blood pressure (beta) | Off by default, behind its own terms (22+). Calibration with your own upper-arm cuff (3 rounds, you type the cuff's numbers), readings from the watch's blood-pressure app, and Health Connect blood-pressure records if you turn that on. Not a medical device ([services/bp/BP.md](services/bp/BP.md)) | Beta, untested: protocol worked out from Samsung's phone app; no calibration has been done through it yet |
| Cycle tracking (beta) | Off by default. The watch's Women's Health with your periods kept in Health Connect (shared with cycle apps that use it); Watch Bridge estimates only the next periods (average of your recent cycles, 28 days to start), no fertile window or ovulation. Asks for your last period start when there is none ([services/health/CYCLE.md](services/health/CYCLE.md)) | Works on the Watch3: with one period start entered on the phone, Women's Health shows the next period, and "period started" on the watch reaches Health Connect. Logging flow or symptoms on the watch not tested yet |
| Watch faces and apps | See the watch's faces, switch between them, reorder them and remove ones you installed; the last list stays visible while the watch is away ([services/hostmanager/WATCHFACES.md](services/hostmanager/WATCHFACES.md)). Apps: reorder, hide, open on the watch, uninstall ones you installed. Tiles: reorder, add and remove. Photos for the My Photo, Photo and U1 faces, both ways ([HOSTMANAGER.md](services/hostmanager/HOSTMANAGER.md) §5.1, §5.4). Experimental: install a `.tpk`/`.wgt` file you already have (main screen, or open or share the file with Watch Bridge); the watch accepts files with their original Galaxy Store signature ([services/packages/INSTALL.md](services/packages/INSTALL.md)) | Listing, switching, reordering, "Edit on phone" and installing work (a 2017 Galaxy Store face installed); removing not tried. Adding and removing tiles and photo-face photos are new and not tried yet |
| Watch settings | Do Not Disturb (also in step with the phone), theater and goodnight modes, power saving, the watch's notification switches, sound mode, volumes, vibration, system sounds, brightness, screen timeout, always-on, watch-face icons, the Home key, gestures and wake-up ([services/hostmanager/SETTINGS.md](services/hostmanager/SETTINGS.md)) | The watch sends all its settings; Do Not Disturb (until a time, scheduled days) and theater mode's duration were tried and work. Power saving, notification switches, volumes, the Home key and the rest are new and not tried yet |
| Watch storage and location | Storage by kind, clearing app caches, closing running apps you tick, and "Locate": the watch finds its own position and Watch Bridge shows it on a map ([HOSTMANAGER.md](services/hostmanager/HOSTMANAGER.md) §5.2) | New, not tried yet |
| Watch backup | **Back up and restore the watch (beta)** (main screen) saves one zip: the watch's settings, the order of faces, apps and tiles, the face that shows, hidden apps, and the files of faces and apps installed with Watch Bridge (kept after each install). Restoring shows what it would change first, then installs the faces and apps the watch is missing and sets what differs; it never removes anything. Apps' own data and health data can't be reached: Samsung backs those up only to Samsung Cloud ([services/hostmanager/HOSTMANAGER.md](services/hostmanager/HOSTMANAGER.md) §5) | Beta: backup (0.0.20) and restore (0.0.21) not yet tried on the watch |
| Watch logs (beta) | Developer options ▸ Health check ▸ Watch logs asks the watch for a zip of its own logs (its log buffers, a system-state dump and module logs) to share for bug reports ([services/hostmanager/HOSTMANAGER.md](services/hostmanager/HOSTMANAGER.md) §5.5; what it holds: [PRIVACY.md](PRIVACY.md)) | Works on the Watch3 (0.0.25): the watch collected its logs in under a minute and sent a 6.4 MB zip over Wi-Fi Direct in 5 s. When Wi-Fi Direct is off or fails, it comes over Bluetooth (about a minute for 7 MB) |
| Reminders | Off by default. Kept in [Tasks.org](https://tasks.org) 15.12 or later (offered for install when turned on; reminders kept in OpenTasks by earlier versions are copied over once): title, done, due time, repeat and check list both ways ([services/reminder/REMINDER.md](services/reminder/REMINDER.md)) | Works with the Watch3 now that Watch Bridge reports vendor "samsung" (the default): a reminder created on the watch arrived with its due time (in OpenTasks, before the move to Tasks.org). The other directions were tested on the emulator against OpenTasks; against Tasks.org only the copy is tested so far |
| Other | Find my phone, alarms | Find my phone works; alarms show on the watch, and dismiss or snooze from it. Checked with Google Clock and the Xiaomi Clock; the ColorOS (Oppo, Realme) and Samsung clocks are recognised but not tried yet |

[ARCHITECTURE.md](ARCHITECTURE.md) maps the code and explains the protocol terms.
Per-feature protocol notes live next to the code in `services/*/*.md`;
`FINDINGS.md` is the running research log.

## How the protocols were worked out

Samsung never documented these protocols. Their phone side was read from
Samsung's own Android apps (the watch plugin, Samsung Accessory Service and
Galaxy Wearable), decompiled for interoperability, and written down per service
with every statement marked as verified in the code, inferred, or unknown.
Watch Bridge's code is then written from those notes; it does not copy or
include decompiled code. The
watch's security protocol (WSM), which lives in a closed native library, was
reconstructed by tracing that library until an independent model reproduced it
byte for byte. Each finding is then tested against a simulated watch on the
emulator and, where possible, a real watch, using Watch Bridge's frame
recordings and the watch's own log. No Samsung code is in this repository: the
only Samsung names in it are the ones a protocol or Samsung's library requires
(message and field names, and the class and function names Samsung's WSM library
binds to).
[REVERSE-ENGINEERING.md](REVERSE-ENGINEERING.md) has the method, the tools and
how to get Samsung's APKs for research.

## Using it with a watch

1. **Install.** Download `watchbridge-<version>.apk` from the
   [Releases](https://github.com/nicosp/watch-bridge/releases) page and open it
   on the phone (Android asks you to allow installing from your browser or file
   manager; if Play Protect blocks it, see [Known problems](#known-problems)).
   Optional: compare its SHA-256 with the `.sha256` file next to it,
   or rebuild it from this source with `re/verify-release.sh` to confirm they
   match (see [DEVELOPMENT.md](DEVELOPMENT.md#building), which also explains building it yourself).
2. **Pair.** Open Watch Bridge and tap **Set up your watch**. Android's
   companion-device dialog finds the watch and grants the needed permissions.
   If the watch doesn't know this phone yet (it is new or reset and says "Check
   your phone", or it was set up with another phone or app), the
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
  cut-off as Samsung's own phone app). v1 depends on a secret table inside
  Samsung's library, which we haven't extracted and won't publish. The app asks
  for the library when such a watch connects.
- if you turn off **Use the open-source WSM** in Developer options, to use
  Samsung's implementation instead. The switch applies from the next connection.

The SAP version comes with the watch's firmware, not its model, and Samsung
doesn't publish it. These are the firmwares we have read it from (FINDINGS §65).
The Tizen version is the one each firmware reports (`platform.version`):

| Tizen | Firmware | Watch | SAP version | WSM | Samsung's library |
|---|---|---|---|---|---|
| 2.2.1 | R750XXU1ANJ4 (2014) | Gear S (SM-R750, not supported) | 518 | v1 | Needed |
| 2.3.1 | R720XXU2AOJ3 (2015, launch) | Gear S2 sport (SM-R720) | 770 (SAP 3.2) | v1 | Needed |
| 4.0.0.7 | R760XXU2FTD4 (2020, last) | Gear S3 frontier (SM-R760) | 1025 (SAP 4.1) | v2 | Not needed |
| 5.5.0.2 | R850XXU1DWK2 (2023) | Galaxy Watch3 (SM-R850) | 1025 (SAP 4.1) | v2 | Not needed |

Not yet read: the Gear S2's later firmware (up to Tizen 2.3.2, 2017), the
Gear Sport (last Tizen 4.0) and the other Tizen 5.5 watches (Galaxy Watch,
Watch Active, Active2). Going by the table, the Tizen 4.0 and 5.5 ones very
likely speak 4.1 as well.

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
- **Bundle it at build time**, for your own APK only: [DEVELOPMENT.md](DEVELOPMENT.md#bundling-samsungs-libraries-in-your-own-build).

An APK built without it (`WSM_LIBS=none`, see [DEVELOPMENT.md](DEVELOPMENT.md#building)) contains no
Samsung code and can be shared.

When it is used, Samsung's library runs only in a separate **isolated process**
(`app/.../secure/WsmService`, `android:isolatedProcess`). That process has no
permissions and can't reach Watch Bridge's files, contacts, notifications or
the network. It exists only while a watch is connected, so the library is
unloaded whenever no watch is connected, and a crash there doesn't take Watch
Bridge down. The app hands it the added `libwsm2.so` as an open file, because
the isolated process can't open the app's files.

## Development

Building the app, the project layout, the tests and the test emulators are in
[DEVELOPMENT.md](DEVELOPMENT.md). [CONTRIBUTING.md](CONTRIBUTING.md) explains how
to help, [ARCHITECTURE.md](ARCHITECTURE.md) maps the code and
[REVERSE-ENGINEERING.md](REVERSE-ENGINEERING.md) describes how the protocols were
worked out.

## Safety

Samsung's servers are gone, so a watch that gets factory-reset or
reactivation-locked may not be recoverable. Watch Bridge therefore **never
sends** the host-manager messages that reset, lock, log out of, or wipe the
watch, and never builds destructive messages on other services. The block list
is enforced in `services/hostmanager/HostManagerSession.java` and covered by
tests. First-time setup (OOBE) mode is only for a watch that is already reset;
don't enable it for a watch that is set up and working.

**Don't rely on Watch Bridge in an emergency.** The watch's SOS (pressing the
Home key 3 times, fall detection) doesn't work: Watch Bridge tells the watch
it is off ([SOS.md](services/hostmanager/SOS.md)). Android lets only the
phone's own dialer call an emergency number such as 112, so dialling one on
the watch opens it in the phone's dialer, where you press call.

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
