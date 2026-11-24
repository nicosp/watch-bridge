#!/usr/bin/env python3
"""Checks the app's text resources (run-all-tests.sh; run with python3 -I).

1. No user-visible English hard-coded in app/src: text given to screens, dialogs, toasts and
   notifications must come from app/res/values/strings.xml, so it can be translated.
   (Developer diagnostics built with StringBuilder, e.g. WatchService.statusText, are English
   on purpose and aren't matched by these patterns.)
2. The manifest's labels are @string references.
3. Each translation (app/res/values-*/strings.xml) is well-formed, names only strings the
   English file has, and keeps each string's placeholders (%1$s, %2$d, ...) exactly: a
   mismatch would crash the app when that text is shown.

    python3 -I re/strings-check.py <repo root>
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else ".")
problems = []

# --- 1. hard-coded text: a call that shows text, given a string literal that starts with a letter
SHOWS = [
    r'\.set(?:Text|Title|Message|ContentTitle|ContentText|Hint|ContentDescription)\(\s*"[A-Za-z]',
    r'\bUi\.(?:note|text|header|button|switchRow)\(\s*\w+\s*,\s*\w+\s*,\s*"[A-Za-z]',
    r'\b(?:Ui\.)?toast\(\s*(?:\w+\s*,\s*)?"[A-Za-z]',
    r'\bNotify\.post\(\s*\w+\s*,\s*"[A-Za-z]',
    r'\bnew NotificationChannel\(\s*[\w"]+\s*,\s*"[A-Za-z]',
    r'\.set(?:Positive|Negative|Neutral)Button\(\s*"[A-Za-z]',
    r'\bAction\.Builder\(\s*\w+\s*,\s*"[A-Za-z]',
    r'\bmenu?\w*\.add\([^)]*,\s*"[A-Za-z]',
    r'\bm\.add\([^)]*,\s*"[A-Za-z]',
    r'\bToast\.makeText\(\s*\w+\s*,\s*"[A-Za-z]',
]
pat = re.compile('|'.join(SHOWS))
for f in sorted((root / "app/src").rglob("*.java")):
    for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
        if line.lstrip().startswith(("//", "*", "/*")):
            continue
        if pat.search(line):
            problems.append(f"{f.relative_to(root)}:{n}: hard-coded text: move it to app/res/values/strings.xml\n    {line.strip()[:140]}")

# --- 2. manifest labels
man = (root / "app/AndroidManifest.xml").read_text(encoding="utf-8")
for m in re.finditer(r'android:label="([^"]*)"', man):
    if not m.group(1).startswith("@string/"):
        problems.append(f'app/AndroidManifest.xml: android:label="{m.group(1)}" should be a @string/ reference')

# --- 3. translations
PH = re.compile(r"%(\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXc%]")


def texts(path):
    """name -> list of texts (one for a string, one per quantity for plurals)."""
    out = {}
    tree = ET.parse(path)
    for e in tree.getroot():
        name = e.get("name")
        if e.tag == "string":
            out[name] = ["".join(e.itertext())]
        elif e.tag == "plurals":
            out[name] = ["".join(i.itertext()) for i in e.findall("item")]
    return out


def placeholders(s):
    return sorted(m.group(0) for m in PH.finditer(s) if m.group(0) != "%%")


base_file = root / "app/res/values/strings.xml"
try:
    base = texts(base_file)
except ET.ParseError as e:
    problems.append(f"app/res/values/strings.xml: not well-formed: {e}")
    base = {}
for name, vals in base.items():
    for v in vals:
        ph = placeholders(v)
        if len(ph) > 1 and any("$" not in p for p in ph):
            problems.append(f"strings.xml: {name}: several placeholders need positions (%1$s, %2$s) so translations can reorder them")
for tf in sorted((root / "app/res").glob("values-*/strings.xml")):
    rel = tf.relative_to(root)
    try:
        tr = texts(tf)
    except ET.ParseError as e:
        problems.append(f"{rel}: not well-formed: {e}")
        continue
    for name, vals in tr.items():
        if name not in base:
            problems.append(f"{rel}: {name}: not in the English strings.xml (renamed or removed?)")
            continue
        want = placeholders(base[name][0])
        for v in vals:
            if placeholders(v) != want:
                problems.append(f"{rel}: {name}: placeholders {placeholders(v)} but the English has {want}")

for p in problems:
    print("  " + p)
langs = len(list((root / "app/res").glob("values-*/strings.xml")))
print(f"RESULT: {len(base)} strings, {langs} translation(s), {len(problems)} problem(s)")
sys.exit(1 if problems else 0)
