#!/usr/bin/env python3
"""Every relative link in the repository's Markdown files points at a file or folder that exists.

Checks [text](target), <img src="target"> and [ref]: target. Web links, in-page anchors and
GitHub's own pages (../../issues, ../../pulls) are not checked. Usage: re/doc-links.py [repo root]
"""
import os, re, subprocess, sys

root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
os.chdir(root)
files = [f for f in subprocess.check_output(['git', 'ls-files', '*.md'], text=True).split('\n') if f and not f.startswith('private/')]
LINK = re.compile(r'\]\(([^)\s]+)\)|<img[^>]*\bsrc="([^"]+)"|^\[[^\]]*\]:\s*(\S+)', re.M)
FENCE = re.compile(r'^```.*?^```', re.M | re.S)
bad = []
for f in files:
    text = FENCE.sub('', open(f, encoding='utf-8').read())
    for m in LINK.finditer(text):
        t = next(g for g in m.groups() if g is not None)
        if re.match(r'^[a-z][a-z0-9+.-]*:', t) or t.startswith('#') or re.match(r'^(\.\./)+(issues|pulls|releases|discussions)\b', t):
            continue
        path = t.split('#', 1)[0]
        if not path:
            continue
        if not os.path.exists(os.path.normpath(os.path.join(os.path.dirname(f), path))):
            bad.append(f'{f}: {t}')
for b in bad:
    print(b)
print(f'RESULT: {len(files)} Markdown files, {len(bad)} broken link(s)')
sys.exit(1 if bad else 0)
