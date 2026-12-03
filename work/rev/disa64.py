import sys
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM

PATH='work/lib64/libVPhoneGaGaLib.so'
f=open(PATH,'rb'); e=ELFFile(f)

def va2off(va):
    for seg in e.iter_segments():
        if seg['p_type']=='PT_LOAD':
            if seg['p_vaddr']<=va<seg['p_vaddr']+seg['p_filesz']:
                return seg['p_offset']+(va-seg['p_vaddr'])
    return None

def read(va,n):
    o=va2off(va)
    f.seek(o); return f.read(n)

md=Cs(CS_ARCH_ARM64, CS_MODE_ARM)
md.detail=True

def dis(va,n,name=''):
    code=read(va,n)
    print(f'==== {name} {hex(va)} len={n}')
    for i in md.disasm(code,va):
        line=f'{i.address:08x}  {i.mnemonic:8s} {i.op_str}'
        print(line)

if __name__=='__main__':
    va=int(sys.argv[1],16); n=int(sys.argv[2])
    dis(va,n,sys.argv[3] if len(sys.argv)>3 else '')
