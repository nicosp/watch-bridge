#!/usr/bin/env python3
"""WSM protocol v2, reconstructed: a reference model checked against Samsung's libwsm2.so.

Built from traces of the library's own crypto calls (re/wsm-cli/trace.sh; method and findings:
re/WSM-PROTOCOL.md). `verify` recomputes a traced run from its two private keys alone and
compares every byte with what the library produced.

    .venv/bin/python re/wsm_model.py verify private/wsm-trace/<run>     # a handshake or encrypt run

Covered: the v2 handshake (4 messages), the confirmation code, the session key, AppCipher keys
and AppCipher v2 encryption. Not yet: protocol v1, AppCipher v1, re-authentication with a stored
key, and what WSM_getESAPKey exports (white-box wrapped, see re/WSM-CALLSITES.md).
"""
import hashlib
import hmac
import pathlib
import re
import sys

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

CURVE = ec.SECP521R1()          # NID 716
POINT = 133                     # uncompressed P-521 point
CODE_MOD = 52 ** 6              # "19770609664" in the library


def pub(k):
    return k.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)


def sha512(b):
    return hashlib.sha512(b).digest()


# ---------------------------------------------------------------- handshake (v2)
# Roles as the library names them: the client (phone) commits first; the server is the watch.
# S, C: the server's and the client's identity strings (Watch Bridge: the watch's peer id, and
# the phone's; FINDINGS.md section 45). Header: [version 2][type][total length].
def m1_commitment(client):
    return bytes([2, 6, 3 + 64]) + sha512(pub(client))


def m2_client_challenge(server):
    return bytes([2, 0, 3 + POINT]) + pub(server)


def shared(own, peer_pub):
    return own.exchange(ec.ECDH(), peer_pub).rjust(66, b"\0")      # P-521 x coordinate, 66 bytes


def m3_server_challenge(client, z, s, c):
    k1 = sha512(z + bytes(16) + s + c)[:32]                         # 16 zero bytes: an unused field
    return bytes([2, 1, 3 + POINT + 64]) + pub(client) + hmac.new(k1, s + c, hashlib.sha512).digest()


def k2(z, s, c):
    return sha512(z + s + c)[:32]


def m4_client_response(z, s, c):
    return bytes([2, 2, 3 + 64]) + hmac.new(k2(z, s, c), c + s, hashlib.sha512).digest()


def confirmation_code(z, s, c):
    """6 letters both sides show. The remainder's big-endian bytes are read back as a 64-bit
    little-endian number; then 6 base-52 digits, A-Z then a-z, where the next step subtracts
    the letter's ASCII offset (+6 for lowercase) rather than the digit: as the library does."""
    r = int.from_bytes(k2(z, s, c), "big") % CODE_MOD
    x = int.from_bytes(r.to_bytes((r.bit_length() + 7) // 8 or 1, "big").ljust(8, b"\0"), "little")
    out = ""
    for _ in range(6):
        d = x % 52
        if d > 25:
            d += 6
        out += chr(0x41 + d)
        x = ((x - d) & (2 ** 64 - 1)) // 52
    return out


def session_key(z, client_pub, server_pub, s, c):
    return hmac.new(z[:32], z + client_pub + server_pub + s + c, hashlib.sha256).digest()


def app_key(sk, provider, consumer):
    return hmac.new(sk, sk + provider.to_bytes(4, "little") + consumer.to_bytes(4, "little"), hashlib.sha256).digest()


# ---------------------------------------------------------------- AppCipher v2
def appcipher_v2(key, iv16, plaintext, counter4):
    """iv (16, random) | AES-256-GCM keystream with that 16-byte IV, no tag | counter (4) |
    HMAC-SHA-512(key, iv | ciphertext | counter). The receiver decrypts with AES-256-CTR from
    GCM's first counter block."""
    body = AESGCM(key).encrypt(iv16, plaintext, None)[:len(plaintext)]
    return iv16 + body + counter4 + hmac.new(key, iv16 + body + counter4, hashlib.sha512).digest()


# ---------------------------------------------------------------- checking a traced run
def _messages(out):
    msgs = {}
    for block in re.split(r"\n(?=\d [a-z])", out):
        m = re.match(r"(\d) ", block)
        if m:
            msgs[int(m.group(1))] = bytes.fromhex("".join(re.findall(r"^\s+[0-9a-f]{4}  ((?:[0-9a-f]{2} ?)+)", block, re.M)).replace(" ", ""))
    return msgs


def verify(d):
    d = pathlib.Path(d)
    out = (d / "output.txt").read_text()
    ids = re.search(r'server id "([^"]+)", client id "([^"]+)"', out)
    traces = sorted(d.glob("trace.*"))
    keys = [ec.derive_private_key(int(m, 16), CURVE) for f in traces for m in re.findall(r"EC_KEY_generate_key \S+ r=1 priv=([0-9a-f]+)", f.read_text())]
    ok = True

    def check(what, cond):
        nonlocal ok
        ok &= cond
        print(f"  {'MATCH' if cond else 'DIFFERENT'}  {what}")

    msgs = _messages(out)
    if ids and msgs:
        s, c = ids.group(1).encode(), ids.group(2).encode()
        client = next(k for k in keys if pub(k) == msgs[3][3:3 + POINT])
        server = next(k for k in keys if pub(k) == msgs[2][3:3 + POINT])
        z = shared(client, server.public_key())
        check("shared secret is the same on both sides", z == shared(server, client.public_key()))
        check("message 1 (commitment)", m1_commitment(client) == msgs[1])
        check("message 2 (client challenge)", m2_client_challenge(server) == msgs[2])
        check("message 3 (server challenge)", m3_server_challenge(client, z, s, c) == msgs[3])
        check("message 4 (client response)", m4_client_response(z, s, c) == msgs[4])
        seen = re.search(r"confirmation code: phone (\w+)", out)
        if seen:
            check(f"confirmation code {seen.group(1)}", confirmation_code(z, s, c) == seen.group(1))
        sk = session_key(z, pub(client), pub(server), s, c)
        logged = re.findall(r"HMAC md=sha256 key=\S+ data=\S+ out=([0-9a-f]+)", traces[0].read_text())
        check("session key (the library's first HMAC-SHA-256)", bool(logged) and logged[0] == sk.hex())
        if len(logged) > 1:
            check("app key, provider 1 / consumer 2", logged[1] == app_key(sk, 1, 2).hex())
    ct = re.search(r"hex: ([0-9a-f]+)", out)
    pt = re.search(r"plaintext \((\d+) bytes\)", out)
    if ct and pt:
        ct = bytes.fromhex(ct.group(1)); n = int(pt.group(1))
        tr = "".join(f.read_text() for f in traces)
        key = bytes.fromhex(re.search(r"EVP_EncryptInit_ex \S+ cipher=\(same\) key=([0-9a-f]+)", tr).group(1))
        plain = bytes.fromhex(re.search(r"EVP_EncryptUpdate \S+ data in=([0-9a-f]+)", tr).group(1))
        check(f"AppCipher v2 ciphertext ({len(ct)} bytes for {n})", appcipher_v2(key, ct[:16], plain, ct[16 + n:20 + n]) == ct)
    print("RESULT:", "the model reproduces this run" if ok else "the model does NOT reproduce this run")
    return 0 if ok else 1


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "verify":
        sys.exit(verify(sys.argv[2]))
    print(__doc__)
    sys.exit(2)
