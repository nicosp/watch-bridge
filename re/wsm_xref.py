import sys
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
path=sys.argv[1]; targets=set(int(x,0) for x in sys.argv[2:])
f=open(path,'rb'); elf=ELFFile(f)
names={}
for s in elf.get_section_by_name('.dynsym').iter_symbols():
    if s.name and s['st_shndx']!='SHN_UNDEF': names[s['st_value']]=(s.name,s['st_size'])
text=elf.get_section_by_name('.text'); base=text['sh_addr']; data=text.data()
md=Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
# scan all exported funcs; report which call a target
funcs=sorted([(a,n,sz) for a,(n,sz) in names.items() if sz>0])
res={t:[] for t in targets}
for a,n,sz in funcs:
    off=a-base
    if off<0 or off+sz>len(data): continue
    for ins in md.disasm(data[off:off+sz], a):
        if ins.mnemonic=='bl':
            try: t=int(ins.op_str.replace('#',''),0)
            except: continue
            if t in res: res[t].append(n)
for t in targets:
    tn=names.get(t,('?',0))[0]
    print(f"\ncallers of {tn} (0x{t:x}): {len(res[t])}")
    for c in sorted(set(res[t]))[:25]: print("   ",c)
