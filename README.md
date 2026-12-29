# Watch Bridge — Samsung Tizen watches on modern Android

Samsung has ended support for its Tizen watches (Galaxy Watch3 and earlier). On
current Android versions Galaxy Wearable can no longer install the watch
plugins, and their cloud services are gone. **Watch Bridge**
(`io.github.nicosp.watchbridge`) is an independent companion app: it talks to
the watch directly over Bluetooth, replacing Galaxy Wearable, the watch plugin
and Samsung Accessory Service.

What it does:

- Sets up a new or reset watch, and keeps it connected in the background
- Notifications with replies and dismiss sync, calls, SMS, contacts and calendar
- Weather, music control, photo and music transfer (or a folder of songs kept on the watch), phone GPS and internet for the watch
- Health data to Health Connect; ECG, blood pressure and cycle tracking, each off until you turn it on
- Watch faces, apps and tiles: switch, reorder, customise built-in faces, add and remove tiles, photos for photo faces, install `.tpk`/`.wgt` files; backup and restore (beta)
- The watch's own settings, power saving, storage clean-up, and locating the watch
- Find my phone, phone alarms on the watch, reminders, and "Open on phone"

[docs/FEATURES.md](docs/FEATURES.md) lists every feature and what has been tried on a real watch.

This project is not affiliated with or endorsed by Samsung. "Samsung", "Galaxy"
and "Tizen" are trademarks of their owners.

## Screenshots

<table>
  <tr>
    <td><img src="docs/screenshots/main.png" width="200" alt="The main screen, with a watch connected"></td>
    <td><img src="docs/screenshots/settings.png" width="200" alt="Settings: the features, grouped, each with a description"></td>
    <td><img src="docs/screenshots/faces.png" width="200" alt="Watch faces: the faces on the watch, the one showing marked"></td>
    <td><img src="docs/screenshots/ecg.png" width="200" alt="An ECG recording from the watch on ECG paper, with the watch's result"></td>
  </tr>
  <tr>
    <td>Main screen</td><td>Settings</td><td>Watch faces</td><td>ECG recording</td>
  </tr>
</table>

Taken on the Android emulator with made-up data (`app/test/screenshots.sh`).

## What you need

