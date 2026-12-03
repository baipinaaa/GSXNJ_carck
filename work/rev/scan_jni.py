from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM

PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
segs=[(s['p_vaddr'],s['p_offset'],s['p_filesz']) for s in e.iter_segments() if s['p_type']=='PT_LOAD']
text=[s for s in e.iter_sections() if s.name=='.text'][0]
va0=text['sh_addr']; off0=text['sh_offset']; size=text['sh_size']
code=data[off0:off0+size]
md=Cs(CS_ARCH_ARM64, CS_MODE_ARM); md.detail=True
WANT={0x1b0:'GetFieldID',0x1c0:'GetBooleanField',0x1e0:'GetIntField',0x1e8:'GetLongField',0x1a8:'GetMethodID',0x1d0:'GetObjectField',0x210:'SetBooleanField'}
hits={}
for ins in md.disasm(code,va0):
    if ins.mnemonic in ('ldr','str') and '#' in ins.op_str:
        try:
            mem=ins.operands[1].mem
        except Exception:
            continue
        d=mem.disp
        if d in WANT and ins.reg_name(ins.operands[1].mem.base) in ('x0','x1','x19','x20','x21','x8','x9','x10','x11','x12','x22','x23','x24','x25'):
            hits.setdefault(WANT[d],[]).append(ins.address)
for k,v in hits.items():
    print(k, len(v), [hex(x) for x in v[:20]])
