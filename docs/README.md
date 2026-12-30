# Documentation

Start with the [README](../README.md): what Watch Bridge does, installing it and setting up a
watch. Everything else is here.

## Using Watch Bridge

| Document | What it covers |
|---|---|
| [FEATURES.md](FEATURES.md) | Every feature, and what has been tried on a real watch |
| [WATCHES.md](WATCHES.md) | Supported watch models and what is known for each |
| [GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md) | Which watches need Samsung's security library, and how to add it |
| [capture/NEW-WATCH.md](capture/NEW-WATCH.md) | Setting up a new or reset watch |
| [capture/FIRST-SESSION.md](capture/FIRST-SESSION.md) | A first connection, step by step, without resetting the watch |
| [WATCH-SECRET-CODES.md](WATCH-SECRET-CODES.md) | The watch's own test-menu codes (battery status, versions, hardware tests) |
| [PRIVACY.md](PRIVACY.md) | What the app reads, where it goes, which servers it contacts |
| [SECURITY.md](SECURITY.md) | Reporting a security vulnerability |

## Contributing and building

| Document | What it covers |
|---|---|
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to help: watch reports, diagnostics, the watch's own log |
| [DEVELOPMENT.md](DEVELOPMENT.md) | Building the app, making a release, reproducible builds and F-Droid, the project layout, the tests and test emulators |
| [ARCHITECTURE.md](ARCHITECTURE.md) | How the code fits together, and the protocol terms |
| [CLAUDE.md](../CLAUDE.md), [.claude/skills/](../.claude/skills) | The project's rules and working methods, for Claude Code but readable by anyone: features, tests, firmware reading, reports, releases |
| [REMOTE-SERVICES.md](REMOTE-SERVICES.md) | Every server the app contacts (checked by the tests) |
| [services/ADD-A-SERVICE.md](services/ADD-A-SERVICE.md) | Adding support for another watch service |

Folder guides, kept next to their code: [app/](../app/README.md),
[app/wsm-min/](../app/wsm-min/README.md), [sap/](../sap/README.md),
[capture/](../capture/README.md), [re/wsm-cli/](../re/wsm-cli/README.md).

## Research

| Document | What it covers |
|---|---|
| [REVERSE-ENGINEERING.md](REVERSE-ENGINEERING.md) | How the protocols were worked out: method, tools, ground rules |
| [FINDINGS.md](FINDINGS.md) | The running research log, numbered by section |
| [SAMSUNG-BLOB.md](SAMSUNG-BLOB.md) | Samsung's WSM library: why it's needed and the audit of what it can do |
| [re/WSM-PROTOCOL.md](re/WSM-PROTOCOL.md) | The watch's security protocol (WSM v2 and v1), reconstructed |
| [re/WSM-CALLSITES.md](re/WSM-CALLSITES.md) | Samsung's WSM library: call sites and run-time proofs |
| [re/WIFI-DIRECT.md](re/WIFI-DIRECT.md) | Wi-Fi Direct file transfers between phone and watch |
| [capture/PRECAPTURE.md](capture/PRECAPTURE.md) | Checklist before recording Samsung's apps with a lab watch |
| [capture/DECODE-HINTS.md](capture/DECODE-HINTS.md) | Known layouts for reading recorded bytes |

## Watch services (protocol notes)

How the phone and watch talk, one service at a time. Each states what was read in Samsung's code
(verified), what follows from it (inferred) and what is still unknown.

| Document | What it covers |
|---|---|
| [services/SERVICES.md](services/SERVICES.md) | Catalogue of the watch's services and where each is described |
| [services/SAP-REGISTRY.md](services/SAP-REGISTRY.md) | Every service profile and channel, from Samsung's apps |
| [services/hostmanager/HOSTMANAGER.md](services/hostmanager/HOSTMANAGER.md) | Host manager: the watch's main control channel (status, apps, faces, storage, logs) |
| [services/hostmanager/SETTINGS.md](services/hostmanager/SETTINGS.md) | The watch's own settings from the phone |
| [services/hostmanager/WATCHFACES.md](services/hostmanager/WATCHFACES.md) | Watch faces: list, switch, reorder, remove, customise |
| [services/hostmanager/OOBE.md](services/hostmanager/OOBE.md) | First-time setup of a factory-fresh watch |
| [services/hostmanager/OOBE-WEARABLE.md](services/hostmanager/OOBE-WEARABLE.md) | How Galaxy Wearable sets up a new watch |
| [services/hostmanager/SOS.md](services/hostmanager/SOS.md) | SOS and emergency contacts (not implemented, and why) |
| [services/BCMSERVICE.md](services/BCMSERVICE.md) | Bluetooth feature exchange |
| [services/notification/NOTIFICATION.md](services/notification/NOTIFICATION.md) | Notifications |
| [services/notification/NOTIFICATION-WIRE.md](services/notification/NOTIFICATION-WIRE.md) | Notifications: the wire format |
| [services/MESSAGES.md](services/MESSAGES.md) | Messages (SMS) |
| [services/CONTACTS.md](services/CONTACTS.md) | Contacts |
| [services/CALENDAR.md](services/CALENDAR.md) | Calendar |
| [services/reminder/REMINDER.md](services/reminder/REMINDER.md) | Reminders |
| [services/reminder/REMINDER-APP.md](services/reminder/REMINDER-APP.md) | Reminders: Samsung's phone app side |
| [services/ALARM.md](services/ALARM.md) | Alarms |
| [services/EMAIL.md](services/EMAIL.md) | Email (not implemented) |
| [services/WEATHER.md](services/WEATHER.md) | Weather |
| [services/LOCATION.md](services/LOCATION.md) | Phone GPS for the watch |
| [services/WEBPROXY.md](services/WEBPROXY.md) | Internet for the watch through the phone |
| [services/CONTEXT.md](services/CONTEXT.md) | "Open on phone" and smart relay |
| [services/MUSIC-CONTROL.md](services/MUSIC-CONTROL.md) | Music control |
| [services/MUSIC-TRANSFER.md](services/MUSIC-TRANSFER.md) | Sending music, and keeping a folder in sync |
| [services/MEDIA.md](services/MEDIA.md) | Media transfer overview |
| [services/GALLERY.md](services/GALLERY.md) | Photos to and from the watch |
| [services/VOICEMEMO.md](services/VOICEMEMO.md) | Voice memos from the watch |
| [services/SAFT-WIRE.md](services/SAFT-WIRE.md) | File transfer, the protocol under music, photos and voice memos |
| [services/CAMERA.md](services/CAMERA.md) | Camera remote |
| [services/INSTALL.md](services/INSTALL.md) | Installing watch faces and apps from a file |
| [services/health/HEALTH.md](services/health/HEALTH.md) | Health sync overview |
| [services/health/HEALTH-WIRE.md](services/health/HEALTH-WIRE.md) | Health sync: the wire format |
| [services/health/HEALTH-PROFILE.md](services/health/HEALTH-PROFILE.md) | Health: profile, goals and settings sent to the watch |
| [services/health/SHEALTH-SIDE.md](services/health/SHEALTH-SIDE.md) | Health: Samsung Health's side |
| [services/health/CYCLE.md](services/health/CYCLE.md) | Cycle tracking (beta) |
| [services/ECG.md](services/ECG.md) | ECG |
| [services/BP.md](services/BP.md) | Blood pressure (beta) |
