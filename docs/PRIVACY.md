# Privacy

Watch Bridge has no account, no server of its own, no analytics, no ads and no
crash reporting service. It connects your phone to your watch over Bluetooth, and
everything it handles stays on the phone, the watch, or the places on your phone
you choose (Health Connect, your calendar, Tasks.org). Nothing is sent to the
project's maintainers unless you send it yourself.

## What it reads and where it goes

| Data | Why | Goes to |
|---|---|---|
| Notifications (app name, icon, text, actions) | Shown on the watch; replies and dismissals come back | The watch |
| Calls and call log, contacts | Caller names, call alerts, the watch's Phone and Contacts apps, moving a call's sound to the watch when you ask for it there | The watch (contacts encrypted) |
| SMS | The watch's Messages app: texts arrive through their notifications, replies go out as SMS. Only with "Message history on the watch" switched on (off by default; left out of the Google Play build, which is not published) does Watch Bridge read the phone's texts: those of the last 30 days and new ones | The watch; replies are sent as SMS by the phone |
| Calendar | Events and reminders on the watch, edits from it | The watch, and your calendar |
| Reminders (if turned on) | The watch's Reminder app | Tasks.org on the phone, and the watch |
| Location (opt-in for GPS) | A GPS fix for the watch; the location for the weather forecast | The watch; Open-Meteo gets it rounded to about 1 km (see below) |
| Installed apps list | App names and icons for notifications; opening an app the watch asks for; telling the watch which phone apps made to work with a watch app are installed | Used on the phone. The watch gets the name and version only of apps that ask for Samsung's watch companion permission, and an answer when a watch app asks about one phone app |
| Health: steps, heart rate, sleep, exercise, blood oxygen | Health sync | Health Connect on the phone |
| Cycle tracking (beta, off by default) | Periods for the watch's Women's Health | Health Connect, and the watch |
| ECG and blood pressure (off by default, behind their own terms) | Recordings, readings, calibration; date of birth and wrist for the terms | Stored in the app; the date of birth also to the watch (its apps check the age); Health Connect only if you turn that on; files only when you export them |
| Camera (camera remote; for scanning a Wi-Fi QR code see below) | Pictures taken from the watch; the camera's live picture if you turn on "Live preview on the watch" (off by default) | The phone's gallery; a thumbnail to the watch; the live picture to the watch over Wi-Fi Direct, while the camera remote is open. It is not stored |
| A Wi-Fi network's name and password (only when you use "Add Wi-Fi to the watch") | Saving the network on the watch. You type it in, or give its QR code (camera, or a picture you choose or share), which is read on the phone | The watch, encrypted. Watch Bridge doesn't keep it |
| Nearby Wi-Fi devices (Wi-Fi Direct, off by default) | Finding and connecting to your watch directly over Wi-Fi during a big transfer or the camera's live preview; nothing else is looked at, and no location is worked out from it | Nowhere: the connection goes only to the watch |

The watch's own apps also reach the internet through the phone while connected
(web proxy). Watch Bridge forwards those connections to the servers the watch
picks and doesn't read or change them; connections to your local network are
blocked.

## Servers Watch Bridge contacts

Only these, listed with what each receives in
[REMOTE-SERVICES.md](REMOTE-SERVICES.md):

- **Open-Meteo** for the weather forecast: the phone's location rounded to 2
  decimals (about 1 km), and the cities you added as weather locations. The place
  name comes from your phone's own geocoder. When you search for a city to add,
  the name you type goes to your phone's geocoder, or to Open-Meteo's place search
  if the phone has none.
- **GPS assistance files** (Broadcom, Qualcomm or LSI, by watch model): a plain
  download of a public file; nothing about you or the watch is sent.
- **pool.ntp.org** for the time: a standard time request.
- **GitHub**, only when you tap *Check for updates*: a request for the latest release, with
  nothing about you, the phone or the watch. Not in the F-Droid and Google Play versions.

Links you tap (Google Play, F-Droid, GitHub, dontkillmyapp.com) open in your browser or store.

## Kept on the phone

- ECG recordings, blood-pressure readings and calibration, their consent and
  your date of birth.
- Raw copies of watch messages Watch Bridge can't decode yet, and of health
  data, for working out the format (at most 200 files), plus crash logs (the
  last 10).
- Watch Bridge's own log of the last few days (at most 5 MB). It may hold
  message and notification text. It is in the app's folder under
  `Android/data`, which other apps can't read; a computer connected with adb
  can copy it.
- The health check: message and error counts per feature, the last error, and,
  with Extra checks on (Developer options), a connection history. No message
  contents.
- Which apps have shown a notification, and when the last one came, for the
  list in Settings ▸ Notifications ▸ Apps that notify the watch.
- The watch's security keys, and Samsung's library if you added it.

All of these are left out of Android's backups and phone-to-phone transfers
(`app/res/xml/data_extraction_rules.xml`). Uninstalling Watch Bridge deletes
them.

The face and app files you install on the watch are kept too, one per face or
app, so that **Back up the watch** can save them. They are left out of Android's
cloud backup, as they can be large, but a phone-to-phone transfer takes them. A
watch backup holds your watch's settings, the order of its faces, apps and
tiles, and those files; it is saved only where you choose. Photos you send to a
photo watch face, and photos the watch sends when you add one there, are kept as
a copy (cut to a circle, 512 pixels at most) so the screen can show and remove
them; they too are left out of the cloud backup. Data written to Health Connect, your calendar, contacts or Tasks.org stays
there and is managed by those apps.

## Reports you share

**Send a report** (main menu) builds a report from the log and the health check
with personal data removed: no message or notification text, contact names,
phone numbers, e-mail or Bluetooth addresses, and no health records. You see a preview and choose where to share
it. **Export full diagnostics** (Developer options) is not redacted: share it
only privately, when a maintainer asks.

**Watch logs** (Health check) asks the watch for a zip of its own logs and copies it to the phone. Nothing in it
is removed: the watch's logs can include names, numbers, places, app activity and Wi-Fi network names, and possibly
the password of a Wi-Fi network sent to the watch. The zip stays in Watch Bridge's private storage until you share or
save it, and the next request replaces it.

## Turning things off

Each feature has a switch in Settings, and Android's permission screens can take
any permission away. ECG and blood pressure can be turned off and their consent
withdrawn in the app.

Questions or concerns: open an issue, or for anything sensitive see
[SECURITY.md](SECURITY.md).
