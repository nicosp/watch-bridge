#!/usr/bin/env python3
"""Instrument libwsm2.so for a run-time reachability proof: put a trap at the entry of functions.

Each chosen function's first instruction becomes `brk #N` (N = 1, 2, ... in the order listed),
so any call to it, however computed, stops the process with SIGTRAP at that entry; the crash
report names the function (Android symbolises with the library's export table). Nothing else in
the file changes: the tool checks that the patched copy differs from the input only in those
4-byte words, and writes a manifest next to it (<out>.traps.json: N -> function, entry).

Used through env.sh (WSM_TRAP=..., wsm_libs) by re/wsm-trap-test.sh; never for a build that
reaches users.

    .venv/bin/python re/wsm_trap.py <in.so> <out.so> <function|@unreferenced|@callsites=FILE>...
      @unreferenced      every export with no static site (re/wsm_callsites.py, run on <in.so>, with
                         the other .so files in its folder, i.e. the JNI bridge, as callers)
      @callsites=FILE    the same, from a callsites.json already written
"""
import json
import pathlib
import sys

from elftools.elf.elffile import ELFFile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))


def brk(n):
    return (0xD4200000 | (n << 5)).to_bytes(4, "little")


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 2
    src, dst, wanted = argv[0], argv[1], argv[2:]
    data = bytearray(pathlib.Path(src).read_bytes())
    e = ELFFile(open(src, "rb"))
    funcs = {}
    for s in e.get_section_by_name(".dynsym").iter_symbols():
        if s.name and s["st_shndx"] != "SHN_UNDEF" and s["st_info"]["type"] == "STT_FUNC":
            funcs.setdefault(s.name, s["st_value"])
    names = []
    for w in wanted:
        if w == "@unreferenced" or w.startswith("@callsites="):
            if w == "@unreferenced":
                import wsm_callsites
                # the JNI bridge packaged next to the library calls into it too: its imports count
                bridges = [str(b) for b in pathlib.Path(src).resolve().parent.glob("*.so") if b.resolve() != pathlib.Path(src).resolve()]
                res = wsm_callsites.analyse(src, bridges)
            else:
                res = json.loads(pathlib.Path(w.split("=", 1)[1]).read_text())
            names += [r["name"] for r in res if not r["sites"]]
        else:
            names += [n for n in w.split(",") if n]
    names = list(dict.fromkeys(names))                     # once each, in order
    unknown = [n for n in names if n not in funcs]
    if unknown:
        print("not exported by this library: " + ", ".join(unknown), file=sys.stderr)
        return 1
    if len(names) > 0xFFFF:
        print("too many functions for brk numbers", file=sys.stderr)
        return 1
    text = e.get_section_by_name(".text")
    manifest = []
    entries = {}
    for n in names:                                         # aliases share an entry: one trap, first name
        entries.setdefault(funcs[n], []).append(n)
    for i, (addr, ns) in enumerate(sorted(entries.items(), key=lambda kv: names.index(kv[1][0])), 1):
        off = text["sh_offset"] + addr - text["sh_addr"]    # file offset of the entry
        if not (text["sh_addr"] <= addr < text["sh_addr"] + text["sh_size"]):
            print(f"{ns[0]}: entry {addr:#x} is outside .text", file=sys.stderr)
            return 1
        data[off:off + 4] = brk(i)
        manifest.append({"brk": i, "entry": hex(addr), "functions": ns})
    orig = pathlib.Path(src).read_bytes()
    changed = [o for o in range(0, len(orig), 4) if orig[o:o + 4] != data[o:o + 4]]
    expect = sorted(text["sh_offset"] + int(m["entry"], 16) - text["sh_addr"] for m in manifest)
    if changed != expect:
        print("internal error: the patched copy differs in unexpected places", file=sys.stderr)
        return 1
    pathlib.Path(dst).write_bytes(bytes(data))
    pathlib.Path(dst + ".traps.json").write_text(json.dumps(manifest, indent=1))
    print(f"{len(manifest)} trap(s) at {sum(len(m['functions']) for m in manifest)} function(s): {dst}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
