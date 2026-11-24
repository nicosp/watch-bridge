#!/usr/bin/env python3
"""Every way code can reach each exported function of libwsm2.so (static call-site map).

For each exported function it lists the places that could transfer control to it or take its
address, by kind:
  bl/b       direct branch or call to its entry (also b.cond/cbz/cbnz/tbz/tbnz targets)
  adr        single-instruction address of its entry
  adrp+add   two-instruction address of its entry (the usual way to take a function pointer)
  got        a dynamic relocation that names the symbol (GOT/PLT slot), plus code that loads it
  plt        a call into a PLT stub that jumps through such a slot
  data       an 8-byte value equal to its entry in a data section, or a relocation addend
  bridge     imported by a JNI bridge given with --bridge (Samsung's libwsm2_jni.so, ours)
A function with no site at all can only be reached by an address computed some other way
(arithmetic on another address); re/wsm-trap-test.sh checks those at run time.

Every site found is listed. Output: a JSON file (for re/wsm_trap.py --unreferenced) and a
Markdown table; both contain Samsung symbol names and addresses, so the default output goes
to private/ (kept out of the repository).

    .venv/bin/python re/wsm_callsites.py <libwsm2.so> [--bridge <libwsm2_jni.so>]... [--out <dir>]
"""
import argparse
import json
import pathlib
import struct
import sys

from capstone import CS_ARCH_ARM64, CS_MODE_ARM, Cs
from elftools.elf.elffile import ELFFile

BRANCHES = {"bl", "b", "cbz", "cbnz", "tbz", "tbnz"}


def imm(op):
    try:
        return int(op.strip().lstrip("#"), 16 if "0x" in op else 10)
    except ValueError:
        return None


