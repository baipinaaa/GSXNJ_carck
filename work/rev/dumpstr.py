from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
from unicorn import *
from unicorn.arm64_const import *
import re

PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
segs=[(s['p_vaddr'],s['p_offset'],s['p_filesz'],s['p_memsz']) for s in e.iter_segments() if s['p_type']=='PT_LOAD']
text=[s for s in e.iter_sections() if s.name=='.text'][0]
code=data[text['sh_offset']:text['sh_offset']+text['sh_size']]
md=Cs(CS_ARCH_ARM64,CS_MODE_ARM)
# find marker: eor with imm 0x66666666
marks=[]
for i in md.disasm(code,text['sh_addr']):
    if i.mnemonic=='eor' and '0x66666666' in i.op_str:
        marks.append(i.address)
print('marks',len(marks))
# dedupe to cluster starts
starts=[]
for a in marks:
    if not starts or a-starts[-1] > 0x400:
        starts.append(max(text['sh_addr'], a-0x180))
print('clusters',len(starts))
