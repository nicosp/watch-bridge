#!/usr/bin/env python3
"""Static privacy audit of Samsung's WSM libraries (libwsm2.so, libwsm2_jni.so).

Answers: what can this code reach outside itself? A shared library can only act
on the system through (a) functions it imports, (b) raw system-call
instructions, (c) libraries it loads at runtime (dlopen/dlsym), or (d) for JNI
code, Java methods reached through the JNIEnv table. This script checks all four.

    python3 re/wsm_audit.py private/re/lib/lib/arm64-v8a/libwsm2.so \
                            private/re/lib/lib/arm64-v8a/libwsm2_jni.so \
                            [--jni-h /usr/lib/jvm/default-java/include/jni.h]

Needs pyelftools and capstone (pip install pyelftools capstone). The libraries
come from re/decompile.sh or a manual unzip (see SAMSUNG-BLOB.md).
"""
import argparse
import hashlib
import re
import sys

from capstone import CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN, Cs
from elftools.elf.elffile import ELFFile

NETWORK = {"socket", "connect", "bind", "listen", "accept", "accept4", "send", "sendto",
           "sendmsg", "recv", "recvfrom", "recvmsg", "getaddrinfo", "gethostbyname"}
LOADING = {"dlopen", "dlsym", "android_dlopen_ext", "dlvsym"}
PROCESS = {"fork", "vfork", "execve", "execv", "execvp", "system", "popen", "posix_spawn"}
# arm64 syscall numbers worth naming
SYSCALLS = {278: "getrandom", 198: "socket", 203: "connect", 206: "sendto", 56: "openat",
            221: "execve", 220: "clone"}


class Lib:
    def __init__(self, path):
        self.path = path
        self.raw = open(path, "rb").read()
        self.elf = ELFFile(open(path, "rb"))
        self.md = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
        text = self.elf.get_section_by_name(".text")
        self.code = list(self.md.disasm(text.data(), text["sh_addr"]))
        dsym = self.elf.get_section_by_name(".dynsym")
        self.dsym = dsym
        self.imports = sorted({s.name for s in dsym.iter_symbols()
                               if s["st_shndx"] == "SHN_UNDEF" and s.name})
        self.needed = [t.needed for t in self.elf.get_section_by_name(".dynamic").iter_tags()
                       if t.entry.d_tag == "DT_NEEDED"]
        rela = self.elf.get_section_by_name(".rela.plt")
        self.slots = {r["r_offset"]: dsym.get_symbol(r["r_info_sym"]).name for r in rela.iter_relocations()}
        plt = self.elf.get_section_by_name(".plt")
        self.plt_lo, self.plt_hi = plt["sh_addr"], plt["sh_addr"] + plt["sh_size"]
        self.stubs = {}
        ins = list(self.md.disasm(plt.data(), plt["sh_addr"]))
        for a, b in zip(ins, ins[1:]):
            if a.mnemonic == "adrp" and b.mnemonic == "ldr" and a.op_str.startswith("x16"):
                slot = int(a.op_str.split("#")[1], 16) + int(b.op_str.split("#")[1].rstrip("]"), 16)
                if slot in self.slots:
                    self.stubs[a.address] = self.slots[slot]

    def cstr(self, va):
        for s in self.elf.iter_sections():
            a = s["sh_addr"]
            if a and a <= va < a + s["sh_size"]:
                return s.data()[va - a:va - a + 200].split(b"\0")[0].decode("latin-1")
        return None

    def calls(self, name):
        """Yield (index, address) of every direct call to an imported function."""
        for i, c in enumerate(self.code):
            if c.mnemonic in ("bl", "b") and c.op_str.startswith("#"):
                if self.stubs.get(int(c.op_str[1:], 16)) == name:
                    yield i, c.address

    def reg_const(self, i, reg):
        """Constant loaded into a register shortly before instruction i (mov/adrp+add)."""
        low = None                      # pending ":lo12:" part of an adrp+add pair
        for p in reversed(self.code[max(0, i - 16):i]):
            ops = p.op_str.replace(" ", "")
            if not ops.startswith(f"{reg},"):
                continue
            src = ops[len(reg) + 1:]
            if p.mnemonic == "add" and src.startswith(f"{reg},#"):
                low = int(src.split("#")[1], 16)
            elif p.mnemonic == "adrp":
                return int(src.lstrip("#"), 16) + (low or 0)
            elif p.mnemonic in ("mov", "movz") and src.startswith("#"):
                return int(src[1:], 0)
            elif p.mnemonic == "mov" and src in ("wzr", "xzr"):
                return 0
            elif p.mnemonic == "mov" and low is None:
                reg = src                   # value copied from another register: follow it
            else:
                return None
        return None

    def address_taken_imports(self):
        """Imports whose address the code loads (for indirect calls) instead of calling directly."""
        taken = set()
        for a, b in zip(self.code, self.code[1:]):
            if a.mnemonic != "adrp" or b.mnemonic not in ("ldr", "add"):
                continue
            ra = a.op_str.split(",")[0]
            if not re.match(rf"\w+, \[?{ra}\b", b.op_str):
                continue
            try:
                t = int(a.op_str.split("#")[1], 16) + int(b.op_str.split("#")[-1].rstrip("]"), 16)
            except ValueError:
                continue
            if t in self.slots:
                taken.add(self.slots[t])
            elif self.plt_lo <= t < self.plt_hi:
                taken.add(self.stubs.get(t, f"plt@{t:#x}"))
        rd = self.elf.get_section_by_name(".rela.dyn")
        for r in rd.iter_relocations():
            if self.plt_lo <= r["r_addend"] < self.plt_hi:
                taken.add(self.stubs.get(r["r_addend"], "plt"))
        return taken


