#!/usr/bin/env python3
"""Bytecode-level comparison of the service classes in Samsung watch plugins.

  dexdump -d classes*.dex | plugin_classes.py extract OUTDIR
      Writes one normalized disassembly file per service class to OUTDIR.
      Normalization drops what changes between builds without changing
      behaviour: dex pool indices, code offsets, debug info (line numbers,
      local names) and resource IDs (0x7f......).

  plugin_classes.py compare BASEDIR OTHERDIR
      Per package: classes identical / differing / only in one, then the
      string constants (JSON message names, keys, URIs) that appear in only
      one of the two, with the plugin package name masked.

Works on dexdump output rather than decompiled Java, because jadx output
differs between APKs even for identical bytecode (stripped parameter names,
constant inlining).
"""
import collections, hashlib, os, re, sys

PREFIXES = ('Lcom/samsung/android/hostmanager/', 'Lcom/samsung/accessory/goproviders/',
            'Lcom/samsung/accessory/saproviders/', 'Lcom/samsung/accessory/saweather/',
            'Lcom/samsung/accessory/safiletransfer/')


def extract(out):
    os.makedirs(out, exist_ok=True)
    sys.stdin.reconfigure(errors='surrogateescape')
    cur, buf, skip = None, [], False

    def flush():
        if cur:
            path = os.path.join(out, cur.strip('L;').replace('/', '.'))
            with open(path, 'w', errors='surrogateescape') as f:
                f.write('\n'.join(buf) + '\n')

    for line in sys.stdin:
        s = line.strip()
        m = re.match(r"Class descriptor\s*:\s*'(L[^']+;)'", s)
        if m:
            flush()
            cur = m.group(1) if m.group(1).startswith(PREFIXES) else None
            buf, skip = [], False
            continue
        if cur is None:
            continue
        if s.startswith(('positions', 'locals')):
            skip = True
            continue
        if skip:
            if s == '' or re.match(r'0x[0-9a-f]+ (line=|- 0x)', s):
                continue
            skip = False
        if s.startswith(('Class #', 'source_file_idx', 'Source file')):
            continue
        if re.match(r'(code -|insns size|catches|0x[0-9a-f]+ - 0x[0-9a-f]+)', s):
            continue
        if re.match(r'[0-9a-f]{6}:\s+\|\[', s):          # method header with file offset
            continue
        s = re.sub(r'^[0-9a-f]{6}:\s(?:[0-9a-f]{4} ?)+\s*\|[0-9a-f]{4}: ', '', s)
        s = re.sub(r'(string|type|field|method|call_site|method_handle|proto)@[0-9a-f]+', '', s)
        s = re.sub(r'// [+-]?[0-9a-f]{4}', '// off', s)
        s = re.sub(r'#int 21\d{8}', '#int RID', s)
        s = re.sub(r'#?(0x)?7f[0-9a-f]{6}\b', 'RID', s)
        s = re.sub(r'(goto[/\w]*|if-\w+ [^,]*(?:, \w+)*,) [0-9a-f]{4}', r'\1 L', s)
        s = re.sub(r'^\(in L[^;]+;\)$', '', s)
        buf.append(s)
    flush()


def group(cls):
    p = cls.split('.')
    return '.'.join(p[3:5])


def compare(base, other):
    def load(d):
        return {f: open(os.path.join(d, f), 'rb').read() for f in os.listdir(d)}
    A, B = load(base), load(other)
    st = collections.defaultdict(lambda: [0, 0, 0, 0])
    for c in set(A) | set(B):
        g = group(c)
        if c in A and c in B:
            st[g][0 if hashlib.sha1(A[c]).digest() == hashlib.sha1(B[c]).digest() else 1] += 1
        elif c in A:
            st[g][2] += 1
        else:
            st[g][3] += 1
    nb, no = os.path.basename(base.rstrip('/')), os.path.basename(other.rstrip('/'))
    print(f'== classes: same / differ / only-{nb} / only-{no}')
    for g, v in sorted(st.items(), key=lambda kv: -sum(kv[1][1:])):
        if sum(v[1:]):
            print(f'  {g:40s} {v}')
    print(f'  ({sum(1 for v in st.values() if not sum(v[1:]))} packages identical)')

    mask = lambda s: re.sub(r'gear[a-z]plugin', 'gearXplugin', re.sub(r'\bGear[A-Z]\b', 'GearX', s))
    def strings(M):
        r = collections.defaultdict(set)
        for c, data in M.items():
            for m in re.finditer(rb'const-string(?:/jumbo)? v\d+, "(.*)" //', data):
                r[group(c)].add(mask(m.group(1).decode('utf-8', 'replace')))
        return r
    SA, SB = strings(A), strings(B)
    print('== string constants only in one side')
    for g in sorted(set(SA) | set(SB)):
        a, b = SA.get(g, set()), SB.get(g, set())
        if a != b:
            print(f'  {g}: -{nb}: {sorted(a - b)[:30]}')
            print(f'  {" " * len(g)}  +{no}: {sorted(b - a)[:30]}')


if __name__ == '__main__':
    if len(sys.argv) == 3 and sys.argv[1] == 'extract':
        extract(sys.argv[2])
    elif len(sys.argv) == 4 and sys.argv[1] == 'compare':
        compare(sys.argv[2], sys.argv[3])
    else:
        sys.exit(__doc__)