def analyse(lib, bridges):
    f = open(lib, "rb")
    e = ELFFile(f)
    dyn = e.get_section_by_name(".dynsym")
    syms = list(dyn.iter_symbols())
    funcs = {}                                    # entry -> name
    for s in syms:
        if s.name and s["st_shndx"] != "SHN_UNDEF" and s["st_info"]["type"] == "STT_FUNC":
            funcs.setdefault(s["st_value"], s.name)
    size = {s["st_value"]: s["st_size"] for s in syms if s["st_value"] in funcs}
    sites = {a: [] for a in funcs}
    owner_starts = sorted(funcs)

    def owner(addr):                              # the exported function an address is in
        import bisect
        i = bisect.bisect_right(owner_starts, addr) - 1
        if i >= 0 and addr < owner_starts[i] + max(size[owner_starts[i]], 4):
            return funcs[owner_starts[i]]
        return "(not in an exported function)"

    # dynamic relocations: GOT/PLT slots naming a symbol, and addends equal to an entry
    slot = {}                                     # slot address -> function entry
    for rs in e.iter_sections():
        if not rs.name.startswith(".rela"):
            continue
        for r in rs.iter_relocations():
            si = r["r_info_sym"]
            if si and syms[si]["st_value"] in funcs and syms[si]["st_shndx"] != "SHN_UNDEF":
                a = syms[si]["st_value"]
                slot[r["r_offset"]] = a
                sites[a].append({"kind": "got", "at": hex(r["r_offset"]), "in": rs.name})
            add = r.entry.get("r_addend", 0) if hasattr(r, "entry") else 0
            if add in funcs:
                sites[add].append({"kind": "data", "at": hex(r["r_offset"]), "in": rs.name + " addend"})

    # raw 8-byte pointers in data sections
    for sec in e.iter_sections():
        if sec["sh_type"] in ("SHT_NOBITS", "SHT_DYNSYM", "SHT_SYMTAB", "SHT_RELA", "SHT_STRTAB", "SHT_GNU_HASH", "SHT_HASH") \
                or sec.name in (".text", ".plt") or not sec["sh_flags"] & 2:      # SHF_ALLOC only
            continue
        d = sec.data()
        for off in range(0, len(d) - 7, 4):
            v = struct.unpack_from("<Q", d, off)[0]
            if v in funcs:
                sites[v].append({"kind": "data", "at": hex(sec["sh_addr"] + off), "in": sec.name})

    md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    md.skipdata = True                            # data inside .text: skip it, keep decoding (else capstone stops there)
    # PLT stubs: which slot each one jumps through
    stubs = {}
    plt = e.get_section_by_name(".plt")
    if plt:
        pg = {}
        for i in md.disasm(plt.data(), plt["sh_addr"]):
            o = [x.strip() for x in i.op_str.split(",")]
            if i.mnemonic == "adrp":
                pg[o[0]] = imm(o[1])
            elif i.mnemonic == "ldr" and len(o) >= 2 and o[1].startswith("["):
                r = o[1].strip("[]")
                off = imm(o[2].rstrip("]!")) if len(o) > 2 else 0
                if r in pg and off is not None and pg[r] + off in slot:
                    stubs[i.address & ~0xF] = slot[pg[r] + off]

    # code: branches, adr, adrp+add, adrp+ldr of a slot, calls into PLT stubs
    for sec in e.iter_sections():
        if not (sec["sh_flags"] & 4) or sec.name == ".plt":                    # SHF_EXECINSTR
            continue
        pg = {}
        for i in md.disasm(sec.data(), sec["sh_addr"]):
            o = [x.strip() for x in i.op_str.split(",")]
            m = i.mnemonic.split(".")[0]
            if m in BRANCHES or i.mnemonic.startswith("b."):
                t = imm(o[-1])
                if t in funcs:
                    sites[t].append({"kind": "bl/b", "at": hex(i.address), "in": owner(i.address), "insn": i.mnemonic})
                elif t is not None and (t & ~0xF) in stubs:
                    a = stubs[t & ~0xF]
                    sites[a].append({"kind": "plt", "at": hex(i.address), "in": owner(i.address)})
            elif m == "adr":
                t = imm(o[1])
                if t in funcs:
                    sites[t].append({"kind": "adr", "at": hex(i.address), "in": owner(i.address)})
            elif m == "adrp":
                pg[o[0]] = imm(o[1])
            elif m == "add" and len(o) == 3 and o[1] in pg and o[2].startswith("#"):
                t = pg[o[1]] + imm(o[2])
                if t in funcs:
                    sites[t].append({"kind": "adrp+add", "at": hex(i.address), "in": owner(i.address)})
            elif m == "ldr" and len(o) >= 3 and o[1].startswith("[") and o[1].strip("[") in pg:
                off = imm(o[2].rstrip("]!"))
                if off is not None and pg[o[1].strip("[")] + off in slot:
                    a = slot[pg[o[1].strip("[")] + off]
                    sites[a].append({"kind": "got", "at": hex(i.address), "in": owner(i.address), "insn": "ldr"})

    # bridges: which exports each imports
    for b in bridges:
        be = ELFFile(open(b, "rb"))
        names = {s.name for s in be.get_section_by_name(".dynsym").iter_symbols() if s.name and s["st_shndx"] == "SHN_UNDEF"}
        for a, n in funcs.items():
            if n in names:
                sites[a].append({"kind": "bridge", "at": pathlib.Path(b).name, "in": b})
    return [{"name": funcs[a], "entry": hex(a), "size": size[a], "sites": sites[a]} for a in sorted(funcs)]


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("lib")
    ap.add_argument("--bridge", action="append", default=[])
    ap.add_argument("--out", default=str(pathlib.Path(__file__).resolve().parent.parent / "private" / "wsm-callsites"))
    a = ap.parse_args()
    res = analyse(a.lib, a.bridge)
    out = pathlib.Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "callsites.json").write_text(json.dumps(res, indent=1))
    lines = ["| function | entry | size | sites (kind: where) |", "|---|---|---|---|"]
    for r in res:
        s = "; ".join(f"{x['kind']}: {x['at']}" + (f" in {x['in']}" if x["kind"] not in ("bridge",) else "") for x in r["sites"]) or "none"
        lines.append(f"| {r['name']} | {r['entry']} | {r['size']} | {s} |")
    (out / "callsites.md").write_text("\n".join(lines) + "\n")
    none = [r for r in res if not r["sites"]]
    kinds = {}
    for r in res:
        for x in r["sites"]:
            kinds[x["kind"]] = kinds.get(x["kind"], 0) + 1
    print(f"{len(res)} exported functions; sites by kind: {dict(sorted(kinds.items()))}")
    print(f"{len(none)} exported functions with no site at all (only an address computed some other way could reach them)")
    print(f"written: {out}/callsites.json, {out}/callsites.md")


if __name__ == "__main__":
    sys.exit(main())
