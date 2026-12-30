---
name: watch-firmware
description: Answer a question about how the Tizen watch behaves by reading Samsung's watch firmware or decompiled phone apps in private/. Use when docs/ doesn't say what a message does, which fields the watch needs, why the watch ignores, rejects or undoes something, or which messages it could send or accept, and before guessing or asking the user to try things on their watch.
---

# Reading the watch's firmware

`private/` (gitignored) holds Samsung's material. If `private/LOCAL.md` exists, read it first: it says
where the firmware, the existing decompiled files and the decompiler are on this computer. Without
the material, say so; don't answer from guesses.

## Limits

These come from docs/REVERSE-ENGINEERING.md, "Ground rules":

- Nothing of Samsung's leaves `private/` or the scratch folder: no binaries, no decompiled code, no
  long excerpts in the repository, issues, pull requests or uploads. A message name, a field, a
  constant or a log line is fine.
- Write the finding into the spec in your own words, then write the code from the spec. Don't
  carry over Samsung's code or structure.
- Never extract the WSM v1 secret table. Never add code that sends reset, lock, reactivation-lock,
  account or wipe messages, even if the firmware shows how.
- Treat the firmware as read-only. Work on copies in the scratch folder.

## 1. Look where the answer may already be

```sh
grep -rn "<msgId or word>" docs services sap/src app/src    # specs, FINDINGS.md and code
re/open-questions.sh <area>                                  # known to be open?
grep -rln "<msgId>" private/re --include='*.java' --include='*.c'   # already decompiled
```

`docs/FINDINGS.md` §73 and later came from the firmware. The phone side (what Samsung's app sends,
and when) is in `private/re/plugin-src`; the firmware shows what the watch does with it. Many
questions need both.

## 2. Find the program that handles it

```sh
re/fw-find.sh <rootfs.img> mgr_widgets_order_res     # about 2 s; prints the files that contain it
```

Search for a message id, a vconf key (`db/wms/...`), a log text from the watch's log, or a file name.
No match doesn't prove the watch lacks it: the text can be built at run time, be UTF-16, or sit in
a `.tpk`. Host manager messages are in `w-manager-service`, but the app that acts on them is often
another program (`w-home` for apps and tiles, a library for watch faces). Search for the file or
key the first program writes to find the next one.

Copy the program out (`debugfs` is often in `/sbin` or `/usr/sbin`):

```sh
debugfs -R "dump <path in the image> <scratch>/<name>" <rootfs.img>
debugfs -R "ls -p /usr/apps/<app>" <rootfs.img>
```

## 3. Decompile

With IDA in batch mode, on a copy in an empty scratch folder:

```sh
TVHEADLESS=1 idat -A -Ohexrays:<name>:ALL -Lida.log <name>              # everything -> <name>.c
TVHEADLESS=1 idat -A -Ohexrays:fn:0x<address> -Lida.log <name>.i64      # one function -> fn.c
```

- The `.c` is written only at the end. A small service takes seconds, `w-manager-service` (0.9 MB)
  about half a minute, an 8 MB program more than 25 minutes. Run big ones in the background and
  don't use a short timeout: a stopped run leaves nothing.
- Exit code 0 isn't proof. Check that the `.c` exists and `ida.log` says "completely decompiled".
- For a big program with an existing `.i64`, copy that and decompile only the functions you need.

Print each function that mentions a text:

```sh
awk -v t='<text>' 'BEGIN{RS="//-----"} index($0,t){print "//-----" $0}' <name>.c
```

Then follow its callers (`grep -n 'sub_<address>(' <name>.c`). Samsung's log calls usually keep the
original function and file names, and those texts can be matched with a real watch log.

## 4. Check the reading

Before calling it an answer, look for what usually goes wrong:

- **Which branch runs?** Vendor, SAP version, model and vconf keys change the path. Watch Bridge
  reports vendor "samsung" by default.
- **Is it reachable?** Check for a caller. Code for a removed feature is still in the firmware.
- **What happens later?** Timers, state files and a second program can undo a change (tile order
  did exactly this). Trace the state value to everything that reads it.
- **Which side?** The same message id can mean different things from the phone and from the watch.
- **Does a real log agree?** A watch log beats a reading of the code. Predictions from the firmware
  have been wrong before (FINDINGS.md §75).

Only the Watch3's firmware (R850XXU1DWK2) has been read this way. Don't state the result for other
models.

## 5. Write it down

- In the service's spec under `docs/services/`, mark each statement **VERIFIED** (read in the code),
  **INFERRED** or **UNKNOWN**, with the program, function and firmware version. If it closes an open
  question, update that line.
- In `docs/FINDINGS.md`, add a section when the way there or a dead end is worth keeping.
- "VERIFIED in the firmware" is not "works on a real watch". Say which one it is, and use the
  `real-device-checks` skill for the second.

When reporting to the user: the answer first, then how sure it is, then what only their watch can
confirm.
