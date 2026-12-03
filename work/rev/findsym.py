from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
def va2off(va):
    for s in e.iter_segments():
        if s['p_type']=='PT_LOAD' and s['p_vaddr']<=va<s['p_vaddr']+s['p_filesz']:
            return s['p_offset']+(va-s['p_vaddr'])
md=Cs(CS_ARCH_ARM64,CS_MODE_ARM)
def prologue(addr, back=0x600):
    code=data[va2off(addr-back):va2off(addr)]
    ins=list(md.disasm(code,addr-back))
    cands=[i.address for i in ins if (i.mnemonic=='stp' and i.op_str.startswith('x29, x30')) or (i.mnemonic=='sub' and i.op_str.startswith('sp, sp'))]
    return cands[-3:] if cands else []
if __name__=='__main__':
    import sys
    a=int(sys.argv[1],16)
    print([hex(x) for x in prologue(a)])
