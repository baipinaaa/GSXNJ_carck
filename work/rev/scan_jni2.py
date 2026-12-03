from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
text=[s for s in e.iter_sections() if s.name=='.text'][0]
va0=text['sh_addr']; off0=text['sh_offset']; size=text['sh_size']
code=data[off0:off0+size]
md=Cs(CS_ARCH_ARM64, CS_MODE_ARM); md.detail=True
NAME={0x30:'FindClass',0x108:'GetMethodID',0x2f0:'GetFieldID',0x2f8:'GetObjectField',0x320:'GetIntField',
0x328:'GetLongField',0x330:'GetBooleanField',0x338:'GetFloatField',0x360:'SetBooleanField',0x368:'SetIntField',
0x370:'SetLongField',0x378:'SetObjectField',0x538:'NewStringUTF',0x388:'GetStaticMethodID',0x1a0:'GetStaticFieldID'}
hits={}
for ins in md.disasm(code,va0):
    if ins.mnemonic=='ldr' and len(ins.operands)==2:
        op=ins.operands[1]
        if op.type==3:
            d=op.mem.disp
            if d in NAME:
                hits.setdefault(NAME[d],[]).append(ins.address)
for k,v in sorted(hits.items(), key=lambda x:-len(x[1])):
    print(f'{k:18s} {len(v):4d}  ', ' '.join(hex(x) for x in v[:8]))
