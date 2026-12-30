---
name: real-device-checks
description: Decide what in Watch Bridge only a real phone or a real watch can confirm, then prepare and run that check with the user. Use when a change touches what the watch shows or does, Bluetooth, calls, camera, Wi-Fi Direct or background limits; when writing a check list for the user; when installing a test build on their phone; when reading phone or watch logs; or before calling a feature "working".
---

# Checking on a real phone and watch

The user's time and watch are the scarcest things here. First settle everything that the
`emulator-testing` and `watch-firmware` skills can settle, then ask for one short check that covers the
rest. If `private/LOCAL.md` exists, it has the local devices and the test-build steps.

## What needs what

| Claim | Emulator | Real phone | Real watch |
|---|---|---|---|
| Our bytes match our spec; the app's logic, screens and stored data | Enough | | |
| The spec matches the watch: it accepts, shows, keeps or undoes something | | | Needed |
| Look on the watch: text, icons, buttons, tile and face order | | | Needed |
| Pairing, range, reconnecting, sleep overnight | | Needed | Needed |
| Call sound; answering and mute from the watch | | Needed | Needed |
| Camera pictures, live preview, delay | | Needed | Needed |
| Wi-Fi Direct and transfer speed | | Needed | Needed |
| Autostart, battery limits, restart, the phone's own clock, dialer and gallery | | Needed, that maker's | Often |
| An update over the last release keeps the data and pairing | Partly | Needed | To confirm the reconnect |
| Works on another watch model or firmware | | | That model |

A result holds for the watch, firmware, phone and version it was seen on. Everything confirmed so
far is in docs/FEATURES.md and docs/WATCHES.md, almost all on one Galaxy Watch3.

## Never

- Send, or ask the user to do, anything that resets, locks or wipes the watch, changes its account, or
  uses "Connect to new phone" (docs/CONTRIBUTING.md, "Before you start"). Setting up a new watch is
  only for a watch the user is willing to reset (docs/capture/NEW-WATCH.md).
- Use `sdb root`, `push`, `install` or `uninstall`, or suggest a code marked ⚠ in
  docs/WATCH-SECRET-CODES.md.
- Install, uninstall, clear data, change settings or take a screenshot on the user's phone without
  their agreement for that action. Uninstalling loses the pairing data.

## Preparing the check

1. Build something that installs over what they have: same signing key, and a version code not above
   the current release's, so that the next release still installs over it. Mark the version name as
   a test build.
2. Put related changes into one build. Say what is new in it.
3. Add log lines for what you will need to know, before the build goes out. Never log passwords,
   message texts, positions or health values.
4. Install with `adb -s <serial> install -r`, always with the serial. Then check the version, that
   the app is running with no crash in `logcat -b crash`, and that the watch reconnected.

## Writing the check list

Short numbered steps, each with one action and what should be seen, where to look (phone or watch), and
how long to wait. Put the most important first, since people often stop early. For example:

> 1. On the phone, move a tile to the top. Wait 20 seconds with the watch's screen on. The tile
>    should be first on the watch too.
> 2. Close "Apps and tiles" and open it again. The order should be the same.

- Say if the wait matters. The watch can take a change and undo it seconds later.
- Ask what they saw, not whether it worked. "It moved, then jumped back" finds the bug.
- Accept "can't test now". List it as untested and go on.

## Reading what happened

From the phone, soon after the test, because the log is overwritten:

```sh
adb -s <serial> logcat -d -v time --pid="$(adb -s <serial> shell pidof io.github.nicosp.watchbridge)"
```

`WatchSvc` has the connection and most messages; the bridges have their own tags (`NotiForwarder`,
`SaftHub`, ...). For the exact messages: Developer options, "Record raw Bluetooth frames" on before
connecting, then `capture/decode-frames.sh`.

From the watch: Developer options, Health check, "Watch logs", or `sdb` as in docs/CONTRIBUTING.md §2,
decoded with `capture/watch-log-decode.py`. The watch's log often names the reason; look it up with
the `watch-firmware` skill. Its clock can show another time zone, so match events by what happened.

All of these hold personal data. Keep them in `private/` or scratch, never in the repository or an
issue; for sharing, use the app's "Send a report" or `capture/redact-diagnostics.py`, and read the
result first.

If the phone's log shows the message sent and answered but the watch shows something else, the
spec is wrong: go to the watch's log and firmware, not to more retries.

## Afterwards

- Say what was confirmed, by whom, and what wasn't tried. Use "works on the Watch3 (0.2.1)" only for
  what someone saw; otherwise write "not tried yet".
- Update the last column in docs/FEATURES.md, the spec, and FINDINGS.md if something was learned.
- Turn what the watch did into a fixture or a simulated-watch step, so it needs no watch next time.
