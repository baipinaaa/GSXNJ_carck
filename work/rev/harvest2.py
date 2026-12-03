import sys, re
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
from unicorn import *
from unicorn.arm64_const import *

PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
PAGE=0x1000
mu=Uc(UC_ARCH_ARM64, UC_MODE_ARM)
def maprange(a,b):
    a&=~(PAGE-1); b=(b+PAGE-1)&~(PAGE-1)
    try: mu.mem_map(a,b-a)
    except UcError: pass
maprange(0,0x4000)          # zero page trap absorber
for s in e.iter_segments():
    if s['p_type']=='PT_LOAD':
        maprange(s['p_vaddr'], s['p_vaddr']+s['p_memsz'])
        mu.mem_write(s['p_vaddr'], data[s['p_offset']:s['p_offset']+s['p_filesz']])
STACK=0x10000000; maprange(STACK, STACK+0x40000)
HEAP=0x20000000; maprange(HEAP, HEAP+0x40000)

text=[s for s in e.iter_sections() if s.name=='.text'][0]
code=data[text['sh_offset']:text['sh_offset']+text['sh_size']]
md=Cs(CS_ARCH_ARM64,CS_MODE_ARM)
marks=[i.address for i in md.disasm(code,text['sh_addr']) if i.mnemonic=='eor' and '0x66666666' in i.op_str]
ins=list(md.disasm(code,text['sh_addr']))
starts=[i.address for i in ins if i.mnemonic=='stp' and i.op_str.startswith('x29, x30, [sp, #-')]
print('marks',len(marks),'fnstarts',len(starts)); sys.stdout.flush()
import bisect
res=set()
step=int(sys.argv[1]) if len(sys.argv)>1 else 1
for a in marks[::step]:
    k=bisect.bisect_left(starts,a)-1
    if k<0: continue
    start=starts[k]
    for r in range(31): mu.reg_write(UC_ARM64_REG_X0+r, 0)
    mu.reg_write(UC_ARM64_REG_SP, STACK+0x20000)
    mu.reg_write(UC_ARM64_REG_X29, STACK+0x20000)
    mu.reg_write(UC_ARM64_REG_LR, 0)
    try:
        mu.emu_start(start, 0, count=4000)
    except UcError:
        pass
    for base,size in ((STACK,0x8000),(HEAP,0x8000)):
        try: buf=bytes(mu.mem_read(base,size))
        except UcError: continue
        for m in re.finditer(rb'[ -~]{6,90}', buf):
            res.add(m.group())
print('strings', len(res))
open('work/rev/native_strings.txt','w',encoding='utf-8').write('\n'.join(sorted(s.decode() for s in res)))
