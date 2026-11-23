import sys
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
path=sys.argv[1]; target=int(sys.argv[2],0); n=int(sys.argv[3]) if len(sys.argv)>3 else 60
f=open(path,'rb'); elf=ELFFile(f)
names={}
for s in elf.get_section_by_name('.dynsym').iter_symbols():
    if s.name and s['st_shndx']!='SHN_UNDEF': names[s['st_value']]=s.name
text=elf.get_section_by_name('.text'); base=text['sh_addr']; data=text.data()
md=Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
off=target-base; c=0
for ins in md.disasm(data[off:off+n*4], target):
    tgt=''
    if ins.mnemonic in ('bl','b') :
        try:
            t=int(ins.op_str.replace('#',''),0); tgt='  -> '+names.get(t,f'sub_{t:x}')
        except: pass
    print(f"0x{ins.address:x}: {ins.mnemonic:8} {ins.op_str}{tgt}")
    c+=1
    if ins.mnemonic=='ret' or c>=n: break
