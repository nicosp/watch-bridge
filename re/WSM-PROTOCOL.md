# WSM protocol v2, reconstructed

How Samsung's WSM authenticates a phone and a watch and encrypts their messages (protocol
version 2, used by watches with SAP version 773 and later). Reconstructed from what
`libwsm2.so` does: its calls into its own BoringSSL functions were traced with their inputs and
outputs, then an independent model (`re/wsm_model.py`) recomputed every byte. Status: the model
reproduces every traced run byte for byte (17 runs, 2026-11-24). It has not yet talked to a
real watch.

This is what a WSM implementation of our own needs; Samsung's library would then not be needed.

## Method

1. **Trace** (`re/wsm-cli/trace.sh`). `wsmcli-trace` is `wsmcli` plus `trace.c`, which defines
   the BoringSSL functions the WSM code calls (`re/WSM-CALLSITES.md`: the library calls them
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
  `createAppKey` unwraps it (`re/WSM-CALLSITES.md`). That layer is local to each device. An
  implementation of our own keeps `SK` itself and needs no white-box.

## AppCipher v2 (per-message encryption)

`iv` (16 random bytes) ‖ ciphertext ‖ counter (4 bytes) ‖ `HMAC-SHA-512(key, iv ‖ ciphertext ‖ counter)`

- **Ciphertext.** AES-256 in GCM's counter mode with the 16-byte `iv`, without GCM's own tag:
  the receiver decrypts with AES-256-CTR from GCM's first counter block.
- **Overhead.** 84 bytes per message (16 + 4 + 64), as measured before (FINDINGS §65).
- **Counter.** A message counter in the clear, counting each encryption with that key. The
  receiver doesn't check it, so replays are accepted (§65).

## Still to do for an implementation of our own

- **Re-authentication with a stored key** (`WSM_Reauth_*`): what the watch stores after a
  handshake and what the re-authentication messages contain. Watches reconnect this way, so it
  must interoperate. Trace it in the simulated watch, which uses it.
- **Protocol v1 and AppCipher v1**, for watches below SAP version 773 (`wsmcli -v 1`).
- **Interoperability tests.** Our implementation against Samsung's library in the simulated
  watch, in both roles. Then a real watch.