**A phone with Android 13 or later.** Health sync also needs Android's Health
Connect, built into Android 14 and later; without it, health sync is off and
everything else works. Tried so far on a Xiaomi phone on Android 17, and
reported working on a Galaxy S20 FE with LineageOS 24
([#1](https://github.com/nicosp/watch-bridge/issues/1)).

**A Samsung Tizen watch.** The Galaxy Watch3 is the reference model, and a 2018
Galaxy Watch is reported working. The Galaxy Watch Active and Active2 and the
Gear S2, S3 and Sport are expected to work but not tried yet:
[docs/WATCHES.md](docs/WATCHES.md) has the models and what is known for each.
The Galaxy Watch4 and later run Wear OS and are not supported.

Most watches need nothing from Samsung. Some older watch firmware needs
Samsung's security library, which you add once; the app asks when a watch
needs it ([docs/GET-SAMSUNG-LIBRARY.md](docs/GET-SAMSUNG-LIBRARY.md)).

### On a Samsung phone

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
    Samsung's library ([docs/GET-SAMSUNG-LIBRARY.md](docs/GET-SAMSUNG-LIBRARY.md)).
- **These can stay:** Samsung Health, Samsung Health Monitor and Galaxy Store.
  Without Accessory Service they can't reach the watch. Galaxy Store helps: the
  Store's "Show on phone" on the watch opens it.
- **Auto Blocker** (Settings ▸ Security and privacy ▸ Auto Blocker) blocks apps from outside
  Galaxy Store: turn it off while you install the APK, then back on.

With adb, `capture/switch-to-watchbridge.sh` disables Galaxy Wearable, the
Watch3 plugin and Accessory Service in one go and `capture/restore-samsung.sh`
puts them back (both accept `--dry-run`).

## Install and set up

1. **Install.** Download `watchbridge-<version>.apk` from the
   [Releases](https://github.com/nicosp/watch-bridge/releases) page and open it
   on the phone (Android asks you to allow installing from your browser or file
   manager; if Play Protect blocks it, see [Known problems](#known-problems)).
   Optional: compare its SHA-256 with the `.sha256` file next to it,
   or rebuild it from this source with `re/verify-release.sh` to confirm they
   match (see [DEVELOPMENT.md](docs/DEVELOPMENT.md#reproducible-builds), which also explains building it yourself).
   From 0.1.1 each release also has `watchbridge-fdroid-<version>.apk`, the build
   for F-Droid: only free software, so watches on very old firmware that need
   Samsung's library ([docs/GET-SAMSUNG-LIBRARY.md](docs/GET-SAMSUNG-LIBRARY.md))
   can't connect with it. Both are signed with the same key and install over
   each other.
2. **Pair.** Open Watch Bridge and tap **Set up your watch**. It asks you to turn
   Bluetooth on if it is off, then which watch: one already paired with this phone,
   or one that isn't paired yet. A paired watch with a changed name is recognised
   too; if it isn't, choose **My watch is paired, but isn't listed here**. Android's
   companion-device dialog then finds the watch and grants the needed permissions.
   If the watch doesn't know this phone yet (it is new or reset and says "Check
   your phone", or it was set up with another phone or app), the
   main screen says so and offers **Set up**: Watch Bridge never sets a watch up
   from scratch unless you tap it, and you confirm once more at the end. For
   another watch later, use ⋮ ▸ **Set up a watch…**.
   Setting up with a new phone resets the watch, so note your faces, apps and
   settings first. `docs/capture/NEW-WATCH.md` covers the new-watch setup in detail.
3. **Choose features.** The main screen shows the connection and a checklist
   of what's left to allow; the feature switches are in **Settings** (the gear
   at the top).
   ECG, blood pressure, cycle tracking and reminders stay off until you turn
   them on.
4. **Keep it running.** Watch Bridge has to keep running in the background to
   stay connected. Pairing exempts it from Android's own battery optimisation,
   and Developer options ▸ Health check says if that or background use is
   restricted. Phone makers add their own app killers on top, which apps can't
   see, so check these once (they are also in the app, under ⋮ ▸ **Help**).
   If the phone keeps Watch Bridge from starting after an update or a restart,
   the main screen says so the next time you open it:
   - Xiaomi: turn **Autostart** on for Watch Bridge (**Open Autostart** in
     Help, or the phone's Security app; on older versions also in App info), and
     in Settings ▸ Apps ▸ Manage apps ▸ Watch Bridge set **Battery saver** to
     **No restrictions**.
   - Samsung: Settings ▸ Apps ▸ Watch Bridge ▸ Battery: **Unrestricted**; and
     in Settings ▸ Battery ▸ Background usage limits, keep Watch Bridge out of
     Sleeping and Deep sleeping apps (or add it to Never sleeping apps).
   - Other makers: [dontkillmyapp.com](https://dontkillmyapp.com) lists the
     settings per phone.
5. **Update.** Settings, About, *Check for updates* says if there is a newer version and
   opens its page. Install a newer APK from Releases over the old one; the pairing
   and your settings are kept.

## Known problems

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
  itself when the watch is in range again, but the watch doesn't tell the phone
  it is back: after more than half an hour off or away it can take 15 minutes or
  more. Tap **Try now** on the main screen to connect at once. A longer gap usually
  means the phone stopped Watch Bridge in the background: check
  [Keep it running](#install-and-set-up) and the Health check. With Extra
  checks on (Developer options), **⋮ ▸ Send a report…** includes a connection
  history: each disconnect with its reason, and each reconnect.
- **Calls have no sound on the watch.** The watch takes calls over Android's
  Bluetooth hands-free link; Watch Bridge now tells the watch to open that link
  itself, so call audio comes up on its own when the watch connects, including
  after it has been out of range. If a call still has no sound, open the watch
  in the phone's Bluetooth settings and turn **Calls** (call audio) off and on
  again; if that doesn't help, turn Bluetooth off and on. Developer options ▸
  Health check shows whether call audio to the watch is connected.

If Samsung's watch apps are still on the phone, remove or disable them first
([On a Samsung phone](#on-a-samsung-phone)). `docs/capture/FIRST-SESSION.md` walks through
a first connection in detail.

## Safety

A factory reset on its own is recoverable: Watch Bridge can run first-time setup
on a reset watch, and we have done so on a Galaxy Watch3. The real danger is
**Reactivation Lock**. With it on, a reset watch demands its Samsung account
before it will set up again, and Watch Bridge can't satisfy that — it needs
Samsung's servers. Getting past it then takes Samsung's own software (Galaxy
Wearable with the Galaxy Watch3 plug-in) on a phone with an older Android version
that still runs them. Watch Bridge therefore **never sends** the messages that
reset, lock, log out of, or wipe the watch. First-time setup mode is only for a
watch that is already reset; don't use it for a watch that is set up and working.

**Don't rely on Watch Bridge in an emergency.** The watch's SOS (pressing the
Home key 3 times, fall detection) doesn't work: Watch Bridge tells the watch it
is off ([SOS.md](docs/services/hostmanager/SOS.md)). Android lets only the
phone's own dialer call an emergency number such as 112, so dialling one on the
watch opens it in the phone's dialer, where you press call.

ECG and blood pressure are off until you accept their terms, and Watch Bridge is
not a medical device.

## Privacy

Your data stays on the phone: health data, diagnostics, crash logs and the
watch's security keys are left out of Android's backups and phone-to-phone
transfers. What the app reads, where it goes and which servers it contacts:
[docs/PRIVACY.md](docs/PRIVACY.md). To report a security vulnerability, see
[docs/SECURITY.md](docs/SECURITY.md); please don't open a public issue for it.

## Help wanted

Reports from real watches are the most useful contribution, even "it connected"
or "it didn't" from a model nobody has tried yet: open a
[watch report](../../issues/new?template=watch-report.yml).
[docs/CONTRIBUTING.md](docs/CONTRIBUTING.md) explains how to export diagnostics,
remove personal data from them, and read the watch's own log.

## Documentation

Everything else is in [docs/](docs/README.md): features, supported
watches, building the app, the code's architecture, how the protocols were
worked out, and the protocol notes for each watch service.

## How it was made

Watch Bridge was developed with heavy use of AI: most of the code, the protocol
analysis and the documentation were written with Anthropic's Claude (Claude
Code), under the maintainer's direction. The maintainer sets the goals and
decisions and tests each build on a real Galaxy Watch3 and phone; reports from
those tests drive the fixes. Commits Claude co-wrote are marked in the git
history (`Co-Authored-By: Claude`). Everything is open source, so anyone can
review it. The protocols were worked out from Samsung's own Android apps for
interoperability, and no Samsung code is in this repository
([docs/REVERSE-ENGINEERING.md](docs/REVERSE-ENGINEERING.md)).

## License

Watch Bridge is free software under the **GNU General Public License v3.0 or
later** ([LICENSE](LICENSE)). Anyone who distributes the app or a modified
version must publish the complete source under the same license.

Because the app loads Samsung's closed-source WSM libraries at runtime, it adds
a GPL section 7 **permission to combine it with those libraries**
([LICENSE-EXCEPTION](LICENSE-EXCEPTION)). The permission covers only the
combination. It gives no rights to Samsung's libraries, which you still have to
obtain yourself (see [docs/GET-SAMSUNG-LIBRARY.md](docs/GET-SAMSUNG-LIBRARY.md)).

Wi-Fi QR codes are read with [ZXing](https://github.com/zxing/zxing), under the Apache License 2.0.
