#!/usr/bin/env python3
"""Writes an APK without its APK Signing Block: the unsigned APK it was signed from.

    re/apk-unsign.py signed.apk unsigned.apk

A v2/v3 signature (all Watch Bridge releases have, and only those: no v1 signature files) is a block
between the last file and the zip's central directory, after zeros that start it on a 4 KiB page.
Taking both out, and moving the central directory's offset back, gives the APK as it was before
signing. That is what F-Droid compares with its own unsigned build before it copies the signature
across (apksigcopier), and what re/verify-release.sh compares with this source's build.
"""
import struct
import sys

MAGIC = b"APK Sig Block 42"


def unsign(data: bytes) -> bytes:
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0 or len(data) - eocd < 22:
        raise ValueError("not a zip file: no end of central directory")
    if struct.unpack_from("<H", data, eocd + 20)[0] != len(data) - eocd - 22:
        raise ValueError("zip comment doesn't match: not an APK")
    cd = struct.unpack_from("<I", data, eocd + 16)[0]
    if data[cd - 16:cd] != MAGIC:
        raise ValueError("no APK Signing Block (not signed with v2/v3)")
    size = struct.unpack_from("<Q", data, cd - 24)[0]       # the block's size, without its first field
    start = cd - size - 8
    if start < 0 or struct.unpack_from("<Q", data, start)[0] != size:
        raise ValueError("malformed APK Signing Block")
    # apksigner pads the files with zeros so that the block starts on a 4 KiB page (as apksigcopier
    # knows): the files end where the last one does, by the central directory
    end = files_end(data, cd, eocd)
    if end > start or data[end:start].strip(b"\0"):
        raise ValueError("data between the last file and the APK Signing Block")
    eocd_new = bytearray(data[eocd:])
    struct.pack_into("<I", eocd_new, 16, end)                 # the central directory moves back
    return data[:end] + data[cd:eocd] + bytes(eocd_new)


def files_end(data: bytes, cd: int, eocd: int) -> int:
    """Where the zip's last file ends: its local header, name, extra field, data and descriptor."""
    end, pos = 0, cd
    while pos < eocd:
        if data[pos:pos + 4] != b"PK\x01\x02":
            raise ValueError("malformed central directory")
        flags, = struct.unpack_from("<H", data, pos + 8)
        csize, = struct.unpack_from("<I", data, pos + 20)
        n, m, k = struct.unpack_from("<HHH", data, pos + 28)
        local, = struct.unpack_from("<I", data, pos + 42)
        ln, lm = struct.unpack_from("<HH", data, local + 26)
        e = local + 30 + ln + lm + csize
        if flags & 8:                                           # a data descriptor follows the data
            e += 16 if data[e:e + 4] == b"PK\x07\x08" else 12
        end = max(end, e)
        pos += 46 + n + m + k
    return end


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__.strip().split("\n\n")[1], file=sys.stderr)
        return 2
    with open(sys.argv[1], "rb") as f:
        data = f.read()
    try:
        out = unsign(data)
    except ValueError as e:
        print(f"{sys.argv[1]}: {e}", file=sys.stderr)
        return 1
    with open(sys.argv[2], "wb") as f:
        f.write(out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
