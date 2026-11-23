#!/usr/bin/env python3
"""Turn a capture/out directory into filled-in protocol details.

Reads the plaintext payloads (appcipher.log), the Bluetooth/auth capture
(bridge.log / logcat), and extracts the TODO(capture) items:
  - the watch's SAP version + authMode (decides if WSM auth is needed),
  - each service channel's real messages (JSON schema / OpCodes / identifiers),
  - service-connection channel ids.

Run:  python3 parse.py <out-dir>
Everything read here is untrusted capture data; it is only parsed, never executed.
"""
import sys, os, re, json, glob
from collections import defaultdict, OrderedDict

def read(path):
    try:
        with open(path, 'r', errors='replace') as f: return f.read()
    except OSError: return ''

def main(outdir):
    report = []
    def out(s=''): report.append(s)

    # --- 1. authMode / version ---
    out('# Captured protocol details\n')
    peer = []
    for f in glob.glob(os.path.join(outdir, '*.log')):
        for m in re.finditer(r'version=(\d+)\s+authMode=(\d+)', read(f)):
            peer.append((int(m.group(1)), int(m.group(2))))
    out('## 1. Peer description (authMode)')
    if peer:
        v, a = peer[0]
        skip = (v >= 1025 and a == 0)
        out(f'- SAP version = {v}, authMode = {a}')
        out(f'- shouldSkipSecurity = {skip} -> ' +
            ('NO WSM auth needed (plaintext SAP!)' if skip else 'WSM handshake REQUIRED (use wsm-test path)'))
    else:
        out('- not observed (need the frida hook or a verbose SAFrameworkUtils log during pairing)')
    out()

    # --- 2. plaintext payloads per channel (appId) ---
    out('## 2. Service payloads (plaintext, per app-key/channel)')
    ac = read(os.path.join(outdir, 'appcipher.log'))
    by_chan = defaultdict(list)
    for m in re.finditer(r'CAP (OUT|IN )\s+appId=(\S+)\s+len=(\d+)\s+ascii="([^"]*)"\s+hex=([0-9a-f]*)', ac):
        direction, appId, ln, asc, hx = m.group(1).strip(), m.group(2), m.group(3), m.group(4), m.group(5)
        try: raw = bytes.fromhex(hx)
        except ValueError: raw = b''
        by_chan[appId].append((direction, int(ln), asc, raw))
    if not by_chan:
        out('- no plaintext captured (frida hook not active). bridge.log still has the')
        out('  encrypted transport + the WSM auth; re-run capture.sh with frida for schemas.')
    for appId, msgs in by_chan.items():
        out(f'\n### channel appId={appId}  ({len(msgs)} messages)')
        seen = OrderedDict()
        for direction, ln, asc, raw in msgs:
            kind, detail = classify(raw, asc)
            key = (direction, kind, detail.get('key',''))
            if key in seen: continue
            seen[key] = True
            out(f'- {direction} {kind}: {json.dumps(detail, ensure_ascii=False)[:400]}')
    out()

    # --- 3. service-connection channel ids from logs ---
    out('## 3. Service-connection channel / profile ids observed')
    chans = set()
    for f in glob.glob(os.path.join(outdir, '*.log')):
        for m in re.finditer(r'(?:channelId|acceptorId|profileId)[=\s:"]+([0-9A-Za-z._/-]+)', read(f)):
            chans.add(m.group(1))
    out('- ' + (', '.join(sorted(chans)) if chans else 'none parsed (grep logcat for SERVICE_CONNECTION)'))
    out()

    out('## Next: fold these into the service specs')
    out('- authMode -> SapProtocol / WatchService path choice')
    out('- channel appId payloads -> NotificationCodec / SaCallCodec / SaftCodec field names')
    out('- channel ids -> SapConnection.openServiceConnection')

    text = '\n'.join(report)
    dst = os.path.join(outdir, 'DETAILS.md')
    with open(dst, 'w') as f: f.write(text + '\n')
    print(text)
    print(f'\n[written to {dst}]')

def classify(raw, asc):
    """Best-effort: identify the message family + pull its discriminator + keys."""
    s = asc
    # notification packet? byte0 = [version:4|type:4], version in {2,3,4,15},
    # followed by a JSON (v4) or TLV body. Check before generic JSON.
    if len(raw) > 1 and ((raw[0] >> 4) & 0xF) in (2, 3, 4, 15) and raw[1:2] in (b'{', b'['):
        ver, typ = (raw[0] >> 4) & 0xF, raw[0] & 0xF
        rest = raw[1:].decode('utf-8', 'replace')
        return 'notification', {'key': f'v{ver} type{typ}', 'body': rest[:200]}
    # JSON?
    txt = raw.decode('utf-8', 'replace')
    j = txt[txt.find('{'):txt.rfind('}')+1] if '{' in txt else ''
    try:
        obj = json.loads(j) if j else None
    except Exception:
        obj = None
    if isinstance(obj, dict):
        if 'OpCode' in obj:
            return 'SAFT', {'key': 'OpCode=%s' % obj.get('OpCode'), 'params': list((obj.get('Parameters') or {}).keys())}
        if 'msgId' in obj:
            return 'host-manager/media', {'key': obj['msgId'], 'fields': [k for k in obj if k != 'msgId']}
        if 'identifier' in obj:
            return 'call', {'key': obj['identifier'], 'fields': [k for k in obj if k != 'identifier']}
        return 'json', {'key': '', 'fields': list(obj.keys())}
    # notification binary header [version:4|type:4]?
    if raw:
        b0 = raw[0]
        ver, typ = (b0 >> 4) & 0xF, b0 & 0xF
        if ver in (2, 3, 4, 15):
            rest = raw[1:].decode('utf-8', 'replace')
            return 'notification', {'key': f'v{ver} type{typ}', 'body': rest[:200]}
    return 'binary', {'key': '', 'len': len(raw), 'head': raw[:16].hex()}

if __name__ == '__main__':
    if len(sys.argv) < 2:
        print('usage: python3 parse.py <out-dir>'); sys.exit(2)
    main(sys.argv[1])
