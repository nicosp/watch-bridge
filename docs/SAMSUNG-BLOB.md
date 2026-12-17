# The Samsung WSM library: why it's needed and what it can do

Watch Bridge is open source, but it loads two closed-source libraries from
Samsung's own app: `libwsm2.so` and `libwsm2_jni.so`, taken from Samsung
Accessory Service. This page explains why, what we found inside them, and why
we're confident they can't be used to get around your privacy. You can repeat
every check yourself (see [Check it yourself](#check-it-yourself)).

**In short:** the libraries are a self-contained crypto engine. They can't
access the network, can't read or write your files (they open only the
system's random-number devices), can't start programs, can't load other code,
and can't call Android APIs. They do see the messages they encrypt for the
watch, but have no way to send them anywhere.

## Why the app needs them

Before a Tizen watch accepts a phone, it may require a mutual authentication
handshake called **WSM**. After it, each message can be encrypted with keys from
that handshake. Samsung implemented WSM only inside these libraries, and hid it:
the library reaches its crypto only through function pointers, and it contains
a *white-box AES* engine (a fixed key hidden inside scrambled lookup tables).

We have since reconstructed the protocol ([docs/re/WSM-PROTOCOL.md](re/WSM-PROTOCOL.md),
FINDINGS §67–§68), and it splits by version:

- **WSM v2** (watches with SAP version 773 or later) uses only standard crypto
  (P-521 ECDH, SHA-512, HMAC, AES). The white-box only wraps the session key the
  library exports for storage, locally on the phone. Watch Bridge has its own
  open-source implementation, `JavaWsmCrypto`, tested against Samsung's library
  and confirmed with a real Galaxy Watch3 (FINDINGS §71). It is the default:
  v2 watches need no Samsung library. **Use the open-source WSM** in Developer
  options can be turned off to use Samsung's library instead; every connection
  is a fresh login, so the switch applies from the next one.
- **WSM v1** (watches below SAP 3.5, such as the Gear S2's launch firmware; see [GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md#which-watches-need-it)) derives its keys through a table of 128 secret values
  that the library decrypts with its white-box AES: a Samsung-wide secret. We
  have not extracted it and won't publish it, so v1 watches always need
  Samsung's library.

So Watch Bridge loads Samsung's own copy of the library only when a watch needs it
(v1) or you choose it.
You add or extract it yourself (see the
[GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md)), because we can't
redistribute it.

**It may not be used at all.** The watch says in its first message whether it
requires WSM (`authMode` 3) or not (`authMode` 0). With `authMode` 0, Watch
Bridge never loads the library. The status screen (`Link:` line) and the log in
the diagnostics export (`peer:` line) show which one your watch used.

## What's inside

| | |
|---|---|
| Version | WSM 2.2.13, shipped in Samsung Accessory Service 3.1.96.61123 |
| `libwsm2.so` | 1.7 MB, arm64. The WSM engine plus a statically linked copy of BoringSSL (Google's open-source crypto library) and the white-box AES engine |
| `libwsm2_jni.so` | Small bridge that lets Java call the engine (the `Java_com_sec_android_WSM_*` functions) |
| Our side | `app/wsm-min/`: our own minimal Java wrapper (no Samsung code). Only `app/.../secure/WsmBlobCrypto.java` uses it |
| Optional | `app/wsm-jni/wsm_jni.c`: our open-source replacement for `libwsm2_jni.so` (see [below](#the-open-source-bridge)) |
| How it gets on the phone | Bundled by `app/build-app.sh` (`WSM_LIBS=bundle`), or added by the user in the app (`WsmLibrary`): only `libwsm2.so`, copied from Samsung Accessory Service into the app's private storage, read-only, and only when it matches the audited hash. Blob-free builds carry our bridge and `app/wsm-jni/wsm_loader.c` instead of Samsung's bridge |
| Where it runs | Only in an isolated process (`app/.../secure/WsmService`, `android:isolatedProcess`): no permissions, no access to the app's data, alive only while a watch is connected. The app passes an added library as a file descriptor and every WSM call (handshake and per-message encryption) over Binder (`WsmHost`, `RemoteWsmCrypto`) |

## What the libraries can and cannot do

A native library can affect the system only by: calling functions it imports
from other libraries; issuing system calls directly; loading more code at
runtime; or, for JNI code, calling Java methods through the `JNIEnv` table it
receives. We checked all four in both libraries (audited SHA-256 hashes
below).

| Check | `libwsm2.so` | `libwsm2_jni.so` |
|---|---|---|
| Network functions (`socket`, `connect`, `send*`, `recv*`, DNS) | none imported | none imported |
| Loading code (`dlopen`, `dlsym`) | none imported | none imported |
| Starting programs (`fork`, `exec*`, `system`, `popen`) | none imported | none imported |
| Raw system-call instructions (`svc`) | none | none |
| Imported functions called through pointers (which could hide what is called) | none | none |
| `syscall()` | 3 sites, all with the constant 278 = `getrandom` | not imported |
| Files opened | `/dev/urandom` and `/dev/random`, read-only | `open` not imported |
| Writes | one `write()` to stderr: BoringSSL's fixed "entropy pool not initialised" warning | none |
| Java / Android access (JNI) | no JNI functions | Only byte-array and string access on its own arguments, plus one `StringBuilder.append` (returns the 6-character confirmation code into a `StringBuilder` we pass in). No `FindClass` or static method calls, so it cannot reach any Android API. |
| Samsung system service | `is_WSM_connected()` is hard-wired to return 0: this build has no code to contact Samsung's WSM daemon. Nothing inside the library calls it (static map and a run-time trap proof: [docs/re/WSM-CALLSITES.md](re/WSM-CALLSITES.md)) | — |
| Logging | Android log, tag `WSM`: short step codes (`[ci]`, `[gwek]`…), the version, and an 8-hex-digit identity fingerprint | Android log only |

The full list of functions `libwsm2.so` imports is short:

`__android_log_print`, `__android_log_write`, `__cxa_atexit`,
`__cxa_finalize`, `__errno`, `__stack_chk_fail`, `__stack_chk_guard`,
`abort`, `bsearch`, `close`, `dup`, `exit`, `fcntl`, `free`, `isxdigit`,
`malloc`, `memchr`, `memcmp`, `memcpy`, `memmove`, `memset`, `open`,
`perror`, `printf`, `pthread_mutex_lock`, `pthread_mutex_unlock`, `putchar`,
`puts`, `qsort`, `read`, `realloc`, `snprintf`, `strchr`, `strlen`,
`strncmp`, `strncpy`, `syscall`, `vsnprintf`, `write`

These are memory, string, locking and logging functions, plus the
random-number reads described above. Everything else the library does is pure
computation in its own memory.

### What the library does see

When Samsung's library is in use, every encrypted message to and from the watch
passes through it to be encrypted or decrypted (with `JavaWsmCrypto`, none does). That includes notifications, messages
and health data. That's unavoidable, since encrypting them is its job. The
table above is why that's safe: the data goes in and comes back out, and the
library has no channel to send it anywhere else, store it, or pass it to other
code.

It also receives the two identities used for the handshake: the watch's peer
id or Bluetooth address, and the phone's Bluetooth address. It logs an 8-digit
fingerprint of each (`c.identity.xxxxxxxx`).
`capture/redact-diagnostics.py` masks these before you share a log.

### Runtime check

We also ran the handshake and encryption on the Android emulator
(`wsm-test/`) and captured the whole system log. The library wrote only the
step codes, version and identity fingerprints shown above: no keys, no message
contents.

## The open-source bridge

`libwsm2_jni.so` contains no cryptography. Each of its functions converts Java
arguments (byte arrays, strings) to C pointers, calls the matching `WSM_*`
function in `libwsm2.so`, and copies the results back. We recovered the
C interface (`app/wsm-jni/wsm.h`: types, handle format, error codes) from the
disassembly of both libraries and rewrote the bridge as `app/wsm-jni/wsm_jni.c`
(about 200 lines, GPL). It does the same things in the same order, including
Samsung's buffer-length checks and return values.

Build with it:

```sh
WSM_JNI=open app/build-app.sh        # needs the Android NDK
```

With it:

- The only closed-source code left is `libwsm2.so`, which has no Java or
  Android access at all (see the table above).
- Every line that touches Java objects is readable source, so the Android
  side of the privacy question can be answered by reading it.
- Only one Samsung file needs the audited-hash check.

**Testing:** the simulated-watch test runs the full first-time handshake in
both roles (phone and watch, including the role switch), the confirmation
code and encrypted traffic through our bridge. All checks pass, the same as
with Samsung's bridge. `run-all-tests.sh` repeats it whenever an NDK is
installed.

Re-authentication from a stored key is no longer used: like Samsung's phone,
Watch Bridge does a full handshake on every connection and stores no session key
(FINDINGS §71). The wrapper still exposes the library's re-authentication, and
`re/wsm-cli` (`reauth`) and `re/wsm_model.py` still check it.

Our bridge is the default whenever the Samsung APK isn't there (`env.sh`), and
release builds (`WSM_LIBS=none`) always use it. If you test it with a real watch,
please say so in your Watch report.

## How Watch Bridge limits it

- **Loaded only if needed.** The library is loaded only when the watch requires
  WSM (`WatchService.runSession` → `SapConnection.needsAuth()`) and the
  open-source WSM switch is off (or the watch speaks v1); then `WsmService` creates
  `WsmBlobCrypto` in the isolated process.
- **Optional open-source bridge.** With `WSM_JNI=open`, Samsung's Java-facing
  library is replaced by our own source (see above).
- **One entry point.** Only `WsmBlobCrypto` references the library. Our
  wrapper exposes only the handshake, re-authentication with the exported
  session key, the confirmation code and message encryption.
- **Only audited builds.** `app/build-app.sh` checks the SHA-256 of the
  extracted libraries against the audited list in `env.sh` and refuses others.
  A different Samsung version has to be audited first (or explicitly allowed
  with `WSM_ALLOW_UNAUDITED=1`).
- **Isolated process.** It runs only in `WsmService` (`android:isolatedProcess`):
  no permissions, no access to the app's files, alive only while a watch is
  connected. Even so, per the analysis above it would use no permissions anyway.

## Check it yourself

```sh
# 1. Extract the libraries from your Samsung Accessory Service APK (see DEVELOPMENT.md)
unzip -o private/apk/com.samsung.accessory.apk 'lib/arm64-v8a/libwsm2*.so' -d private/re/lib
sha256sum private/re/lib/lib/arm64-v8a/*.so

# 2. Run the audit (needs: pip install pyelftools capstone; a JDK for jni.h)
python3 re/wsm_audit.py private/re/lib/lib/arm64-v8a/libwsm2.so \
                        private/re/lib/lib/arm64-v8a/libwsm2_jni.so
```

Output for the audited version:

```
=== libwsm2.so
sha256: 1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8
links against: liblog.so, libc.so, libm.so, libstdc++.so, libdl.so
  network imports: none
  dynamic loading imports: none
  process creation imports: none
  raw system-call instructions: none
  imports used through function pointers: none
  syscall() at 0x4c408: number 278 (getrandom)
  syscall() at 0x4c68c: number 278 (getrandom)
  syscall() at 0x4c6e8: number 278 (getrandom)
  open() at 0x4c730: path '/dev/urandom', flags 0
  open() at 0x6e7c8: path '/dev/random', flags 0
  write() at 0x4c6c0: fd 2 (stderr)

=== libwsm2_jni.so
sha256: d2f95e2d85082150fbecaec87e35ca5656123445f5c99a7d62168aed1a6bd93a
links against: libwsm2.so, liblog.so, libc.so, libm.so, libstdc++.so, libdl.so
  network imports: none
  dynamic loading imports: none
  process creation imports: none
  raw system-call instructions: none
  imports used through function pointers: none
  JNI functions called: GetByteArrayElements x35, ReleaseByteArrayElements x35, GetArrayLength x11,
    GetStringUTFChars x8, GetObjectClass x2, GetMethodID x2, NewStringUTF x2, CallObjectMethod x2,
    GetIntArrayElements x1, ReleaseIntArrayElements x1, reserved3 x1
  JNI class lookup / static calls: none
```

(`reserved3 x1` is one indirect call at offset 0x18 that the script maps onto
the JNI table by position. Offset 0x18 is a reserved, empty JNI slot, so this
is an internal function pointer rather than a JNI call.)

To audit a different version, run the same commands. If the results match,
add its hashes to `WSM_AUDITED` in `env.sh` and open a pull request with the
script output.

## Limits of this analysis

- **Static analysis isn't a formal proof.** The checks rest on how a
  dynamically linked Android library works. Code can reach the system only
  through imports, system-call instructions or loaded code, and we found none
  beyond the list above. The obfuscated internal function-pointer calls can
  only reach the library's own code and those same imports.
- **It covers only the audited files.** Any other build gets a different hash,
  and the build refuses it until it's audited.
- **It doesn't cover the hidden key or the exact algorithm.** We know what the
  code can reach, not every detail of the math it does.
- **Watch Bridge itself has network permission**, for weather and the watch's
  internet proxy. That's our own open-source code. The library doesn't use it.
