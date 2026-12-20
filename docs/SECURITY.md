# Security policy

Watch Bridge reads SMS, contacts, call logs, calendars and notifications, and
runs a web proxy for the watch. Please report vulnerabilities privately so they
can be fixed before they are public.

## How to report

Use **Report a vulnerability** on the repository's **Security** tab (GitHub
private vulnerability reporting). Don't open a public issue or pull request
for a vulnerability.

Include what an attacker needs (a nearby Bluetooth device, an app on the same
phone, a paired watch, a network position), what they gain, and steps or a
proof of concept. Remove personal data from any logs first (CONTRIBUTING.md,
"Report a session").

This is a volunteer project, so there's no fixed response time. Expect an
acknowledgement within about a week; fixes are released as soon as they are
ready, with credit unless you'd rather not be named.

## Supported versions

Only the latest release on the
[Releases](https://github.com/nicosp/watch-bridge/releases) page gets security
fixes: they go into the next release, not into older ones. Check that a problem
is still there in the latest release (or on `main`) before reporting it.

## In scope

- Other apps on the phone reaching data or actions through Watch Bridge's
  exported components (`MainActivity`, `ShareActivity`, `InstallActivity`,
  `PhoneNotificationListener`,
  `CallMonitor`, `CalendarBridge$ReminderReceiver`, `WatchPresenceService`,
  `BootReceiver`, `DebugInject`).
- The web proxy reaching local-network or loopback destinations, or being
  usable by anything other than the paired watch.
- Malformed input from the watch or over Bluetooth (SAP frames, JSON, file
  transfers) causing crashes, file writes outside the app's storage, or
  unintended phone actions such as sending SMS or placing calls.
- Weaknesses in how the app uses WSM authentication and AppCipher encryption,
  or a way to talk to it without completing authentication.
- Any way to make the app send a message on the never-send list
  (`services/hostmanager/HostManagerSession.java`: reset, lock,
  reactivation lock, account, wipe).
- Personal data surviving `capture/redact-diagnostics.py` in the `-public`
  files it produces.

## Out of scope

- Samsung's libraries (`libwsm2.so`, `libwsm2_jni.so`) and the watch's
  firmware: report those to Samsung. Findings about how Watch Bridge *uses*
  them are in scope.
- Attacks that need root, an unlocked bootloader, or physical access to an
  unlocked phone.
- The throwaway debug signing key the build scripts generate locally.
