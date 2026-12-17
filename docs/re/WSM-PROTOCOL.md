# WSM protocols v2 and v1, reconstructed

How Samsung's WSM authenticates a phone and a watch and encrypts their messages (protocol
version 2, used by watches with SAP version 773 and later). Reconstructed from what
`libwsm2.so` does: its calls into its own BoringSSL functions were traced with their inputs and
outputs, then an independent model (`re/wsm_model.py`) recomputed every byte. Status: the model
reproduces every traced run byte for byte (17 runs, 2026-11-24). Watch Bridge's implementation
of it logs in to a real Galaxy Watch3 (FINDINGS.md §71).

Watch Bridge's own implementation of v2, `JavaWsmCrypto`, is built on it (see Implementation
status); v1 depends on a secret table inside the library and is described for completeness.

## Method

1. **Trace** (`re/wsm-cli/trace.sh`). `wsmcli-trace` is `wsmcli` plus `trace.c`, which defines
   the BoringSSL functions the WSM code calls (`docs/re/WSM-CALLSITES.md`: the library calls them
   through its PLT and isn't linked `-Bsymbolic`, so the executable's definitions win). Each
   hook logs its inputs and outputs and the call site, then forwards to the library's own.
   Random bytes can be made deterministic (`SEED=`).
2. **Map** the logged values onto the handshake messages wsmcli prints. Every message field is
   a logged value.
3. **Model** each step with standard algorithms (`re/wsm_model.py`) and **verify** against
   traced runs: `re/wsm_model.py verify private/wsm-trace/<run>`.
4. Where a step isn't a library call (the confirmation code's letters), read the few
   instructions that do it (`0x14194`–`0x141ec`, after `WSM_generateConfirmMessage`).

No key or secret from the library is used or needed: every input is either a message, a
random number, or an identity string.

## Handshake

