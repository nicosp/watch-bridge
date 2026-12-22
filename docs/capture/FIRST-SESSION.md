# First real-watch session — the SAFE route (no reset, no re-pairing)

**Never use "Connect to new phone" on the watch, and never factory-reset it.**
Pairing a Galaxy watch with a new phone always resets it. A reset watch can be set up
again with Watch Bridge — unless **Reactivation Lock** is on, which then takes Samsung's
own software on a phone with an older Android version to clear — so there is no need to
risk it. This route reuses the Bluetooth pairing the watch ALREADY has with its current
phone, so nothing is re-paired.

## 0. Before you start
- [ ] The watch is paired with the phone you'll use (it shows in that phone's
      Settings > Connected devices). If it isn't paired with any phone you control,
      STOP — use a spare "lab" watch with `capture.sh` instead (see PRECAPTURE.md).
- [ ] Watch charged, screen on, near the phone.
- [ ] Optional but recommended: Reactivation Lock state noted (Settings on the watch).
      Watch Bridge never sends any Reactivation Lock / reset / lock / account message
      (enforced in code: HostManagerSession.guard).

## 1. Hand the watch from Samsung's apps to Watch Bridge (reversible)
Only one app can own the watch's SAP link, so Samsung's apps are **disabled** (not uninstalled).
With the phone on USB (USB debugging on):
```
./app/build-app.sh
capture/switch-to-watchbridge.sh      # records which Samsung apps were on, disables them, installs + opens Watch Bridge
```
**To go back at any time** (everything returns to how it was; the watch is never touched):
```
capture/restore-samsung.sh
```
Both accept `--dry-run` to show what they would do. The Bluetooth pairing itself is untouched.

## 2. Set up Watch Bridge
On the phone, in Watch Bridge:
- [ ] in the menu, **Developer options**: switch on **Record raw Bluetooth frames** (needed if anything fails at
      a low level; it includes message contents, so never post the full export publicly; see CONTRIBUTING.md),
      and leave **Log every watch message Watch Bridge handles** on, as it is by default (it shows which
      messages worked, not only the ones that didn't);
- [ ] Samsung's security library: usually not needed, since the open-source WSM (on by default) serves
      WSM v2 watches. Only if the status card asks for it (a WSM v1 watch), tap **Add the library** ->
      **Use Samsung Accessory Service on this phone** (or another option in GET-SAMSUNG-LIBRARY.md).
      This works even after `switch-to-watchbridge.sh` disabled that app;
- [ ] tap **Set up your watch** -> allow "nearby devices" -> pick the watch -> the system dialog shows your
      paired watch -> select it and allow. This one dialog makes Watch Bridge the phone's watch
      app: it reconnects by itself and gets calls, call log, contacts, SMS, calendar and
      notification access (no separate prompts or Settings screens);
- [ ] reopen the app: accept the Health Connect sheet (asked once);
- [ ] "Allow running in the background" (battery optimisation), if the checklist still shows it (pairing
      usually exempts Watch Bridge already);
- [ ] only if you want location sharing: "Allow location" (twice: precise, then all the time);
- [ ] for the FIRST session you may switch off everything except
      *Watch setup handshake* and *Notifications* to keep it simple (the switches are
      in Settings, the gear in the title bar; the handshake one in Developer options; they
      apply without rebuilding).

## 3. Connect
- [ ] After setup Watch Bridge connects by itself (Developer options -> Paired watches ->
      **Connect** starts it right away). The main screen's status updates on its own; you want
      **Connected to <your watch>**. Developer options -> Connection details shows more:
      `Watch: connected`, a link flavour (`classic` or `3.3`), then
      `Setup handshake: CONNECTED (SM-R8xx ...)`.
- [ ] If the status says the watch **is new or was reset**, the watch was already reset. Watch Bridge
      sends nothing more in that state. If you didn't expect that, stop and report it (CONTRIBUTING.md);
      otherwise **Set up** runs its first-time setup (docs/capture/NEW-WATCH.md).
- [ ] Send yourself a notification (e.g. a test message) and check the watch shows it.

## 3b. If a maintainer asks you to change a compatibility option
The **Compatibility options** buttons in Developer options each cycle through the plausible choices (Samsung's is first).
Change only the one named in the issue, then reconnect (Connect button, or toggle the watch's Bluetooth).

## 4. Whatever happens: export diagnostics
- [ ] Menu -> **Send a report…** -> read the preview -> **Share…**, and attach the zip to a
      Watch report issue (see CONTRIBUTING.md). Personal data is removed; message contents
      and health records are left out.
      A maintainer may ask privately for the full export (Developer options -> Export full
      diagnostics): our own logs plus every raw message we kept (no keys or secrets).
- [ ] If the setup dialog did not list the watch: in Developer options use "Ask for each
      permission" and the watch's **Connect** button instead, and report it (export diagnostics).

## What the zip tells us (it answers the open questions)
| Question | Where it shows up |
|---|---|
| Does WSM authentication pass with the peer-id identity? | `WSM identities ... / WSM auth complete` in logcat |
| Flavour, protocol version, compression | `peer: ...` line |
| Capability query the watch expects | capability lines / unhandled dumps |
| Host-manager steps reached, watch replies | `host manager <msgId>` lines |
| Does the watch render our notifications (TLV v2)? INIT contents | `NotiForwarder` lines: `watch INIT`, `-> watch seq` |
| Health tables, bin width, capability fields | `health-*` dumps |

## If something goes wrong
- Watch shows "disconnected" / nothing happens: export diagnostics, then go back
  (section 1, "To go back"). Nothing on the watch is changed by a failed attempt.
- Never try "Connect to new phone" or a reset to "fix" it.
