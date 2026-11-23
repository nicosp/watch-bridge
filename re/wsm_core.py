import sys
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN

path=sys.argv[1]
f=open(path,'rb'); elf=ELFFile(f)
# build addr->name for exported funcs
names={}
dyn=elf.get_section_by_name('.dynsym')
for s in dyn.iter_symbols():
    if s['st_info']['type']=='STT_FUNC' and s['st_shndx']!='SHN_UNDEF' and s.name:
        names[s['st_value']]=s.name
# imports of this lib
imp=[s.name for s in dyn.iter_symbols() if s['st_info']['type']=='STT_FUNC' and s['st_shndx']=='SHN_UNDEF' and s.name]
if '--imports' in sys.argv:
    print("IMPORTS:", len(imp)); [print("  ",i) for i in sorted(imp)]; sys.exit()

# disassemble a named function, list call targets (bl) resolved via PLT/relocs is hard;
# instead resolve bl within-file to local names
text=elf.get_section_by_name('.text')
base=text['sh_addr']; data=text.data()
md=Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN); md.detail=False
def disasm_fn(name):
    addr=[a for a,n in names.items() if n==name]
    if not addr: print("not found",name); return
    a=addr[0]
    # size from symtab
    sz=[s['st_size'] for s in dyn.iter_symbols() if s.name==name][0]
    off=a-base
    code=data[off:off+sz]
    calls=[]
    for ins in md.disasm(code,a):
        if ins.mnemonic=='bl':
            try: t=int(ins.op_str.replace('#',''),0)
            except: continue
            calls.append(names.get(t, f"sub_{t:x}"))
    from collections import Counter
    print(f"\n{name} (@0x{a:x}, {sz}b) calls:")
    for n,c in Counter(calls).most_common(20):
        print(f"   {c}x {n}")
for fn in sys.argv[2:]:
    if fn.startswith('--'): continue
    disasm_fn(fn)
