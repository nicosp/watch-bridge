# How the protocols were worked out

Watch Bridge talks to Samsung's Tizen watches with protocols that Samsung never
documented. This page explains how they were reconstructed, which tools in this
repository do what, and how to repeat or extend the work. It is written for
contributors; you don't need any of it to build or use the app.

The work is done for interoperability: to keep watches people own working after
Samsung ended support. This project is not affiliated with or endorsed by Samsung.

## Ground rules

- **No Samsung material in the repository.** No APKs, `.so` files, decompiled
  sources or long code excerpts. Short excerpts that explain a protocol detail,
  with a source reference, are fine in the specs. Everything Samsung's lives in
  `private/`, which git ignores.
- **Code is written from the specs, never from decompiled code.** Samsung's
  decompiled sources are read only to write the specs (`docs/services/`,
  FINDINGS.md); Watch Bridge's code is then written from the specs and does not
  copy Samsung's code, comments or structure. Samsung names appear in the code
  only where interoperability requires them: protocol message and field names,
  and the class, method and function names that Samsung's WSM library binds to
  (`app/wsm-min/`, `app/wsm-jni/wsm.h`), with our own code behind them.
- **Samsung's WSM v1 secret table is never extracted or published.** WSM v1
  watches use Samsung's own library instead ([GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md#which-watches-need-it)).
- **Nothing that can harm a watch.** Reset, lock, reactivation-lock, account and
  wipe messages are documented where they appear, but never sent
  (`services/hostmanager/HostManagerSession.java` blocks them, and tests check it).

## Method

1. **Read Samsung's phone apps.** The phone side of every protocol is in
   Samsung's Android apps: the Galaxy Watch3 Plugin (the watch services),
   Samsung Accessory Service (the SAP transport, file transfer and WSM) and
   Galaxy Wearable (pairing and setup). They are decompiled with
   [jadx](https://github.com/skylot/jadx) (`re/decompile.sh`) and each service's
   messages, fields and flows are written down next to the code that implements
   them, in `docs/services/`. Every statement there is marked **VERIFIED** (read
   in the code), **INFERRED** (follows from the code) or **UNKNOWN** (can't be
   determined from the phone side), and cites its source file and line.
   `re/open-questions.sh` lists what is still unknown.
2. **Compare the other watches.** The plugins for the other Tizen watches are
   compared with the Watch3 one without decompiling them: their services,
   channels and service code (`re/compare-plugin-services.sh`,
   `re/plugin_classes.py`) and their WSM libraries (`re/compare-plugin-wsm.sh`).
   FINDINGS.md §63–§64 has the results.
3. **Reconstruct WSM.** The watch authenticates the phone with WSM, which lives in
   Samsung's closed native library `libwsm2.so`. The library was first audited
   for what it can reach (`re/wsm_audit.py`; [SAMSUNG-BLOB.md](SAMSUNG-BLOB.md)),
   then run on its own (`re/wsm-cli/`) with its crypto calls traced, until an
   independent model (`re/wsm_model.py`) reproduced every byte.
   [docs/re/WSM-PROTOCOL.md](re/WSM-PROTOCOL.md) describes the protocol and the method,
   and [docs/re/WSM-CALLSITES.md](re/WSM-CALLSITES.md) the library's call sites. Watch
   Bridge's own implementation, `JavaWsmCrypto`, is tested against Samsung's
   library.
4. **Test against a simulated watch.** `sim-test/` plays the watch's side for each
   model on the Android emulator and drives the real app through pairing, WSM and
   the services. Each value it sends says whether it comes from Samsung's code,
   public model data or an assumption.
5. **Check on a real watch.** Watch Bridge can record every frame it exchanges
   (Export diagnostics; `capture/decode-frames.sh` makes them readable).
   `capture/` can also record a session between a watch and Samsung's own apps,
   with the plaintext of encrypted messages (`capture/README.md`). The watch's
   own system log, read over Tizen's debug bridge, shows why the watch accepted or
   rejected something (CONTRIBUTING.md §2, decoded with
   `capture/watch-log-decode.py`); that is how the photo and music transfer fix
   was found (FINDINGS.md §71).
6. **Write it down.** FINDINGS.md is the running research log: what was tried,
   what was found and what is still open. Specs are corrected when a real watch
   disagrees with them.

## Getting Samsung's APKs (for research only)

Only needed for the work above or for recording a session with Samsung's own
apps. Pull them from an Android phone they are installed on, as
[GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md#option-3-just-the-file-extracted-on-a-computer) shows for Samsung Accessory Service, and put them in
`private/apk/`:

| File name | Package |
|---|---|
| `com.samsung.accessory.apk` | `com.samsung.accessory` (Samsung Accessory Service) |
| `gearnplugin.apk` | `com.samsung.android.gearnplugin` (Galaxy Watch3 Plugin) |
| `com.samsung.android.app.watchmanager.apk` | `com.samsung.android.app.watchmanager` (Galaxy Wearable) |
| `plugins/*.apk` | Other watch plugins (`gearoplugin`, `geargplugin`, `gearpplugin`, `gearrplugin`), for `re/compare-plugin-*.sh` |

`re/decompile.sh` decompiles the first three into `private/re/`, one at a time
with a 4 GB heap (override with `JAVA_OPTS`). The specs cite sources as
`$RE/re/plugin-src/...`, which means `private/re/plugin-src/...`.

## Tools

| Tool | What it does |
|---|---|
| `re/decompile.sh` | Decompiles Samsung's APKs with jadx into `private/re/` |
| `re/fw-find.sh` | Finds which files in a watch firmware image contain a text, such as a message name, without unpacking it |
| `re/ghidra/` | Ghidra scripts that decompile a watch program to C from the command line, with the functions Ghidra misses by itself |
| `re/open-questions.sh` | Lists the open questions recorded in the specs and code |
| `re/compare-plugin-services.sh`, `re/plugin_classes.py` | Compare other watch plugins' services and service code with the Watch3 plugin |
| `re/compare-plugin-wsm.sh` | Checks a plugin APK's signature and WSM libraries against the audited build |
| `re/wsm_audit.py` | Static audit of what Samsung's WSM libraries can reach (network, files, processes, Android) |
| `re/wsm-cli/` | Runs both ends of a WSM session with Samsung's library on one device, with a tracer for its crypto calls |
| `re/wsm_model.py` | The reconstructed WSM v2, checked against traces of Samsung's library |
| `re/wsm_disasm.py`, `re/wsm_xref.py`, `re/wsm_symbols.py`, `re/wsm_core.py`, `re/wsm_trace.py` | Disassembly helpers for `libwsm2.so` (`pip install -r re/requirements.txt`) |
| `re/wsm_callsites.py`, `re/wsm_trap.py`, `re/wsm-trap-test.sh` | Map how each library function can be reached, and prove at run time that unused ones are never called |
| `capture/` | Record a session with Samsung's apps, switch a phone between Samsung's apps and Watch Bridge, decode Watch Bridge's frame recordings, decode the watch's own log, make diagnostics share-safe |