def jni_names(path):
    h = open(path).read()
    m = re.search(r"struct JNINativeInterface_?\s*\{(.*?)\};", h, re.S)
    body = m.group(1)
    fields = re.findall(r"void\s*\*\s*(reserved\d)\s*;|\(\s*(?:JNICALL\s*)?\*\s*(\w+)\s*\)\s*\(", body)
    return [a or b for a, b in fields]


def jni_calls(lib, names):
    used = {}
    for i, c in enumerate(lib.code):
        if c.mnemonic != "blr":
            continue
        for p in reversed(lib.code[max(0, i - 12):i]):
            m = re.match(rf"{c.op_str}, \[x\d+, #(0x[0-9a-f]+)\]$", p.op_str)
            if p.mnemonic == "ldr" and m:
                off = int(m.group(1), 16)
                if off % 8 == 0 and off // 8 < len(names):
                    used[names[off // 8]] = used.get(names[off // 8], 0) + 1
                break
    return used


def audit(path, names):
    lib = Lib(path)
    print(f"\n=== {path.rsplit('/', 1)[-1]}")
    print("sha256:", hashlib.sha256(lib.raw).hexdigest())
    print("links against:", ", ".join(lib.needed))
    funcs = [n for n in lib.imports if not n.startswith("WSM_")]
    print(f"imports ({len(lib.imports)}):", " ".join(funcs),
          f"+ {len(lib.imports) - len(funcs)} WSM_* functions" if len(funcs) != len(lib.imports) else "")
    for label, group in (("network", NETWORK), ("dynamic loading", LOADING), ("process creation", PROCESS)):
        hit = sorted(group & set(lib.imports))
        print(f"  {label} imports:", ", ".join(hit) if hit else "none")
    svc = [hex(c.address) for c in lib.code if c.mnemonic in ("svc", "hvc", "smc")]
    print("  raw system-call instructions:", ", ".join(svc) if svc else "none")
    taken = lib.address_taken_imports()
    print("  imports used through function pointers:", ", ".join(sorted(taken)) if taken else "none")
    for i, a in lib.calls("syscall"):
        n = lib.reg_const(i, "w0")
        print(f"  syscall() at {a:#x}: number {n} ({SYSCALLS.get(n, 'unknown') if n is not None else 'not constant!'})")
    for fn in ("open", "fopen", "openat"):
        for i, a in lib.calls(fn):
            p = lib.reg_const(i, "x0")
            flags = lib.reg_const(i, "w1")
            print(f"  {fn}() at {a:#x}: path {lib.cstr(p)!r}" + (f", flags {flags}" if flags is not None else ""))
    for i, a in lib.calls("write"):
        fd = lib.reg_const(i, "w0")
        print(f"  write() at {a:#x}: fd {fd}" + (" (stderr)" if fd == 2 else ""))
    if names and any(n.startswith("Java_") for n in (s.name for s in lib.dsym.iter_symbols())):
        used = jni_calls(lib, names)
        print("  JNI functions called:", ", ".join(f"{k} x{v}" for k, v in sorted(used.items(), key=lambda x: -x[1])))
        risky = [k for k in used if k.startswith(("FindClass", "CallStatic", "GetStatic", "DefineClass", "RegisterNatives"))]
        print("  JNI class lookup / static calls:", ", ".join(risky) if risky else "none")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("libs", nargs="+")
    ap.add_argument("--jni-h", default="/usr/lib/jvm/default-java/include/jni.h",
                    help="jni.h from a JDK or the NDK, to name JNIEnv calls")
    a = ap.parse_args()
    try:
        names = jni_names(a.jni_h)
    except (OSError, AttributeError):
        names = None
        print("(jni.h not found: JNI calls not named; pass --jni-h)", file=sys.stderr)
    for p in a.libs:
        audit(p, names)


if __name__ == "__main__":
    main()
