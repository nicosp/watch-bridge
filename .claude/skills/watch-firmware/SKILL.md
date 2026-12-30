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

### The phone side

What Samsung's phone app sends, in which order and with which field types, is quicker to read in its
Java code. `re/decompile.sh` decompiles the apps in `private/apk/`; docs/REVERSE-ENGINEERING.md says
which ones and how to get them. Then:

```sh
grep -rln '"<msgId>"' private/re/plugin-src        # the Watch3 plugin; other models: gear*plugin-src
```

- Start at the message id, then find who calls the method that builds it: when it is sent matters as much
  as what is in it.
- The type of a JSON field comes from the call that writes it (`put("result", 0)` or `"0"`).
- `send()` is plain and `secureSend()` is encrypted.
- Most names are shortened (`a.b.c`). Log texts and JSON keys are not: search for those.
- A method that jadx couldn't decompile shows as a comment or bytecode. Don't guess its contents;
  try `jadx --show-bad-code` on that class.
- Samsung's app also handles old watches and other phones. Check which branch applies.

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

Work on a copy in an empty scratch folder. Any of these tools will do; use what is installed
(`private/LOCAL.md`, or `command -v idat analyzeHeadless r2`). Ask before installing one.

| Tool | Gives | Cost |
|---|---|---|
| Ghidra | C, as complete as IDA's with the scripts below | Free; Java 25 for Ghidra 12.2 |
| IDA with Hex-Rays | C, fastest | Paid |
| radare2 | Disassembly and references; no good C without a plugin | Free, small |

**Ghidra** (`analyzeHeadless` is in its `support/` folder):

```sh
mkdir -p proj
analyzeHeadless proj <name> -import <name> -scriptPath <repo>/re/ghidra \
  -preScript FunctionsFromExidx.java -postScript DecompileToC.java "$PWD/<name>.c" > ghidra.log 2>&1
# later, one function from the saved project:
analyzeHeadless proj <name> -process <name> -noanalysis -readOnly -scriptPath <repo>/re/ghidra \
  -postScript DecompileToC.java "$PWD/fn.c" 0x<address> > ghidra.log 2>&1
```

- Keep the `-preScript`. The watch's programs have no symbols, and without it Ghidra silently misses
  functions that are only called through a pointer, which are often the message handlers.
- Check that `ghidra.log` has the line "DecompileToC: ... functions, 0 failed". The exit code can be 0
  after a script error.
- `w-manager-service` (0.9 MB) takes one to three minutes, a small service about 15 seconds.

**IDA** (`idat`):

```sh
TVHEADLESS=1 idat -A -Ohexrays:<name>:ALL -Lida.log <name>              # everything -> <name>.c
TVHEADLESS=1 idat -A -Ohexrays:fn:0x<address> -Lida.log <name>.i64      # one function -> fn.c
```

- The `.c` is written only at the end: a stopped run leaves nothing. `w-manager-service` takes about
  half a minute, an 8 MB program more than 25 minutes, so run big ones in the background.
- Exit code 0 isn't proof. Check that the `.c` exists and `ida.log` says "completely decompiled".
- For a big program with an existing `.i64`, copy that and decompile only the functions you need.

**radare2**, to see quickly what uses a text (bash):

```sh
{ echo aaa
  readelf -u <name> | grep -oE '^0x[0-9a-f]+' | sort -u |
    while read -r a; do printf 'af @ 0x%x\n' $((a + 0x800000)); done
  echo aae; } > <name>.r2                                  # function starts from the program's own table
r2 -q -e scr.color=0 -B 0x800000 -i <name>.r2 -c 'iz~<text>' <name>            # address of the text
r2 -q -e scr.color=0 -B 0x800000 -i <name>.r2 -c 'axt 0x<text address>' <name>    # what uses it
r2 -q -e scr.color=0 -B 0x800000 -i <name>.r2 -c 'pdf @ 0x<function>' <name>      # that function
```

- Keep `-B` (r2 skips part of its search when a program starts at address 0) and `aae` (without it
  most uses of texts are missing).
- "(nofunc)" means r2 found the use but not the function around it: read it with
  `pd 60 @ 0x<address>-100`. No result from `axt` doesn't prove that nothing uses the text.

**Addresses differ** between tools for the same code: IDA counts from 0, Ghidra from 0x10000, and r2 from
the `-B` value. In specs, write the address from 0, as IDA shows it.

Then, in the `.c` from Ghidra or IDA, print each function that mentions a text:

```sh
awk -v t='<text>' 'BEGIN{RS="//-----"} index($0,t){print "//-----" $0}' <name>.c
```

Follow its callers by the function's name (`sub_<address>` in IDA, `FUN_<address>` in Ghidra). Samsung's
log calls usually keep the original function and file names, and those texts can be matched with a
real watch log.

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
