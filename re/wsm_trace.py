import sys
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN

path=sys.argv[1]
f=open(path,'rb'); elf=ELFFile(f)
names={}; sizes={}
dyn=elf.get_section_by_name('.dynsym')
for s in dyn.iter_symbols():
    if s['st_info']['type']=='STT_FUNC' and s['st_shndx']!='SHN_UNDEF' and s.name:
        names[s['st_value']]=s.name; sizes[s['st_value']]=s['st_size']
text=elf.get_section_by_name('.text'); base=text['sh_addr']; data=text.data()
# also map via symtab sizes for sub_ by scanning: we only know exported sizes; for sub_ guess 0x400
md=Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
def callees(addr):
    sz=sizes.get(addr, 0x600)
    off=addr-base
    if off<0 or off>=len(data): return []
    out=[]
    for ins in md.disasm(data[off:off+sz], addr):
        if ins.mnemonic in ('bl',):
            try: t=int(ins.op_str.replace('#',''),0)
            except: continue
            out.append(t)
        if ins.mnemonic in ('ret',): break
    return out
INTEREST=('EC_','ECDH','ECDSA','ec_GFp','AES','aes','SHA','sha','HMAC','hmac','md5','MD5','encBlock','decBlock','cbc_wb','DES','BN_mod_exp','RAND','rand','EVP','HKDF','RSA','curve','NID_','point','POINT')
def classify(n):
    return any(k in n for k in INTEREST)
start_names=sys.argv[2:]
addr_by_name={n:a for a,n in names.items()}
import collections
for sn in start_names:
    if sn not in addr_by_name: print("?",sn); continue
    seen=set(); q=[(addr_by_name[sn],0)]; leaves=collections.Counter()
    while q:
        a,d=q.pop()
        if a in seen or d>4: continue
        seen.add(a)
        for t in callees(a):
            nm=names.get(t)
            if nm and classify(nm):
                leaves[nm]+=1
            q.append((t,d+1))
    print(f"\n{sn} -> crypto primitives reached:")
    for nm,c in leaves.most_common(25): print(f"   {nm}")
    if not leaves: print("   (none named; indirect/virtual calls)")
