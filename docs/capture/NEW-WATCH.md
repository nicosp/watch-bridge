# Setting up a brand-new (or deliberately reset) watch with Watch Bridge

Only for a watch you are willing to reset: a spare / second-hand Watch3, or one that was never set
up. **Never your current watch.** Spec: docs/services/hostmanager/OOBE.md, OOBE-WEARABLE.md.

## Before you start
- [ ] The watch shows its first-time screen ("Install Galaxy Wearable" / phone icon) = pairing mode.
- [ ] If it was used before: Reactivation Lock must have been OFF before the reset. If it's on, Watch
      Bridge detects it and stops (unlocking needs Samsung's servers).
- [ ] Watch Bridge installed (capture/switch-to-watchbridge.sh), "Record raw Bluetooth frames" ON (menu -> Developer options); leave "Log every watch message Watch Bridge handles" on (the default).

## Steps
1. Watch Bridge menu -> **Set up a watch…** -> allow "nearby devices" -> **A watch that isn't paired with this phone yet** (not asked when nothing is paired) -> Continue.
2. The system dialog lists the watch in pairing mode: pick it.
3. Confirm the pairing code on the phone AND on the watch.
4. Watch Bridge connects in setup mode and exchanges data (status line: "New-watch setup: ...").
5. When the status says it is **ready to finish setup**, tap **Finish setting up the watch** -> Finish.
6. Status: "New-watch setup: finished". From now on the watch reconnects normally.

## If it stops
- "Reactivation Lock on" / "lock state not reported": nothing was changed on the watch. For the
  second case only, a maintainer may ask you to set Developer options -> Compatibility options -> "New-watch setup when the lock state isn't
  reported" -> allow, and retry.
- Link dropped before step 5: just reconnect; setup restarts from the beginning (the watch stays in
  first-time mode until the very last message).
- Anything else: Send a report (menu) and file it (see CONTRIBUTING.md). "Cancel new-watch setup" (Developer options) returns to normal.

What Watch Bridge sends to finish: the user agreement (diagnostics off, HERE off) and the single
"setup wizard finished" message, once, after your confirmation. It never sends a reset, a
Reactivation Lock change, an account login or a restore.
