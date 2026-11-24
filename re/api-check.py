#!/usr/bin/env python3
"""Finds Android API calls that are newer than the app's minSdk and not behind a version check.

A small stand-in for Android Lint's NewApi check (the project has no Gradle). It reads the compiled
classes (javap), looks every android.* class, method and field they use up in the SDK's
api-versions.xml, and reports those added after minSdk. A method that compares
Build.VERSION.SDK_INT with a level counts as checked for APIs up to that level (coarse: the whole
method, like `if (SDK_INT >= 34) { ... }`). Calls inside a lambda or another method are not
covered by the caller's check: add a check there, or list them in re/api-check-allow.txt
("<Class> <api>", or "<Class> *" for a class only ever reached behind a check).

    re/api-check.py <classes dir> <api-versions.xml> <minSdk> [<allow file>]
Exit 1 if anything is reported. Constants (static final fields) are inlined by javac and can't be
seen; they are harmless at run time.
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def level(s):
    return 0 if s is None else int(float(s))          # "37.0" -> 37


def load_api(path):
    """{class: (since, [supers], {member: since})}; members are 'name(desc)' or 'name'."""
    api = {}
    for c in ET.parse(path).getroot().iter('class'):
        since = level(c.get('since', '1'))
        supers = [e.get('name') for e in c if e.tag in ('extends', 'implements')]
        members = {}
        for m in c:
            if m.tag in ('method', 'field'):
                members[m.get('name')] = level(m.get('since')) or since
        api[c.get('name')] = (since, supers, members)
    return api


def member_since(api, owner, member, seen=None):
    """Level of owner.member, walking superclasses and interfaces; None if not an SDK member."""
    seen = seen or set()
    if owner in seen or owner not in api:
        return None
    seen.add(owner)
    since, supers, members = api[owner]
    if member in members:
        return members[member]
    for s in supers:
        r = member_since(api, s, member, seen)
        if r is not None:
            return r
    return None


HEADER = re.compile(r'^(?:[\w ]*?)(?:class|interface) ([\w.$]+)(?: extends ([\w.$, ]+?))?(?: implements ([\w.$, ]+))? \{$')
METHOD = re.compile(r'^  [^ ].*\(.*\).*;$|^  static \{\};$')   # "  public void f(int) throws X;"
REF = re.compile(r'// (Method|InterfaceMethod|Field|class) ([\w/$]+)(?:\.("?[\w<>$]+"?):([^ ]+))?')
GUARD = re.compile(r'getstatic\s+#\d+\s+// Field android/os/Build\$VERSION\.SDK_INT:I')
CONST = re.compile(r'(?:bipush|sipush)\s+(\d+)|iconst_(\d)')


def strip_generics(s):
    """'implements Foo<A, B<C>>' -> 'implements Foo' (class headers carry type arguments)."""
    prev = None
    while prev != s:
        prev, s = s, re.sub(r'<[^<>]*>', '', s)
    return s


def javap(classes):
    files = sorted(str(p) for p in Path(classes).rglob('*.class'))
    out = []
    for i in range(0, len(files), 200):                # keep the command line short
        out.append(subprocess.run(['javap', '-c', '-p'] + files[i:i + 200], capture_output=True, text=True, check=True).stdout)
    return '\n'.join(out)


def main():
    classes, api_xml, min_sdk = sys.argv[1], sys.argv[2], int(sys.argv[3])
    allow = set()
    if len(sys.argv) > 4 and Path(sys.argv[4]).is_file():
        for line in Path(sys.argv[4]).read_text().splitlines():
            line = line.split('#', 1)[0].strip()
            if line:
                allow.add(line)
    api = load_api(api_xml)

    ours = {}                                          # our class -> its super / interfaces (to resolve inherited SDK members)
    findings = []
    cls = method = None
    guard = 0
    pending_guard = False
    for line in javap(classes).splitlines():
        h = HEADER.match(strip_generics(line.strip())) if not line.startswith(' ') else None
        if h:
            cls = h.group(1).replace('.', '/')
            ours[cls] = [s.strip().replace('.', '/') for g in (h.group(2), h.group(3)) if g for s in g.split(',')]
            method, guard = None, 0
            continue
        if METHOD.match(line):
            method, guard = line.strip(), 0
            continue
        if GUARD.search(line):
            pending_guard = True
            continue
        if pending_guard:
            c = CONST.search(line)
            if c:
                guard = max(guard, int(c.group(1) or c.group(2)))
            pending_guard = False
        r = REF.search(line)
        if not r or cls is None:
            continue
        kind, owner, name, desc = r.groups()
        if kind != 'class' and name is None:           # "// Method foo:()V": a member of this same class
            continue
        owner = owner.strip('"')
        if kind == 'class':
            since = api[owner][0] if owner in api else None
            what = owner
        else:
            name = name.strip('"')
            member = name + desc if kind != 'Field' else name
            o, since = owner, None
            chain = [owner]
            while chain:                               # our class -> its SDK superclass
                o = chain.pop(0)
                if o in api:
                    since = member_since(api, o, member)
                    break
                chain += ours.get(o, [])
            what = owner + '.' + name
        if since is None or since <= min_sdk or since <= guard:
            continue
        key = cls.split('/')[-1] + ' ' + what
        if key in allow or key.split(' ')[0].split('$')[0] + ' *' in allow:   # "<Class> *": the whole class (and its inner classes)
            continue
        findings.append((since, cls.split('/')[-1], (method or '?').split('(')[0].split()[-1], what))

    for since, c, m, what in sorted(set(findings)):
        print(f'API {since}: {c}.{m} uses {what}')
    if findings:
        print(f'{len(set(findings))} use(s) of APIs newer than minSdk {min_sdk} without a version check '
              '(guard with Build.VERSION.SDK_INT, or list "<Class> <api>" in re/api-check-allow.txt with the reason)')
        return 1
    print(f'OK: nothing newer than minSdk {min_sdk} is used without a version check')
    return 0


if __name__ == '__main__':
    sys.exit(main())
