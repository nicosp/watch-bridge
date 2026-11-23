import sys
from elftools.elf.elffile import ELFFile

def syms(path):
    exp, imp = [], []
    with open(path,'rb') as f:
        elf = ELFFile(f)
        for secname in ('.dynsym','.symtab'):
            sec = elf.get_section_by_name(secname)
            if not sec: continue
            for s in sec.iter_symbols():
                n = s.name
                if not n: continue
                info = s['st_info']['type']
                if info != 'STT_FUNC': continue
                if s['st_shndx'] == 'SHN_UNDEF':
                    imp.append(n)
                else:
                    exp.append((n, s['st_value'], s['st_size']))
            break
    return exp, imp

for p in sys.argv[1:]:
    exp, imp = syms(p)
    print(f"\n===== {p.split('/')[-1]}  exports={len(exp)} imports={len(imp)}")
    print("-- exported funcs (name @addr size):")
    for n,a,sz in sorted(exp, key=lambda x:-x[2])[:40]:
        print(f"   {n}  @0x{a:x}  {sz}b")
    # crypto primitives actually imported/linked
    crypto = sorted(set(i for i in imp if any(k in i for k in
        ('AES','ECDH','ECDSA','EC_','SHA','HMAC','EVP','BN_','RAND','RSA','DH_','CMAC','HKDF','PKCS','MD5','curve','NID'))))
    print(f"-- crypto imports ({len(crypto)}):")
    for c in crypto[:60]:
        print("   ", c)
