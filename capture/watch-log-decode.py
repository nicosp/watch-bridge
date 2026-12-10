#!/usr/bin/env python3
"""Decode a Tizen watch's raw system log into text, one line per entry, oldest first.

    python3 -I capture/watch-log-decode.py wl_main.bin wl_system.bin > watch-log.txt

The input is a copy of the watch's kernel log devices (/dev/log_main, /dev/log_system,
/dev/log_radio), recorded over sdb as CONTRIBUTING.md §2 describes. Each entry is a 20-byte
header (u16 payload length, u16 padding, i32 pid, i32 tid, i32 seconds, i32 nanoseconds,
little-endian), then the payload: one priority byte, the tag and the message, each ending in
a zero byte. Several files are merged by time. Colour escapes in messages are removed.

Output: "HH:MM:SS.mmm P/TAG(pid): message", in this computer's time zone.
"""
import re
import struct
import sys
import time

PRIORITIES = "?VVDIWEF"   # 2 verbose, 3 debug, 4 info, 5 warning, 6 error, 7 fatal
HEADER = struct.Struct("<HHiiii")
ANSI = re.compile(r"\x1b\[[0-9;]*m")


def entries(path):
    data = open(path, "rb").read()
    i = 0
    while i + HEADER.size <= len(data):
        length, _pad, pid, _tid, sec, nsec = HEADER.unpack_from(data, i)
        start = i + HEADER.size
        if length == 0 or start + length > len(data):
            break   # a recording can end in the middle of an entry
        payload = data[start:start + length]
        i = start + length
        prio = payload[0]
        parts = payload[1:].split(b"\0")
        tag = parts[0].decode("utf-8", "replace")
        msg = (parts[1] if len(parts) > 1 else b"").decode("utf-8", "replace")
        msg = ANSI.sub("", msg).replace("\n", " ")
        p = PRIORITIES[prio] if prio < len(PRIORITIES) else str(prio)
        stamp = time.strftime("%H:%M:%S", time.localtime(sec)) + ".%03d" % (nsec // 1_000_000)
        yield (sec, nsec), "%s %s/%s(%d): %s" % (stamp, p, tag, pid, msg)


def main(paths):
    if not paths:
        sys.exit(__doc__)
    lines = [e for path in paths for e in entries(path)]
    lines.sort(key=lambda e: e[0])
    for _, line in lines:
        print(line)


if __name__ == "__main__":
    main(sys.argv[1:])
