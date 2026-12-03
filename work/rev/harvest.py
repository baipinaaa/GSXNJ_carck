import sys, re
from elftools.elf.elffile import ELFFile
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM, CS_OPT_DETAIL
from unicorn import *
from unicorn.arm64_const import *

PATH='work/lib64/libVPhoneGaGaLib.so'
data=open(PATH,'rb').read()
e=ELFFile(open(PATH,'rb'))
PAGE=0x1000
mu=Uc(UC_ARCH_ARM64, UC_MODE_ARM)
mapped=set()
def maprange(a,b):
    a&=~(PAGE-1); b=(b+PAGE-1)&~(PAGE-1)
    try:
        mu.mem_map(a,b-a); mapped.add((a,b))
    except UcError:
        pass
for s in e.iter_segments():
    if s['p_type']=='PT_LOAD':
        maprange(s['p_vaddr'], s['p_vaddr']+s['p_memsz'])
        mu.mem_write(s['p_vaddr'], data[s['p_offset']:s['p_offset']+s['p_filesz']])
STACK=0x10000000; maprange(STACK, STACK+0x20000)
HEAP=0x20000000; maprange(HEAP, HEAP+0x20000)
mu.reg_write(UC_ARM64_REG_SP, STACK+0x10000)
mu.reg_write(UC_ARM64_REG_X29, STACK+0x10000)
mu.reg_write(UC_ARM64_REG_X30, 0)
mu.reg_write(UC_ARM64_REG_X24, HEAP)

md=Cs(CS_ARCH_ARM64,CS_MODE_ARM); md.detail=True

def skip_call(uc, addr, size, user):
    try:
        for i in md.disasm(uc.mem_read(addr,4), addr):
            if i.mnemonic in ('bl','blr','b','br'):
                # treat bl/blr as return-to-lr
                uc.reg_write(UC_ARM64_REG_PC, addr+4 if i.mnemonic in ('bl','blr') else uc.reg_read(UC_ARM64_REG_PC))
                return
    except Exception:
        pass
mu.hook_add(UC_HOOK_CODE, skip_call)

results=set()
def run(start, n=0x300):
    mu.reg_write(UC_ARM64_REG_PC, start)
    mu.reg_write(UC_ARM64_REG_SP, STACK+0x10000)
    mu.reg_write(UC_ARM64_REG_X29, STACK+0x10000)
    try:
        mu.emu_start(start, 0, count=n)
    except UcError:
        pass
    for base,size in ((STACK,0x2000),(HEAP,0x4000)):
        try: buf=bytes(mu.mem_read(base,size))
        except UcError: continue
        for m in re.finditer(rb'[ -~]{5,80}', buf):
            results.add(m.group())

marks=[]
text=[s for s in e.iter_sections() if s.name=='.text'][0]
code=data[text['sh_offset']:text['sh_offset']+text['sh_size']]
for i in md.disasm(code,text['sh_addr']):
    if i.mnemonic=='eor' and '0x66666666' in i.op_str:
        marks.append(i.address)
print('marks',len(marks)); sys.stdout.flush()
step = int(sys.argv[1]) if len(sys.argv)>1 else 1
for k,a in enumerate(marks[::step]):
    run(max(text['sh_addr'], a-0x300))
print('strings', len(results))
out=[s.decode() for s in results]
for s in sorted(out):
    print(s)
