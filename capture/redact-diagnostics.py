#!/usr/bin/env python3
"""Make a share-safe copy of a Watch Bridge diagnostics export.

    python3 capture/redact-diagnostics.py watchbridge-diagnostics-XXXX.zip
    -> watchbridge-diagnostics-XXXX-public.zip
    python3 capture/redact-diagnostics.py watch-dlog.txt     (a log from the watch)
    -> watch-dlog-public.txt

Keeps only status.txt and logcat.txt, with these masked:
  - Bluetooth/MAC addresses (the first 3 bytes, the vendor part, are kept; Android's own
    XX:XX:XX:XX:hh:hh form loses its last bytes too)
  - the WSM identities Watch Bridge logs on connecting, and addresses in the feature exchange
  - e-mail addresses
  - phone numbers (runs of 7+ digits, with optional + and separators)
  - IPv4 addresses except 127.x / 0.x
  - Samsung WSM identity fingerprints (c.identity.xxxxxxxx)
Drops everything else (raw frames, health data, unhandled watch messages),
because those can contain message text, contacts and health records that
cannot be masked reliably. The list of dropped files is printed so you can
mention them in the issue; share them only privately, if a maintainer asks.

This is a best-effort filter, not a guarantee: read the result before posting.
"""
import re
import sys
import zipfile

KEEP = ("status.txt", "logcat.txt")

# Not \b: "SAMSUNG_ACCESSARY__1C:..." has a word character right before the address; only
# a longer run of hex bytes is left alone.
MAC = re.compile(r"(?<![0-9A-Fa-f])(?<![0-9A-Fa-f][:-])([0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2})[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}(?![0-9A-Fa-f])(?![:-][0-9A-Fa-f])")
# Android's own logs keep an address's last two bytes (XX:XX:XX:XX:A7:71).
MAC_TAIL = re.compile(r"(?i)\bXX:XX:XX:XX:[0-9A-F]{2}:[0-9A-F]{2}\b")
# The WSM identities Watch Bridge logs on connecting (the watch's holds its address, ours is our own id).
WSM_IDENTITIES = re.compile(r"\b(remote|local)=\S+")
# Feature exchange answers holding an address as hex text (2/2 Bluetooth, 2/6 random LE, 6/2 Wi-Fi P2P).
FEATURE_ADDRESS = re.compile(r"(?<![\d/])((?:2/2|2/6|6/2)/2) [0-9A-Fa-f]{4,}")
EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
PHONE = re.compile(r"(?<![\w.:])\+?\d[\d \-()]{5,}\d(?![\w.])")
# Samsung WSM logs an 8-hex-digit fingerprint of each side's identity (from the BT address).
WSM_ID = re.compile(r"\b([cs])\.identity\.[0-9a-fA-F]{8}\b")
IPV4 = re.compile(r"\b(?!127\.|0\.)(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b")
# logcat's own columns (date, time, pid, tid) must survive the phone filter.
LOGCAT_PREFIX = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+[VDIWEF]\s)")


# As Redactor.PROTOCOL_KEYS / IDENT: "key":"value" in a log line keeps only protocol identifiers.
PROTOCOL_KEYS = {
    "msgId", "identifier", "action", "message", "type", "result", "status", "reason", "cmd", "command",
    "capability_type", "message_type", "sender", "receiver", "version", "message_version", "protocol_version",
    "call_state_change", "call_control_command", "general_command", "transfer_state", "value", "data_type", "mode"}
IDENT = re.compile(r"[A-Za-z][A-Za-z0-9_.\-]{0,63}")
JSON_STRING = re.compile(r'"((?:[^"\\]|\\.)*)("(\s*:)?|$)')


def _json_text(s: str) -> str:
    if '{"' not in s:
        return s
    out, pos, key = [], 0, None
    for g in JSON_STRING.finditer(s):
        out.append(s[pos:g.start()])
        pos = g.end()
        if g.group(3) is not None:
            key = g.group(1)
            out.append(g.group(0))
        elif key in PROTOCOL_KEYS and IDENT.fullmatch(g.group(1)):
            out.append(g.group(0))
        else:
            out.append('"<text %d>' % len(g.group(1)) + g.group(2))
    out.append(s[pos:])
    return "".join(out)


def redact_line(line: str) -> str:
    m = LOGCAT_PREFIX.match(line)
    head, rest = (m.group(1), line[m.end():]) if m else ("", line)
    rest = _json_text(rest)
    if "WSM identities" in rest:
        rest = WSM_IDENTITIES.sub(lambda g: g.group(1) + "=<id>", rest)
    if "feature exchange" in rest:
        rest = FEATURE_ADDRESS.sub(lambda g: g.group(1) + " <address>", rest)
    rest = MAC.sub(lambda g: g.group(1) + ":xx:xx:xx", rest)
    rest = MAC_TAIL.sub("XX:XX:XX:XX:xx:xx", rest)
    rest = EMAIL.sub("<email>", rest)
    rest = WSM_ID.sub(lambda g: g.group(1) + ".identity.<id>", rest)
    rest = IPV4.sub("<ip>", rest)
    rest = PHONE.sub(lambda g: g.group(0) if len(re.sub(r"\D", "", g.group(0))) < 7 else "<number>", rest)
    return head + rest


def main() -> int:
    if len(sys.argv) != 2 or not sys.argv[1].endswith((".zip", ".txt", ".log")):
        print("usage: redact-diagnostics.py <diagnostics.zip | watch-log.txt>", file=sys.stderr)
        return 2
    src = sys.argv[1]
    if not src.endswith(".zip"):
        base, ext = src.rsplit(".", 1)
        dst = base + "-public." + ext
        with open(src, encoding="utf-8", errors="replace") as fin, open(dst, "w", encoding="utf-8") as fout:
            for line in fin:
                fout.write(redact_line(line.rstrip("\n")) + "\n")
        print("wrote", dst)
        print("Read the result before posting it: this filter is best effort.")
        return 0
    dst = src[:-4] + "-public.zip"
    dropped = []
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for info in zin.infolist():
            if info.filename not in KEEP:
                dropped.append(info.filename)
                continue
            text = zin.read(info).decode("utf-8", "replace")
            zout.writestr(info.filename, "\n".join(redact_line(l) for l in text.split("\n")))
    print("wrote", dst)
    if dropped:
        print("left out (may contain personal data; share privately only if asked):")
        for name in dropped:
            print("  ", name)
    print("Read the result before posting it: this filter is best effort.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