Roles as the library names them: the **client** (phone) and the **server** (watch). `S` and `C`
are the server's and the client's identity strings (in Watch Bridge the watch's peer id and the
phone's, FINDINGS.md §45). Every message starts with `[2][type][total length]`.

| # | direction | type | content |
|---|---|---|---|
| 1 | client → server | 6 | `SHA-512(Pc)`: a commitment to the client's public key |
| 2 | server → client | 0 | `Ps`: the server's public key |
| 3 | client → server | 1 | `Pc` ‖ `HMAC-SHA-512(K1, S ‖ C)` |
| 4 | server → client | 2 | `HMAC-SHA-512(K2, C ‖ S)` |

- **Keys.** `Pc`, `Ps`: fresh P-521 (`secp521r1`) key pairs, one per handshake, sent as
  133-byte uncompressed points.
- **Shared secret.** `Z`: the ECDH shared secret, the 66-byte x coordinate.
- **Message keys.** `K1 = SHA-512(Z ‖ 16 zero bytes ‖ S ‖ C)[0:32]`;
  `K2 = SHA-512(Z ‖ S ‖ C)[0:32]`. The 16 zero bytes look like a field that is always empty
  here.
- **Checks (inferred, not yet tested with tampered messages).** Each side checks the other's
  MAC, and the server checks that the key in message 3 matches the commitment from message 1.
  Committing first stops a man in the middle from choosing a key that gives a chosen
  confirmation code.

**Confirmation code** (the 6 letters both screens show):

- `r = int(K2) mod 52^6`, where `52^6 = 19770609664`.
- `r`'s big-endian bytes, without leading zeros, are read back as a 64-bit little-endian number
  `x`.
- Then 6 times: `d = x mod 52`. If `d > 25`, `d += 6`. The letter is `chr(0x41 + d)`, so `A–Z`
  then `a–z`. Then `x = (x − d) / 52`. The library subtracts the adjusted `d`, not the digit, so
  later letters shift after a lowercase one.

The code is the only protection against a man in the middle: like Bluetooth's numeric
comparison, it works only if the user compares it.

## Keys after the handshake

- **Session key** `SK = HMAC-SHA-256(key Z[0:32], Z ‖ Pc ‖ Ps ‖ S ‖ C)`, 32 bytes.
- **AppCipher key** for a channel:
  `HMAC-SHA-256(SK, SK ‖ provider id ‖ consumer id)`, with both ids as 32-bit little-endian
  numbers (`WSM_createAppKey`).
- **What `WSM_getESAPKey` hands out** is wrapped with the library's white-box AES, and
  `createAppKey` unwraps it (`docs/re/WSM-CALLSITES.md`). That layer is local to each device. An
  implementation of our own keeps `SK` itself and needs no white-box.

## Re-authentication (v2): reconnect without re-pairing

**Not used on the wire by Samsung's phone, and not by Watch Bridge since 2026-12-10.** Samsung's
phone client sends its commitment and does a full handshake on every connection
(`SASecurityClientFsm`), and a real Galaxy Watch3 never started a re-authentication (FINDINGS
§71). The library supports the exchange below and the Java code still implements it, but nothing
calls it.

On every reconnect the watch and phone prove they still hold `SK` from first pairing, and set up a
fresh session, with no user interaction. The watch (server) speaks first. Messages mirror the
handshake's 2/3/4 with the type's high bit set.

| # | direction | type | content |
|---|---|---|---|
| 1 | watch → phone | `0x83` | `Pw'` (watch ephemeral P-521 key, 133 bytes) |
| 2 | phone → watch | `0x84` | `Pp'` (phone ephemeral key) ‖ `HMAC-SHA-512(RK1, Z' ‖ S ‖ C)` |
| 3 | watch → phone | `0x85` | `HMAC-SHA-512(RK2, Z' ‖ C ‖ S)` |

- `Z'`: a **fresh** ECDH shared secret from new ephemeral keys (so each reconnect has forward
  secrecy), the 66-byte x coordinate.
- `RK1 = SHA-512(SK ‖ S ‖ C)[0:32]`, `RK2 = SHA-512(SK ‖ C ‖ S)[0:32]`. Only a holder of `SK`
  can form the MACs, so each side authenticates the other and binds the new exchange.
- Afterwards both sides derive a new `SK'` from `Z'` (the same `session_key` formula, with the
  ephemeral keys) and store it; the stored key rotates each reconnect (`key_updated = 1`).
- **No embedded secret.** The only use of the white-box here is to unwrap the library's own
  96-byte stored blob back into `SK` (`WSM_getESAPKey` wraps it, re-init unwraps it). An
  implementation of our own stores `SK` (32 bytes) directly and skips the white-box entirely —
  confirmed: the value recovered from the blob equals the `SK` computed during first pairing.

## AppCipher v2 (per-message encryption)

`iv` (16 random bytes) ‖ ciphertext ‖ counter (4 bytes) ‖ `HMAC-SHA-512(key, iv ‖ ciphertext ‖ counter)`

- **Ciphertext.** AES-256 in GCM's counter mode with the 16-byte `iv`, without GCM's own tag:
  the receiver decrypts with AES-256-CTR from GCM's first counter block.
- **Overhead.** 84 bytes per message (16 + 4 + 64), as measured before (FINDINGS §65).
- **Counter.** A message counter in the clear, counting each encryption with that key. The
  receiver doesn't check it, so replays are accepted (§65).

## Protocol v1 (watches below SAP version 773)

Same shape as v2 on P-256 (NID 415), without the commitment, and with a 2-byte random nonce from
each side. Headers `[0][type][length]`.

| # | direction | type | content |
|---|---|---|---|
| 2 | server → client | 0 | `Ps` (65 bytes) ‖ `Ns` (2) |
| 3 | client → server | 1 | `Pc` (65) ‖ `Nc` (2) ‖ `HMAC-SHA-256(K1, Ns ‖ Nc ‖ S ‖ C)` |
| 4 | server → client | 2 | `HMAC-SHA-256(K2, Nc ‖ Ns ‖ C ‖ S)` |

- `Z`: the 32-byte ECDH secret. `K1 = SHA-256(Z ‖ T(Ns) ‖ S ‖ C)`,
  `K2 = SHA-256(Z ‖ T(Nc) ‖ S ‖ C)`.
- **`T` is a secret of Samsung's.** `T(n)` turns a 2-byte nonce into 16 bytes, through a
  function at `0x12c14`. Each nonce byte selects an entry in a 128 × 16-byte table inside the
  library. The entry is decrypted with the library's white-box AES, in CBC with the previous
  entry as the IV (`0x1fb50` → `cbc_wb_decrypt_nopadding`), and the byte's low bit picks one
  8-byte half. So `T` is a hidden table of 256 eight-byte values. A run-time check confirmed the
  v1 handshake calls the white-box decryption, once per nonce byte; v2's handshake never does.
  The tracer masks these bytes, and the table was not and will not be recorded: see
  "Implications" below.
- **Confirmation code:** `SHA-256(Z ‖ Ns ‖ Nc ‖ S ‖ C)`, then as in v2. It doesn't use `T`.
- **Session key:** `PBKDF2-HMAC-SHA-256(Z, salt Nc ‖ Ns ‖ C ‖ S, 1000 iterations, 32 bytes)`.
- **AppCipher key:** `SHA-256(SK ‖ provider ‖ consumer)`, both ids 32-bit little-endian.

### AppCipher v1

`AES-128-CBC(key = 16 zero bytes, IV = AppCipher key[0:16])`, PKCS#7 padding, no MAC. This is
the call sequence `wsmcli` produces (FINDINGS §68); it still needs confirming in the app's own
flow (simulated watch). It matches what was measured before: deterministic, CBC, padding, no
integrity (§65).

### The watch's side (Gear S, 2014)

Everything above comes from Samsung's phone library, run in both roles. A watch's own library
was checked against it statically (2026-12-13): `usr/lib/libwsm.so` in the Gear S's October
2014 firmware R750XXU1ANJ4 (package `samsung-wsm-0.1.0`; the watch announces SAP 518, so v1;
FINDINGS §65). It is a separate, older build with the same API (`WSM_Server_*`, `WSM_Client_*`,
`WSM_Reauth_*`, `WSM_encrypt`/`decrypt`, `WSM_createAppKey`, `WSM_getESAPKey`) and no
`WSM_set_protocol_version`: it speaks v1 only. It calls the system's OpenSSL, so its parameters
show at the calls:

- **Key pairs:** `EC_KEY_new_by_curve_name(415)`, P-256, public keys written uncompressed
  (65 bytes); used by the server, client and both re-authentication roles.
- **Session key:** a derivation with 1000 iterations and a 32-byte output, the parameters of the
  PBKDF2 above (the helper itself wasn't followed further).
- **HMAC:** `HMAC(EVP_sha256(), key, 32, …)`, a 32-byte key, as for the handshake MACs.
- **AppCipher v1:** `WSM_encrypt` zeroes a 32-byte buffer, decrypts the first 16 bytes (the IV)
  out of the app key with the white-box (`cbc_wb_decrypt_nopadding`), and passes the other 16,
  still zero, as the key to `AES_set_encrypt_key(…, 128)` and `AES_cbc_encrypt`. So the zero
  AES key is confirmed in a real watch's code. The library keeps the app key white-box encrypted
  in memory; that the IV is `AppCipher key[0:16]` is what the phone library's flow shows, not
  re-measured here.

`T` was not looked at in this library either.

**Weakness:** with a zero AES key, the only secret is the IV. Anyone who knows or guesses one
16-byte plaintext block of one message on a channel recovers the IV (`IV = D0(C1) ⊕ P1`), and
can then read and forge every message on that channel. v1 is used only with older watch
firmware (SAP below 773); v2 doesn't have this weakness.

## Implications for an implementation of our own

- **v2:** everything is reconstructed and needs nothing from Samsung (`re/wsm_model.py`). A
  pure Java implementation on Android's standard crypto API is possible.
- **v1:** the handshake needs Samsung's secret table `T`. Getting it would mean using the
  library's white-box to decrypt the table, then copying Samsung's secret into our code. That
  is a different matter from reimplementing a protocol, and isn't done here. For v1 watches,
  keep using Samsung's library. Everything else in v1, including AppCipher v1, is reproduced
  and needs nothing secret.

  Independent corroboration: javispedro's `sapd` (GPLv3, a 2014-era Gear SAP daemon,
  https://git.javispedro.com/cgit/sapd.git) is a v1-era implementation whose headers match this
  exactly — `wmspeer.h` has ECDH (`computeSharedSecret`), `sha256`, and
  `getExpandedPskKey(index)` (a PSK table by index, i.e. our `T(nonce)`); `wmskeys.h` declares
  white-box AES tables (`key_T0/T1/T2/Tin/Tout`, `key_DecT*`, `key_finalT*`) and `key_psk_table`;
  `wmscrypt.h` has `decrypt_block`/`decrypt_block_cbc`. Its public tree does not ship the table
  values (`sap/keys/*.c`) or `wmspeer.cc`/`wmscrypt.cc`, so it confirms the design but doesn't
  provide the secret either.

## Implementation status

A pure-Java v2 WSM (`JavaWsmCrypto`, in `sap/.../transport/secure/`) covers first-pairing, the
confirmation code, re-authentication, session and AppCipher keys, AppCipher v2 and the server
role, on Android's standard crypto (BoringSSL underneath) — no Samsung library, no JNI, no
isolated process. It stores `SK` (32 bytes), not Samsung's 96-byte blob. v1 watches keep the
library (the secret table). It is the default for v2 watches since 2026-12-10, when it logged in
to a real Galaxy Watch3 in about 170 ms (FINDINGS §71); a Developer-options switch turns it off
in builds that can load Samsung's library. Watch Bridge no longer resumes sessions
(re-authentication, above), so the switch applies from the next connection.

**Interop and performance** (sim-test Bench, x86_64 emulator): `JavaWsmCrypto` as the phone
completes a full handshake and bidirectional AppCipher against Samsung's real library as the
watch. The pure-Java handshake is faster than the library (≈16 ms vs ≈30 ms in-process, ≈43 ms
in the isolated process), and per-message times are comparable and far below Bluetooth latency.
Re-auth interop isn't in Bench (the library's re-auth server role isn't wrapped), but the Java
re-auth implements the model that matched the library byte for byte (wsmcli).

## Still to do

- **Interop in the remaining directions.** Bench covers `JavaWsmCrypto` as the phone (client)
  against the library as the watch. Not yet against the library: `JavaWsmCrypto` in the server
  role (implemented and tested Java-to-Java in `JavaWsmCryptoTests`), and re-authentication
  (the library's re-auth server role isn't wrapped for the test).
- **AppCipher v1's zero key** is confirmed in a real watch's library (Gear S, 2014, above); still
  not run in the app's own flow (simulated watch).
- **A real watch** for v1. v2 works on a real Galaxy Watch3 (FINDINGS §71).
